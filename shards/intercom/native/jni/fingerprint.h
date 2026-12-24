/* SPDX-License-Identifier: MIT */
#pragma once

/*
 * Who a call between panels is with. The other panel signs its a=fingerprint, and Kotlin checks that proof, but the
 * keys come from DTLS handshakes that can end long before or after. So a call is bound to the first fingerprint it's
 * given: the proof is checked against that one, every handshake must match it (patches/0006), and an SDP with another
 * is refused. baresip alone compares a handshake with whatever SDP came last, a refused one too.
 */

/* Calls on [ua] are between panels, from here on. NULL: none are. */
void fingerprint_guard(struct ua *ua);
/* Whether [call] is one of those. */
bool fingerprint_guards(const struct call *call);
/* On every SDP of a panel call, [remote] or this side's, before it's used. False: refuse it. A call this panel places
 * is muted here until Kotlin has checked the answer's proof: an early answer (183) would start its sound. */
bool fingerprint_admit(struct call *call, bool remote);

/* The other side's a=fingerprint in [sdp]: the session's, and only when no media line names another. baresip takes a
 * media line's first, so one that differs is a key nobody proved. NULL then, or without one. */
const char *intercom_fingerprint(const struct sdp_session *sdp);
/* The fingerprint [call] is bound to: the one in [sdp] if it had none yet. "" fits no handshake and no proof.
 * [call] is only compared. */
const char *fingerprint_bind(const void *call, const struct sdp_session *sdp);
/* Whether [sdp] names the fingerprint [call] is bound to. */
bool fingerprint_same(const void *call, const struct sdp_session *sdp);
void fingerprint_forget(const void *call);
