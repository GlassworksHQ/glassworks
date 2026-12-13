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
#include <pthread.h>
#include <errno.h>
#include <semaphore.h>
#include <stdlib.h>
#include <string.h>
#include <re.h>
#include <baresip.h>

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
};

static JavaVM *vm;
static jobject sink;          /* the NativeBaresip instance, a global reference while running */
static jmethodID on_event;    /* void onEvent(int, String, String, String, String) */
static pthread_t loop_thread;
static sem_t started;
static int start_err;
static bool running;
static const char *config_text; /* the config file's text, JNI's own buffer, while the loop thread starts */
static size_t config_len;     /* its length in bytes */
static struct ua *account;    /* the one account, or NULL */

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

/* Sends one event to Kotlin from the loop thread. */
static void emit(int code, struct call *call, const char *text)
{
	JNIEnv *env = NULL;
	if (!sink || (*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return;
	jstring id = jstr(env, call ? call_id(call) : NULL);
	jstring uri = jstr(env, call ? call_peeruri(call) : NULL);
	jstring name = jstr(env, call ? call_peername(call) : NULL);
	jstring t = jstr(env, text);
	(*env)->CallVoidMethod(env, sink, on_event, code, id, uri, name, t);
	if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
	(*env)->DeleteLocalRef(env, id);
	(*env)->DeleteLocalRef(env, uri);
	(*env)->DeleteLocalRef(env, name);
	(*env)->DeleteLocalRef(env, t);
}

static void event_handler(enum bevent_ev ev, struct bevent *event, void *arg)
{
	(void)arg;
	struct call *call = bevent_get_call(event);
	const char *text = bevent_get_text(event);
	switch (ev) {
	case BEVENT_REGISTER_OK:       emit(EV_REGISTERED, NULL, text); break;
	case BEVENT_REGISTER_FAIL:     emit(EV_REGISTER_FAILED, NULL, text); break;
	case BEVENT_CALL_INCOMING:     emit(EV_INCOMING, call, text); break;
	case BEVENT_CALL_OUTGOING:     emit(EV_OUTGOING, call, text); break;
	case BEVENT_CALL_RINGING:      emit(EV_RINGING, call, text); break;
	case BEVENT_CALL_ESTABLISHED:  emit(EV_ESTABLISHED, call, text); break;
	case BEVENT_CALL_CLOSED:       emit(EV_CLOSED, call, text); break;
	case BEVENT_AUDIO_ERROR:       emit(EV_AUDIO_ERROR, call, text); break;
	default: break;
	}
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
	if (!err) err = ua_init("Glassworks intercom", true, true, false);
	if (!err) err = conf_modules();
	if (!err) err = bevent_register(event_handler, NULL);
	start_err = err;
	running = !err;
	sem_post(&started);

	if (!err) {
		re_main(NULL); /* no signal handlers: the app keeps its own */
		bevent_unregister(event_handler);
		ua_stop_all(true);
		account = NULL;
		ua_close();
		module_app_unload();
		conf_close();
		baresip_close();
		mod_close();
		re_thread_async_close();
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
	if (running) return EALREADY;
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
		"(ILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V");
	sem_init(&started, 0, 0);
	if (pthread_create(&loop_thread, NULL, loop_main, NULL)) {
		(*env)->ReleaseStringUTFChars(env, config, config_text); config_text = NULL;
		(*env)->DeleteGlobalRef(env, sink); sink = NULL;
		return EAGAIN;
	}
	sem_wait(&started);
	sem_destroy(&started);
	(*env)->ReleaseStringUTFChars(env, config, config_text); config_text = NULL;
	if (start_err) {
		pthread_join(loop_thread, NULL);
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
	re_cancel();
	re_thread_leave();
	pthread_join(loop_thread, NULL);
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
Java_dev_glassworks_shard_intercom_NativeBaresip_nativeDial(JNIEnv *env, jobject self, jstring uri)
{
	(void)self;
	if (!running) return EINVAL;
	const char *u = (*env)->GetStringUTFChars(env, uri, NULL);
	int err;
	re_thread_enter();
	err = account ? ua_connect(account, NULL, NULL, u, VIDMODE_OFF) : ENOENT;
	re_thread_leave();
	(*env)->ReleaseStringUTFChars(env, uri, u);
	return err;
}

/* Answers, declines (code 486) or hangs up (code 0) the call with [id]. */
JNIEXPORT jint JNICALL
Java_dev_glassworks_shard_intercom_NativeBaresip_nativeCall(JNIEnv *env, jobject self, jstring id, jint op)
{
	(void)self;
	if (!running) return EINVAL;
	const char *i = (*env)->GetStringUTFChars(env, id, NULL);
	int err = 0;
	re_thread_enter();
	struct call *call = uag_call_find(i);
	if (!call || !account) {
		err = ENOENT;
	} else switch (op) {
	case 1: err = ua_answer(account, call, VIDMODE_OFF); break;
	case 2: ua_hangup(account, call, 486, "Busy Here"); break;
	case 3: ua_hangup(account, call, 0, NULL); break;
	case 4: audio_mute(call_audio(call), true); break;
	case 5: audio_mute(call_audio(call), false); break;
	default: err = EINVAL;
	}
	re_thread_leave();
	(*env)->ReleaseStringUTFChars(env, id, i);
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
	if (gained) {
		net_flush_addresses(net);
		for (int k = 0; k < count; k++) net_add_address(net, &sas[k]);
		err = uag_reset_transp(true, true);
	} else {
		err = 0;
	}
	re_thread_leave();
	return err;
}
