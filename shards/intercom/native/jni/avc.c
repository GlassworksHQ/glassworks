/* SPDX-License-Identifier: MIT */
/* RFC 6184, single NAL and non-interleaved modes. A marker ends an access unit.
 * EPROTO asks baresip's video_stream_decode for a fresh picture (PLI or FIR). */
#include <errno.h>
#include <string.h>
#include <re.h>
#include <rem.h>
#include <baresip.h>
#include "avc.h"

enum { MAX_AU = 2 * 1024 * 1024 };
static const uint8_t start[] = {0, 0, 0, 1};

struct avc_rx {
	struct mbuf *au;
	struct avc_sets config;
	bool mode1, no_fmtp, synced, have_seq, damaged, idr, picture;
	uint16_t next;
	uint32_t ts;
	uint8_t fragment;
	size_t nal;
};

static void destroy(void *arg)
{
	struct avc_rx *rx = arg;
	mem_deref(rx->au);
}

static int parameter(struct avc_sets *cfg, const uint8_t *p, size_t n)
{
	if (n < 2 || (*p & 0x80)) return EPROTO;
	bool sps = (*p & 31) == H264_NALU_SPS;
	if (!sps && (*p & 31) != H264_NALU_PPS) return EPROTO;
	struct mbuf dst = sps ? (struct mbuf){.buf = cfg->sps, .size = sizeof(cfg->sps)}
	                      : (struct mbuf){.buf = cfg->pps, .size = sizeof(cfg->pps)};
	if (n > dst.size - sizeof(start) || avc_write(&dst, start, sizeof(start)) ||
	    avc_write(&dst, p, n)) return EPROTO;
	if (sps) cfg->sps_size = dst.end;
	else cfg->pps_size = dst.end;
	return 0;
}

struct avc_rx *avc_alloc(const char *fmtp, bool mode1)
{
	struct avc_rx *rx = mem_zalloc(sizeof(*rx), destroy);
	if (!rx) return NULL;
	rx->au = mbuf_alloc(8192);
	if (!rx->au) return mem_deref(rx);
	rx->mode1 = mode1;
	rx->no_fmtp = !str_isset(fmtp);

	/* Some stations only send the parameter sets in SDP. In-band sets
	 * supersede these and can recover from a missing or broken sprop. */
	struct pl params, sets;
	pl_set_str(&params, fmtp ? fmtp : "");
	if (fmt_param_get(&params, "sprop-parameter-sets", &sets)) {
		while (sets.l) {
			uint8_t data[sizeof(rx->config.sps)];
			size_t len = sizeof(data);
			const char *comma = memchr(sets.p, ',', sets.l);
			size_t n = comma ? (size_t)(comma - sets.p) : sets.l;
			if (n <= 2 * sizeof(data) && !base64_decode(sets.p, n, data, &len))
				parameter(&rx->config, data, len);
			if (!comma) break;
			sets.p += n + 1;
			sets.l -= n + 1;
		}
	}
	return rx;
}

static void clear_picture(struct avc_rx *rx)
{
	mbuf_rewind(rx->au);
	rx->fragment = 0;
	rx->idr = rx->picture = false;
}

void avc_reset(struct avc_rx *rx)
{
	clear_picture(rx);
	rx->synced = rx->have_seq = rx->damaged = false;
}

static int finish_nal(struct avc_rx *rx)
{
	const uint8_t *p = rx->au->buf + rx->nal;
	size_t n = rx->au->pos - rx->nal;
	switch (*p & 31) {
	case H264_NALU_SPS:
	case H264_NALU_PPS:
		return parameter(&rx->config, p, n);
	case H264_NALU_IDR_SLICE:
		rx->idr = true;
		rx->picture = true;
		break;
	case H264_NALU_SLICE:
		rx->picture = true;
		break;
	}
	return 0;
}

static int begin_nal(struct avc_rx *rx, uint8_t hdr)
{
	unsigned type = hdr & 31;
	if ((hdr & 0x80) || !type || type >= H264_NALU_STAP_A ||
	    rx->au->pos > MAX_AU - sizeof(start) - 1) return EPROTO;
	if (mbuf_write_mem(rx->au, start, sizeof(start))) return ENOMEM;
	rx->nal = rx->au->pos;
	return mbuf_write_u8(rx->au, hdr);
}

static int single(struct avc_rx *rx, const uint8_t *p, size_t n)
{
	if (n < 2 || begin_nal(rx, *p) || n - 1 > MAX_AU - rx->au->pos ||
	    mbuf_write_mem(rx->au, p + 1, n - 1)) return EPROTO;
	return finish_nal(rx);
}

