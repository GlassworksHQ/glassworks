// This Source Code Form is subject to the terms of the Mozilla Public
// License, v. 2.0. If a copy of the MPL was not distributed with this
// file, You can obtain one at https://mozilla.org/MPL/2.0/.

// QuickJS spike (#3213): size, speed and limits of button-card's [[[ ]]] templates, outside the app.
// One runtime, no libc module: templates see only the language and what's passed in.
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include "quickjs.h"
static double now_ms(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec * 1e3 + t.tv_nsec / 1e6; }
static double deadline;
static int stop(JSContext *c, void *o) { return deadline && now_ms() > deadline; }
#define N 400 // entities
static char state_of[N][16]; static JSValue cached[N]; static int made;
static JSClassID states_id;
static JSValue ent(JSContext *c, int i) {
  if (JS_IsUndefined(cached[i])) {
    char s[700], id[32]; snprintf(id, sizeof id, "light.lamp_%d", i);
    int n = snprintf(s, sizeof s, "{\"entity_id\":\"%s\",\"state\":\"%s\",\"attributes\":{\"friendly_name\":\"Lamp %d\",\"brightness\":%d,\"color_mode\":\"brightness\",\"supported_color_modes\":[\"brightness\"],\"supported_features\":40,\"icon\":\"mdi:lamp\"},\"last_changed\":\"2026-12-23T17:00:00+00:00\",\"last_updated\":\"2026-12-23T17:00:00+00:00\"}", id, state_of[i], i, i % 255);
    cached[i] = JS_ParseJSON(c, s, n, "s"); made++;
  }
  return JS_DupValue(c, cached[i]);
}
static int own(JSContext *c, JSPropertyDescriptor *d, JSValueConst o, JSAtom p) { // states['light.lamp_7'], made when it's read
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
static int cmp(const void *a, const void *b) { double x = *(double *)a - *(double *)b; return x < 0 ? -1 : x > 0; }
static void limit(const char *what, const char *src) { // each in a runtime of its own, as one card's failure
  JSRuntime *rt = JS_NewRuntime(); JS_SetMemoryLimit(rt, 4 << 20); JS_SetMaxStackSize(rt, 128 << 10); JS_SetInterruptHandler(rt, stop, 0);
  JSContext *c = ctx_new(rt); double t = now_ms(); JSValue f = compile(c, src); deadline = now_ms() + 50;
  JSValue r = JS_IsException(f) ? JS_EXCEPTION : JS_Call(c, f, JS_UNDEFINED, 0, 0); t = now_ms() - t; deadline = 0;
  JSValue e = JS_IsException(r) ? JS_GetException(c) : JS_UNDEFINED; const char *m = JS_ToCString(c, JS_IsUndefined(e) ? r : e);
  printf("limit %-14s %6.1f ms  %.70s\n", what, t, m ? m : "(no text)"); JS_FreeCString(c, m); JS_FreeValue(c, e); JS_FreeValue(c, r);
  JSValue g = compile(c, "return 1 + 1;"), a = JS_Call(c, g, JS_UNDEFINED, 0, 0); int v = 0; JS_ToInt32(c, &v, a); if (v != 2) printf("  the runtime is broken afterwards\n");
  JS_FreeValue(c, a); JS_FreeValue(c, g); JS_FreeValue(c, f); JSContext *p; while (JS_ExecutePendingJob(rt, &p) > 0) {} JS_FreeContext(c); JS_FreeRuntime(rt);
}
int main(void) {
  setvbuf(stdout, 0, _IONBF, 0);
  double t0 = now_ms(); JSRuntime *rt = JS_NewRuntime(); JS_SetMemoryLimit(rt, 16 << 20); JS_SetMaxStackSize(rt, 256 << 10); JS_SetInterruptHandler(rt, stop, 0);
  JSContext *c = ctx_new(rt); double t1 = now_ms(); printf("start %.2f ms\n", t1 - t0);
  JS_NewClassID(rt, &states_id); JS_NewClass(rt, states_id, &def); JSValue states = JS_NewObjectClass(c, states_id);
  for (int i = 0; i < N; i++) { strcpy(state_of[i], i % 2 ? "on" : "off"); cached[i] = JS_UNDEFINED; }
  static JSValue fn[100][TN]; double t2 = now_ms();
  for (int k = 0; k < 100; k++) for (int j = 0; j < TN; j++) fn[k][j] = compile(c, T[j]);
  printf("compile %.3f ms each\n", (now_ms() - t2) / (100 * TN));
  JSValue vars = JS_ParseJSON(c, "{\"minutes\":135}", 15, "v");
  int sizes[] = { 1, 20, 100 };
  for (int q = 0; q < 3; q++) {
    static double ms[300]; int cards = sizes[q]; made = 0;
    for (int run = 0; run < 300; run++) { // one entity changes, and every card draws its five templates again
      int ch = run % N; state_of[ch][1] = run & 1 ? 'n' : 'f'; double t = now_ms(); deadline = t + 1000;
      JS_FreeValue(c, cached[ch]); cached[ch] = JS_UNDEFINED;
      for (int k = 0; k < cards; k++) { JSValue e = ent(c, k); JSValueConst a[5] = { states, e, JS_UNDEFINED, JS_UNDEFINED, vars };
        for (int j = 0; j < TN; j++) { JSValue r = JS_Call(c, fn[k][j], JS_UNDEFINED, 5, a); const char *s = JS_ToCString(c, r); if (!s) { printf("failed\n"); return 1; } JS_FreeCString(c, s); JS_FreeValue(c, r); }
        JS_FreeValue(c, e); }
      ms[run] = now_ms() - t; }
    deadline = 0; qsort(ms, 300, sizeof *ms, cmp);
    printf("%3d cards, 5 templates each, one change: half in %.3f ms, 90%% in %.3f, slowest %.3f (%.4f ms a template)\n", cards, ms[150], ms[270], ms[299], ms[150] / (cards * TN));
  }
  JSMemoryUsage u; JS_ComputeMemoryUsage(rt, &u); printf("memory %.0f KB with 100 cards and %d entities read\n", u.malloc_size / 1024.0, 100);
  limit("endless loop", "while (true) {}"); limit("regex", "return /^(a+)+$/.test('a'.repeat(40) + 'b');"); limit("memory", "var a = []; while (true) a.push('x'.repeat(1000) + a.length);");
  limit("recursion", "function f() { return f() + 1; } return f();"); limit("big string", "var s = 'x'; for (var i = 0; i < 40; i++) s += s; return s.length;"); limit("sort", "var a = Array.from({length: 1e5}, (_, i) => -i); while (true) a.sort((x, y) => x - y);");
  limit("globals", "return Object.getOwnPropertyNames(globalThis).filter(k => /^(std|os|fetch|XML|WebSocket|setTimeout|setInterval|require|process|import|print|console|java|document|window|localStorage)/.test(k)).join() || 'none of them';");
  limit("import()", "return String(import('os'));"); limit("other names", "return String(typeof fetch) + typeof setTimeout + typeof document;");
  return 0;
}
