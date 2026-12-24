// This Source Code Form is subject to the terms of the Mozilla Public
// License, v. 2.0. If a copy of the MPL was not distributed with this
// file, You can obtain one at https://mozilla.org/MPL/2.0/.

// QuickJS spike (#3213): the calls between Java and QuickJS, through JNI.
#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "quickjs.h"
static JavaVM *vm; static jclass host; static jmethodID jstate; static JNIEnv *env;
#define N 400
static JSValue cached[N]; static int fetched; static JSClassID states_id; static JSRuntime *rt; static JSContext *c; static JSValue states, vars; static JSValue fn[100][5];
// states[id]: asked of Java once after each change, as JSON
static JSValue ent(JSContext *c, int i) {
  if (JS_IsUndefined(cached[i])) {
    jstring s = (*env)->CallStaticObjectMethod(env, host, jstate, (jint)i); const char *t = (*env)->GetStringUTFChars(env, s, 0);
    cached[i] = JS_ParseJSON(c, t, strlen(t), "s"); (*env)->ReleaseStringUTFChars(env, s, t); (*env)->DeleteLocalRef(env, s); fetched++;
  }
  return JS_DupValue(c, cached[i]);
}
static int own(JSContext *c, JSPropertyDescriptor *d, JSValueConst o, JSAtom p) {
  const char *k = JS_AtomToCString(c, p); int i = -1, r = 0; if (!k) return -1;
  if (sscanf(k, "light.lamp_%d", &i) == 1 && i >= 0 && i < N) { r = 1; if (d) { d->flags = JS_PROP_ENUMERABLE; d->getter = d->setter = JS_UNDEFINED; d->value = ent(c, i); } }
  JS_FreeCString(c, k); return r;
}
static JSClassExoticMethods ex = { .get_own_property = own };
static JSClassDef def = { "States", .exotic = &ex };
static const char *T[] = {
  "return entity.state === 'on' ? 'var(--state-light-active-color)' : 'var(--disabled-color)';",
  "return `${entity.attributes.friendly_name}: ${Math.round(entity.attributes.brightness / 2.55)}%`;",
  "return parseFloat(states['light.lamp_3'].attributes.brightness) > 20 ? '1px solid red' : 'none';",
  "var on = 0; for (var i = 1; i <= 12; i++) { var s = states['light.lamp_' + i]; if (s && s.state === 'on') on++; } return on + ' on';",
  "const h = Math.floor(variables.minutes / 60), m = variables.minutes % 60; return h > 0 ? h + ' h ' + String(m).padStart(2, '0') : m + ' min';",
};
#define TN 5
static JSContext *ctx_new(JSRuntime *rt) {
  JSContext *c = JS_NewContextRaw(rt);
  JS_AddIntrinsicBaseObjects(c); JS_AddIntrinsicDate(c); JS_AddIntrinsicEval(c); JS_AddIntrinsicRegExpCompiler(c); JS_AddIntrinsicRegExp(c); JS_AddIntrinsicJSON(c); JS_AddIntrinsicMapSet(c); JS_AddIntrinsicPromise(c);
  return c;
}
static JSValue compile(JSContext *c, const char *src) {
  size_t n = strlen(src) + 100; char *b = malloc(n); snprintf(b, n, "(function(states,entity,user,hass,variables){'use strict'; %s\n})", src);
  JSValue f = JS_Eval(c, b, strlen(b), "t", JS_EVAL_TYPE_GLOBAL); free(b); return f;
}

JNIEXPORT void JNICALL Java_Bench_open(JNIEnv *e, jclass k) {
  env = e; host = (*e)->NewGlobalRef(e, k); jstate = (*e)->GetStaticMethodID(e, k, "state", "(I)Ljava/lang/String;");
  rt = JS_NewRuntime(); JS_SetMemoryLimit(rt, 16 << 20); JS_SetMaxStackSize(rt, 256 << 10); c = ctx_new(rt);
  JS_NewClassID(rt, &states_id); JS_NewClass(rt, states_id, &def); states = JS_NewObjectClass(c, states_id);
  for (int i = 0; i < N; i++) cached[i] = JS_UNDEFINED;
  for (int k2 = 0; k2 < 100; k2++) for (int j = 0; j < 5; j++) fn[k2][j] = compile(c, T[j]);
  vars = JS_ParseJSON(c, "{\"minutes\":135}", 15, "v");
}
JNIEXPORT void JNICALL Java_Bench_nothing(JNIEnv *e, jclass k) {}
JNIEXPORT void JNICALL Java_Bench_changed(JNIEnv *e, jclass k, jint i) { JS_FreeValue(c, cached[i]); cached[i] = JS_UNDEFINED; }
static JSValue run(int card, int j) { JSValue en = ent(c, card); JSValueConst a[5] = { states, en, JS_UNDEFINED, JS_UNDEFINED, vars }; JSValue r = JS_Call(c, fn[card][j], JS_UNDEFINED, 5, a); JS_FreeValue(c, en); return r; }
// one call for each template
JNIEXPORT jstring JNICALL Java_Bench_one(JNIEnv *e, jclass k, jint card, jint j) {
  env = e; JSValue r = run(card, j); const char *s = JS_ToCString(c, r); jstring o = (*e)->NewStringUTF(e, s ? s : "failed"); JS_FreeCString(c, s); JS_FreeValue(c, r); return o;
}
// one call for a card's five, answered as an array
JNIEXPORT jobjectArray JNICALL Java_Bench_card(JNIEnv *e, jclass k, jint card) {
  env = e; static jclass str; if (!str) str = (*e)->NewGlobalRef(e, (*e)->FindClass(e, "java/lang/String")); jobjectArray out = (*e)->NewObjectArray(e, 5, str, 0);
  for (int j = 0; j < 5; j++) { jstring s = Java_Bench_one(e, k, card, j); (*e)->SetObjectArrayElement(e, out, j, s); (*e)->DeleteLocalRef(e, s); } return out;
}
JNIEXPORT jint JNICALL Java_Bench_fetched(JNIEnv *e, jclass k) { int n = fetched; fetched = 0; return n; }
