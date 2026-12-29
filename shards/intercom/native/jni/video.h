/* SPDX-License-Identifier: MIT */
#pragma once
#include "avc.h"

int intercom_video_init(void);
void intercom_video_close(void);
/* The panel-to-panel account's video: one format. */
int intercom_panel_video(struct ua *ua);
/* A call sends this panel's camera only when it's placed, answered or changed [with_camera], one call at a time. */
int intercom_dial(struct ua *ua, const char *uri, bool with_camera);
int intercom_answer(struct ua *ua, struct call *call, bool with_camera);
void intercom_allow(struct call *call, bool with_camera);
/* Starts or stops the camera on a call that's on, with a re-INVITE. The last wish counts, whatever is still being
 * answered. A start the other side doesn't take ends in intercom_camera_refused, on the loop. */
int intercom_camera(struct call *call, bool on);
void intercom_camera_refused(struct call *call);
/* The call is on. */
void intercom_established(const struct call *call);
/* Keeps a call's video to what intercom_allow gave it. On every SDP, before it goes out. */
void intercom_limit(struct call *call);
/* The other side's SDP is taken: what this side offered last holds. */
void intercom_agreed(const struct call *call);
void intercom_closed(const struct call *call);
bool intercom_receiving(const struct call *call);
bool intercom_sending(const struct call *call);
/* "<flags> <pixels>", or "" with no video: r, a picture comes in; s, the camera goes out; c, the other side takes
 * one; and the most pixels it takes. Keep in step with Media.parse. */
void intercom_media(const struct call *call, bool panel, char *buf, size_t size);
/* One H.264 picture of the camera, Annex B, with its parameter sets when it's a keyframe. EAGAIN: the next one should
 * be a keyframe. ENOENT: this call doesn't send. */
int intercom_picture(const struct call *call, uint8_t *data, size_t size, bool key, uint64_t pts_us);

/* One visible card. Transfer ownership of its renderer to the re loop.
 * A late detach for an older call cannot take down its successor. */
struct renderer;
struct ANativeWindow;
struct renderer *renderer_open(struct ANativeWindow *window, const char *call_id);
void intercom_video_size(const char *id, unsigned width, unsigned height);
void intercom_video_stats(const char *id, uint64_t packets_rx, uint64_t packets_dropped);
void intercom_video_frame(const char *id);
void intercom_video_flush(const struct video *video);
void intercom_display(const struct video *video, struct renderer *renderer);
void renderer_close(struct renderer *renderer);
int renderer_submit(const struct avc_sets *config, const uint8_t *data,
	size_t size, uint64_t pts_us, bool idr, void *arg);
