/* SPDX-License-Identifier: MIT */
/* The shard's own video code on real calls, with bytes in place of Android's decoder and encoder. */
/* The host test must execute its checks even with release CFLAGS. */
#undef NDEBUG
#include <assert.h>
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <re.h>
#include <rem.h>
#include <baresip.h>
#include "core.h"
#include "calls.h"
#include "fingerprint.h"
#include "turn.h"
#include "video.h"

static struct ua *panel;
struct renderer { unsigned frames; };
static struct renderer sink;
static bool loopback, expect_video, outgoing, reinvite;
/* The camera: "camera" answers a plain SIP peer with it. "peer" and "caller" are two panels on an encrypted call, and
 * "old" is a panel whose Intercom has no video. */
static bool sends, panel_call, caller, old_panel;
/* A stranger between two panels. "swaps" sends on a panel's INVITE, with that panel's fingerprint, to "swapped", then
 * a change with its own. "early" answers "calls" early with its own, then sends on the real panel's answer. */
static bool swaps, swapped, calls, early;
/* A door station that won't take the camera ("refused"), or offers something itself just then ("clash"). */
static bool refused, clash;
/* One that drops its video line while the camera is on, and brings it back later ("held"). */
static bool held;
/* Calls the panel can't take, before one it can ("flooded"), and a second call with the first one's Call-ID ("twice"). */
static bool flooded, twice;
#define SOMEONE "SHA-256 00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF"
static struct call *on;
static struct tmr camera_tmr;
static uint8_t shot[70000];
static size_t shot_size;
static uint64_t shot_pts = 1000;
static bool want_key, rtp_keys;
static unsigned fresh, received, stage;
static unsigned changes;
static bool showing = true; /* the peer: the caller's camera was on after the last change */
static int result = 1;
enum { PORT_TAKEN = 75 }; /* as in video_loopback.py */
static struct tmr timeout;

void renderer_close(struct renderer *r)
{
	assert(!r || r == &sink);
}

int renderer_submit(const struct avc_sets *sets, const uint8_t *data,
	size_t n, uint64_t pts, bool idr, void *arg)
{
	assert(arg == &sink && (idr || panel_call) && sets->sps_size && sets->pps_size);
	++sink.frames;
	if (!loopback) {
		static const uint8_t expected[] = {0,0,0,1,0x65,1,2,3};
		assert(pts == 123 && n == sizeof(expected) && !memcmp(expected, data, n));
		return sink.frames == 2 ? EIO : 0;
	}
	if (panel_call) {
		if (idr) assert(n == shot_size && !memcmp(data, shot, n));
		++received;
		return 0;
	}
	unsigned width, height;
	assert(!avc_dimensions(sets, &width, &height) && width == 1280 && height == 720);
	if (fwrite(sets->sps, 1, sets->sps_size, stdout) != sets->sps_size ||
	    fwrite(sets->pps, 1, sets->pps_size, stdout) != sets->pps_size ||
	    fwrite(data, 1, n, stdout) != n || fflush(stdout)) {
		re_cancel();
		return EIO;
	}
	result = 0;
	re_cancel();
	return 0;
}

static int packet(struct avc_rx *rx, uint16_t seq, uint32_t ts, bool marker,
	const uint8_t *data, size_t n)
{
	struct rtp_header h = {.m = marker, .seq = seq, .ts = ts};
	struct mbuf mb = {.buf = (uint8_t *)data, .size = n, .end = n};
	struct viddec_packet pkt = {.hdr = &h, .mb = &mb, .timestamp = 123};
	int err = avc_receive(rx, &pkt, renderer_submit, &sink);
	assert(!pkt.intra || (!err && marker));
	return err;
}

#define SEND(seq, ts, m, ...) packet(rx, seq, ts, m, (const uint8_t[]){__VA_ARGS__}, sizeof((uint8_t[]){__VA_ARGS__}))

struct fake_codec {
	struct avc_queue input;
	unsigned slots, frames;
	uint8_t received[8];
};

static int feed(const uint8_t *data, size_t size, uint64_t pts, void *arg)
{
	struct fake_codec *codec = arg;
	if (!codec->slots) return EAGAIN;
	--codec->slots;
	assert(size == 6 && data[3] == 1 && data[5] == pts);
	codec->received[codec->frames++] = data[5];
	return 0;
}

