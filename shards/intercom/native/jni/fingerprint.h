/* SPDX-License-Identifier: MIT */
#pragma once

/*
 * The other side's a=fingerprint in [sdp], as a call between panels proves it: the session's, and only when no media
 * line names another. baresip checks each stream's DTLS certificate against its own media line's fingerprint first, so
 * one that differs from the signed one would carry a key nobody proved. NULL then, or without one.
 */
const char *intercom_fingerprint(const struct sdp_session *sdp);

/*
 * The fingerprint each panel call was checked with, by call: a second call coming in must not stand in for the first.
 * [call] is only compared. A call that isn't here, or came without one, is never the same.
 */
void fingerprint_keep(const void *call, const char *fingerprint);
bool fingerprint_same(const void *call, const char *fingerprint);
void fingerprint_forget(const void *call);
