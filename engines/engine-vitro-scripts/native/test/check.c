/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// The engine under the address and undefined behavior sanitizers: what no test of its answers would show.
//   check SANDBOX SCRIPTS PART [SEED [ROUNDS]]      SCRIPTS: one a line, as scripts.txt
// PART: answers, apart, stack, regexp, memory or broken. They don't need each other, so build.sh's callers run them side by side.
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/wait.h>
#include <unistd.h>

#include "engine.h"

static const char *SPACE = "(function (host) { 'use strict'; const f = new Map(); return {"
    "run(reader, src) { let g = f.get(src); if (!g) { g = host.script('states', 'entity', 'hass', '\\'use strict\\';' + src); f.set(src, g); }"
    "  let v; try { v = g(host.states, host.entity('light.a'), host.guard('hass')); } catch (x) { if (host.shared(x)) host.leave('shared'); throw x; }"
    "  return 'v:' + (typeof v === 'object' ? JSON.stringify(v) : String(v)); } } })";
static const char *STATE = "{\"entity_id\":\"light.a\",\"state\":\"on\",\"attributes\":{\"brightness\":128,\"friendly_name\":\"L\\u00e4mp \\ud83d\\udca1\",\"list\":[1,2,3]},"
    "\"withheld\":{\"state\":[\"context\"],\"attributes\":[\"access_token\"]}}";
static char *sandbox; static size_t sandbox_len;

static char *state(void *o, const char *id, size_t *len) { if (strcmp(id, "light.a") && strcmp(id, "light.b")) return NULL; *len = strlen(STATE); return strdup(STATE); }
static int many;
static int all(void *o, Engine *e) {
    for (int i = 0; i < many; i++) { char id[40]; snprintf(id, sizeof id, "sensor.n%d", i); if (engine_put(e, id, STATE, strlen(STATE))) return -1; }
    return engine_put(e, "light.a", STATE, strlen(STATE)) || engine_put(e, "light.b", STATE, strlen(STATE)) ? -1 : 0;
}
static const EngineHome HOME = { NULL, state, all };

static char *quoted(const char *s, size_t n, size_t *len) {
    char *q = malloc(n * 6 + 3), *p = q; *p++ = '"';
    for (size_t i = 0; i < n; i++) {
        unsigned char c = (unsigned char)s[i];
        if (c == '"' || c == '\\') { *p++ = '\\'; *p++ = (char)c; } else if (c < 32) p += sprintf(p, "\\u%04x", c); else *p++ = (char)c;
    }
    *p++ = '"'; *p = 0; *len = (size_t)(p - q); return q;
}

static EngineAnswer run(Engine *e, int reader, const char *src, size_t n) {
    size_t len; char *args = quoted(src, n, &len); EngineAnswer a;
    engine_call(e, "s", "run", reader, args, len, 50, &a);
    free(args); return a;
}

static Engine *fresh(size_t memory) {
    Engine *e = engine_open(memory, &HOME, sandbox, sandbox_len);
    if (e && engine_space(e, "s", SPACE, strlen(SPACE), 1000)) { engine_close(e); return NULL; }
    return e;
}

static int wrong, no_leaks;
// QuickJS leaks a little where memory runs out. That engine's process ends, so only the parts that go on look for leaks.
int __lsan_is_turned_off(void);
int __lsan_is_turned_off(void) { return no_leaks; }

static int expect(Engine *e, const char *src, int status, const char *text) {
    EngineAnswer a = run(e, 1, src, strlen(src));
    const char *got = a.text ? a.text : a.what;
    int spent = a.spent;
    if (a.status != status || (text && (!got || strcmp(got, text)))) { wrong++; printf("WRONG %.80s: status %d, %.80s\n", src, a.status, got ? got : "-"); }
    engine_answer_free(&a);
    return spent;
}

static char *read_file(const char *path, size_t *len) {
    FILE *f = fopen(path, "rb"); if (!f) { perror(path); exit(2); }
    fseek(f, 0, SEEK_END); *len = (size_t)ftell(f); rewind(f);
    char *s = malloc(*len + 1); if (fread(s, 1, *len, f) != *len) exit(2); s[*len] = 0; fclose(f); return s;
}

static unsigned long long seed;
static unsigned rnd(unsigned n) { seed = seed * 6364136223846793005ULL + 1442695040888963407ULL; return (unsigned)(seed >> 33) % n; }

static char *lines[4096]; static int n;

