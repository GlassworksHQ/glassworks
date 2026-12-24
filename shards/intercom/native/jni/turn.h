/* SPDX-License-Identifier: MIT */
#pragma once
#include <stddef.h>
#include <stdint.h>

/* One plane of a picture: [size] bytes, [stride] from row to row, [pixel] from one sample to the next. */
struct plane {
	uint8_t *data;
	size_t size;
	size_t stride, pixel;
	unsigned width, height;
};

/*
 * Copies [src] into [dst], turned [degrees] clockwise (0, 90, 180 or 270) and shrunk [shrink] times each way (1, 2 or
 * 4, each sample the average of the ones it stands for). [dst] takes the middle: [left] and [top] are how many of its
 * own samples are cut off before it. EINVAL, with nothing written, when either plane doesn't hold what that needs.
 */
int plane_turn(const struct plane *src, const struct plane *dst, unsigned degrees, unsigned shrink,
	unsigned left, unsigned top);