static int enqueue(const struct avc_sets *sets, const uint8_t *data, size_t size,
	uint64_t pts, bool idr, void *arg)
{
	struct fake_codec *codec = arg;
	assert(sets->sps_size && sets->pps_size && idr == (data[4] == 0x65));
	return avc_queue_submit(&codec->input, data, size, pts, feed, codec);
}

/* As in video_stream_decode, a nonzero return requests a picture update. */
static int picture(struct avc_rx *rx, struct fake_codec *codec, uint8_t seq, bool idr)
{
	uint8_t data[] = {idr ? 0x65 : 0x41, seq};
	struct rtp_header h = {.m = true, .seq = seq, .ts = seq};
	struct mbuf mb = {.buf = data, .size = sizeof(data), .end = sizeof(data)};
	struct viddec_packet pkt = {.hdr = &h, .mb = &mb, .timestamp = seq};
	return avc_receive(rx, &pkt, enqueue, codec);
}

static void stalls(void)
{
	struct avc_rx *rx = avc_alloc("sprop-parameter-sets=ZwE=,aAI=", true);
	struct fake_codec codec = {0};
	assert(rx);
	/* Cold start. No PLI, and retries preserve the bytes, timestamps and order. */
	assert(!picture(rx, &codec, 1, true));
	assert(!picture(rx, &codec, 2, false));
	assert(codec.input.count == 2 && !codec.frames);
	codec.slots = 1;
	assert(avc_queue_drain(&codec.input, feed, &codec) == EAGAIN);
	codec.slots = 2;
	assert(!picture(rx, &codec, 3, false));
	assert(!codec.input.count && codec.frames == 3);
	assert(!memcmp(codec.received, (uint8_t[]){1,2,3}, 3));

	/* No slots for four pictures. Discard the broken chain and resume at an IDR. */
	for (unsigned i = 4; i <= 6; ++i) assert(!picture(rx, &codec, i, false));
	assert(picture(rx, &codec, 7, false) == EPROTO);
	assert(!codec.input.count);
	codec.slots = 1;
	assert(picture(rx, &codec, 8, false) == EPROTO);
	assert(!picture(rx, &codec, 9, true));
	assert(codec.frames == 4 && codec.received[3] == 9);
	assert(!picture(rx, &codec, 10, false));
	avc_queue_clear(&codec.input);
	assert(!codec.input.count);
	mem_deref(rx);
}

static void unit(void)
{
	uint8_t bytes[2] = {0};
	struct mbuf dst = {.buf = bytes, .size = sizeof(bytes)};
	assert(!avc_write(&dst, (const uint8_t *)"a", 1));
	assert(avc_write(&dst, (const uint8_t *)"bc", 2) == EOVERFLOW);
	assert(dst.pos == 1 && bytes[0] == 'a' && bytes[1] == 0);
	stalls();
	struct avc_rx *rx = avc_alloc(NULL, true);
	assert(rx);
	assert(!SEND(65534, 1, true, 0x78,0,2,0x67,1,0,2,0x68,2));
	assert(!SEND(65535, 2, false, 0x7c,0x85,1));
	assert(!SEND(0, 2, false, 0x7c,5,2));
	assert(!SEND(1, 2, true, 0x7c,0x45,3));
	assert(sink.frames == 1);
	assert(!SEND(2, 3, false, 0x7c,0x85,1));
	assert(SEND(4, 3, true, 0x7c,0x45,3) == EPROTO); /* lost middle */
	assert(SEND(5, 4, true, 0x41,1) == EPROTO); /* need IDR */
	assert(SEND(6, 5, true, 0x65,1,2,3) == EPROTO); /* renderer failure */
	assert(SEND(7, 6, true, 0x41,1) == EPROTO);
	assert(!SEND(8, 7, true, 0x65,1,2,3));
	assert(sink.frames == 3);
	assert(SEND(9, 8, true, 0x78,0,5,0x67,1) == EPROTO);
	assert(SEND(10, 9, true, 0x78,0,0) == EPROTO);
	assert(SEND(11, 10, true, 0x7c,0x85,1) == EPROTO);
	assert(SEND(12, 11, true, 0x7c,0x45,3) == EPROTO);
	assert(!SEND(13, 12, false, 0x7c,0x85,1));
	assert(SEND(14, 13, true, 0x7c,0x45,3) == EPROTO);
	/* A lost marker or a hostile sender can't grow one picture forever. */
	uint8_t chunk[32768] = {0x7c, 0x85};
	assert(!packet(rx, 15, 14, false, chunk, sizeof(chunk)));
	chunk[1] = 5;
	for (unsigned i = 16; i < 79; ++i)
		assert(!packet(rx, (uint16_t)i, 14, false, chunk, sizeof(chunk)));
	assert(packet(rx, 79, 14, false, chunk, sizeof(chunk)) == EPROTO);
	avc_reset(rx);
	assert(!SEND(1, 15, true, 0x65,1,2,3)); /* surface replaced, retained SPS and PPS */
	mem_deref(rx);

	rx = avc_alloc("profile-level-id=42e01f;sprop-parameter-sets=ZwE=,aAI=", false);
	assert(rx);
	assert(SEND(1, 1, true, 0x78,0,2,0x67,1) == EPROTO);
	assert(SEND(2, 2, false, 0x7c,0x85,1) == EPROTO);
	assert(!SEND(3, 3, true, 0x65,1,2,3));
	assert(sink.frames == 5);
	mem_deref(rx);

	/* A bare H264 offer with in-band SPS/PPS and fragmented slices. Only FU-A gets this exception. */
	rx = avc_alloc(NULL, false);
	assert(rx);
	assert(SEND(1, 1, true, 0x78,0,2,0x67,1) == EPROTO);
	assert(!SEND(2, 2, true, 0x67,1));
	assert(!SEND(3, 3, true, 0x68,2));
	assert(!SEND(4, 4, false, 0x7c,0x85,1));
	assert(SEND(6, 4, true, 0x7c,0x45,3) == EPROTO);
	assert(!SEND(7, 5, false, 0x7c,0x85,1));
	assert(!SEND(8, 5, true, 0x7c,0x45,2,3));
	assert(sink.frames == 6);
	mem_deref(rx);

	rx = avc_alloc("packetization-mode=0", false);
	assert(rx);
	assert(SEND(1, 1, false, 0x7c,0x85,1) == EPROTO);
	mem_deref(rx);
}

