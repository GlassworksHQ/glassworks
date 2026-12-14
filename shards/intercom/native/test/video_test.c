/* SPDX-License-Identifier: MIT */
/* Same receiver as the shard, with a byte sink in place of Android. */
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
#include "video.h"

static struct ua *panel;
struct renderer { unsigned frames; };
static struct renderer sink;
static bool loopback, expect_video, outgoing, panel_call, reinvite;
static unsigned changes;
static int result = 1;
static struct tmr timeout;

void renderer_close(struct renderer *r)
{
	assert(!r || r == &sink);
}

int renderer_submit(const struct avc_sets *sets, const uint8_t *data,
	size_t n, uint64_t pts, bool idr, void *arg)
{
	assert(arg == &sink && idr && sets->sps_size && sets->pps_size);
	++sink.frames;
	if (!loopback) {
		static const uint8_t expected[] = {0,0,0,1,0x65,1,2,3};
		assert(pts == 123 && n == sizeof(expected) && !memcmp(expected, data, n));
		return sink.frames == 2 ? EIO : 0;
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
}

static void events(enum bevent_ev ev, struct bevent *event, void *arg)
{
	(void)arg;
	struct call *call = bevent_get_call(event);
	switch (ev) {
	case BEVENT_CALL_REMOTE_SDP:
	case BEVENT_CALL_LOCAL_SDP:
		if (!panel_call) intercom_recvonly(call);
		if (reinvite && ev == BEVENT_CALL_REMOTE_SDP && call_state(call) == CALL_STATE_ESTABLISHED) {
			bool receiving = intercom_receiving(call);
			++changes;
			assert(receiving == (changes % 2 == 1));
			intercom_display(call_video(call), receiving ? &sink : NULL);
		}
		break;
	case BEVENT_CALL_INCOMING:
		if (panel_call) {
			assert(!call_video(call));
			assert(!ua_answer(panel, call, VIDMODE_OFF));
		}
		else assert(!intercom_answer(panel, call));
		break;
	case BEVENT_CALL_ESTABLISHED:
		assert(intercom_receiving(call) == expect_video);
		if (expect_video) intercom_display(call_video(call), &sink);
		else if (!reinvite) {
			result = 0;
			re_cancel();
		}
		break;
	case BEVENT_CALL_CLOSED:
		intercom_display(call_video(call), NULL);
		if (outgoing) result = 0;
		re_cancel();
		break;
	default: break;
	}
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
	loopback = true;
	assert(argc == 3 || argc == 4);
	outgoing = argc == 4;
	expect_video = !strcmp(argv[2], "video");
	reinvite = !strcmp(argv[2], "reinvite");
	panel_call = !strcmp(argv[2], "panel");
	struct sa lo;
	sa_set_in(&lo, INADDR_LOOPBACK, 0);
	char ip[64], config[512], aor[128];
	assert(!sa_ntop(&lo, ip, sizeof(ip)));
	int len = snprintf(config, sizeof(config),
		"sip_listen %s:%s\ncall_accept yes\naudio_player aufile,/dev/null\n"
		"audio_source ausine,440\naudio_alert aufile,/dev/null\n"
		"module g711.so\nmodule ausine.so\nmodule aufile.so\n", ip, argv[1]);
	snprintf(aor, sizeof(aor), "<sip:panel@%s>;regint=0", ip);
	assert(len > 0 && (size_t)len < sizeof(config));
	assert(!conf_configure_buf((const uint8_t *)config, (size_t)len));
	assert(!baresip_init(conf_config()));
	assert(!net_add_address(baresip_network(), &lo));
	assert(!ua_init("video test", true, false, false));
	assert(!conf_modules());
	assert(!intercom_video_init());
	assert(!vidsrc_find(baresip_vidsrcl(), NULL));
	assert(list_count(baresip_vidcodecl()) == 4);
	for (struct le *le = list_head(baresip_vidcodecl()); le; le = le->next) {
		struct vidcodec *codec = le->data;
		assert(!codec->ench && !codec->encupdh && !codec->packetizeh);
	}
	assert(!ua_alloc(&panel, aor));
	if (panel_call) assert(!intercom_audio_only(panel));
	assert(!bevent_register(events, NULL));
	tmr_init(&timeout);
	tmr_start(&timeout, 8000, expire, NULL);
	puts("ready");
	fflush(stdout);
	if (outgoing) {
		char target[128];
		snprintf(target, sizeof(target), "sip:door@%s:%s", ip, argv[3]);
		assert(!intercom_dial(panel, target));
	}
	re_main(NULL);
	if (reinvite) assert(changes == 3);
	tmr_cancel(&timeout);
	bevent_unregister(events);
	ua_stop_all(true);
	ua_close();
	intercom_video_close();
	conf_close();
	baresip_close();
	mod_close();
	libre_close();
	return result;
}
