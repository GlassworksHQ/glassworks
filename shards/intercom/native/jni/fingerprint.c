/* SPDX-License-Identifier: MIT */
#include <string.h>
#include <re.h>
#include <rem.h>
#include <baresip.h>
#include "fingerprint.h"

/* baresip allows two calls at once (SipConfig). */
static struct bound { const void *call; char fingerprint[400]; } bound[4];
static const struct ua *panels;

static struct bound *find(const void *call)
{
	for (size_t i = 0; i < RE_ARRAY_SIZE(bound); i++) if (bound[i].call == call) return &bound[i];
	return NULL;
}

const char *fingerprint_bind(const void *call, const struct sdp_session *sdp)
{
	if (!call) return "";
	struct bound *b = find(call);
	if (b) return b->fingerprint;
	b = find(NULL);
	if (!b) return "";
	const char *fingerprint = intercom_fingerprint(sdp);
	b->call = call;
	b->fingerprint[0] = '\0';
	if (str_len(fingerprint) < sizeof(b->fingerprint)) str_ncpy(b->fingerprint, fingerprint, sizeof(b->fingerprint));
	return b->fingerprint;
}

bool fingerprint_same(const void *call, const struct sdp_session *sdp)
{
	const struct bound *b = call ? find(call) : NULL;
	const char *fingerprint = intercom_fingerprint(sdp);
	return b && fingerprint && b->fingerprint[0] && !str_casecmp(b->fingerprint, fingerprint);
}

void fingerprint_forget(const void *call)
{
	struct bound *b = call ? find(call) : NULL;
	if (b) memset(b, 0, sizeof(*b));
}

static bool differs(const char *name, const char *value, void *arg)
{
	(void)name;
	return str_casecmp(value, arg) != 0;
}

const char *intercom_fingerprint(const struct sdp_session *sdp)
{
	const char *signed_fp = sdp ? sdp_session_rattr(sdp, "fingerprint") : NULL;
	if (!signed_fp) return NULL;
	for (int local = 0; local < 2; local++) {
		struct le *le;
		LIST_FOREACH(sdp_session_medial(sdp, local != 0), le) {
			if (sdp_media_rattr_apply(le->data, "fingerprint", differs, (void *)signed_fp)) return NULL;
		}
	}
	return signed_fp;
}

/* What a handshake on [arg], a call, must match. NULL leaves it to the SDP, as baresip does: a server's calls. */
static const char *expected(void *arg)
{
	const struct call *call = arg;
	return fingerprint_guards(call) ? fingerprint_bind(call, call_sdp(call)) : NULL;
}

bool fingerprint_guards(const struct call *call)
{
	return panels && call_get_ua(call) == panels;
}

void fingerprint_guard(struct ua *ua)
{
	panels = ua;
	memset(bound, 0, sizeof(bound)); /* the calls of the account before are gone, some without a word */
	menc_set_fingerprint_handler(ua ? expected : NULL);
}

bool fingerprint_admit(struct call *call, bool remote)
{
	if (call_is_outgoing(call) && call_state(call) != CALL_STATE_ESTABLISHED) audio_mute(call_audio(call), true);
	/* A call still coming in may yet be dropped without a word. It's bound once it rings (calls.c). */
	if (!remote || call_state(call) == CALL_STATE_IDLE) return true;
	/* The first one is for the proof to judge. */
	if (!find(call)) { (void)fingerprint_bind(call, call_sdp(call)); return true; }
	return fingerprint_same(call, call_sdp(call));
}
