/* SPDX-License-Identifier: MIT */
/* baresip's H.264 for the intercom, both ways, with Android's own codecs on either end: a decoder that hands
 * compressed pictures to the card, and a source and packetizer for the ones the panel's camera made. No pixels pass
 * through baresip. Like the JNI call controls, all of this runs under re's lock (the default rtp_rxmode, main). */
#include <errno.h>
#include <string.h>
#include <re.h>
#include <rem.h>
#include <baresip.h>
#include "core.h" /* stream_rtp_sock in pinned baresip 4.14 */
#include "video.h"

/* This getter is exported but internal. Fail at compile time on signature
 * drift, and at link time if the pinned library stops exporting it. */
_Static_assert(_Generic(&stream_rtp_sock, struct rtp_sock *(*)(const struct stream *): 1, default: 0),
	"Check baresip's stream_rtp_sock API before upgrading (mode 0 receive size)");

struct viddec_state {
	struct le le;
	const struct video *video;
	struct sdp_format *format;
	struct avc_rx *rx;
	uint64_t generation;
	uint64_t rx_packets;
	uint64_t dropped_packets;
	uint64_t last_stats_ms;
	bool drop_reported;
};

static struct list decoders = LIST_INIT;

static const char *call_id_for_video(const struct video *video)
{
	for (struct le *u = list_head(uag_list()); u; u = u->next) {
		for (struct le *c = list_head(ua_calls(u->data)); c; c = c->next) {
			struct call *call = c->data;
			if (call_video(call) == video) return call_id(call);
		}
	}
	return NULL;
}

static void report_stats(struct viddec_state *dec, bool force)
{
	if (!dec->rx_packets) return;
	uint64_t now = tmr_jiffies();
	bool first_drop = dec->dropped_packets > 0 && !dec->drop_reported;
	if (!force && dec->rx_packets > 1 && !first_drop && now - dec->last_stats_ms < 1000) return;
	const char *id = call_id_for_video(dec->video);
	if (!id) return;
	dec->last_stats_ms = now;
	if (first_drop) dec->drop_reported = true;
	intercom_video_stats(id, dec->rx_packets, dec->dropped_packets);
}

static struct vidisp *display;
static const struct video *visible;
static struct renderer *screen;
static uint64_t generation;

void intercom_display(const struct video *video, struct renderer *renderer)
{
	if (!renderer && video != visible) return;
	renderer_close(screen);
	screen = renderer;
	visible = renderer ? video : NULL;
	++generation;
}

void intercom_video_flush(const struct video *video)
{
	if (!video) return;
	for (struct le *le = list_head(&decoders); le; le = le->next) {
		struct viddec_state *dec = le->data;
		if (dec->video == video) report_stats(dec, true);
	}
}

static void decoder_close(void *arg)
{
	struct viddec_state *dec = arg;
	report_stats(dec, true);
	list_unlink(&dec->le);
	mem_deref(dec->format);
	mem_deref(dec->rx);
}

static int decoder_open(struct viddec_state **out, const struct vidcodec *vc,
	const char *fmtp, const struct video *video)
{
	struct stream *stream = video_strm(video);
	struct rtp_sock *rtp = stream_rtp_sock(stream);
	/* Mode 0 stations can send a whole slice in a single UDP datagram.
	 * baresip's 8192-byte default truncates it before dech sees the NAL. */
	if (rtp) udp_rxsz_set(rtp_sock(rtp), 65536);

	/* baresip may pass NULL or reuse the decoder for another payload. */
	(void)vc;
	(void)fmtp;
	struct viddec_state *dec = mem_zalloc(sizeof(*dec), decoder_close);
	if (!dec) return ENOMEM;
	dec->video = video;
	list_append(&decoders, &dec->le, dec);
	*out = dec;
	return 0;
}

static int decode(struct viddec_state *dec, struct vidframe *frame, struct viddec_packet *pkt)
{
	(void)frame; /* Android renders directly. No decoded pixels enter baresip. */
	++dec->rx_packets;
	/* Match the actual RTP payload, even when several H264 formats were
	 * offered. A re-INVITE can replace the remote format under the same PT. */
	struct sdp_format *fmt = sdp_media_format(stream_sdpmedia(video_strm(dec->video)),
		false, NULL, pkt->hdr->pt, "H264", -1, -1);
	if (!fmt || !fmt->sup || !fmt->data) {
		++dec->dropped_packets;
		report_stats(dec, false);
		return EPROTO;
	}
	/* The same format, offered again: the pictures before it still count. */
	if (dec->rx && dec->format != fmt && dec->format->data == fmt->data && !str_cmp(dec->format->params, fmt->params)) {
		mem_deref(dec->format);
		dec->format = mem_ref(fmt);
	}
	if (dec->format != fmt) {
		const struct vidcodec *vc = fmt->data;
		struct avc_rx *rx = avc_alloc(fmt->params, !strcmp(vc->variant, "packetization-mode=1"));
		if (!rx) return ENOMEM;
		mem_deref(dec->rx);
		mem_deref(dec->format);
		dec->rx = rx;
		dec->format = mem_ref(fmt);
	}
	/* Keep in-band SPS/PPS that arrived before TextureView was ready. */
	if (!screen || dec->video != visible) {
		if (avc_receive(dec->rx, pkt, NULL, NULL)) ++dec->dropped_packets;
		report_stats(dec, false);
		return 0;
	}
	if (dec->generation != generation) {
		avc_reset(dec->rx);
		dec->generation = generation;
	}
	int err = avc_receive(dec->rx, pkt, renderer_submit, screen);
	if (err) ++dec->dropped_packets;
	report_stats(dec, false);
	return err;
}

