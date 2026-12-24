/* SPDX-License-Identifier: MIT */
#pragma once

/*
 * What the bridge sees to itself on a call's event, before Kotlin hears of it: who a panel call is with
 * (fingerprint.h), what its video may do (video.h), and one call to a Call-ID. False: Kotlin doesn't hear of it.
 * No JNI here, so the host test runs the same.
 */
bool intercom_event(enum bevent_ev ev, struct bevent *event);
