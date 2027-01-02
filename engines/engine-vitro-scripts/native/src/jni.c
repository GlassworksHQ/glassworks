/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// The engine for dev.glassworks.scripts.NativeEngine. Texts cross as UTF-8 bytes: JNI's own "UTF-8" isn't (emoji).
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>

#include "engine.h"

typedef struct { Engine *engine; JNIEnv *env; jobject home; jmethodID state, all; } Held;

// [bytes] as text that ends in \0, from malloc.
static char *text_of(JNIEnv *env, jbyteArray bytes, size_t *len) {
    jsize n = (*env)->GetArrayLength(env, bytes);
    char *s = malloc((size_t)n + 1);
    if (!s) return NULL;
    (*env)->GetByteArrayRegion(env, bytes, 0, n, (jbyte *)s);
    s[n] = 0;
    *len = (size_t)n;
    return s;
}

static jbyteArray bytes_of(JNIEnv *env, const char *s, size_t len) {
    jbyteArray b = s ? (*env)->NewByteArray(env, (jsize)len) : NULL;
    if (b) (*env)->SetByteArrayRegion(env, b, 0, (jsize)len, (const jbyte *)s);
    return b;
}

static char *home_state(void *o, const char *id, size_t id_len, size_t *len) {
    Held *h = o;
    JNIEnv *env = h->env;
    jbyteArray name = bytes_of(env, id, id_len);
    jbyteArray json = name ? (*env)->CallObjectMethod(env, h->home, h->state, name) : NULL;
    if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); json = NULL; }
    char *s = json ? text_of(env, json, len) : NULL;
    if (json) (*env)->DeleteLocalRef(env, json);
    if (name) (*env)->DeleteLocalRef(env, name);
    return s;
}

// The home calls nativePut for each of its states.
static int home_all(void *o, Engine *engine) {
    Held *h = o;
    jboolean ok = (*h->env)->CallBooleanMethod(h->env, h->home, h->all);
    if ((*h->env)->ExceptionCheck(h->env)) { (*h->env)->ExceptionClear(h->env); return -1; }
    return ok ? 0 : -1;
}

// Written out in full: tools/release/check_jni_names.py reads these names.

JNIEXPORT jlong JNICALL Java_dev_glassworks_scripts_NativeEngine_nativeOpen(JNIEnv *env, jclass k, jlong memory, jobject home, jbyteArray sandbox) {
    Held *h = calloc(1, sizeof *h);
    if (!h) return 0;
    jclass type = (*env)->FindClass(env, "dev/glassworks/scripts/EngineHome");
    h->env = env;
    h->state = type ? (*env)->GetMethodID(env, type, "state", "([B)[B") : NULL;
    h->all = h->state ? (*env)->GetMethodID(env, type, "all", "()Z") : NULL;
    h->home = h->all ? (*env)->NewGlobalRef(env, home) : NULL;
    size_t len = 0;
    char *s = h->home ? text_of(env, sandbox, &len) : NULL;
    EngineHome from = { h, home_state, home_all };
    if (s) h->engine = engine_open((size_t)memory, &from, s, len);
    free(s);
    if (h->engine) return (jlong)(intptr_t)h;
    if (h->home) (*env)->DeleteGlobalRef(env, h->home);
    free(h);
    return 0;
}

JNIEXPORT void JNICALL Java_dev_glassworks_scripts_NativeEngine_nativeClose(JNIEnv *env, jclass k, jlong at) {
    Held *h = (Held *)(intptr_t)at;
    engine_close(h->engine);
    (*env)->DeleteGlobalRef(env, h->home);
    free(h);
}

JNIEXPORT jboolean JNICALL Java_dev_glassworks_scripts_NativeEngine_nativeSpace(JNIEnv *env, jclass k, jlong at, jbyteArray name, jbyteArray source, jint ms) {
    Held *h = (Held *)(intptr_t)at;
    h->env = env;
    size_t n, len;
    char *what = text_of(env, name, &n), *s = text_of(env, source, &len);
    int ok = what && s && engine_space(h->engine, what, s, len, ms) == 0;
    free(what); free(s);
    return ok;
}

JNIEXPORT jboolean JNICALL Java_dev_glassworks_scripts_NativeEngine_nativePut(JNIEnv *env, jclass k, jlong at, jbyteArray id, jbyteArray json) {
    Held *h = (Held *)(intptr_t)at;
    size_t n, len = 0;
    char *name = text_of(env, id, &n), *s = json ? text_of(env, json, &len) : NULL;
    int ok = name && (s || !json) && engine_put(h->engine, name, s, len) == 0;
    free(name); free(s);
    return ok;
}

// The status, and 8 for an engine that has to be replaced; out[0]: the answer, or what the script asked for; out[1]: the ids it hadn't read before.
JNIEXPORT jint JNICALL Java_dev_glassworks_scripts_NativeEngine_nativeCall(JNIEnv *env, jclass k, jlong at, jbyteArray space, jbyteArray method, jint reader, jbyteArray args, jint ms, jobjectArray out) {
    Held *h = (Held *)(intptr_t)at;
    h->env = env;
    size_t n, len = 0;
    char *where = text_of(env, space, &n), *what = text_of(env, method, &n), *s = args ? text_of(env, args, &len) : NULL;
    EngineAnswer a = { ENGINE_MEMORY, 1 };
    if (where && what && (s || !args)) engine_call(h->engine, where, what, reader, s, len, ms, &a);
    free(where); free(what); free(s);
    jbyteArray text = a.text ? bytes_of(env, a.text, a.text_len) : a.what ? bytes_of(env, a.what, a.what_len) : NULL;
    jbyteArray reads = bytes_of(env, a.reads, a.reads_len);
    if (text) (*env)->SetObjectArrayElement(env, out, 0, text);
    if (reads) (*env)->SetObjectArrayElement(env, out, 1, reads);
    jint status = a.status | (a.spent ? 8 : 0);
    engine_answer_free(&a);
    return status;
}

JNIEXPORT void JNICALL Java_dev_glassworks_scripts_NativeEngine_nativeForget(JNIEnv *env, jclass k, jlong at, jint reader) { engine_forget(((Held *)(intptr_t)at)->engine, reader); }
// The one call that comes while another is under way.
JNIEXPORT jint JNICALL Java_dev_glassworks_scripts_NativeEngine_nativeBusy(JNIEnv *env, jclass k, jlong at) { return engine_busy(((Held *)(intptr_t)at)->engine); }
JNIEXPORT jlong JNICALL Java_dev_glassworks_scripts_NativeEngine_nativeBytes(JNIEnv *env, jclass k, jlong at) { return (jlong)engine_bytes(((Held *)(intptr_t)at)->engine); }