static void turning(void)
{
	/* 4x2, its rows padded to 6 bytes:  0 1 2 3
	 *                                   4 5 6 7 */
	uint8_t in[] = {0,1,2,3,99,99, 4,5,6,7,99,99}, out[8];
	const struct plane src = {in, sizeof(in), 6, 1, 4, 2};
	const struct plane wide = {out, sizeof(out), 4, 1, 4, 2}, tall = {out, sizeof(out), 2, 1, 2, 4};
	assert(!plane_turn(&src, &wide, 0, 1, 0, 0) && !memcmp(out, (uint8_t[]){0,1,2,3,4,5,6,7}, 8));
	assert(!plane_turn(&src, &tall, 90, 1, 0, 0) && !memcmp(out, (uint8_t[]){4,0,5,1,6,2,7,3}, 8));
	assert(!plane_turn(&src, &wide, 180, 1, 0, 0) && !memcmp(out, (uint8_t[]){7,6,5,4,3,2,1,0}, 8));
	assert(!plane_turn(&src, &tall, 270, 1, 0, 0) && !memcmp(out, (uint8_t[]){3,7,2,6,1,5,0,4}, 8));
	/* Shrunk: each sample the average of four. Cut: the middle two columns. */
	const struct plane half = {out, 2, 2, 1, 2, 1}, middle = {out, 4, 2, 1, 2, 2};
	assert(!plane_turn(&src, &half, 0, 2, 0, 0) && out[0] == 3 && out[1] == 5);
	assert(!plane_turn(&src, &middle, 0, 1, 1, 0) && !memcmp(out, (uint8_t[]){1,2,5,6}, 4));
	/* Interleaved chroma on both ends leaves the bytes between alone. */
	uint8_t uv[] = {1,9,2,9}, nv[] = {0,7,0,7};
	const struct plane from = {uv, 4, 4, 2, 2, 1}, to = {nv, 4, 4, 2, 2, 1};
	assert(!plane_turn(&from, &to, 180, 1, 0, 0) && !memcmp(nv, (uint8_t[]){2,7,1,7}, 4));
	/* Nothing is read or written past what a plane says it holds. */
	struct plane shorter = src;
	shorter.size = 9;
	assert(plane_turn(&shorter, &wide, 0, 1, 0, 0) == EINVAL);
	shorter = wide;
	shorter.size = 7;
	assert(plane_turn(&src, &shorter, 0, 1, 0, 0) == EINVAL);
	assert(plane_turn(&src, &wide, 90, 1, 0, 0) == EINVAL);
	assert(plane_turn(&src, &wide, 0, 1, 1, 0) == EINVAL);
	assert(plane_turn(&src, &wide, 45, 1, 0, 0) == EINVAL && plane_turn(&src, &wide, 0, 3, 0, 0) == EINVAL);
}

