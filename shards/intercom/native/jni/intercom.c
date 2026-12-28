/* SPDX-License-Identifier: MIT */
/*
 * The intercom shard's bridge to baresip (#940): dev.glassworks.shard.intercom.NativeBaresip's native methods.
 *
 * One thread, started by nativeStart, owns baresip: it initialises re and baresip, runs re's main loop, and closes
 * them again when nativeStop cancels the loop. Every other call comes from Kotlin's threads and takes re's lock
 * (re_thread_enter/re_thread_leave), the way re lets another thread into its loop. Events go back to Kotlin from the
 * loop's thread, which is attached to the VM for its whole life.
 *
 * The account's password reaches baresip through account_set_auth_pass only. It's never in the account line, never
 * logged, and never kept here once baresip has it. baresip's own log goes to Android's log at warnings and errors
 * only, with SIP addresses but no secrets in it.
 */
#include <jni.h>
#include <android/log.h>
#include <android/native_window_jni.h>
#include <pthread.h>
#include <errno.h>
#include <semaphore.h>
#include <stdlib.h>
#include <string.h>
#include <re.h>
#include <rem.h>
#include <baresip.h>
#include "calls.h"
#include "fingerprint.h"
#include "turn.h"
#include "video.h"

#define TAG "Glassworks.Intercom"

/* Event codes for NativeBaresip.onEvent; keep in step with NativeBaresip.Event. */
enum {
	EV_REGISTERED = 1,
	EV_REGISTER_FAILED = 2,
	EV_INCOMING = 3,
	EV_OUTGOING = 4,
	EV_RINGING = 5,
	EV_ESTABLISHED = 6,
	EV_CLOSED = 7,
	EV_AUDIO_ERROR = 8,
	EV_SECURE = 9,      /* the call's media is encrypted (DTLS-SRTP done) */
	EV_MESSAGE = 10,    /* a pairing message to the panel account; extra: its source address */
	EV_VIDEO = 11,
	EV_VIDEO_SIZE = 12,
	EV_CAMERA_REFUSED = 13, /* the other side didn't take the camera nativeCall started */
	EV_VIDEO_STATS = 14,    /* redacted incoming RTP video packet counters: rx, dropped */
	EV_VIDEO_FRAME = 15,    /* first incoming video frame rendered to the display surface */
};

static JavaVM *vm;
static jobject sink;          /* the NativeBaresip instance, a global reference while running */
static jmethodID on_event;    /* void onEvent(int, String, String, String, String, String) */
static jmethodID panel_proof; /* String panelProof(String callId, String fingerprint) */
static pthread_t loop_thread;
static bool alive;            /* a loop thread exists: from nativeStart until nativeStop has joined it */
static sem_t started;
static int start_err;
static bool running;
static struct tmr turn;       /* runs on the loop's own thread: its first turn (on_running), then its last (on_stop) */
/* The last transport reset failed (say, a port still bound for a moment): the next address call does it again. */
static bool transp_failed;
static const char *config_text; /* the config file's text, JNI's own buffer, while the loop thread starts */
static size_t config_len;     /* its length in bytes */
static struct ua *account;    /* the server account, or NULL */

/*
 * The panel-to-panel account (#2289): no registrar, DTLS-SRTP required, its user fixed so another panel (or a pairing
 * request, which doesn't know this panel's id yet) can reach it at sip:gw-panel@<address>. The X-Glassworks-Id header
 * that proves a panel is copied off its calls both ways (patches/0001).
 */
#define PANEL_USER "gw-panel"
#define PROOF_HEADER "X-Glassworks-Id"
static struct ua *panel_ua;
static struct sip_lsnr *message_lsnr;
static struct call *pending;  /* a panel call allocated but not yet connected (nativePanelPrepare) */
static struct call *connecting;     /* the panel call call_connect is sending now: its proof goes on at OUTGOING */
static char connecting_fp[400];     /* this panel's a=fingerprint on it, which the proof signs */

static void log_handler(uint32_t level, const char *msg)
{
	if (level < LEVEL_WARN) return;
	__android_log_write(level >= LEVEL_ERROR ? ANDROID_LOG_ERROR : ANDROID_LOG_WARN, TAG, msg);
}

static struct log logh = { .h = log_handler };

/* A Java string from C, or null. */
static jstring jstr(JNIEnv *env, const char *s)
{
	return s ? (*env)->NewStringUTF(env, s) : NULL;
}

