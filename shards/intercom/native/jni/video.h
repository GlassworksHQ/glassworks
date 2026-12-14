/* SPDX-License-Identifier: MIT */
#pragma once
#include "avc.h"

int intercom_video_init(void);
void intercom_video_close(void);
int intercom_audio_only(struct ua *ua);
int intercom_dial(struct ua *ua, const char *uri);
int intercom_answer(struct ua *ua, struct call *call);
void intercom_recvonly(struct call *call);
bool intercom_receiving(const struct call *call);

/* One visible card. Transfer ownership of its renderer to the re loop.
 * A late detach for an older call cannot take down its successor. */
struct renderer;
struct ANativeWindow;
struct renderer *renderer_open(struct ANativeWindow *window, const char *call_id);
void intercom_video_size(const char *id, unsigned width, unsigned height);
void intercom_display(const struct video *video, struct renderer *renderer);
void renderer_close(struct renderer *renderer);
int renderer_submit(const struct avc_sets *config, const uint8_t *data,
	size_t size, uint64_t pts_us, bool idr, void *arg);