/* The other side's SDP, with [session] and, on its media lines, [audio] and [video]. */
static struct sdp_session *offered(const char *session, const char *audio, const char *video)
{
	struct sdp_session *sdp = NULL;
	struct sdp_media *a = NULL, *v = NULL;
	struct sa lo;
	struct mbuf *mb = mbuf_alloc(1024);
	sa_set_in(&lo, INADDR_LOOPBACK, 0);
	assert(mb && !sdp_session_alloc(&sdp, &lo));
	assert(!sdp_media_add(&a, sdp, "audio", 9, "RTP/AVP") && !sdp_media_add(&v, sdp, "video", 9, "RTP/AVP"));
	assert(!sdp_format_add(NULL, a, false, "0", "PCMU", 8000, 1, NULL, NULL, NULL, false, NULL));
	assert(!sdp_format_add(NULL, v, false, "96", "H264", 90000, 1, NULL, NULL, NULL, false, NULL));
	assert(!mbuf_printf(mb, "v=0\r\no=- 1 1 IN IP4 %j\r\ns=-\r\nc=IN IP4 %j\r\nt=0 0\r\n%s"
		"m=audio 9 RTP/AVP 0\r\n%sm=video 9 RTP/AVP 96\r\na=rtpmap:96 H264/90000\r\n%s",
		&lo, &lo, session, audio, video));
	mb->pos = 0;
	assert(!sdp_decode(sdp, mb, true));
	mem_deref(mb);
	return sdp;
}

/* Whether a panel's proof can cover it: one fingerprint, for the session. */
static bool proves(const char *session, const char *audio, const char *video)
{
	struct sdp_session *sdp = offered(session, audio, video);
	const char *fp = intercom_fingerprint(sdp);
	assert(!fp || !strcmp(fp, "SHA-256 AA:BB"));
	mem_deref(sdp);
	return fp;
}

static void fingerprints(void)
{
	const char *good = "a=fingerprint:SHA-256 AA:BB\r\n", *bad = "a=fingerprint:SHA-256 CC:DD\r\n";
	assert(proves(good, "", ""));
	assert(proves(good, good, "a=fingerprint:sha-256 aa:bb\r\n"));
	/* baresip would take the media line's certificate, which nobody signed. */
	assert(!proves(good, bad, "") && !proves(good, "", bad) && !proves(good, good, bad));
	assert(!proves("", good, good) && !proves("", "", ""));

	/* A call keeps the first it's given, a second call has its own, and none stands in for another's. */
	int first = 0, second = 0, others[3] = {0};
	struct sdp_session *a = offered(good, "", ""), *b = offered(bad, "", ""), *none = offered("", good, ""),
		*mixed = offered(good, bad, "");
	assert(!fingerprint_same(&first, a) && !fingerprint_same(NULL, a));
	assert(!strcmp(fingerprint_bind(&first, a), "SHA-256 AA:BB") && !strcmp(fingerprint_bind(&second, b), "SHA-256 CC:DD"));
	assert(!strcmp(fingerprint_bind(&first, b), "SHA-256 AA:BB"));
	assert(fingerprint_same(&first, a) && !fingerprint_same(&first, b) && fingerprint_same(&second, b));
	assert(!fingerprint_same(&first, none) && !fingerprint_same(&first, mixed) && !fingerprint_same(&first, NULL));
	/* Without one it fits nothing, even when a good one comes later. No room: the same, and the others stay. */
	assert(!*fingerprint_bind(&others[0], none) && !*fingerprint_bind(&others[0], a) && !fingerprint_same(&others[0], a));
	assert(*fingerprint_bind(&others[1], a) && !*fingerprint_bind(&others[2], a) && !fingerprint_same(&others[2], a));
	assert(!*fingerprint_bind(NULL, a) && fingerprint_same(&first, a));
	fingerprint_forget(&first);
	assert(!fingerprint_same(&first, a) && fingerprint_same(&second, b));
	fingerprint_forget(&second);
	fingerprint_forget(&others[0]);
	fingerprint_forget(&others[1]);
	mem_deref(a);
	mem_deref(b);
	mem_deref(none);
	mem_deref(mixed);
}

