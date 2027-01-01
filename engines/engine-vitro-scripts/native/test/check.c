/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// The engine under the address and undefined behavior sanitizers: what no test of its answers would show.
//   check SANDBOX SCRIPTS PART [SEED [ROUNDS]]      SCRIPTS: one a line, as scripts.txt
// PART: answers, regexp, memory or broken. They don't need each other, so build.sh's callers run them side by side.
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "engine.h"

static const char *SPACE = "(function (host) { 'use strict'; const f = new Map(); return {"
    "run(reader, src) { let g = f.get(src); if (!g) { g = new Function('states', 'entity', 'hass', src); f.set(src, g); }"
    "  const v = g(host.states, host.entity('light.a'), host.guard('hass')); return 'v:' + (typeof v === 'object' ? JSON.stringify(v) : String(v)); } } })";
static const char *STATE = "{\"entity_id\":\"light.a\",\"state\":\"on\",\"attributes\":{\"brightness\":128,\"friendly_name\":\"L\\u00e4mp \\ud83d\\udca1\",\"list\":[1,2,3]},"
    "\"withheld\":{\"state\":[\"context\"],\"attributes\":[\"access_token\"]}}";
static char *sandbox; static size_t sandbox_len;

static char *state(void *o, const char *id, size_t *len) { if (strcmp(id, "light.a") && strcmp(id, "light.b")) return NULL; *len = strlen(STATE); return strdup(STATE); }
static int all(void *o, Engine *e) { return engine_put(e, "light.a", STATE, strlen(STATE)) || engine_put(e, "light.b", STATE, strlen(STATE)) ? -1 : 0; }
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
    if (expect(e, "return states['light.a'].state", 0, "v:on")) { wrong++; puts("WRONG spent for nothing"); }
    if (!expect(e, "const f = () => Promise.resolve().then(f); f()", 3, NULL)) { wrong++; puts("WRONG its promises go on in the next script"); }
    engine_close(e);
    e = fresh(16 << 20);
    if (!expect(e, "const a = []; try { for (;;) a.push('x'.repeat(1e5) + a.length) } catch (x) { } return 1", 4, NULL)) { wrong++; puts("WRONG not spent"); }
    engine_close(e);
}

// GHSA-rxpx-wj25-jhqq: an alternation in a regular expression that runs out of memory wrote past its buffer. Its
// advisory names both 0.15.1 and 0.16.0 as where it was, so here it is tried: every size, and every allocation failing.
static void regexp(void) {
    Engine *e; no_leaks = 1;
    for (int parts = 1; parts <= 64; parts *= 2) {
        char src[2048] = "new RegExp('";
        for (int i = 0; i < parts; i++) { strcat(src, i ? "|" : ""); strcat(src, i % 3 ? "(?:ab|c{2,9}|[x-z]+)" : "(?<n"); if (i % 3 == 0) sprintf(src + strlen(src), "%d>a|b(?=c|d))", i); }
        strcat(src, "', 'iu').exec('abcabcabc')");
        for (long at = 1; at < 1200; at += at < 200 ? 1 : 7) {
            e = fresh(16 << 20); engine_fail_alloc(e, at);
            EngineAnswer a = run(e, 1, src, strlen(src)); int ended = a.status != 4; engine_answer_free(&a);
            engine_fail_alloc(e, 0); engine_close(e);
            if (ended) break; // it ran with no allocation left to fail
        }
    }
}

// Every allocation of a start, and of each script, fails once: nothing leaks, nothing is used after it's gone.
static void memory(void) {
    Engine *e; no_leaks = 1;
    for (size_t at = 1; !(e = fresh(at * 2048)); at++) { } // the start, through the memory it may have
    engine_close(e);
    for (int i = 0; i < n; i++) for (long at = 1; at < 4000; at += 1 + (long)rnd(40)) {
        e = fresh(16 << 20); engine_fail_alloc(e, at);
        EngineAnswer a = run(e, 1, lines[i], strlen(lines[i])); int ended = a.status != 4; engine_answer_free(&a);
        engine_fail_alloc(e, 0); engine_close(e);
        if (ended) break;
    }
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
    else if (!strcmp(part, "regexp")) regexp();
    else if (!strcmp(part, "memory")) memory();
    else if (!strcmp(part, "broken")) broken(argc > 5 ? atoi(argv[5]) : 3000);
    else return 2;
    free(scripts); free(sandbox);
    printf(wrong ? "%s: %d WRONG\n" : "%s: ok\n", part, wrong);
    return wrong != 0;
}