// What one reader does to what all of them share goes nowhere, and sends it to a browser.
static void apart(void) {
    Engine *e = fresh(16 << 20);
    const char *bad[] = { "JSON.stringify = () => 'bad'", "Array.prototype.map = () => { for (;;); }", "Map.prototype.get = () => () => 'bad'", "Array.prototype.sum = () => 1",
        "Function.prototype.call = () => 'bad'", "String.prototype.trim = () => 'bad'", "Object.keys = () => ['bad']", "Object.prototype.toString = () => 'bad'", "Object.prototype.state = 'bad'",
        "Error.prototype.name = 'bad'", "entity.state = 'bad'", "entity.attributes.list.sort((a, b) => b - a)", "entity.attributes.list.push(9)", "entity.attributes.more = 1", "delete entity.attributes.list",
        "Object.getPrototypeOf(entity).brightness = 'bad'", "Object.setPrototypeOf(entity, null)", "Object.setPrototypeOf(states, {})", "Array.kept = 'bad'", "Object.defineProperty(Array.prototype, 'map', { value: 1 })", "delete Math.max",
        "Object.defineProperty(Object.prototype, 'x', { get: () => 'bad' })", "Object.getPrototypeOf(function* () {}).next = 1", "Object.getPrototypeOf(Object.getPrototypeOf([].values())).map = 1",
        "Object.getPrototypeOf(async function () {}).x = 1", "Array.prototype.map.x = 1", "Object.getOwnPropertyDescriptor(Object.prototype, 'toString').get.x = 1", "console.log = 1", "Math.PI = 3", "Symbol.prototype.x = 1" };
    for (int i = 0; i < (int)(sizeof bad / sizeof *bad); i++) {
        EngineAnswer a = run(e, 10 + i, bad[i], strlen(bad[i]));
        if (a.status != 2 || strcmp(a.what, "shared")) { wrong++; printf("WRONG %s: %d %s\n", bad[i], a.status, a.what ? a.what : a.text ? a.text : "-"); }
        engine_answer_free(&a);
    }
    // Caught, from code that isn't strict, or through what `eval` declares: it leaves or it's as if nothing was done.
    const char *quiet[] = { "try { JSON.stringify = () => 'bad' } catch (x) { } return 1", "Function('Array.prototype.map = 1; Array.kept = 1; kept = 1; entity = 1')(); return 1", "(0, eval)('var JSON = { stringify: () => 1 }; let Map = 1'); return 1",
        "Reflect.set(Array.prototype, 'map', 1); Reflect.defineProperty(Math, 'max', { value: 1 }); return 1", "eval('1')", "Error.stackTraceLimit = 1; return 1", "Error.prepareStackTrace = (x, s) => s; return new Error().stack",
        "Object.assign(states, { 'light.a': { state: 'bad' } }); return 1", "hass.x = 1; return 1", "const o = {}; o.__proto__.x = 1; return 1" };
    for (int i = 0; i < (int)(sizeof quiet / sizeof *quiet); i++) { EngineAnswer a = run(e, 50 + i, quiet[i], strlen(quiet[i])); engine_answer_free(&a); }
    expect(e, "return entity.state + JSON.stringify(states['light.a'].attributes.list.map((x) => x)) + ' a '.trim() + Object.keys({ b: 1 }) + {} + ({}).state + Array.kept + Math.max(1, 2) + typeof Map + [].x + ({}).x", 0,
        "v:on[1,2,3]ab[object Object]undefinedundefined2functionundefinedundefined");
    // A script's own objects are its own.
    expect(e, "const o = {}; o.toString = () => 'mine'; o.valueOf = () => 5; o.constructor = 1; const f = () => 1; f.call = 7; class E extends Error {} const x = new E('a'); x.name = 'N'; x.message = 'm';"
        "function P() {} P.prototype.toString = () => 'p'; const a = [1]; a.toString = () => 'list'; return `${o}` + (o + 1) + Object.keys(o) + f.call + x + new P() + a + {}", 0, "v:mine6toString,valueOf,constructor7N: mplist[object Object]");
    expect(e, "const c = structuredCopy(entity); function structuredCopy(v) { return JSON.parse(JSON.stringify({ l: v.attributes.list })); } c.l.sort((a, b) => b - a); return [...entity.attributes.list].reverse().join() + c.l", 0, "v:3,2,13,2,1");
    size_t held = engine_bytes(e);
    for (int i = 0; i < 300; i++) expect(e, "const k = []; for (let i = 0; i < 50; i++) k.push('y'.repeat(20000) + i); return k.length", 0, "v:50");
    if (engine_bytes(e) > held + 20000) { wrong++; printf("WRONG %zu bytes stayed\n", engine_bytes(e) - held); }
    engine_close(e);
}