/* The encoder's stand-in: a keyframe when one is wanted, else a picture that builds on it. */
static void shoot(void *arg)
{
	(void)arg;
	static uint8_t delta[] = {0,0,0,1,0x41,1,2,3};
	tmr_start(&camera_tmr, 30, shoot, NULL);
	bool key = want_key;
	int err = intercom_picture(on, key ? shot : delta, key ? shot_size : sizeof(delta), key, shot_pts += 30000);
	assert(!err || err == EAGAIN || err == ENOENT);
	/* Not one picture before the stream it goes on is encrypted, whichever of its handshakes ends first. */
	assert(!panel_call || err == ENOENT || rtp_keys);
	if (key && !err) ++fresh;
	want_key = err == EAGAIN;
	/* "camera": the first picture was asked for by the start, the second by the peer's PLI. */
	if (sends && !panel_call && fresh == 2) {
		result = 0;
		re_cancel();
	}
}

/* The caller's side of two panels: both cameras, its own off and on again, then the end. */
static void script(void *arg)
{
	(void)arg;
	tmr_start(&timeout, 100, script, NULL);
	static unsigned waited, seen;
	++waited;
	assert(waited < 80);
	switch (stage) {
	case 0:
		if (old_panel ? waited < 5 : received < 5 || fresh < 1) return;
		if (old_panel) {
			assert(!call_has_video(on) && !received && !fresh && intercom_camera(on, true) == ENOTSUP);
			stage = 3;
			return;
		}
		/* Two taps, the second before the first is answered: the last one counts, on both sides. */
		assert(intercom_sending(on) && !intercom_camera(on, true) && !intercom_camera(on, false));
		assert(intercom_picture(on, shot, shot_size, true, shot_pts) == ENOENT);
		/* A new card needs a fresh picture from a side that now only sends, so it must hear a PLI. */
		intercom_display(call_video(on), &sink);
		break;
	case 1:
		/* Its own camera is off, and the other one keeps coming. */
		if (intercom_sending(on) || received < seen + 5) return;
		if (!call_refresh_allowed(on) || stream_ldir(video_strm(call_video(on))) != SDP_RECVONLY) return;
		assert(intercom_receiving(on) && !intercom_camera(on, false) && !intercom_camera(on, true));
		break;
	case 2:
		if (!intercom_sending(on) || fresh < 2 || received < seen + 5) return;
		break;
	default:
		tmr_cancel(&timeout);
		result = 0;
		ua_hangup(panel, on, 0, NULL);
		re_cancel();
		return;
	}
	seen = received;
	waited = 0;
	++stage;
}

/* Loses the caller's video handshake for RTP until the one for RTCP is done, so they always end in that order. */
static bool rtcp_keys;
static bool lose(struct sa *src, struct mbuf *mb, void *arg)
{
	(void)src; (void)mb; (void)arg;
	return !rtcp_keys;
}

void intercom_camera_refused(struct call *call)
{
	assert(refused && call == on && !intercom_sending(call));
	result = 0;
	re_cancel();
}

void intercom_video_stats(const char *id, uint64_t packets_rx, uint64_t packets_dropped)
{
	(void)id;
	(void)packets_rx;
	(void)packets_dropped;
}

/* "clash": the camera goes out once the other side takes the offer that clashed. */
static void retried(void *arg)
{
	(void)arg;
	tmr_start(&camera_tmr, 50, retried, NULL);
	if (!intercom_sending(on) || !call_refresh_allowed(on)) return;
	result = 0;
	re_cancel();
}

static bool asked, turned_down;
/* Loses the stranger's handshakes until its change was refused, so they end when the SDP already names its own. */
static bool lose_until_refused(struct sa *src, struct mbuf *mb, void *arg)
{
	(void)src; (void)mb; (void)arg;
	return !asked || !call_refresh_allowed(on);
}

static void name_fingerprint(struct call *call, const char *fingerprint)
{
	assert(!sdp_session_set_lattr(call_sdp(call), true, "fingerprint", "%s", fingerprint));
	assert(!sdp_media_set_lattr(stream_sdpmedia(audio_strm(call_audio(call))), true, "fingerprint", "%s", fingerprint));
	assert(!sdp_media_set_lattr(stream_sdpmedia(video_strm(call_video(call))), true, "fingerprint", "%s", fingerprint));
}