/* Sends one event to Kotlin from the loop thread. [extra]: a panel call's details, or a message's source. */
static void emit_extra(int code, struct call *call, const char *text, const char *extra)
{
	JNIEnv *env = NULL;
	if (!sink || (*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return;
	jstring id = jstr(env, call ? call_id(call) : NULL);
	jstring uri = jstr(env, call ? call_peeruri(call) : NULL);
	jstring name = jstr(env, call ? call_peername(call) : NULL);
	jstring t = jstr(env, text);
	jstring x = jstr(env, extra);
	(*env)->CallVoidMethod(env, sink, on_event, code, id, uri, name, t, x);
	if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
	(*env)->DeleteLocalRef(env, id);
	(*env)->DeleteLocalRef(env, uri);
	(*env)->DeleteLocalRef(env, name);
	(*env)->DeleteLocalRef(env, t);
	(*env)->DeleteLocalRef(env, x);
}

static void emit(int code, struct call *call, const char *text)
{
	emit_extra(code, call, text, NULL);
}

void intercom_video_size(const char *id, unsigned width, unsigned height)
{
	struct call *call = uag_call_find(id);
	if (!call) return;
	char w[16], h[16];
	re_snprintf(w, sizeof(w), "%u", width);
	re_snprintf(h, sizeof(h), "%u", height);
	emit_extra(EV_VIDEO_SIZE, call, w, h);
}

void intercom_video_stats(const char *id, uint64_t packets_rx, uint64_t packets_dropped)
{
	struct call *call = id ? uag_call_find(id) : NULL;
	if (!call) return;
	char rx[24], drop[24];
	re_snprintf(rx, sizeof(rx), "%llu", (unsigned long long)packets_rx);
	re_snprintf(drop, sizeof(drop), "%llu", (unsigned long long)packets_dropped);
	emit_extra(EV_VIDEO_STATS, call, rx, drop);
}

void intercom_video_frame(const char *id)
{
	struct call *call = id ? uag_call_find(id) : NULL;
	if (!call) return;
	emit(EV_VIDEO_FRAME, call, NULL);
}

void intercom_camera_refused(struct call *call)
{
	emit(EV_CAMERA_REFUSED, call, NULL);
}

static int set_proof(struct call *call, const char *header);

/*
 * A panel call's Call-ID exists only once call_connect has made it, and call_connect sends the INVITE right after
 * raising OUTGOING, on this same thread: so the proof is asked for here, from Kotlin (the key is in the Keystore),
 * and goes on the call before the INVITE does. No proof, no header: the other panel refuses the call.
 */
static void sign_connecting(struct call *call)
{
	JNIEnv *env = NULL;
	if (!sink || !panel_proof || (*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return;
	jstring id = jstr(env, call_id(call));
	jstring fp = jstr(env, connecting_fp);
	jstring h = (jstring)(*env)->CallObjectMethod(env, sink, panel_proof, id, fp);
	if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); h = NULL; }
	if (h) {
		const char *c = (*env)->GetStringUTFChars(env, h, NULL);
		if (c) { (void)set_proof(call, c); (*env)->ReleaseStringUTFChars(env, h, c); }
		(*env)->DeleteLocalRef(env, h);
	}
	(*env)->DeleteLocalRef(env, id);
	(*env)->DeleteLocalRef(env, fp);
}

/*
 * This panel's own a=fingerprint on [call], into [buf]: read off its SDP encoded as an [offer] or an answer (re has no
 * getter for a session's own attributes).
 */
static bool local_fingerprint(struct call *call, bool offer, char *buf, size_t size)
{
	struct sdp_session *sdp = call_sdp(call);
	struct mbuf *mb = NULL;
	bool found = false;
	buf[0] = '\0';
	if (!sdp || sdp_encode(&mb, sdp, offer)) return false;
	struct pl text = PL_INIT, fp;
	pl_set_mbuf(&text, mb);
	if (!re_regex(text.p, text.l, "a=fingerprint:[^\r\n]+", &fp)) {
		pl_strcpy(&fp, buf, size);
		found = true;
	}
	mem_deref(mb);
	return found;
}

/* custom_hdrs_apply's visitor: the proof header's value, into the buffer in [arg]. */
struct proof { char *buf; size_t size; bool found; };

static int find_proof(const struct pl *name, const struct pl *val, void *arg)
{
	struct proof *p = arg;
	if (pl_strcasecmp(name, PROOF_HEADER)) return 0;
	pl_strcpy(val, p->buf, p->size);
	p->found = true;
	return 1;
}

/* A panel call's details for Kotlin: "<source address>\t<their fingerprint>\t<their X-Glassworks-Id>". The fingerprint
 * is the one every handshake must match (fingerprint.h), so the proof covers the keys, not just the last SDP. */
static void panel_details(struct call *call, bool with_source, char *out, size_t size)
{
	char src[64] = "", hdr[512] = "";
	struct sa sa;
	if (with_source && !call_msg_src(call, &sa)) re_snprintf(src, sizeof(src), "%j", &sa);
	struct proof p = { hdr, sizeof(hdr), false };
	(void)custom_hdrs_apply(call_get_custom_hdrs(call), find_proof, &p);
	re_snprintf(out, size, "%s\t%s\t%s", src, fingerprint_bind(call, call_sdp(call)), p.found ? hdr : "");
}

static void event_handler(enum bevent_ev ev, struct bevent *event, void *arg)
{
	(void)arg;
	struct call *call = bevent_get_call(event);
	const char *text = bevent_get_text(event);
	bool panel = call && panel_ua && call_get_ua(call) == panel_ua;
	char details[768], media[32];
	if (!intercom_event(ev, event)) return;
	switch (ev) {
	case BEVENT_REGISTER_OK:       emit(EV_REGISTERED, NULL, text); break;
	case BEVENT_REGISTER_FAIL:     emit(EV_REGISTER_FAILED, NULL, text); break;
	case BEVENT_CALL_INCOMING:
		intercom_media(call, panel, media, sizeof(media));
		if (panel) { panel_details(call, true, details, sizeof(details)); emit_extra(EV_INCOMING, call, media, details); }
		else emit(EV_INCOMING, call, media);
		break;
	case BEVENT_CALL_OUTGOING:
		if (call && call == connecting) sign_connecting(call);
		emit(EV_OUTGOING, call, text);
		break;
	case BEVENT_CALL_RINGING:      emit(EV_RINGING, call, text); break;
	case BEVENT_CALL_REMOTE_SDP:
		/* Both a new offer and the answer to a local re-INVITE arrive here
		 * after SDP decode. Establishment itself is only signalled once. */
		if (call_state(call) == CALL_STATE_ESTABLISHED) {
			intercom_media(call, panel, media, sizeof(media));
			emit(EV_VIDEO, call, media);
		}
		break;
	case BEVENT_CALL_ESTABLISHED:
		intercom_media(call, panel, media, sizeof(media));
		/*
		 * A panel this one called: the answer's proof and fingerprint, for Kotlin to check. The microphone stays muted
		 * until it has (Calls unmutes it, or hangs up): DTLS can finish before Kotlin gets to it, and nothing of this
		 * room may reach an answer that isn't proven. The camera isn't open yet: Calls starts it after the check.
		 */
		if (panel && call_is_outgoing(call)) {
			audio_mute(call_audio(call), true);
			panel_details(call, false, details, sizeof(details));
			emit_extra(EV_ESTABLISHED, call, media, details);
		}
		else emit(EV_ESTABLISHED, call, media);
		break;
	case BEVENT_CALL_MENC:
		/* "<menc_event>,<param>": MENC_EVENT_SECURE (0) on audio means DTLS-SRTP is done for the call's sound. */
		if (text && text[0] == '0' && text[1] == ',' && strstr(text, "audio")) emit(EV_SECURE, call, text);
		break;
	case BEVENT_CALL_CLOSED:
		if (call) intercom_video_flush(call_video(call));
		emit(EV_CLOSED, call, text);
		break;
	case BEVENT_AUDIO_ERROR:       emit(EV_AUDIO_ERROR, call, text); break;
	default: break;
	}
}

/*
 * The call's playback gain (#940): the panel's master volume, which Android's call stream doesn't follow, applied to
 * the decoded audio before the player. Decode side only: the microphone's path is untouched, and Android's echo
 * canceller still hears what is actually played. In Q16 (65536 is unity); 0 writes silence. Kotlin sets it from any
 * thread (nativeGain), the audio thread reads it.
 */
enum { GAIN_UNITY = 65536 };
static int32_t gain_q16 = GAIN_UNITY;

struct gain_dec {
	struct aufilt_dec_st af; /* baresip's filter state, first */
	int32_t logged;          /* the gain this stream last logged, -1 before its first frame */
};

static void gain_dec_destructor(void *arg)
{
	struct gain_dec *st = arg;
	list_unlink(&st->af.le);
}

static int gain_decupd(struct aufilt_dec_st **stp, void **ctx, const struct aufilt *af, struct aufilt_prm *prm,
	const struct audio *au)
{
	(void)ctx; (void)au;
	if (!stp || !af || !prm) return EINVAL;
	if (*stp) return 0;
	if (prm->fmt != AUFMT_S16LE && prm->fmt != AUFMT_FLOAT) {
		__android_log_print(ANDROID_LOG_WARN, TAG, "playback gain: format %d not handled; the call plays at full", prm->fmt);
		return ENOTSUP;
	}
	struct gain_dec *st = mem_zalloc(sizeof(*st), gain_dec_destructor);
	if (!st) return ENOMEM;
	st->logged = -1;
	*stp = (struct aufilt_dec_st *)st;
	return 0;
}

static int gain_decode(struct aufilt_dec_st *stp, struct auframe *af)
{
	struct gain_dec *st = (struct gain_dec *)stp;
	if (!st || !af || !af->sampv) return EINVAL;
	int32_t g = __atomic_load_n(&gain_q16, __ATOMIC_RELAXED);
	if (g != st->logged) {
		/* The debug line a check reads: the factor and the decoded level it applies to. */
		__android_log_print(ANDROID_LOG_INFO, TAG, "playback gain %.3f on decoded audio at %.1f dBov",
			g / (double)GAIN_UNITY, auframe_level(af));
		st->logged = g;
	}
	if (g >= GAIN_UNITY) return 0;
	if (af->fmt == AUFMT_S16LE) {
		int16_t *s = af->sampv;
		if (g <= 0) { memset(s, 0, af->sampc * sizeof(*s)); return 0; }
		for (size_t i = 0; i < af->sampc; i++) s[i] = (int16_t)(((int32_t)s[i] * g) >> 16);
	}
	else if (af->fmt == AUFMT_FLOAT) {
		float *s = af->sampv;
		if (g <= 0) { memset(s, 0, af->sampc * sizeof(*s)); return 0; }
		float f = g / (float)GAIN_UNITY;
		for (size_t i = 0; i < af->sampc; i++) s[i] *= f;
	}
	return 0;
}

static struct aufilt gain_filter = {
	.name = "glassworks_gain",
	.enabled = true,
	.decupdh = gain_decupd,
	.dech = gain_decode,
};

/*
 * Pairing messages (#2289). baresip's message module hands an application the From and the body, not where the
 * request came from, so the bridge listens itself (nothing here calls message_listen, so there's no clash). It claims
 * only a MESSAGE to the panel account's user and returns false for anything else, so baresip's own handling is
 * untouched; from a local address only, at most MESSAGES_PER_MIN a minute from one address, and a body of at most
 * MESSAGE_MAX bytes, all checked before the body is read.
 */
enum { MESSAGE_MAX = 2048, MESSAGES_PER_MIN = 10, RATE_SLOTS = 16 };
static struct { struct sa sa; uint64_t since; unsigned count; } rate[RATE_SLOTS];

/* net_laddr_apply's visitor: whether one of this panel's own global IPv6 addresses shares [m]'s /64. */
struct on_link { const struct sa *sa; bool found; };

static bool same_64(const char *ifname, const struct sa *sa, void *arg)
{
	struct on_link *m = arg;
	(void)ifname;
	if (sa_af(sa) != AF_INET6 || sa_is_linklocal(sa)) return false;
	if (memcmp(sa->u.in6.sin6_addr.s6_addr, m->sa->u.in6.sin6_addr.s6_addr, 8)) return false;
	m->found = true;
	return true;
}

/* RFC 1918 and IPv4 link-local, IPv6 link-local and ULA, and a global IPv6 address on one of this panel's /64s
 * (an IPv6-only LAN): the same policy as PanelDirectory.local. */
static bool is_local(const struct sa *sa)
{
	if (sa_af(sa) == AF_INET) {
		uint32_t a = sa_in(sa);
		return (a >> 24) == 10 || (a >> 20) == 0xac1 || (a >> 16) == 0xc0a8 || (a >> 16) == 0xa9fe;
	}
	if (sa_af(sa) == AF_INET6) {
		if (sa_is_linklocal(sa)) return true;
		if ((sa->u.in6.sin6_addr.s6_addr[0] & 0xfe) == 0xfc) return true;
		struct on_link m = { sa, false };
		net_laddr_apply(baresip_network(), same_64, &m);
		return m.found;
	}
	return false;
}

static bool admit(const struct sa *src)
{
	uint64_t now = tmr_jiffies();
	int free_slot = -1, oldest = 0;
	for (int i = 0; i < RATE_SLOTS; i++) {
		if (rate[i].since && sa_cmp(&rate[i].sa, src, SA_ADDR)) {
			if (now - rate[i].since > 60000) { rate[i].since = now; rate[i].count = 0; }
			return ++rate[i].count <= MESSAGES_PER_MIN;
		}
		if (!rate[i].since && free_slot < 0) free_slot = i;
		if (rate[i].since < rate[oldest].since) oldest = i;
	}
	int i = free_slot >= 0 ? free_slot : oldest;
	sa_cpy(&rate[i].sa, src);
	rate[i].since = now;
	rate[i].count = 1;
	return true;
}

static bool message_handler(const struct sip_msg *msg, void *arg)
{
	(void)arg;
	if (pl_strcmp(&msg->met, "MESSAGE") || !panel_ua || pl_strcmp(&msg->uri.user, PANEL_USER)) return false;
	if (!is_local(&msg->src) || !admit(&msg->src)) {
		(void)sip_treply(NULL, uag_sip(), msg, 403, "Forbidden");
		return true;
	}
	char body[MESSAGE_MAX + 1], src[64] = "";
	size_t n = mbuf_get_left(msg->mb);
	if (n == 0 || n >= sizeof(body)) { /* the bound is the buffer's, so it can't drift from it */
		(void)sip_treply(NULL, uag_sip(), msg, 413, "Request Entity Too Large");
		return true;
	}
	/* re's own bounded copy: it fails rather than overrun body, though the check above already rules that out. */
	struct pl text = { (const char *)mbuf_buf(msg->mb), n };
	if (pl_strcpy(&text, body, sizeof(body))) {
		(void)sip_treply(NULL, uag_sip(), msg, 413, "Request Entity Too Large");
		return true;
	}
	re_snprintf(src, sizeof(src), "%j", &msg->src);
	(void)sip_treply(NULL, uag_sip(), msg, 200, "OK");
	emit_extra(EV_MESSAGE, NULL, body, src);
	return true;
}

/*
 * re's lock only works while its loop runs: re_thread_enter and re_thread_leave do nothing outside it. So the loop says
 * itself when it's running, and stops itself. Cancelled from another thread, between that thread's enter and leave, the
 * lock was never let go, and the loop waited for it for good.
 */
static void on_running(void *arg)
{
	(void)arg;
	running = true;
	sem_post(&started);
}

static void on_stop(void *arg)
{
	(void)arg;
	re_cancel();
}

/* The loop thread: starts baresip, runs re's loop until nativeStop, then closes everything it started. */
static void *loop_main(void *arg)
{
	(void)arg;
	JNIEnv *env = NULL;
	JavaVMAttachArgs attach = { JNI_VERSION_1_6, "intercom-sip", NULL };
	(*vm)->AttachCurrentThread(vm, &env, &attach);

	int err = libre_init();
	if (!err) {
		log_enable_stdout(false);
		log_register_handler(&logh);
		err = conf_configure_buf((const uint8_t *)config_text, config_len);
	}
	if (!err) err = re_thread_async_init(2);
	if (!err) err = baresip_init(conf_config());
	if (!err) aufilt_register(baresip_aufiltl(), &gain_filter);
	if (!err) err = ua_init("Glassworks intercom", true, true, false);
	if (!err) err = conf_modules();
	if (!err) err = bevent_register(event_handler, NULL);
	if (!err) err = sip_listen(&message_lsnr, uag_sip(), true, message_handler, NULL);
	if (!err) err = intercom_video_init();
	start_err = err;
	transp_failed = false;

	if (err) {
		sem_post(&started);
	}
	else {
		tmr_init(&turn);
		tmr_start(&turn, 0, on_running, NULL);
		err = re_main(NULL); /* no signal handlers: the app keeps its own */
		bool never_ran = tmr_isrunning(&turn) && !running;
		tmr_cancel(&turn);
		bevent_unregister(event_handler);
		message_lsnr = mem_deref(message_lsnr);
		pending = mem_deref(pending);
		ua_stop_all(true);
		account = NULL;
		panel_ua = NULL;
		fingerprint_guard(NULL);
		ua_close();
		intercom_video_close();
		module_app_unload();
		conf_close();
		aufilt_unregister(&gain_filter);
		baresip_close();
		mod_close();
		re_thread_async_close();
		if (never_ran) { /* nativeStart still waits */
			start_err = err ? err : EIO;
			sem_post(&started);
		}
	}
	log_unregister_handler(&logh);
	libre_close();
	(*vm)->DetachCurrentThread(vm);
	return NULL;
}

JNIEXPORT jint JNI_OnLoad(JavaVM *jvm, void *reserved)
{
	(void)reserved;
	vm = jvm;
	return JNI_VERSION_1_6;
}

JNIEXPORT jint JNICALL
Java_dev_glassworks_shard_intercom_NativeBaresip_nativeStart(JNIEnv *env, jobject self, jstring config)
{
	/* A loop still closing (nativeStop's join not done) counts too: never two loops at once. */
	if (running || alive) return EALREADY;
	if (!config) return EINVAL;
	/* The config is the shard's own text, a few hundred bytes. Its length is JNI's, never a scan for a NUL. */
	enum { MAX_CONFIG = 64 * 1024 };
	jsize len = (*env)->GetStringUTFLength(env, config);
	if (len <= 0 || len > MAX_CONFIG) return EINVAL;
	/* No copy: the loop thread reads JNI's buffer, released once the thread has started. */
	config_text = (*env)->GetStringUTFChars(env, config, NULL);
	if (!config_text) return ENOMEM;
	config_len = (size_t)len;
	sink = (*env)->NewGlobalRef(env, self);
	jclass cls = (*env)->GetObjectClass(env, self);
	on_event = (*env)->GetMethodID(env, cls, "onEvent",
		"(ILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V");
	panel_proof = (*env)->GetMethodID(env, cls, "panelProof", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;");
	sem_init(&started, 0, 0);
	alive = true;
	if (pthread_create(&loop_thread, NULL, loop_main, NULL)) {
		alive = false;
		(*env)->ReleaseStringUTFChars(env, config, config_text); config_text = NULL;
		(*env)->DeleteGlobalRef(env, sink); sink = NULL;
		return EAGAIN;
	}
	sem_wait(&started);
	sem_destroy(&started);
	(*env)->ReleaseStringUTFChars(env, config, config_text); config_text = NULL;
	if (start_err) {
		pthread_join(loop_thread, NULL);
		alive = false;
		(*env)->DeleteGlobalRef(env, sink); sink = NULL;
	}
	return start_err;
}

JNIEXPORT void JNICALL
Java_dev_glassworks_shard_intercom_NativeBaresip_nativeStop(JNIEnv *env, jobject self)
{
	(void)self;
	if (!running) return;
	running = false;
	re_thread_enter();
	tmr_start(&turn, 0, on_stop, NULL);
	re_thread_leave();
	pthread_join(loop_thread, NULL);
	alive = false;
	(*env)->DeleteGlobalRef(env, sink);
	sink = NULL;
}

/* The one account: aor is `"Name" <sip:user@server>;params`, without the password, which goes in alone. */
JNIEXPORT jint JNICALL
Java_dev_glassworks_shard_intercom_NativeBaresip_nativeAccount(JNIEnv *env, jobject self, jstring aor, jstring password)
{
	(void)self;
	if (!running) return EINVAL;
	const char *a = aor ? (*env)->GetStringUTFChars(env, aor, NULL) : NULL;
	const char *p = password ? (*env)->GetStringUTFChars(env, password, NULL) : NULL;
	int err = 0;
	re_thread_enter();
	if (account) {
		ua_unregister(account);
		ua_destroy(account);
		account = NULL;
	}
	if (a) {
		err = ua_alloc(&account, a);
		if (!err && p && *p) err = account_set_auth_pass(ua_account(account), p);
		if (!err) err = ua_register(account);
		if (err && account) { ua_destroy(account); account = NULL; }
	}
	re_thread_leave();
	if (a) (*env)->ReleaseStringUTFChars(env, aor, a);
	if (p) (*env)->ReleaseStringUTFChars(env, password, p);
	return err;
}

JNIEXPORT jint JNICALL
Java_dev_glassworks_shard_intercom_NativeBaresip_nativeDial(JNIEnv *env, jobject self, jstring uri, jboolean camera)
{
	(void)self;
	if (!running) return EINVAL;
	const char *u = (*env)->GetStringUTFChars(env, uri, NULL);
	int err;
	re_thread_enter();
	err = account ? intercom_dial(account, u, camera) : ENOENT;
	re_thread_leave();
	(*env)->ReleaseStringUTFChars(env, uri, u);
	return err;
}

/* Answers, declines (code 486), hangs up (code 0), mutes, or starts or stops the camera on the call with [id]. */
JNIEXPORT jint JNICALL
Java_dev_glassworks_shard_intercom_NativeBaresip_nativeCall(JNIEnv *env, jobject self, jstring id, jint op)
{
	(void)self;
	if (!running) return EINVAL;
	const char *i = (*env)->GetStringUTFChars(env, id, NULL);
	int err = 0;
	re_thread_enter();
	struct call *call = uag_call_find(i);
	struct ua *ua = call ? call_get_ua(call) : NULL;
	if (!call || !ua) {
		err = ENOENT;
	} else switch (op) {
	case 1:
	case 6: {
		/* An incoming call's headers are the caller's (the filter copied them): none of them goes back on the answer. */
		struct list none = LIST_INIT;
		call_set_custom_hdrs(call, &none);
		err = intercom_answer(ua, call, op == 6);
		break;
	}
	case 2: ua_hangup(ua, call, 486, "Busy Here"); break;
	case 3: ua_hangup(ua, call, 0, NULL); break;
	case 4: audio_mute(call_audio(call), true); break;
	case 5: audio_mute(call_audio(call), false); break;
	case 7: err = intercom_camera(call, true); break;
	case 8: err = intercom_camera(call, false); break;
	default: err = EINVAL;
	}
	re_thread_leave();
	(*env)->ReleaseStringUTFChars(env, id, i);
	return err;
}

/* Runs on the serialized call executor. A Surface may have been destroyed
 * or its call ended while the attachment was queued. */
JNIEXPORT void JNICALL
Java_dev_glassworks_shard_intercom_NativeBaresip_nativeDisplay(JNIEnv *env, jobject self,
	jstring id, jobject surface)
{
	(void)self;
	if (!running || !id) return;
	const char *i = (*env)->GetStringUTFChars(env, id, NULL);
	if (!i) return;
	ANativeWindow *window = surface ? ANativeWindow_fromSurface(env, surface) : NULL;
	if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
	re_thread_enter();
	struct call *call = uag_call_find(i);
	if (call && (!surface || (window && intercom_receiving(call)))) {
		intercom_display(call_video(call), renderer_open(window, i));
	}
	re_thread_leave();
	if (window) ANativeWindow_release(window);
	(*env)->ReleaseStringUTFChars(env, id, i);
}

/*
 * One picture of the panel's camera for call [id], from the encoder's own thread: the first [size] bytes of [data].
 * 0, EAGAIN when the next one should be a keyframe, ENOENT when the call doesn't send.
 */
JNIEXPORT jint JNICALL
Java_dev_glassworks_shard_intercom_NativeBaresip_nativePicture(JNIEnv *env, jobject self,
	jstring id, jbyteArray data, jint size, jboolean key, jlong pts_us)
{
	(void)self;
	if (!running || !id || !data || size <= 0 || size > (*env)->GetArrayLength(env, data)) return EINVAL;
	const char *i = (*env)->GetStringUTFChars(env, id, NULL);
	if (!i) return ENOMEM;
	jbyte *bytes = (*env)->GetByteArrayElements(env, data, NULL);
	int err = ENOMEM;
	if (bytes) {
		re_thread_enter();
		err = intercom_picture(uag_call_find(i), (uint8_t *)bytes, (size_t)size, key, (uint64_t)pts_us);
		re_thread_leave();
		(*env)->ReleaseByteArrayElements(env, data, bytes, JNI_ABORT);
	}
	(*env)->ReleaseStringUTFChars(env, id, i);
	return err;
}

/* One plane from the camera's bytes into the encoder's buffer, turned and shrunk (turn.h). */
JNIEXPORT jint JNICALL
Java_dev_glassworks_shard_intercom_NativePictures_turn(JNIEnv *env, jobject self, jbyteArray from, jint stride,
	jint pixel, jint width, jint height, jint degrees, jint shrink, jint left, jint top,
	jobject to, jint to_stride, jint to_pixel, jint to_width, jint to_height)
{
	(void)self;
	if (!from || !to || stride < 0 || pixel < 1 || width < 1 || height < 1 || degrees < 0 || shrink < 1 || left < 0 ||
	    top < 0 || to_stride < 0 || to_pixel < 1 || to_width < 1 || to_height < 1) return EINVAL;
	uint8_t *out = (*env)->GetDirectBufferAddress(env, to);
	jlong room = (*env)->GetDirectBufferCapacity(env, to);
	if (!out || room <= 0) return EINVAL;
	jsize len = (*env)->GetArrayLength(env, from);
	void *in = (*env)->GetPrimitiveArrayCritical(env, from, NULL);
	if (!in) return ENOMEM;
	const struct plane src = { in, (size_t)len, (size_t)stride, (size_t)pixel, (unsigned)width, (unsigned)height };
	const struct plane dst = { out, (size_t)room, (size_t)to_stride, (size_t)to_pixel, (unsigned)to_width, (unsigned)to_height };
	int err = plane_turn(&src, &dst, (unsigned)degrees, (unsigned)shrink, (unsigned)left, (unsigned)top);
	(*env)->ReleasePrimitiveArrayCritical(env, from, in, JNI_ABORT);
	return err;
}

/*
 * Registers the account again on the transports baresip has now (RegistrationRetry): after a first registration
 * that found no way out (the panel booted before its Wi-Fi), or once the network is back.
 */
JNIEXPORT jint JNICALL
Java_dev_glassworks_shard_intercom_NativeBaresip_nativeRegister(JNIEnv *env, jobject self)
{
	(void)env; (void)self;
	if (!running) return EINVAL;
	re_thread_enter();
	int err = account ? ua_register(account) : ENOENT;
	re_thread_leave();
	return err;
}

/* The call's playback gain, 0 to 1 (gain_filter). Any thread, also before a call or a start: the next frame uses it. */
JNIEXPORT void JNICALL
Java_dev_glassworks_shard_intercom_NativeBaresip_nativeGain(JNIEnv *env, jobject self, jfloat gain)
{
	(void)env; (void)self;
	float g = gain != gain ? 1.0f : gain; /* NaN plays at full rather than silencing a call */
	if (g < 0.0f) g = 0.0f;
	if (g > 1.0f) g = 1.0f;
	__atomic_store_n(&gain_q16, (int32_t)(g * GAIN_UNITY + 0.5f), __ATOMIC_RELAXED);
}

/*
 * The panel-to-panel account (#2289): [aor] like `"Name" <sip:gw-panel@panel>;regint=0;mediaenc=dtls_srtp;...`, or
 * null to remove it. The proof header is read off its calls.
 */
JNIEXPORT jint JNICALL
Java_dev_glassworks_shard_intercom_NativeBaresip_nativeLocal(JNIEnv *env, jobject self, jstring aor)
{
	(void)self;
	if (!running) return EINVAL;
	const char *a = aor ? (*env)->GetStringUTFChars(env, aor, NULL) : NULL;
	int err = 0;
	re_thread_enter();
	if (panel_ua) { ua_destroy(panel_ua); panel_ua = NULL; }
	fingerprint_guard(NULL);
	if (a) {
		err = ua_alloc(&panel_ua, a);
		if (!err) err = intercom_panel_video(panel_ua);
		if (!err) err = ua_add_xhdr_filter(panel_ua, PROOF_HEADER);
		if (err && panel_ua) { ua_destroy(panel_ua); panel_ua = NULL; }
		fingerprint_guard(panel_ua);
	}
	re_thread_leave();
	if (a) (*env)->ReleaseStringUTFChars(env, aor, a);
	return err;
}

/* Puts [header] as the only X-Glassworks-Id on [call]. Under re's lock. */
static int set_proof(struct call *call, const char *header)
{
	struct list hdrs = LIST_INIT;
	int err = custom_hdrs_add(&hdrs, PROOF_HEADER, "%s", header);
	if (!err) call_set_custom_hdrs(call, &hdrs);
	list_flush(&hdrs);
	return err;
}

/* Answers a panel's call with this panel's proof on the 200 OK (patches/0001). */
JNIEXPORT jint JNICALL
Java_dev_glassworks_shard_intercom_NativeBaresip_nativeAnswerWith(JNIEnv *env, jobject self, jstring id, jstring header,
	jboolean camera)
{
	(void)self;
	if (!running || !id || !header) return EINVAL;
	const char *i = (*env)->GetStringUTFChars(env, id, NULL);
	const char *h = (*env)->GetStringUTFChars(env, header, NULL);
	int err;
	re_thread_enter();
	struct call *call = uag_call_find(i);
	struct ua *ua = call ? call_get_ua(call) : NULL;
	err = ua ? set_proof(call, h) : ENOENT;
	if (!err) err = intercom_answer(ua, call, camera);
	re_thread_leave();
	(*env)->ReleaseStringUTFChars(env, id, i);
	(*env)->ReleaseStringUTFChars(env, header, h);
	return err;
}

/* Refuses a call that isn't trusted, before it rings: 403 with [reason] as the phrase. */
JNIEXPORT jint JNICALL
Java_dev_glassworks_shard_intercom_NativeBaresip_nativeRefuse(JNIEnv *env, jobject self, jstring id, jboolean clocks_disagree)
{
	(void)self;
	if (!running || !id) return EINVAL;
	const char *i = (*env)->GetStringUTFChars(env, id, NULL);
	int err = 0;
	re_thread_enter();
	struct call *call = uag_call_find(i);
	struct ua *ua = call ? call_get_ua(call) : NULL;
	/* The caller's card reads the phrase: a stale proof says why (Panels.failed matches "clocks"). */
	if (ua) ua_hangup(ua, call, 403, clocks_disagree ? "Clocks disagree" : "Forbidden"); else err = ENOENT;
	re_thread_leave();
	(*env)->ReleaseStringUTFChars(env, id, i);
	return err;
}

/*
 * A call to another panel, step 1: allocates it on the panel account and returns this panel's a=fingerprint on
 * it, or null. Step 2 (nativePanelConnect) sends the INVITE, with the proof Kotlin makes once the Call-ID exists
 * (sign_connecting): baresip makes the Call-ID in call_connect, not before (S1 and tablet runs, #2289).
 */
JNIEXPORT jstring JNICALL
Java_dev_glassworks_shard_intercom_NativeBaresip_nativePanelPrepare(JNIEnv *env, jobject self, jboolean camera)
{
	(void)self;
	if (!running) return NULL;
	char out[600] = "", fp[400];
	re_thread_enter();
	if (pending) intercom_closed(pending);
	pending = mem_deref(pending);
	if (panel_ua && !ua_call_alloc(&pending, panel_ua, VIDMODE_ON, NULL, NULL, NULL, true)) {
		intercom_allow(pending, camera);
		if (local_fingerprint(pending, true, fp, sizeof(fp))) str_ncpy(out, fp, sizeof(out));
		else { intercom_closed(pending); pending = mem_deref(pending); }
	}
	re_thread_leave();
	return out[0] ? jstr(env, out) : NULL;
}

/* A call to another panel, step 2: the INVITE to [uri], its proof signed on the way (sign_connecting). */
JNIEXPORT jint JNICALL
Java_dev_glassworks_shard_intercom_NativeBaresip_nativePanelConnect(JNIEnv *env, jobject self, jstring uri)
{
	(void)self;
	if (!running || !uri) return EINVAL;
	const char *u = (*env)->GetStringUTFChars(env, uri, NULL);
	int err;
	re_thread_enter();
	if (!pending) {
		err = ENOENT;
	} else {
		struct pl pl;
		pl_set_str(&pl, u);
		if (!local_fingerprint(pending, true, connecting_fp, sizeof(connecting_fp))) connecting_fp[0] = '\0';
		connecting = pending;
		err = call_connect(pending, &pl);
		connecting = NULL;
		if (err) { intercom_closed(pending); mem_deref(pending); }
		pending = NULL; /* connected: the UA owns it now */
	}
	re_thread_leave();
	(*env)->ReleaseStringUTFChars(env, uri, u);
	return err;
}

/* This panel's own a=fingerprint on call [id]: what its answer's proof signs. */
JNIEXPORT jstring JNICALL
Java_dev_glassworks_shard_intercom_NativeBaresip_nativeLocalFingerprint(JNIEnv *env, jobject self, jstring id)
{
	(void)self;
	if (!running || !id) return NULL;
	const char *i = (*env)->GetStringUTFChars(env, id, NULL);
	char fp[400] = "";
	re_thread_enter();
	struct call *call = uag_call_find(i);
	bool ok = call && local_fingerprint(call, false, fp, sizeof(fp));
	re_thread_leave();
	(*env)->ReleaseStringUTFChars(env, id, i);
	return ok ? jstr(env, fp) : NULL;
}

/* Sends a pairing message to [uri] (sip:gw-panel@<address>:<port>) from the panel account. */
JNIEXPORT jint JNICALL
Java_dev_glassworks_shard_intercom_NativeBaresip_nativeMessage(JNIEnv *env, jobject self, jstring uri, jstring body)
{
	(void)self;
	if (!running || !uri || !body) return EINVAL;
	const char *u = (*env)->GetStringUTFChars(env, uri, NULL);
	const char *b = (*env)->GetStringUTFChars(env, body, NULL);
	int err;
	re_thread_enter();
	err = panel_ua ? message_send(panel_ua, u, b, NULL, NULL) : ENOENT;
	re_thread_leave();
	(*env)->ReleaseStringUTFChars(env, uri, u);
	(*env)->ReleaseStringUTFChars(env, body, b);
	return err;
}

/* Waits for the loop thread to finish what it's doing: after a closed call's event, its audio has gone too. */
JNIEXPORT void JNICALL
Java_dev_glassworks_shard_intercom_NativeBaresip_nativeSync(JNIEnv *env, jobject self)
{
	(void)env; (void)self;
	if (!running) return;
	re_thread_enter();
	re_thread_leave();
}

/* net_laddr_apply's visitor: whether the network already has the address in [arg]. */
struct known { const struct sa *sa; bool found; };

static bool find_address(const char *ifname, const struct sa *sa, void *arg)
{
	struct known *k = arg;
	(void)ifname;
	if (sa_cmp(sa, k->sa, SA_ADDR)) { k->found = true; return true; }
	return false;
}

/* Whether baresip holds an address the panel no longer has. */
struct current { const struct sa *sas; int count; bool lost; };

static bool find_lost(const char *ifname, const struct sa *sa, void *arg)
{
	struct current *c = arg;
	(void)ifname;
	for (int k = 0; k < c->count; k++) if (sa_cmp(sa, &c->sas[k], SA_ADDR)) return false;
	c->lost = true;
	return true;
}

/*
 * The panel's addresses now, as text. When the panel gained an address baresip doesn't have (Wi-Fi joined after the
 * start, a new IP), baresip forgets the old ones, binds these and registers again: the new address is a new contact.
 * It does the same when an address baresip holds is gone and the panel still has others (a second network dropped):
 * the contact changes then too. With no address at all nothing changes, and when the same address comes back the
 * registration refresh (every 60 s) finds the way again. Otherwise nothing changes. Rebinding and registering again on the same address can lose the panel: a new
 * registration frees the old one, which sends an unregister for its contact (reg_register in baresip's reg.c), and
 * with the same contact that unregister can land after the new REGISTER and remove the panel from the registrar.
 * A reset that failed leaves the panel with no SIP socket at all (S1, #2289: "Address already in use" once, just
 * after a start), so the next call does it again whatever the addresses; the shard calls again until it works.
 */
JNIEXPORT jint JNICALL
Java_dev_glassworks_shard_intercom_NativeBaresip_nativeAddresses(JNIEnv *env, jobject self, jobjectArray addresses)
{
	(void)self;
	if (!running) return EINVAL;
	enum { MAX_ADDRESSES = 16 };
	struct sa sas[MAX_ADDRESSES];
	int count = 0;
	jsize n = (*env)->GetArrayLength(env, addresses);
	for (jsize k = 0; k < n && count < MAX_ADDRESSES; k++) {
		jstring s = (jstring)(*env)->GetObjectArrayElement(env, addresses, k);
		const char *c = s ? (*env)->GetStringUTFChars(env, s, NULL) : NULL;
		if (c) {
			if (!sa_set_str(&sas[count], c, 0)) count++;
			(*env)->ReleaseStringUTFChars(env, s, c);
		}
		(*env)->DeleteLocalRef(env, s);
	}
	int err;
	re_thread_enter();
	struct network *net = baresip_network();
	bool gained = false;
	for (int k = 0; k < count && !gained; k++) {
		struct known known = { &sas[k], false };
		net_laddr_apply(net, find_address, &known);
		gained = !known.found;
	}
	if (!gained && count > 0) {
		struct current current = { sas, count, false };
		net_laddr_apply(net, find_lost, &current);
		gained = current.lost;
	}
	if (gained || (transp_failed && count > 0)) {
		net_flush_addresses(net);
		for (int k = 0; k < count; k++) net_add_address(net, &sas[k]);
		err = uag_reset_transp(true, true);
		transp_failed = err != 0;
	} else {
		err = 0;
	}
	re_thread_leave();
	return err;
}
