/* SPDX-License-Identifier: MIT */
/* Receive-only baresip vidcodec. Like the JNI call controls, these callbacks
 * run under re's lock (the default rtp_rxmode, main). */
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
	const struct video *video;
	struct sdp_format *format;
	struct avc_rx *rx;
	uint64_t generation;
};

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

static void decoder_close(void *arg)
{
	struct viddec_state *dec = arg;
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
	*out = dec;
	return 0;
}

static int decode(struct viddec_state *dec, struct vidframe *frame, struct viddec_packet *pkt)
{
	(void)frame; /* Android renders directly. No decoded pixels enter baresip. */
	/* Match the actual RTP payload, even when several H264 formats were
	 * offered. A re-INVITE can replace the remote format under the same PT. */
	struct sdp_format *fmt = sdp_media_format(stream_sdpmedia(video_strm(dec->video)),
		false, NULL, pkt->hdr->pt, "H264", -1, -1);
	if (!fmt || !fmt->sup || !fmt->data) return EPROTO;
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
		avc_receive(dec->rx, pkt, NULL, NULL);
		return 0;
	}
	if (dec->generation != generation) {
		avc_reset(dec->rx);
		dec->generation = generation;
	}
	return avc_receive(dec->rx, pkt, renderer_submit, screen);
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

#define AVC(mode, id) { .name = "H264", .variant = "packetization-mode=" mode, \
	.fmtp = "packetization-mode=" mode ";profile-level-id=" id ";level-asymmetry-allowed=1", \
	.fmtp_cmph = matches, .decupdh = decoder_open, .dech = decode }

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
	display = mem_deref(display);
}

void intercom_recvonly(struct call *call)
{
	if (!call_video(call)) return;
	enum sdp_dir audio, video;
	call_get_media_estdir(call, &audio, &video);
	call_set_media_estdir(call, audio, video & SDP_RECVONLY);
	enum sdp_dir local = sdp_media_ldir(stream_sdpmedia(video_strm(call_video(call))));
	if (local & SDP_SENDONLY) call_set_video_ldir(call, local & SDP_RECVONLY);
}

bool intercom_receiving(const struct call *call)
{
	return call_has_video(call) &&
		(sdp_media_dir(stream_sdpmedia(video_strm(call_video(call)))) & SDP_RECVONLY);
}

/* The panel account must opt out of global video codecs before an INVITE
 * arrives. In 4.14 NULL clears preferences and falls back to the global list,
 * while an explicit empty list disables video. */
int intercom_audio_only(struct ua *ua)
{
	return account_set_video_codecs(ua_account(ua), "");
}

int intercom_dial(struct ua *ua, const char *uri)
{
	return ua_connect_dir(ua, NULL, NULL, uri, VIDMODE_ON, SDP_SENDRECV, SDP_RECVONLY);
}

int intercom_answer(struct ua *ua, struct call *call)
{
	intercom_recvonly(call);
	return ua_answer(ua, call, VIDMODE_ON);
}