static char own[128];

static void finish(void *arg)
{
	(void)arg;
	re_cancel();
}

static void change_sdp(void *arg)
{
	(void)arg;
	asked = true;
	assert(on && !call_modify(on));
}

static void answer_late(void *arg)
{
	struct call *call = arg;
	name_fingerprint(call, SOMEONE);
	assert(!intercom_answer(panel, call, true));
}

static void stop_held(void *arg)
{
	(void)arg;
	asked = true;
	assert(!intercom_camera(on, false));
}

/* A panel call has the only fingerprint kept: the calls that never rang left none. */
static void none_left_over(struct call *call)
{
	int others[3];
	assert(fingerprint_same(call, call_sdp(call)));
	for (unsigned i = 0; i < 3; i++) assert(*fingerprint_bind(&others[i], call_sdp(call)));
	for (unsigned i = 0; i < 3; i++) fingerprint_forget(&others[i]);
	result = 0;
	tmr_start(&camera_tmr, 100, finish, NULL);
}

/* A panel call with a stranger in it. True: [ev] is done with. */
static bool strange(enum bevent_ev ev, struct bevent *event, struct call *call)
{
	static bool secure;
	switch (ev) {
	case BEVENT_CALL_LOCAL_SDP:
		if (swaps && call_state(call) == CALL_STATE_OUTGOING) {
			name_fingerprint(call, SOMEONE);
			struct stream *streams[] = {audio_strm(call_audio(call)), video_strm(call_video(call))};
			for (unsigned i = 0; i < 2; i++) {
				struct rtp_sock *rtp = stream_rtp_sock(streams[i]);
				assert(!udp_register_helper(NULL, rtp_sock(rtp), 0, NULL, lose_until_refused, NULL));
				assert(!udp_register_helper(NULL, rtcp_sock(rtp), 0, NULL, lose_until_refused, NULL));
			}
		}
		else if (swaps) name_fingerprint(call, own);
		return swaps || early;
	case BEVENT_CALL_REMOTE_SDP:
		assert(!swaps || !asked); /* the change gets no answer */
		return swaps || early;
	case BEVENT_CALL_INCOMING:
		if (!early) return false;
		assert(!call_progress_dir(call, SDP_SENDRECV, SDP_SENDRECV));
		return true;
	case BEVENT_CALL_ESTABLISHED:
		assert(!calls); /* the real panel's proof never vouches for the stranger's keys */
		on = call;
		if (swaps) tmr_start(&camera_tmr, 50, change_sdp, NULL);
		return true;
	case BEVENT_CALL_MENC:
		assert(!swapped); /* the refused change named this certificate, and it still isn't the panel's */
		/* The stranger has the call's keys, and hears nothing of the room. */
		if (calls) assert(audio_ismuted(call_audio(call)) && strcmp(fingerprint_bind(call, call_sdp(call)), SOMEONE));
		if (early && !secure) tmr_start(&camera_tmr, 0, answer_late, call);
		secure = true;
		return true;
	case BEVENT_CALL_CLOSED:
		if (swapped) assert(turned_down && !strcmp(bevent_get_text(event), "mediaenc failed"));
		const char *refusal = strerror(EPERM);
		if (calls) assert(secure && strstr(bevent_get_text(event), refusal));
		result = 0;
		return false;
	default: return false;
	}
}

