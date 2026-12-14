/* SPDX-License-Identifier: MIT */
/*
 * The intercom's baresip patches (#2289), checked on a real call: two accounts in one baresip, on loopback.
 *
 * A calls B with an X-Glassworks-Id header. B checks the INVITE's (the filter copies it), puts its own header and a
 * session-level SDP attribute on its answer, and answers. A checks, once the call is on:
 * - the 200 OK's X-Glassworks-Id reached call_get_custom_hdrs() (patches/0001: custom headers both ways);
 * - B's session attribute reads through call_sdp() (patches/0002: the getter).
 * Without 0002 this doesn't link; without 0001 it fails. Exit 0 when both hold.
 */
#include <re.h>
#include <baresip.h>
#include <stdio.h>
#include <string.h>

#define HEADER "X-Glassworks-Id"
#define PORT 15060

static struct ua *ua_a, *ua_b;
static struct tmr timeout;
static int result = 1;

struct found { char value[64]; bool ok; };

static int find(const struct pl *name, const struct pl *val, void *arg)
{
	struct found *f = arg;
	if (pl_strcasecmp(name, HEADER)) return 0;
	pl_strcpy(val, f->value, sizeof(f->value));
	f->ok = true;
	return 1;
}

static const char *header_of(const struct call *call, struct found *f)
{
	memset(f, 0, sizeof(*f));
	(void)custom_hdrs_apply(call_get_custom_hdrs(call), find, f);
	return f->ok ? f->value : NULL;
}

static void fail(const char *why)
{
	fprintf(stderr, "FAIL: %s\n", why);
	result = 1;
	re_cancel();
}

static void event_handler(enum bevent_ev ev, struct bevent *event, void *arg)
{
	(void)arg;
	struct call *call = bevent_get_call(event);
	struct found f;
	const char *h;

	switch (ev) {

	case BEVENT_CALL_INCOMING:
		if (call_get_ua(call) != ua_b) return;
		h = header_of(call, &f);
		if (!h || strcmp(h, "from-a")) return fail("B didn't get the INVITE's header");
		{
			struct list hdrs = LIST_INIT;
			if (custom_hdrs_add(&hdrs, HEADER, "%s", "from-b")) return fail("custom_hdrs_add");
			call_set_custom_hdrs(call, &hdrs);
			list_flush(&hdrs);
		}
		if (!call_sdp(call)) return fail("call_sdp() is NULL on B's call");
		if (sdp_session_set_lattr(call_sdp(call), true, "x-glassworks-test", "from-b"))
			return fail("sdp_session_set_lattr");
		if (ua_answer(ua_b, call, VIDMODE_OFF)) return fail("ua_answer");
		break;

	case BEVENT_CALL_ESTABLISHED:
		if (call_get_ua(call) != ua_a) return;
		h = header_of(call, &f);
		if (!h || strcmp(h, "from-b")) return fail("A didn't get the 200 OK's header (patches/0001)");
		{
			const char *attr = sdp_session_rattr(call_sdp(call), "x-glassworks-test");
			if (!attr || strcmp(attr, "from-b")) return fail("A can't read B's session attribute (patches/0002)");
		}
		printf("OK: the 200 OK's %s reached call_get_custom_hdrs(), and call_sdp() reads the answer's session\n", HEADER);
		result = 0;
		re_cancel();
		break;

	case BEVENT_CALL_CLOSED:
		if (result) fail(bevent_get_text(event));
		break;

	default:
		break;
	}
}

static void on_timeout(void *arg)
{
	(void)arg;
	fail("no call within 10 s");
}

int main(void)
{
	static const char config[] =
		"sip_listen\t127.0.0.1:15060\n"
		"call_accept\tyes\n"
		"audio_player\taufile,/dev/null\n"
		"audio_source\tausine,440\n"
		"audio_alert\taufile,/dev/null\n"
		"module\tg711.so\n"
		"module\tausine.so\n"
		"module\taufile.so\n";
	int err = libre_init();
	if (!err) err = conf_configure_buf((const uint8_t *)config, sizeof(config) - 1);
	if (!err) err = baresip_init(conf_config());
	/* baresip leaves loopback out of its addresses; both agents live there. */
	if (!err) {
		struct sa lo;
		sa_set_str(&lo, "127.0.0.1", 0);
		err = net_add_address(baresip_network(), &lo);
	}
	if (!err) err = ua_init("patches test", true, false, false);
	if (!err) err = conf_modules();
	if (!err) err = ua_alloc(&ua_a, "<sip:a@127.0.0.1>;regint=0");
	if (!err) err = ua_alloc(&ua_b, "<sip:b@127.0.0.1>;regint=0");
	if (!err) err = ua_add_xhdr_filter(ua_a, HEADER) | ua_add_xhdr_filter(ua_b, HEADER);
	if (!err) {
		struct pl name, value;
		pl_set_str(&name, HEADER);
		pl_set_str(&value, "from-a");
		err = ua_add_custom_hdr(ua_a, &name, &value);
	}
	if (!err) err = bevent_register(event_handler, NULL);
	if (err) {
		fprintf(stderr, "FAIL: setup (%d)\n", err);
		return 1;
	}
	char uri[64];
	snprintf(uri, sizeof(uri), "sip:b@127.0.0.1:%d", PORT);
	err = ua_connect(ua_a, NULL, NULL, uri, VIDMODE_OFF);
	if (err) {
		fprintf(stderr, "FAIL: ua_connect (%d)\n", err);
		return 1;
	}
	tmr_init(&timeout);
	tmr_start(&timeout, 10000, on_timeout, NULL);
	re_main(NULL);
	tmr_cancel(&timeout);
	bevent_unregister(event_handler);
	ua_stop_all(true);
	ua_close();
	conf_close();
	baresip_close();
	mod_close();
	libre_close();
	return result;
}
