/* SPDX-License-Identifier: MIT */
#include <string.h>
#include <re.h>
#include "fingerprint.h"

/* baresip allows two calls at once (SipConfig). */
static struct kept { const void *call; char fingerprint[400]; } kept[4];

static struct kept *find(const void *call)
{
	for (size_t i = 0; i < RE_ARRAY_SIZE(kept); i++) if (kept[i].call == call) return &kept[i];
	return NULL;
}

void fingerprint_keep(const void *call, const char *fingerprint)
{
	struct kept *k = find(call);
	if (!k) k = find(NULL);
	if (!k) return;
	k->call = call;
	str_ncpy(k->fingerprint, fingerprint ? fingerprint : "", sizeof(k->fingerprint));
}

bool fingerprint_same(const void *call, const char *fingerprint)
{
	const struct kept *k = call ? find(call) : NULL;
	return k && fingerprint && k->fingerprint[0] && !str_casecmp(k->fingerprint, fingerprint);
}

void fingerprint_forget(const void *call)
{
	struct kept *k = call ? find(call) : NULL;
	if (k) memset(k, 0, sizeof(*k));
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