static void events(enum bevent_ev ev, struct bevent *event, void *arg)
{
	(void)arg;
	struct call *call = bevent_get_call(event);
	/* The strangers do without the shard's own part. */
	if (!swaps && !early && !intercom_event(ev, event)) {
		assert(swapped || calls || twice);
		turned_down = true;
		return;
	}
	if ((swaps || swapped || calls || early) && strange(ev, event, call)) return;
	switch (ev) {
	case BEVENT_CALL_REMOTE_SDP:
	case BEVENT_CALL_LOCAL_SDP:
		/* Not yet bound: this one may be dropped without a word, and here its address would only hide that. */
		if (flooded && ev == BEVENT_CALL_REMOTE_SDP) assert(!fingerprint_same(call, call_sdp(call)));
		if (held && ev == BEVENT_CALL_REMOTE_SDP && call_state(call) == CALL_STATE_ESTABLISHED) {
			if (!call_has_video(call)) tmr_start(&camera_tmr, 0, stop_held, NULL);
			else {
				assert(asked && !intercom_sending(call));
				result = 0;
			}
		}
		if (caller && !calls && !old_panel && ev == BEVENT_CALL_LOCAL_SDP && call_state(call) == CALL_STATE_OUTGOING)
			assert(!udp_register_helper(NULL, rtp_sock(stream_rtp_sock(video_strm(call_video(call)))), 0,
				NULL, lose, NULL));
		if (reinvite && ev == BEVENT_CALL_REMOTE_SDP && call_state(call) == CALL_STATE_ESTABLISHED) {
			bool receiving = intercom_receiving(call);
			++changes;
			assert(receiving == (changes % 2 == 1));
			intercom_display(call_video(call), receiving ? &sink : NULL);
		}
		if (panel_call && !caller && ev == BEVENT_CALL_REMOTE_SDP && call_state(call) == CALL_STATE_ESTABLISHED) {
			/* The caller stopped its camera, then started it, tapping about. This side's never stops. */
			if (intercom_receiving(call) != showing) ++changes;
			showing = intercom_receiving(call);
			assert(intercom_sending(call));
		}
		break;
	case BEVENT_CALL_INCOMING:
		{
			char media[32];
			intercom_media(call, panel_call, media, sizeof(media));
			if (sends && !old_panel && !flooded) assert(!strcmp(media, "rc 921600"));
			assert(!intercom_answer(panel, call, sends || held));
			if (flooded) none_left_over(call);
		}
		break;
	case BEVENT_CALL_ESTABLISHED:
		if (panel_call && caller) audio_mute(call_audio(call), false);
		if (held || twice) {
			assert(!on && intercom_sending(call) == held);
			on = call;
			break;
		}
		if (refused || clash) {
			on = call;
			assert(!intercom_sending(call) && !intercom_camera(call, true));
			if (clash) tmr_start(&camera_tmr, 50, retried, NULL);
			break;
		}
		if (sends) {
			on = call;
			assert(intercom_sending(call) == !old_panel);
			if (panel_call && !old_panel) {
				assert(intercom_receiving(call) && intercom_fingerprint(call_sdp(call)));
				intercom_display(call_video(call), &sink);
			}
			tmr_start(&camera_tmr, 0, shoot, NULL);
			if (caller) tmr_start(&timeout, 0, script, NULL);
			break;
		}
		assert(intercom_receiving(call) == expect_video);
		if (expect_video) intercom_display(call_video(call), &sink);
		else if (!reinvite) {
			result = 0;
			re_cancel();
		}
		break;
	case BEVENT_CALL_MENC:
		if (strstr(bevent_get_text(event), "video,RTP")) {
			assert(!caller || rtcp_keys);
			rtp_keys = true;
		}
		if (strstr(bevent_get_text(event), "video,RTCP")) rtcp_keys = true;
		break;
	case BEVENT_CALL_CLOSED:
		if (panel_call && !caller) {
			if (!swapped && !early) printf("%u %u %u\n", received, fresh, showing ? changes : 0);
			result = 0;
		}
		if (twice) {
			assert(call == on && turned_down);
			result = 0;
		}
		on = NULL;
		if (outgoing) result = 0;
		re_cancel();
		break;
	default: break;
	}
}

/* This process's own a=fingerprint, off a call's SDP. */
static void take_own(struct call *call)
{
	struct mbuf *mb = NULL;
	struct pl text, fp;
	assert(!sdp_encode(&mb, call_sdp(call), true));
	pl_set_mbuf(&text, mb);
	assert(!re_regex(text.p, text.l, "a=fingerprint:[^\r\n]+", &fp) && !pl_strcpy(&fp, own, sizeof(own)));
	mem_deref(mb);
}

static void expire(void *arg)
{
	(void)arg;
	re_cancel();
}

