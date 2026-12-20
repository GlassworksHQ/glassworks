/* SPDX-License-Identifier: MIT */
#pragma once

struct avc_rx;

/* A borrowed destination (including a codec input slot) must never be resized. */
static inline int avc_write(struct mbuf *dst, const uint8_t *src, size_t n)
{
	return n > mbuf_get_space(dst) ? EOVERFLOW : mbuf_write_mem(dst, src, n);
}

/* All buffers include Annex B start codes. Valid only during submit. */
struct avc_sets {
	uint8_t sps[4096], pps[4096];
	size_t sps_size, pps_size;
};

typedef int (avc_submit_h)(const struct avc_sets *config, const uint8_t *data,
	size_t size, uint64_t pts_us, bool idr, void *arg);

struct avc_rx *avc_alloc(const char *fmtp, bool mode1);
int avc_dimensions(const struct avc_sets *cfg, unsigned *width, unsigned *height);
void avc_reset(struct avc_rx *rx);
int avc_receive(struct avc_rx *rx, struct viddec_packet *pkt, avc_submit_h *submit, void *arg);

/* One decoder configuration per queue. The codec returns EAGAIN while
 * all input slots are in use. Only then do we copy compressed pictures. */
struct avc_picture;
struct avc_queue {
	struct avc_picture *waiting[3];
	unsigned count;
};
typedef int (avc_input_h)(const uint8_t *data, size_t size, uint64_t pts_us, void *arg);
void avc_queue_clear(struct avc_queue *q);
int avc_queue_drain(struct avc_queue *q, avc_input_h *input, void *arg);
int avc_queue_submit(struct avc_queue *q, const uint8_t *data, size_t size, uint64_t pts_us,
	avc_input_h *input, void *arg);
