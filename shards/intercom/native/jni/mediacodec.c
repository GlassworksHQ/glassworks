/* SPDX-License-Identifier: MIT */
/* Android owns decoding and presentation. Only compressed bytes pass through
 * the shard. Never wait for a buffer on the SIP loop. */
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
	AMediaCodec *codec;
	struct avc_sets config;
	struct tmr drain;
	unsigned pending;
	uint64_t last_output;
};

struct renderer *renderer_open(ANativeWindow *window)
{
	if (!window) return NULL;
	struct renderer *r = mem_zalloc(sizeof(*r), NULL);
	if (!r) return NULL;
	ANativeWindow_acquire(window);
	r->window = window;
	tmr_init(&r->drain);
	return r;
}

static void stop(struct renderer *r)
{
	tmr_cancel(&r->drain);
	if (r->codec) {
		AMediaCodec_stop(r->codec);
		AMediaCodec_delete(r->codec);
		r->codec = NULL;
	}
	r->pending = 0;
}

void renderer_close(struct renderer *r)
{
	if (!r) return;
	stop(r);
	ANativeWindow_release(r->window);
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
	return 0;
}

/* Output may arrive after the last input. Poll only while frames are pending,
 * and give a stalled decoder a bounded time to return a frame. */
static void drain(void *arg)
{
	struct renderer *r = arg;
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
		if (r->pending) --r->pending;
		r->last_output = tmr_jiffies();
	}
	if (r->pending && tmr_jiffies() - r->last_output > 2000) {
		stop(r);
		return;
	}
	if (r->pending) tmr_start(&r->drain, 10, drain, r);
}

int renderer_submit(const struct avc_sets *cfg, const uint8_t *data, size_t size,
	uint64_t pts_us, bool idr, void *arg)
{
	struct renderer *r = arg;
	if (r->codec && (cfg->sps_size != r->config.sps_size || cfg->pps_size != r->config.pps_size ||
	    memcmp(cfg->sps, r->config.sps, cfg->sps_size) || memcmp(cfg->pps, r->config.pps, cfg->pps_size)))
		stop(r);
	if (!r->codec && (!idr || start(r, cfg))) return EPROTO;

	ssize_t index = AMediaCodec_dequeueInputBuffer(r->codec, 0);
	/* A just-started decoder may still be preparing its input buffers.
	 * Request a fresh IDR without repeatedly tearing it down. */
	if (index == AMEDIACODEC_INFO_TRY_AGAIN_LATER) return EPROTO;
	if (index < 0) goto failed;
	size_t capacity = 0;
	uint8_t *buf = AMediaCodec_getInputBuffer(r->codec, (size_t)index, &capacity);
	if (!buf || size > capacity) goto failed;
	memcpy(buf, data, size);
	if (AMediaCodec_queueInputBuffer(r->codec, (size_t)index, 0, size, pts_us, 0) != AMEDIA_OK)
		goto failed;
	if (!r->pending) r->last_output = tmr_jiffies();
	++r->pending;
	drain(r);
	return r->codec ? 0 : EPROTO;

failed:
	stop(r);
	return EPROTO;
}