/* RFC 6184 defaults to mode 0 and Constrained Baseline. Compare profile
 * and constraint_set1, allowing the station to advertise a different level. */
static int profile(const char *fmtp)
{
	struct pl p, v;
	pl_set_str(&p, fmtp ? fmtp : "");
	int mode = 0;
	if (fmt_param_get(&p, "packetization-mode", &v)) {
		if (v.l != 1 || (*v.p != '0' && *v.p != '1')) return -1;
		mode = *v.p - '0';
	}
	if (!fmt_param_get(&p, "profile-level-id", &v)) return mode;
	if (v.l != 6 || strspn(v.p, "0123456789abcdefABCDEF") < 6) return -1;
	uint32_t id = pl_x32(&v);
	unsigned profile = id >> 16, constraints = (id >> 8) & 255;
	if (profile == 66) return (constraints & 0x40) ? mode : 2 + mode;
	if ((profile == 77 && (constraints & 0x80)) ||
	    (profile == 88 && (constraints & 0xc0) == 0xc0)) return mode;
	return -1;
}

static bool matches(const char *local, const char *remote, void *arg)
{
	(void)arg;
	return profile(local) == profile(remote);
}

/* The largest payload a mode 0 stream may carry: one NAL a packet, whole, so the network splits it, not us. */
enum { MODE0_MAX = 65000 };

struct videnc_state {
	const struct video *video;
	videnc_packet_h *send;
	size_t largest;
};

static int encoder_open(struct videnc_state **out, const struct vidcodec *vc, struct videnc_param *prm,
	const char *fmtp, videnc_packet_h *send, const struct video *video)
{
	(void)fmtp;
	if (*out) return 0;
	struct videnc_state *enc = mem_zalloc(sizeof(*enc), NULL);
	if (!enc) return ENOMEM;
	enc->video = video;
	enc->send = send;
	enc->largest = strcmp(vc->variant, "packetization-mode=1") ? MODE0_MAX : prm->pktsize;
	*out = enc;
	return 0;
}

/* baresip takes a codec for an encoder only if it can encode a raw frame. Nothing here makes one. */
static int no_raw_frames(struct videnc_state *enc, bool update, const struct vidframe *frame, uint64_t ts)
{
	(void)enc; (void)update; (void)frame; (void)ts;
	return ENOTSUP;
}

static int send_payload(bool marker, uint64_t ts, const uint8_t *hdr, size_t hdr_len,
	const uint8_t *pld, size_t pld_len, void *arg)
{
	struct videnc_state *enc = arg;
	return enc->send(marker, ts, hdr, hdr_len, pld, pld_len, enc->video);
}

static int packetize(struct videnc_state *enc, const struct vidpacket *picture)
{
	return h264_packetize(video_calc_rtp_timestamp_fix(picture->timestamp), picture->buf, picture->size,
		enc->largest, send_payload, enc);
}

/* The camera, as baresip's video source. It exists while a call's video goes out: only one call may ([camera]). */
struct vidsrc_st {
	vidsrc_packet_h *send;
	void *arg;
	bool started; /* a keyframe has gone: the pictures after it mean something */
};

static struct vidsrc *source_module;
static struct vidsrc_st *source;
/* The call that may send this panel's camera, or NULL. [dialling]: the one being placed now, which has no name yet. */
static const struct call *camera;
static bool dialling;

/*
 * The camera's last start or stop, until it's settled. baresip sends no offer while another is being answered and
 * says nothing about it, and nobody hears when the other side refuses one: so it's looked after here.
 */
enum { LOOK_MS = 100, REFUSED_LOOKS = 40 }; /* 4 s without a word: a clash of offers is tried again within 3 */
static struct { struct tmr tmr; struct call *call; bool unsent, agreed; unsigned quiet; } change;

static void source_close(void *arg)
{
	if (source == arg) source = NULL;
}