static int unpack(struct avc_rx *rx, struct mbuf *mb)
{
	size_t n = mbuf_get_left(mb);
	if (n < 2) return EPROTO;
	const uint8_t *p = mbuf_buf(mb);
	struct h264_nal_header hdr;
	h264_nal_header_decode_buf(&hdr, p);
	if (hdr.f || (rx->fragment && hdr.type != H264_NALU_FU_A)) return EPROTO;
	if (hdr.type < H264_NALU_STAP_A) return single(rx, p, n);
	/* Some door stations (Dahua VTO2211G-P) offer just H264/90000, then fragment slices.
	 * Accept FU-A on that bare offer only. Keep explicit mode 0 strict and send as negotiated. */
	if (!rx->mode1 && !(rx->no_fmtp && hdr.type == H264_NALU_FU_A)) return EPROTO;

	if (hdr.type == H264_NALU_STAP_A) {
		for (size_t i = 1; i < n;) {
			if (n - i < 2) return EPROTO;
			size_t len = (p[i] << 8) | p[i + 1];
			i += 2;
			if (len > n - i || single(rx, p + i, len)) return EPROTO;
			i += len;
		}
		return 0;
	}
	if (hdr.type != H264_NALU_FU_A || n < 3) return EPROTO;
	struct h264_fu fu;
	struct mbuf payload = *mb;
	payload.pos++;
	if (h264_fu_hdr_decode(&fu, &payload) || fu.r || (fu.s && fu.e)) return EPROTO;
	uint8_t nal = (hdr.nri << 5) | fu.type;
	if (fu.s) {
		if (rx->fragment || begin_nal(rx, nal)) return EPROTO;
		rx->fragment = nal;
	}
	else if (!rx->fragment || rx->fragment != nal) return EPROTO;
	if (n - 2 > MAX_AU - rx->au->pos || mbuf_write_mem(rx->au, p + 2, n - 2)) return EPROTO;
	if (!fu.e) return 0;
	rx->fragment = 0;
	return finish_nal(rx);
}

int avc_receive(struct avc_rx *rx, struct viddec_packet *pkt, avc_submit_h *submit, void *arg)
{
	const struct rtp_header *h = pkt->hdr;
	bool lost = rx->have_seq && (rx->next != h->seq || (rx->ts != h->ts && rx->au->pos));
	if (rx->ts != h->ts) rx->damaged = false;
	rx->ts = h->ts;
	rx->next = (uint16_t)(h->seq + 1);
	rx->have_seq = true;
	if (lost || rx->damaged || unpack(rx, pkt->mb)) goto broken;
	if (!h->m) return 0;
	if (rx->fragment) goto broken;
	if (rx->picture && submit) {
		if ((!rx->synced && !rx->idr) || !rx->config.sps_size || !rx->config.pps_size ||
		    submit(&rx->config, rx->au->buf, rx->au->pos, pkt->timestamp, rx->idr, arg))
			goto broken;
		pkt->intra = rx->idr;
		rx->synced = true;
	}
	clear_picture(rx);
	return 0;

broken:
	clear_picture(rx);
	rx->synced = false;
	rx->damaged = true;
	return EPROTO;
}

struct avc_picture {
	uint64_t pts;
	size_t size;
	uint8_t data[];
};

void avc_queue_clear(struct avc_queue *q)
{
	while (q->count) mem_deref(q->waiting[--q->count]);
}

int avc_queue_drain(struct avc_queue *q, avc_input_h *input, void *arg)
{
	while (q->count) {
		struct avc_picture *p = q->waiting[0];
		int err = input(p->data, p->size, p->pts, arg);
		if (err) return err;
		mem_deref(p);
		--q->count;
		memmove(q->waiting, q->waiting + 1, q->count * sizeof(*q->waiting));
	}
	return 0;
}

int avc_queue_submit(struct avc_queue *q, const uint8_t *data, size_t size, uint64_t pts_us,
	avc_input_h *input, void *arg)
{
	int err = avc_queue_drain(q, input, arg);
	if (!err) err = input(data, size, pts_us, arg);
	if (err != EAGAIN) return err;

	/* A full queue breaks the reference chain. avc_receive will request a
	 * picture update and ignore dependent pictures until the next IDR. */
	if (q->count == RE_ARRAY_SIZE(q->waiting) || size > MAX_AU) {
		avc_queue_clear(q);
		return EPROTO;
	}
	struct avc_picture *p = mem_alloc(sizeof(*p) + size, NULL);
	if (!p) return ENOMEM;
	p->pts = pts_us;
	p->size = size;
	struct mbuf dst = {.buf = p->data, .size = size};
	if (avc_write(&dst, data, size)) {
		mem_deref(p);
		return EPROTO;
	}
	q->waiting[q->count++] = p;
	return 0;
}

int avc_dimensions(const struct avc_sets *cfg, unsigned *width, unsigned *height)
{
	/* Parse the unescaped SPS payload for the initial decoder dimensions.
	 * Keep the original, escaped Annex B bytes for MediaCodec's csd. */
	uint8_t rbsp[sizeof(cfg->sps)];
	size_t n = 0;
	for (size_t i = 5; i < cfg->sps_size; ++i) {
		if (cfg->sps[i] == 3 && !cfg->sps[i-1] && !cfg->sps[i-2]) continue;
		rbsp[n++] = cfg->sps[i];
	}
	struct h264_sps sps;
	if (h264_sps_decode(&sps, rbsp, n)) return EPROTO;

	h264_sps_resolution(&sps, width, height);
	/* Bound the coded size too. A crop can hide a much larger frame. */
	if (!*width || !*height || sps.pic_width_in_mbs > 120 || sps.pic_height_in_map_units > 120 ||
	    sps.pic_width_in_mbs * sps.pic_height_in_map_units > 120 * 68)
		return EPROTO;
	return 0;
}
