/* SPDX-License-Identifier: MIT */
/* The camera's picture as the encoder wants it: upright, no larger than the other side takes. No Android or baresip
 * here, so the host test runs it. */
#include <errno.h>
#include "turn.h"

static int holds(const struct plane *p)
{
	if (!p->data || !p->width || !p->height || !p->pixel) return 0;
	/* 64 bits: size_t would wrap on a 32-bit panel. */
	return (uint64_t)(p->height - 1) * p->stride + (uint64_t)(p->width - 1) * p->pixel < p->size;
}

int plane_turn(const struct plane *src, const struct plane *dst, unsigned degrees, unsigned shrink,
	unsigned left, unsigned top)
{
	if (!holds(src) || !holds(dst) || degrees % 90 || degrees > 270 ||
	    (shrink != 1 && shrink != 2 && shrink != 4)) return EINVAL;
	const int sideways = degrees == 90 || degrees == 270;
	const unsigned upright_w = (sideways ? src->height : src->width) / shrink;
	const unsigned upright_h = (sideways ? src->width : src->height) / shrink;
	if (left > upright_w || dst->width > upright_w - left ||
	    top > upright_h || dst->height > upright_h - top) return EINVAL;

	/* Where the upright picture's first sample is in src, and the way to the next one across and down. */
	const ptrdiff_t px = (ptrdiff_t)src->pixel, row = (ptrdiff_t)src->stride;
	const ptrdiff_t last_x = (ptrdiff_t)(src->width - 1) * px, last_y = (ptrdiff_t)(src->height - 1) * row;
	ptrdiff_t first, across, down;
	switch (degrees) {
	case 90:  first = last_y;          across = -row; down = px;   break;
	case 180: first = last_y + last_x; across = -px;  down = -row; break;
	case 270: first = last_x;          across = row;  down = -px;  break;
	default:  first = 0;               across = px;   down = row;  break;
	}
	const ptrdiff_t s = (ptrdiff_t)shrink;
	const unsigned samples = shrink * shrink;
	for (unsigned y = 0; y < dst->height; y++) {
		ptrdiff_t at = first + (ptrdiff_t)(top + y) * s * down + (ptrdiff_t)left * s * across;
		uint8_t *out = dst->data + (size_t)y * dst->stride;
		if (shrink == 1) {
			for (unsigned x = 0; x < dst->width; x++, at += across, out += dst->pixel) *out = src->data[at];
			continue;
		}
		for (unsigned x = 0; x < dst->width; x++, at += s * across, out += dst->pixel) {
			unsigned sum = samples / 2;
			for (ptrdiff_t j = 0; j < s; j++)
				for (ptrdiff_t i = 0; i < s; i++) sum += src->data[at + j * down + i * across];
			*out = (uint8_t)(sum / samples);
		}
	}
	return 0;
}