static int source_open(struct vidsrc_st **out, const struct vidsrc *vs, struct vidsrc_prm *prm,
	const struct vidsz *size, const char *fmt, const char *dev, vidsrc_frame_h *frameh,
	vidsrc_packet_h *packeth, vidsrc_error_h *errorh, void *arg)
{
	(void)vs; (void)prm; (void)size; (void)fmt; (void)dev; (void)frameh; (void)errorh;
	struct vidsrc_st *st = mem_zalloc(sizeof(*st), source_close);
	if (!st) return ENOMEM;
	st->send = packeth;
	st->arg = arg;
	*out = source = st;
	return 0;
}

int intercom_picture(const struct call *call, uint8_t *data, size_t size, bool key, uint64_t pts_us)
{
	if (!call || !source || !intercom_sending(call)) return ENOENT;
	if (!source->started && !key) return EAGAIN;
	struct vidpacket picture = {.buf = data, .size = size, .timestamp = pts_us, .keyframe = key};
	source->send(&picture, source->arg);
	source->started = true;
	/* baresip marks the picture when the other side asked for a fresh one (PLI, FIR). */
	return picture.picup && !key ? EAGAIN : 0;
}

#define AVC(mode, id) { .name = "H264", .variant = "packetization-mode=" mode, \
	.fmtp = "packetization-mode=" mode ";profile-level-id=" id ";level-asymmetry-allowed=1", \
	.fmtp_cmph = matches, .decupdh = decoder_open, .dech = decode, \
	.encupdh = encoder_open, .ench = no_raw_frames, .packetizeh = packetize }

static struct vidcodec codecs[] = {
	AVC("1", "42e01f"), AVC("0", "42e01f"),
	AVC("1", "42001f"), AVC("0", "42001f"),
};

/* Without a registered display baresip suppresses reception entirely. */
static int allocate(struct vidisp_st **out, const struct vidisp *vd, struct vidisp_prm *prm,
	const char *device, vidisp_resize_h *resize, void *arg)
{
	(void)vd; (void)prm; (void)device; (void)resize; (void)arg;
	*out = mem_zalloc(1, NULL);
	return *out ? 0 : ENOMEM;
}

static int discard(struct vidisp_st *st, const char *title, const struct vidframe *frame, uint64_t ts)
{
	(void)st; (void)title; (void)frame; (void)ts;
	return 0;
}

int intercom_video_init(void)
{
	int err = vidisp_register(&display, baresip_vidispl(), "mediacodec", allocate, NULL, discard, NULL);
	if (!err) err = vidsrc_register(&source_module, baresip_vidsrcl(), "camera", source_open, NULL);
	if (err) return err;
	for (size_t i = 0; i < RE_ARRAY_SIZE(codecs); ++i)
		vidcodec_register(baresip_vidcodecl(), &codecs[i]);
	return 0;
}

void intercom_video_close(void)
{
	intercom_display(visible, NULL);
	for (size_t i = 0; i < RE_ARRAY_SIZE(codecs); ++i)
		vidcodec_unregister(&codecs[i]);
	source_module = mem_deref(source_module);
	display = mem_deref(display);
	camera = NULL;
	tmr_cancel(&change.tmr);
	change.call = NULL;
}

static enum sdp_dir allowed(const struct call *call)
{
	return call == camera || (dialling && call_is_outgoing(call) && call_state(call) != CALL_STATE_ESTABLISHED)
		? SDP_SENDRECV : SDP_RECVONLY;
}

void intercom_limit(struct call *call)
{
	if (!call_video(call)) return;
	enum sdp_dir max = allowed(call), audio, video;
	call_get_media_estdir(call, &audio, &video);
	call_set_media_estdir(call, audio, video & max);
	enum sdp_dir local = sdp_media_ldir(stream_sdpmedia(video_strm(call_video(call))));
	if (local & ~max) call_set_video_ldir(call, local & max);
}

static enum sdp_dir negotiated(const struct call *call)
{
	return call_has_video(call) ? sdp_media_dir(stream_sdpmedia(video_strm(call_video(call)))) : SDP_INACTIVE;
}

bool intercom_receiving(const struct call *call)
{
	return negotiated(call) & SDP_RECVONLY;
}

bool intercom_sending(const struct call *call)
{
	bool asking = change.call == call && !change.agreed;
	return call == camera && !asking && (negotiated(call) & SDP_SENDONLY);
}

/* What the other side takes, from the level it named: 1280x720 from level 3.1 on, 640x480 below it or without one.
 * Every door station that takes video takes that much. */
static unsigned largest_picture(const struct call *call)
{
	const struct sdp_format *fmt = sdp_media_rformat(stream_sdpmedia(video_strm(call_video(call))), NULL);
	struct pl p, v;
	pl_set_str(&p, fmt && fmt->params ? fmt->params : "");
	bool hd = fmt_param_get(&p, "profile-level-id", &v) && v.l == 6 && (pl_x32(&v) & 255) >= 31;
	return hd ? 1280 * 720 : 640 * 480;
}