int main(int argc, char **argv)
{
	assert(!libre_init());
	log_enable_stdout(false);
	unit();
	turning();
	fingerprints();
	loopback = true;
	assert(argc == 3 || argc == 4);
	outgoing = !strcmp(argv[2], "outgoing");
	swaps = !strcmp(argv[2], "swaps");
	swapped = !strcmp(argv[2], "swapped");
	calls = !strcmp(argv[2], "calls");
	early = !strcmp(argv[2], "early");
	refused = !strcmp(argv[2], "refused");
	clash = !strcmp(argv[2], "clash");
	held = !strcmp(argv[2], "held");
	flooded = !strcmp(argv[2], "flooded");
	twice = !strcmp(argv[2], "twice");
	caller = !strcmp(argv[2], "caller") || !strcmp(argv[2], "caller-old") || swaps || calls;
	old_panel = !strcmp(argv[2], "caller-old") || !strcmp(argv[2], "old");
	panel_call = caller || !strcmp(argv[2], "peer") || !strcmp(argv[2], "old") || swapped || early || flooded;
	sends = panel_call || !strcmp(argv[2], "camera");
	if (sends) {
		FILE *f = fopen("picture.h264", "rb");
		assert(f);
		shot_size = fread(shot, 1, sizeof(shot), f);
		int closed = fclose(f);
		assert(!closed && shot_size > 8192 && shot_size < sizeof(shot));
	}
	expect_video = !strcmp(argv[2], "video");
	reinvite = !strcmp(argv[2], "reinvite");
	struct sa lo;
	sa_set_in(&lo, INADDR_LOOPBACK, 0);
	char ip[64], config[512], aor[128];
	assert(!sa_ntop(&lo, ip, sizeof(ip)));
	int len = snprintf(config, sizeof(config),
		"sip_listen %s:%s\ncall_accept yes\naudio_player aufile,/dev/null\n"
		"audio_source ausine,440\naudio_alert aufile,/dev/null\n"
		"module g711.so\nmodule ausine.so\nmodule aufile.so\nmodule srtp.so\nmodule dtls_srtp.so\n"
		"video_source camera,\nvideo_sendrate 4000000\n", ip, argv[1]);
	snprintf(aor, sizeof(aor), "<sip:panel@%s>;regint=0%s", ip, panel_call ? ";mediaenc=dtls_srtp" : "");
	assert(len > 0 && (size_t)len < sizeof(config));
	assert(!conf_configure_buf((const uint8_t *)config, (size_t)len));
	assert(!baresip_init(conf_config()));
	assert(!net_add_address(baresip_network(), &lo));
	/* Someone took the port since it was found free: the script finds another. */
	if (ua_init("video test", true, false, false)) return PORT_TAKEN;
	assert(!conf_modules());
	assert(!intercom_video_init());
	assert(vidsrc_find(baresip_vidsrcl(), "camera"));
	assert(list_count(baresip_vidcodecl()) == 4);
	for (struct le *le = list_head(baresip_vidcodecl()); le; le = le->next) {
		struct vidcodec *codec = le->data;
		assert(codec->ench && codec->encupdh && codec->packetizeh);
	}
	assert(!ua_alloc(&panel, aor));
	if (panel_call) {
		/* A stranger does as it likes. */
		if (!swaps && !early) fingerprint_guard(panel);
		assert(!intercom_panel_video(panel) && list_count(account_vidcodecl(ua_account(panel))) == 1);
		assert(list_count(baresip_vidcodecl()) == 4);
	}
	/* Intercom 1.0.0's panel account. */
	if (!strcmp(argv[2], "old")) assert(!account_set_video_codecs(ua_account(panel), ""));
	assert(!bevent_register(events, NULL));
	tmr_init(&timeout);
	tmr_init(&camera_tmr);
	tmr_start(&timeout, 8000, expire, NULL);
	puts("ready");
	fflush(stdout);
	if (outgoing || caller) {
		char target[128];
		snprintf(target, sizeof(target), "sip:%s@%s:%s", caller ? "panel" : "door", ip, argv[3]);
		if (caller) {
			/* In two steps, as the shard calls a panel: it signs in between. */
			struct call *call = NULL;
			struct pl uri;
			pl_set_str(&uri, target);
			assert(!ua_call_alloc(&call, panel, VIDMODE_ON, NULL, NULL, NULL, true));
			intercom_allow(call, true);
			take_own(call);
			assert(!call_connect(call, &uri));
		}
		else assert(!intercom_dial(panel, target, false));
	}
	re_main(NULL);
	if (reinvite) assert(changes == 3);
	tmr_cancel(&timeout);
	tmr_cancel(&camera_tmr);
	bevent_unregister(events);
	ua_stop_all(true);
	ua_close();
	fingerprint_guard(NULL);
	intercom_video_close();
	conf_close();
	baresip_close();
	mod_close();
	libre_close();
	return result;
}
