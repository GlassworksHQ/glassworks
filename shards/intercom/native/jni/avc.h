/* SPDX-License-Identifier: MIT */
#pragma once

struct avc_rx;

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