void intercom_media(const struct call *call, bool panel, char *buf, size_t size)
{
	buf[0] = '\0';
	if (!call_has_video(call)) return;
	/* A panel always has a card to show us on, whatever it asks for now. Anything else says what it takes. */
	bool takes = panel || (sdp_media_rdir(stream_sdpmedia(video_strm(call_video(call)))) & SDP_SENDONLY);
	re_snprintf(buf, size, "%s%s%s %u", intercom_receiving(call) ? "r" : "", intercom_sending(call) ? "s" : "",
		takes ? "c" : "", largest_picture(call));
}

int intercom_panel_video(struct ua *ua)
{
	/* One format between panels, Constrained Baseline in mode 1, so the signed INVITE stays small. NULL preferences
	 * would fall back to the global list, so the account names H264 and keeps the first. */
	int err = account_set_video_codecs(ua_account(ua), "H264");
	if (err) return err;
	struct list *formats = account_vidcodecl(ua_account(ua));
	while (list_count(formats) > 1) list_unlink(list_tail(formats));
	return 0;
}

int intercom_dial(struct ua *ua, const char *uri, bool with_camera)
{
	struct call *call = NULL;
	dialling = with_camera;
	int err = ua_connect_dir(ua, &call, NULL, uri, VIDMODE_ON, SDP_SENDRECV, with_camera ? SDP_SENDRECV : SDP_RECVONLY);
	dialling = false;
	camera = !err && with_camera ? call : NULL;
	return err;
}

/* Sets what [call] will offer or answer, before it does. */
void intercom_allow(struct call *call, bool with_camera)
{
	enum sdp_dir audio, video;
	camera = with_camera ? call : NULL;
	/* A call that isn't connected yet has no streams: they start out with this. */
	call_get_media_estdir(call, &audio, &video);
	call_set_media_estdir(call, audio, allowed(call));
	if (call_video(call)) call_set_video_ldir(call, allowed(call));
}

int intercom_answer(struct ua *ua, struct call *call, bool with_camera)
{
	intercom_allow(call, with_camera);
	return ua_answer(ua, call, VIDMODE_ON);
}

static void follow(void *arg);

/* An account that's removed takes its calls with it, without a word. */
static bool exists(const struct call *call)
{
	for (struct le *u = list_head(uag_list()); u; u = u->next)
		for (struct le *c = list_head(ua_calls(u->data)); c; c = c->next) if (c->data == call) return true;
	return false;
}

static int offer(struct call *call)
{
	change.call = call;
	change.quiet = 0;
	change.agreed = false;
	change.unsent = !call_refresh_allowed(call);
	int err = change.unsent ? 0 : call_set_video_dir(call, allowed(call));
	if (err) change.call = NULL;
	else tmr_start(&change.tmr, LOOK_MS, follow, NULL);
	return err;
}

static void follow(void *arg)
{
	struct call *call = change.call;
	(void)arg;
	if (!call || !exists(call)) { change.call = NULL; return; }
	bool idle = call_refresh_allowed(call), refused = false;
	if (change.unsent && idle) refused = offer(call) != 0;
	else if (!change.unsent && (change.agreed || call != camera)) {
		change.call = NULL;
		refused = !intercom_sending(call); /* it answered, without taking the camera */
	}
	else {
		change.quiet = idle ? change.quiet + 1 : 0;
		refused = change.quiet >= REFUSED_LOOKS;
		if (!refused) tmr_start(&change.tmr, LOOK_MS, follow, NULL);
	}
	if (!refused) return;
	change.call = NULL;
	if (call != camera) return;
	camera = NULL;
	intercom_camera_refused(call);
}

int intercom_camera(struct call *call, bool on)
{
	/* Off counts even with no video now (the other side dropped it): it may come back. */
	if (!on && camera == call) camera = NULL;
	if (!call_has_video(call)) {
		if (change.call == call) change.call = NULL;
		return on ? ENOTSUP : 0;
	}
	camera = on ? call : NULL;
	int err = offer(call);
	if (err) camera = NULL;
	return err;
}

void intercom_agreed(const struct call *call)
{
	if (change.call == call && !change.unsent) change.agreed = true;
}

void intercom_established(const struct call *call)
{
	/* The other side didn't take the camera. If it wants it later, this side starts out not sending. */
	if (camera == call && !intercom_sending(call)) camera = NULL;
}

void intercom_closed(const struct call *call)
{
	intercom_display(call_video(call), NULL);
	if (camera == call) camera = NULL;
	if (change.call == call) change.call = NULL;
}
