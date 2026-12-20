/* SPDX-License-Identifier: MIT */
/*
 * What the bridge's panel calls rely on (#2289, jni/intercom.c sign_connecting): baresip makes a call's Call-ID in
 * call_connect, raises OUTGOING on the same thread with it set, and only then sends the INVITE. So a proof signed
 * over the Call-ID at OUTGOING goes out on the INVITE. Fails if a baresip update changes that order.
 */
#include <string.h>
#include <stdio.h>
#include <re.h>
#include <baresip.h>
static struct ua *a, *b; static struct call *connecting; static int result = 1;
static int find(const struct pl *n, const struct pl *v, void *arg) { if (!pl_strcasecmp(n, "X-Glassworks-Id")) pl_strcpy(v, arg, 128); return 0; }
static void eh(enum bevent_ev ev, struct bevent *e, void *arg)
{
	(void)arg; struct call *c = bevent_get_call(e); char h[128] = "";
	if (ev == BEVENT_CALL_OUTGOING && c == connecting) {
		printf("OUTGOING, call_id=%s\n", call_id(c) ? "set" : "NULL");
		struct list hdrs = LIST_INIT; custom_hdrs_add(&hdrs, "X-Glassworks-Id", "proof-for-%s", call_id(c));
		call_set_custom_hdrs(c, &hdrs); list_flush(&hdrs);
	}
	if (ev == BEVENT_CALL_INCOMING && call_get_ua(c) == b) {
		custom_hdrs_apply(call_get_custom_hdrs(c), find, h);
		char want[128]; re_snprintf(want, sizeof(want), "proof-for-%s", call_id(c));
		printf("INCOMING header %s\n", !strcmp(h, want) ? "matches the Call-ID: OK" : "MISSING or wrong");
		result = strcmp(h, want) != 0; re_cancel();
	}
}
static void to(void *arg) { (void)arg; printf("timeout\n"); re_cancel(); }
int main(void)
{
	static const char config[] = "sip_listen\t127.0.0.1:15080\ncall_accept\tyes\naudio_player\taufile,/dev/null\naudio_source\tausine,440\naudio_alert\taufile,/dev/null\nmodule\tg711.so\nmodule\tausine.so\nmodule\taufile.so\n";
	struct tmr t; struct call *call = NULL; int err = libre_init();
	if (!err) err = conf_configure_buf((const uint8_t *)config, sizeof(config) - 1);
	if (!err) err = baresip_init(conf_config());
	if (!err) { struct sa lo; sa_set_str(&lo, "127.0.0.1", 0); err = net_add_address(baresip_network(), &lo); }
	if (!err) err = ua_init("order", true, false, false);
	if (!err) err = conf_modules();
	if (!err) err = ua_alloc(&a, "<sip:a@127.0.0.1>;regint=0") | ua_alloc(&b, "<sip:b@127.0.0.1>;regint=0");
	if (!err) err = ua_add_xhdr_filter(b, "X-Glassworks-Id");
	if (!err) err = bevent_register(eh, NULL);
	if (!err) err = ua_call_alloc(&call, a, VIDMODE_OFF, NULL, NULL, NULL, true);
	if (err) { printf("setup %d\n", err); return 1; }
	struct pl uri; pl_set_str(&uri, "sip:b@127.0.0.1:15080");
	connecting = call; err = call_connect(call, &uri); connecting = NULL;
	printf("call_connect %d\n", err);
	tmr_init(&t); tmr_start(&t, 5000, to, NULL); re_main(NULL);
	return result;
}