// Recursion that reads a new state at every depth, on a stack of 1 MB as a binder thread's.
static void *deep(void *o) {
    Engine *e = fresh(16 << 20);
    const char *all[] = { "let n = 0; const f = () => { n++; states['a.' + n]; f(); }; try { f() } catch (x) { return x.name }",
        "let n = 0; const f = () => { n++; states['a.' + n]; [1].map(f); }; try { f() } catch (x) { return x.name }",
        "let n = 0; const f = () => { n++; if (n % 50 == 0) Object.keys(states); states['a.' + n]; 'x'.replace(/x/, f); }; try { f() } catch (x) { return x.name }" };
    for (int i = 0; i < 3; i++) expect(e, all[i], 0, "v:RangeError");
    // Frames of 56 KB each: one that's larger than a guard page must not step over it.
    static char src[40000]; strcpy(src, "const h = () => 0; let n = 0; const f = (d) => { n++; states['b.' + n]; if (d < 0) h(0");
    for (int i = 0; i < 7000; i++) strcat(src, ",0");
    strcat(src, "); f(d + 1); }; try { f(1) } catch (x) { return x.name }");
    expect(e, src, 0, "v:RangeError");
    engine_close(e);
    return o;
}
static void stack(void) {
    pthread_attr_t a; pthread_t t;
    pthread_attr_init(&a); pthread_attr_setstacksize(&a, 1 << 20);
    if (pthread_create(&t, &a, deep, NULL)) { wrong++; return; }
    pthread_join(t, NULL);
}

static void answers(void) {
    Engine *e = fresh(16 << 20);
    if (!e) { puts("the engine didn't start"); exit(1); }
    expect(e, "return states['light.a'].state", 0, "v:on");
    expect(e, "return entity.attributes.friendly_name", 0, "v:L\xc3\xa4mp \xf0\x9f\x92\xa1");
    expect(e, "return Object.keys(states)", 0, "v:[\"light.a\",\"light.b\"]");
    expect(e, "return states['light.none'] === undefined && !('light.none' in states) && 'light.a' in states", 0, "v:true");
    expect(e, "return entity.attributes.access_token", 2, "withheld");
    expect(e, "return JSON.stringify(entity)", 2, "withheld");
    expect(e, "try { return hass.connection } catch (x) { return 1 }", 2, "hass");
    expect(e, "return typeof document", 2, "page");
    expect(e, "for (;;);", 3, NULL);
    expect(e, "try { for (;;); } catch (x) { return 1 } finally { for (;;); }", 3, NULL);
    expect(e, "return /(a+)+$/.test('a'.repeat(40) + 'b')", 3, NULL);
    expect(e, "let n = 0; Promise.resolve().then(() => { n = 1 }); return n", 0, "v:0");
    // A home that names something as withheld and gives it all the same.
    const char *both = "{\"entity_id\":\"light.b\",\"state\":\"s3cret\",\"attributes\":{\"code\":\"s3cret\",\"a\":1},\"withheld\":{\"state\":[\"state\"],\"attributes\":[\"code\"]}}";
    engine_put(e, "light.b", both, strlen(both));
    expect(e, "return states['light.b'].attributes.code", 2, "withheld");
    expect(e, "return states['light.b'].state", 2, "withheld");
    expect(e, "return states['light.b'].attributes.a + Object.keys(states['light.b'].attributes).join()", 0, "v:1a,code");
    expect(e, "const d = Object.getOwnPropertyDescriptor(states['light.b'].attributes, 'code'); return 'value' in d", 0, "v:false");
    if (expect(e, "return states['light.a'].state", 0, "v:on")) { wrong++; puts("WRONG spent for nothing"); }
    if (!expect(e, "const f = () => Promise.resolve().then(f); f()", 3, NULL)) { wrong++; puts("WRONG its promises go on in the next script"); }
    engine_close(e);
}

// An engine that ran out of memory leaves it behind, so those that do in bulk get a process each.
static int fork_for(void) { fflush(stdout); pid_t p = fork(); if (p < 0) exit(3); return p; }
static void wait_all(void) { int s; while (wait(&s) > 0) if (s) { wrong++; printf("WRONG a part of it ended with %x\n", s); } }

// GHSA-rxpx-wj25-jhqq: an alternation in a regular expression that runs out of memory wrote past its buffer. Its
// advisory names both 0.15.1 and 0.16.0 as where it was, so here it is tried: every size, and every allocation failing.
static void regexp(void) {
    Engine *e; no_leaks = 1;
    for (int parts = 1; parts <= 64; parts *= 2) if (!fork_for()) {
        char src[2048] = "new RegExp('";
        for (int i = 0; i < parts; i++) { strcat(src, i ? "|" : ""); strcat(src, i % 3 ? "(?:ab|c{2,9}|[x-z]+)" : "(?<n"); if (i % 3 == 0) sprintf(src + strlen(src), "%d>a|b(?=c|d))", i); }
        strcat(src, "', 'iu').exec('abcabcabc')");
        for (long at = 1; at < 1200; at += at < 200 ? 1 : 7) {
            e = fresh(16 << 20); engine_fail_alloc(e, at);
            EngineAnswer a = run(e, 1, src, strlen(src)); int ended = a.status != 4; engine_answer_free(&a);
            engine_fail_alloc(e, 0); engine_close(e);
            if (ended) break; // it ran with no allocation left to fail
        }
        exit(wrong != 0);
    }
    wait_all();
}

