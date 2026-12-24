/* SPDX-License-Identifier: MIT */
#include <errno.h>
#include <re.h>
#include <rem.h>
#include <baresip.h>
#include "calls.h"
#include "fingerprint.h"
#include "video.h"

/* The call being refused as another one's double. */
static const struct call *doubled;

/* Kotlin knows a call by its Call-ID alone. SIP allows one that's taken, from another tag, and then hanging up the
 * newcomer would end the wrong call on one side or the other. */
static bool taken(const struct call *call)
{
	for (struct le *u = list_head(uag_list()); u; u = u->next)
		for (struct le *c = list_head(ua_calls(u->data)); c; c = c->next)
			if (c->data != call && !str_cmp(call_id(c->data), call_id(call))) return true;
	return false;
}

bool intercom_event(enum bevent_ev ev, struct bevent *event)
{
	struct call *call = bevent_get_call(event);
	if (!call) return true;
	const bool panel = fingerprint_guards(call);
	switch (ev) {
	case BEVENT_CALL_INCOMING:
		if (taken(call)) {
			warning("intercom: refused a call with the Call-ID of another\n");
			doubled = call;
			ua_hangup(call_get_ua(call), call, 482, "Merged Request"); /* CLOSED comes in here, then it's gone */
			doubled = NULL;
			return false;
		}
		fingerprint_forget(call);
		if (panel) (void)fingerprint_bind(call, call_sdp(call));
		break;
	case BEVENT_CALL_OUTGOING:
		fingerprint_forget(call);
		break;
	case BEVENT_CALL_REMOTE_SDP:
		/* Nothing signs what comes after the first SDP (a camera started or stopped, an answer after an early one). */
		if (panel && !fingerprint_admit(call, true)) {
			warning("intercom: refused a change to a panel call: not the panel it's with\n");
			bevent_set_error(event, EPERM); /* baresip refuses the offer, and no media starts from it */
			return false;
		}
		intercom_limit(call);
		intercom_agreed(call);
		break;
	case BEVENT_CALL_LOCAL_SDP:
		if (panel) (void)fingerprint_admit(call, false);
		intercom_limit(call);
		break;
	case BEVENT_CALL_ESTABLISHED:
		intercom_established(call);
		break;
	case BEVENT_CALL_CLOSED:
		if (call == doubled) return false;
		intercom_closed(call);
		fingerprint_forget(call);
		break;
	default: break;
	}
	return true;
}
