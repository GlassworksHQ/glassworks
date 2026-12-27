/* SPDX-License-Identifier: MIT */
/* Android owns decoding and presentation. Only compressed bytes pass through
 * the shard. A busy input slot must not hold up the SIP loop. */
#include <errno.h>
#include <string.h>
#include <android/native_window.h>
#include <media/NdkMediaCodec.h>
#include <re.h>
#include <rem.h>
#include <baresip.h>
#include "video.h"

struct renderer {
	ANativeWindow *window;
	char *id;
	AMediaCodec *codec;
	struct avc_sets config;
	struct avc_queue input;
	struct tmr drain;
	unsigned pending;
	uint64_t last_output;
	bool first_frame_reported;
};

struct renderer *renderer_open(ANativeWindow *window, const char *id)
{
	if (!window) return NULL;
	struct renderer *r = mem_zalloc(sizeof(*r), NULL);
	if (!r) return NULL;
	if (str_dup(&r->id, id)) return mem_deref(r);
	ANativeWindow_acquire(window);
	r->window = window;
	tmr_init(&r->drain);
	return r;
}

static void stop(struct renderer *r)
{
	tmr_cancel(&r->drain);
	avc_queue_clear(&r->input);
	if (r->codec) {
		AMediaCodec_stop(r->codec);
		AMediaCodec_delete(r->codec);
		r->codec = NULL;
	}
	r->pending = 0;
	r->first_frame_reported = false;
}

void renderer_close(struct renderer *r)
{
	if (!r) return;
	stop(r);
	ANativeWindow_release(r->window);
	mem_deref(r->id);
	mem_deref(r);
}

static int start(struct renderer *r, const struct avc_sets *cfg)
{
	unsigned width, height;
	if (avc_dimensions(cfg, &width, &height)) return EPROTO;

	AMediaFormat *f = AMediaFormat_new();
	if (!f) return ENOMEM;
	AMediaFormat_setString(f, AMEDIAFORMAT_KEY_MIME, "video/avc");
	AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_WIDTH, (int32_t)width);
	AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_HEIGHT, (int32_t)height);
	AMediaFormat_setBuffer(f, "csd-0", cfg->sps, cfg->sps_size);
	AMediaFormat_setBuffer(f, "csd-1", cfg->pps, cfg->pps_size);
	AMediaCodec *codec = AMediaCodec_createDecoderByType("video/avc");
	bool ok = codec && AMediaCodec_configure(codec, f, r->window, NULL, 0) == AMEDIA_OK &&
		AMediaCodec_start(codec) == AMEDIA_OK;
	AMediaFormat_delete(f);
	if (!ok) {
		if (codec) AMediaCodec_delete(codec);
		return EIO;
	}
	r->codec = codec;
	r->config = *cfg;
	intercom_video_size(r->id, width, height);
	return 0;
}

static int feed(const uint8_t *data, size_t size, uint64_t pts_us, void *arg)
{
	struct renderer *r = arg;
	/* Wait at most 1 ms. A longer stall goes back to the re timer. */
	ssize_t index = AMediaCodec_dequeueInputBuffer(r->codec, 1000);
	if (index == AMEDIACODEC_INFO_TRY_AGAIN_LATER) return EAGAIN;
	if (index < 0) return EIO;
	size_t capacity = 0;
	uint8_t *buf = AMediaCodec_getInputBuffer(r->codec, (size_t)index, &capacity);
	struct mbuf dst = {.buf = buf, .size = capacity};
	if (!buf || avc_write(&dst, data, size)) return EIO;
	if (AMediaCodec_queueInputBuffer(r->codec, (size_t)index, 0, size, pts_us, 0) != AMEDIA_OK)
		return EIO;
	if (!r->pending) r->last_output = tmr_jiffies();
	++r->pending;
	return 0;
}

static void retry(void *arg);

/* Output may arrive after the last input. Poll only while frames are pending,
 * and give a stalled decoder a bounded time to return a frame. */
static void drain(struct renderer *r)
{
	for (unsigned i = 0; i < 16; i++) {
		AMediaCodecBufferInfo info;
		ssize_t index = AMediaCodec_dequeueOutputBuffer(r->codec, &info, 0);
		if (index == AMEDIACODEC_INFO_TRY_AGAIN_LATER) break;
		if (index == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED ||
		    index == AMEDIACODEC_INFO_OUTPUT_BUFFERS_CHANGED) continue;
		if (index < 0 || AMediaCodec_releaseOutputBuffer(r->codec, (size_t)index, true) != AMEDIA_OK) {
			stop(r);
			return;
		}
		if (!r->first_frame_reported && info.size > 0 && !(info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM)) {
			r->first_frame_reported = true;
			intercom_video_frame(r->id);
		}
		if (r->pending) --r->pending;
		r->last_output = tmr_jiffies();
	}
	if ((r->pending || r->input.count) && tmr_jiffies() - r->last_output > 2000) {
		stop(r);
		return;
	}
	if (r->input.count || r->pending) tmr_start(&r->drain, r->input.count ? 5 : 10, retry, r);
}

static void retry(void *arg)
{
	struct renderer *r = arg;
	int err = avc_queue_drain(&r->input, feed, r);
	if (err && err != EAGAIN) stop(r);
	else drain(r);
}

int renderer_submit(const struct avc_sets *cfg, const uint8_t *data, size_t size,
	uint64_t pts_us, bool idr, void *arg)
{
	struct renderer *r = arg;
	if (r->codec && (cfg->sps_size != r->config.sps_size || cfg->pps_size != r->config.pps_size ||
	    memcmp(cfg->sps, r->config.sps, cfg->sps_size) || memcmp(cfg->pps, r->config.pps, cfg->pps_size)))
		stop(r);
	if (!r->codec && (!idr || start(r, cfg))) return EPROTO;

	if (!r->pending && !r->input.count) r->last_output = tmr_jiffies();
	int err = avc_queue_submit(&r->input, data, size, pts_us, feed, r);
	if (err) {
		if (err != EPROTO) stop(r);
		return err;
	}
	drain(r);
	return r->codec ? 0 : EPROTO;
}