// Every allocation of a start, and of each script, fails once: nothing leaks, nothing is used after it's gone.
static void memory(void) {
    Engine *e; no_leaks = 1;
    e = fresh(16 << 20);
    if (!expect(e, "const a = []; try { for (;;) a.push('x'.repeat(1e5) + a.length) } catch (x) { } return 1", 4, NULL)) { wrong++; puts("WRONG not spent"); }
    expect(e, "return 1", 4, NULL);
    engine_close(e);
    e = fresh(900000); // it dies while the home gives its states, in the middle of a run
    many = 20000; expect(e, "try { return Object.keys(states).length } catch (x) { return 1 }", 4, NULL); many = 0;
    engine_close(e);
    for (size_t at = 1; !(e = fresh(at * 2048)); at++) { } // the start, through the memory it may have
    engine_close(e);
    for (int i = 0; i < n; i++) if (!fork_for()) { for (long at = 1; at < 4000; at += 1 + (long)rnd(40)) {
        e = fresh(16 << 20); engine_fail_alloc(e, at);
        EngineAnswer a = run(e, 1, lines[i], strlen(lines[i])); int ended = a.status != 4; engine_answer_free(&a);
        engine_fail_alloc(e, 0); engine_close(e);
        if (ended) break;
    } exit(wrong != 0); }
    wait_all();
}

// Broken scripts in bulk: bytes changed, pieces cut, doubled and mixed. An engine that ran out of memory is replaced, as the app does.
static void broken(int rounds) {
    no_leaks = 1;
    int ends[5] = {0}; Engine *e = fresh(4 << 20);
    for (int r = 0; r < rounds; r++) {
        char src[8192]; const char *a = lines[rnd((unsigned)n)], *b = lines[rnd((unsigned)n)];
        int m = snprintf(src, sizeof src, "%.*s%s", rnd(2) ? (int)rnd((unsigned)strlen(a) + 1) : (int)strlen(a), a, rnd(4) ? "" : b + rnd((unsigned)strlen(b) + 1));
        if (m >= (int)sizeof src) m = sizeof src - 1;
        for (unsigned k = rnd(4); k > 0 && m > 0; k--) src[rnd((unsigned)m)] = rnd(4) ? "(){}[]'\"`.,;:=+-*/<>!&|?0n$\\"[rnd(29)] : (char)(1 + rnd(255));
        EngineAnswer x = run(e, r % 50, src, (size_t)m); ends[x.status]++; int gone = x.spent; engine_answer_free(&x);
        if (rnd(40) == 0) engine_forget(e, r % 50);
        if (rnd(10) == 0) { char bad[300]; size_t at = rnd((unsigned)strlen(STATE)); snprintf(bad, sizeof bad, "%.*s", (int)at, STATE); engine_put(e, "light.b", bad, strlen(bad)); }
        if (gone || r % 1500 == 1499) { engine_close(e); e = fresh(4 << 20); }
    }
    expect(e, "return 1 + 1", 0, "v:2");
    engine_close(e);
    printf("%d broken scripts: %d answered, %d threw, %d left, %d out of time, %d out of memory\n", rounds, ends[0], ends[1], ends[2], ends[3], ends[4]);
}

int main(int argc, char **argv) {
    if (argc < 4) return 2;
    setvbuf(stdout, NULL, _IONBF, 0);
    size_t len;
    sandbox = read_file(argv[1], &sandbox_len);
    char *scripts = read_file(argv[2], &len);
    for (char *l = strtok(scripts, "\n"); l && n < 4096; l = strtok(NULL, "\n")) lines[n++] = l;
    const char *part = argv[3];
    seed = argc > 4 ? strtoull(argv[4], NULL, 10) : 1;
    if (!strcmp(part, "answers")) answers();
    else if (!strcmp(part, "apart")) apart();
    else if (!strcmp(part, "stack")) stack();
    else if (!strcmp(part, "regexp")) regexp();
    else if (!strcmp(part, "memory")) memory();
    else if (!strcmp(part, "broken")) broken(argc > 5 ? atoi(argv[5]) : 3000);
    else return 2;
    free(scripts); free(sandbox);
    printf(wrong ? "%s: %d WRONG\n" : "%s: ok\n", part, wrong);
    return wrong != 0;
}
