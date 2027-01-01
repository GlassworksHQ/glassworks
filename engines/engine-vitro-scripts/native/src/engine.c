/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

#include "engine.h"

#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#ifdef __APPLE__
#include <malloc/malloc.h>
#define malloc_usable_size malloc_size
#else
#include <malloc.h>
#endif

#include "quickjs.h"

#define STACK (256 << 10) // of the calling thread's: a binder thread has about 1 MB
#define TEXT_MAX (64 << 10)
#define LABELS 24

struct Engine {
    JSRuntime *rt;
    JSContext *c;
    EngineHome home;
    size_t limit, used;
    long fail;            // tests: allocations left before they fail
    int out_of_memory;    // one failed since the engine opened
    JSClassID states_class, guard_class;
    JSValue held;         // id -> state; null: there is none
    JSValue spaces;       // name -> what the space returned
    JSValue readers;      // reader -> the ids it has read
    JSValue reading;      // the set of the reader that runs now, or undefined
    JSValue host;
    int all_held;         // `held` has every state, in the home's order
    int ms;               // of the call under way; 0: none
    double began;         // on this thread's processor clock
    int timed_out;
    const char *left;     // one of labels
    char *labels[LABELS];
    char *reads;
    size_t reads_len, reads_cap;
};

static double cpu_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_THREAD_CPUTIME_ID, &t);
    return t.tv_sec * 1e3 + t.tv_nsec / 1e6;
}

// ---- Memory: counted here, so that a script that catches "out of memory" can't hide it ----

static int refused(Engine *e, size_t more) {
    if (e->fail > 0 && --e->fail == 0) e->fail = -1;
    if (e->fail >= 0 && more <= e->limit && e->used <= e->limit - more) return 0;
    e->out_of_memory = 1;
    return 1;
}

static void *counted(Engine *e, void *p) {
    if (p) e->used += malloc_usable_size(p);
    else e->out_of_memory = 1;
    return p;
}

static void *m_calloc(void *o, size_t n, size_t size) {
    size_t all;
    if (__builtin_mul_overflow(n, size, &all)) { ((Engine *)o)->out_of_memory = 1; return NULL; }
    return refused(o, all) ? NULL : counted(o, calloc(n, size));
}

static void *m_malloc(void *o, size_t size) { return refused(o, size) ? NULL : counted(o, malloc(size)); }

static void m_free(void *o, void *p) {
    if (!p) return;
    ((Engine *)o)->used -= malloc_usable_size(p);
    free(p);
}

static void *m_realloc(void *o, void *p, size_t size) {
    Engine *e = o;
    if (!p) return size ? m_malloc(o, size) : NULL;
    if (!size) { m_free(o, p); return NULL; }
    size_t was = malloc_usable_size(p);
    if (size > was && refused(e, size - was)) return NULL;
    void *q = realloc(p, size);
    if (!q) { e->out_of_memory = 1; return NULL; }
    e->used = e->used - was + malloc_usable_size(q);
    return q;
}

static size_t m_size(const void *p) { return malloc_usable_size((void *)p); }

static const JSMallocFunctions MEMORY = { m_calloc, m_malloc, m_free, m_realloc, m_size };

// ---- Ending a script: errors it can't catch ----

static Engine *of(JSContext *c) { return JS_GetRuntimeOpaque(JS_GetRuntime(c)); }

static int over_time(JSContext *c, void *o) {
    Engine *e = o;
    if (e->ms && cpu_ms() - e->began > e->ms) e->timed_out = 1;
    // One that left or ran out of memory goes no further either, whatever it caught.
    return e->timed_out || e->left || e->out_of_memory;
}

static JSValue leave(JSContext *c, const char *label) {
    Engine *e = of(c);
    if (!e->left) e->left = label;
    JS_ThrowInternalError(c, "left");
    JSValue x = JS_GetException(c);
    JS_SetUncatchableError(c, x);
    return JS_Throw(c, x);
}

// Only the sandbox and the spaces make labels, a handful each. Kept for good: a guard points at its own.
static const char *label_of(Engine *e, JSValueConst v) {
    const char *s = JS_ToCString(e->c, v);
    if (!s) return NULL;
    const char *found = "more";
    for (int i = 0; i < LABELS; i++) {
        if (!e->labels[i]) e->labels[i] = strdup(s);
        if (!e->labels[i]) break;
        if (!strcmp(e->labels[i], s)) { found = e->labels[i]; break; }
    }
    JS_FreeCString(e->c, s);
    return found;
}

static JSValue host_leave(JSContext *c, JSValueConst this_val, int argc, JSValueConst *argv) {
    const char *label = label_of(of(c), argv[0]);
    return label ? leave(c, label) : JS_EXCEPTION;
}

// ---- Guards: an object that has what was put on it, and leaves when asked for anything else ----

static const char *guard_label(Engine *e, JSValueConst o) { const char *l = JS_GetOpaque(o, e->guard_class); return l ? l : "more"; }

static int is_symbol(JSContext *c, JSAtom p) {
    JSValue v = JS_AtomToValue(c, p);
    int yes = JS_IsSymbol(v);
    JS_FreeValue(c, v);
    return yes;
}

static JSValue guard_get(JSContext *c, JSValueConst o, JSAtom p, JSValueConst receiver) {
    return is_symbol(c, p) ? JS_UNDEFINED : leave(c, guard_label(of(c), o)); // symbols: how the language itself looks at an object
}
static int guard_has(JSContext *c, JSValueConst o, JSAtom p) {
    if (is_symbol(c, p)) return 0;
    int own = JS_GetOwnProperty(c, NULL, o, p);
    if (own) return own;
    leave(c, guard_label(of(c), o));
    return -1;
}
static int guard_own(JSContext *c, JSPropertyDescriptor *d, JSValueConst o, JSAtom p) { return 0; }
static int guard_names(JSContext *c, JSPropertyEnum **names, uint32_t *n, JSValueConst o) {
    *names = NULL; *n = 0;
    leave(c, guard_label(of(c), o));
    return -1;
}
static JSClassExoticMethods guard_methods = { .get_own_property = guard_own, .get_own_property_names = guard_names, .has_property = guard_has, .get_property = guard_get };
static const JSClassDef guard_def = { "Object", .exotic = &guard_methods };

static JSValue host_guard(JSContext *c, JSValueConst this_val, int argc, JSValueConst *argv) {
    Engine *e = of(c);
    const char *label = label_of(e, argv[0]);
    if (!label) return JS_EXCEPTION;
    JSValue o = JS_NewObjectClass(c, e->guard_class);
    if (!JS_IsException(o)) JS_SetOpaque(o, (void *)label);
    return o;
}

// ---- States ----

static void note_read(Engine *e, JSAtom p, const char *id) {
    if (JS_IsUndefined(e->reading)) return;
    int had = JS_HasProperty(e->c, e->reading, p);
    if (had) { if (had < 0) JS_FreeValue(e->c, JS_GetException(e->c)); return; }
    if (JS_SetProperty(e->c, e->reading, p, JS_TRUE) < 0) JS_FreeValue(e->c, JS_GetException(e->c));
    size_t n = strlen(id);
    if (e->reads_len + n + 1 > e->reads_cap) {
        size_t cap = (e->reads_len + n + 1) * 2;
        char *more = realloc(e->reads, cap);
        if (!more) { e->out_of_memory = 1; return; }
        e->reads = more; e->reads_cap = cap;
    }
    memcpy(e->reads + e->reads_len, id, n);
    e->reads[e->reads_len + n] = '\n';
    e->reads_len += n + 1;
}

// What the home withholds from a state ({"withheld":{"state":[…],"attributes":[…]}}) is there, and leaves when it's read:
// a script that gets `undefined` for it would answer wrongly.
static JSValue withheld_get(JSContext *c, JSValueConst this_val) { return leave(c, "withheld"); }
static int withhold(JSContext *c, JSValueConst object, JSValueConst lists, const char *list) {
    JSValue names = JS_GetPropertyStr(c, lists, list);
    int bad = JS_IsException(names);
    uint32_t n = 0;
    if (JS_IsArray(names)) {
        JSValue len = JS_GetPropertyStr(c, names, "length");
        JS_ToUint32(c, &n, len);
        JS_FreeValue(c, len);
    }
    for (uint32_t i = 0; i < n && !bad; i++) {
        JSValue name = JS_GetPropertyUint32(c, names, i);
        JSAtom p = JS_ValueToAtom(c, name);
        JS_FreeValue(c, name);
        JSValue get = JS_NewCFunction2(c, (JSCFunction *)(void *)withheld_get, "", 0, JS_CFUNC_getter, 0);
        bad = p == JS_ATOM_NULL || JS_IsException(get) || JS_DefinePropertyGetSet(c, object, p, get, JS_UNDEFINED, JS_PROP_ENUMERABLE) < 0;
        if (p != JS_ATOM_NULL) JS_FreeAtom(c, p);
    }
    JS_FreeValue(c, names);
    return bad ? -1 : 0;
}

static JSValue parse_state(Engine *e, const char *json, size_t len) {
    JSContext *c = e->c;
    JSValue s = JS_ParseJSON(c, json, len, "state");
    if (!JS_IsObject(s)) return s;
    JSAtom key = JS_NewAtom(c, "withheld");
    JSValue lists = key == JS_ATOM_NULL ? JS_EXCEPTION : JS_GetProperty(c, s, key);
    int bad = JS_IsException(lists);
    if (JS_IsObject(lists)) {
        JSValue attributes = JS_GetPropertyStr(c, s, "attributes");
        bad = JS_DeleteProperty(c, s, key, 0) < 0 || withhold(c, s, lists, "state") || (JS_IsObject(attributes) && withhold(c, attributes, lists, "attributes"));
        JS_FreeValue(c, attributes);
    }
    JS_FreeValue(c, lists);
    if (key != JS_ATOM_NULL) JS_FreeAtom(c, key);
    if (!bad) return s;
    JS_FreeValue(c, s);
    return JS_EXCEPTION;
}

int engine_put(Engine *e, const char *id, const char *json, size_t len) {
    JSContext *c = e->c;
    JS_UpdateStackTop(e->rt);
    JSValue s = json ? parse_state(e, json, len) : JS_NULL;
    // Not JSON: nothing the home sends. As if there were none.
    if (JS_IsException(s)) { JS_FreeValue(c, JS_GetException(c)); s = JS_NULL; }
    if (JS_SetPropertyStr(c, e->held, id, s) < 0) JS_FreeValue(c, JS_GetException(c));
    return e->out_of_memory ? ENGINE_MEMORY : 0;
}

// The home's own time isn't the script's.
static double pause_clock(Engine *e) { return cpu_ms() - e->began; }
static void resume_clock(Engine *e, double spent) { e->began = cpu_ms() - spent; }

// The state `p` names (owned), JS_NULL for none, asked of the home the first time.
static JSValue state_of(JSContext *c, JSAtom p, int note) {
    Engine *e = of(c);
    size_t n;
    const char *id = JS_AtomToCStringLen(c, &n, p);
    if (!id) return JS_EXCEPTION;
    JSValue s = JS_NULL;
    if (memchr(id, '.', n) && strlen(id) == n && !memchr(id, '\n', n)) { // every entity's id has a dot
        if (note) note_read(e, p, id);
        s = JS_GetProperty(c, e->held, p);
        if (JS_IsUndefined(s)) {
            s = JS_NULL;
            if (!e->all_held) {
                double spent = pause_clock(e);
                size_t len = 0;
                char *json = e->home.state(e->home.opaque, id, &len);
                engine_put(e, id, json, len);
                free(json);
                resume_clock(e, spent);
                JS_FreeValue(c, s);
                s = JS_GetProperty(c, e->held, p);
                if (JS_IsUndefined(s)) s = JS_NULL;
            }
        }
    }
    JS_FreeCString(c, id);
    return e->out_of_memory && !JS_IsException(s) ? (JS_FreeValue(c, s), JS_ThrowOutOfMemory(c)) : s;
}

static JSValue states_get(JSContext *c, JSValueConst o, JSAtom p, JSValueConst receiver) {
    if (is_symbol(c, p)) return JS_UNDEFINED;
    JSValue s = state_of(c, p, 1);
    return JS_IsNull(s) ? JS_UNDEFINED : s;
}
static int states_has(JSContext *c, JSValueConst o, JSAtom p) {
    if (is_symbol(c, p)) return 0;
    JSValue s = state_of(c, p, 0);
    int is = JS_IsException(s) ? -1 : JS_IsObject(s);
    JS_FreeValue(c, s);
    return is;
}
static int states_own(JSContext *c, JSPropertyDescriptor *d, JSValueConst o, JSAtom p) {
    if (is_symbol(c, p)) return 0;
    JSValue s = state_of(c, p, 0);
    if (!JS_IsObject(s)) { int bad = JS_IsException(s); JS_FreeValue(c, s); return bad ? -1 : 0; }
    if (!d) { JS_FreeValue(c, s); return 1; }
    d->flags = JS_PROP_ENUMERABLE | JS_PROP_CONFIGURABLE;
    d->value = s; d->getter = d->setter = JS_UNDEFINED;
    return 1;
}
static int states_names(JSContext *c, JSPropertyEnum **names, uint32_t *n, JSValueConst o) {
    Engine *e = of(c);
    *names = NULL; *n = 0;
    if (!e->all_held) {
        double spent = pause_clock(e);
        // From the start: the object's own order is the order they come in.
        JSValue was = e->held;
        e->held = JS_NewObjectProto(c, JS_NULL);
        if (JS_IsException(e->held)) { e->held = was; return -1; }
        int bad = e->home.all(e->home.opaque, e);
        JS_FreeValue(c, was);
        resume_clock(e, spent);
        if (e->out_of_memory) { JS_ThrowOutOfMemory(c); return -1; }
        if (bad) { leave(c, "states"); return -1; }
        e->all_held = 1;
    }
    JSAtom every = JS_NewAtom(c, "*");
    if (every == JS_ATOM_NULL) return -1;
    note_read(e, every, "*");
    JS_FreeAtom(c, every);
    if (JS_GetOwnPropertyNames(c, names, n, e->held, JS_GPN_STRING_MASK) < 0) return -1;
    uint32_t kept = 0;
    for (uint32_t i = 0; i < *n; i++) {
        JSValue s = JS_GetProperty(c, e->held, (*names)[i].atom);
        if (JS_IsObject(s)) (*names)[kept++] = (*names)[i]; else JS_FreeAtom(c, (*names)[i].atom);
        JS_FreeValue(c, s);
    }
    *n = kept;
    return 0;
}
// A script's own writes to `states` go nowhere: they're Home Assistant's.
static int states_define(JSContext *c, JSValueConst o, JSAtom p, JSValueConst v, JSValueConst g, JSValueConst s, int flags) { return 1; }
static int states_delete(JSContext *c, JSValueConst o, JSAtom p) { return 1; }
static int states_set(JSContext *c, JSValueConst o, JSAtom p, JSValueConst v, JSValueConst r, int flags) { return 1; }
static JSClassExoticMethods states_methods = { .get_own_property = states_own, .get_own_property_names = states_names, .delete_property = states_delete,
    .define_own_property = states_define, .has_property = states_has, .get_property = states_get, .set_property = states_set };
static const JSClassDef states_def = { "Object", .exotic = &states_methods };

// host.entity(id): a state without noting that it was read.
static JSValue host_entity(JSContext *c, JSValueConst this_val, int argc, JSValueConst *argv) {
    JSAtom p = JS_ValueToAtom(c, argv[0]);
    if (p == JS_ATOM_NULL) return JS_EXCEPTION;
    JSValue s = state_of(c, p, 0);
    JS_FreeAtom(c, p);
    return JS_IsNull(s) ? JS_UNDEFINED : s;
}

// ---- The engine ----

static int add_host(Engine *e) {
    JSContext *c = e->c;
    e->host = JS_NewObject(c);
    if (JS_IsException(e->host)) return -1;
    JSValue states = JS_NewObjectClass(c, e->states_class);
    if (JS_IsException(states)) return -1;
    return JS_SetPropertyStr(c, e->host, "states", states) < 0
        || JS_SetPropertyStr(c, e->host, "leave", JS_NewCFunction(c, host_leave, "leave", 1)) < 0
        || JS_SetPropertyStr(c, e->host, "guard", JS_NewCFunction(c, host_guard, "guard", 1)) < 0
        || JS_SetPropertyStr(c, e->host, "entity", JS_NewCFunction(c, host_entity, "entity", 1)) < 0 ? -1 : 0;
}

// Runs `source`, a function, with the host. What it returns, or an exception.
static JSValue with_host(Engine *e, const char *source, size_t len, const char *name) {
    JSValue f = JS_Eval(e->c, source, len, name, JS_EVAL_TYPE_GLOBAL);
    if (JS_IsException(f)) return f;
    JSValueConst host = e->host;
    JSValue r = JS_Call(e->c, f, JS_UNDEFINED, 1, &host);
    JS_FreeValue(e->c, f);
    return r;
}

static void begin(Engine *e, int ms) {
    JS_UpdateStackTop(e->rt);
    e->left = NULL; e->timed_out = 0; e->ms = ms; e->began = cpu_ms();
}

Engine *engine_open(size_t memory, const EngineHome *home, const char *sandbox, size_t len) {
    Engine *e = calloc(1, sizeof *e);
    if (!e) return NULL;
    e->home = *home; e->limit = memory;
    e->held = e->spaces = e->readers = e->reading = e->host = JS_UNDEFINED;
    e->rt = JS_NewRuntime2(&MEMORY, e);
    if (!e->rt) { free(e); return NULL; }
    JS_SetRuntimeOpaque(e->rt, e);
    JS_SetMaxStackSize(e->rt, STACK);
    JS_SetInterruptHandler(e->rt, over_time, e);
    JSContext *c = e->c = JS_NewContextRaw(e->rt);
    // Left out on purpose: Proxy, typed arrays (with Atomics and SharedArrayBuffer) and weak references. A script
    // that wants one is sent to a browser, as for any name this engine doesn't have.
    int ok = c && !JS_AddIntrinsicBaseObjects(c) && !JS_AddIntrinsicDate(c) && !JS_AddIntrinsicEval(c)
        && (JS_AddIntrinsicRegExpCompiler(c), 1) && !JS_AddIntrinsicRegExp(c) && !JS_AddIntrinsicJSON(c)
        && !JS_AddIntrinsicMapSet(c) && !JS_AddIntrinsicPromise(c);
    if (ok) {
        JS_NewClassID(e->rt, &e->states_class);
        JS_NewClassID(e->rt, &e->guard_class);
        ok = !JS_NewClass(e->rt, e->states_class, &states_def) && !JS_NewClass(e->rt, e->guard_class, &guard_def);
    }
    if (ok) {
        e->held = JS_NewObjectProto(c, JS_NULL);
        e->spaces = JS_NewObjectProto(c, JS_NULL);
        e->readers = JS_NewObjectProto(c, JS_NULL);
        ok = !JS_IsException(e->held) && !JS_IsException(e->spaces) && !JS_IsException(e->readers) && !add_host(e);
    }
    if (ok) {
        begin(e, 1000);
        JSValue r = with_host(e, sandbox, len, "sandbox");
        ok = !JS_IsException(r);
        JS_FreeValue(c, r);
        e->ms = 0;
    }
    if (ok && !e->out_of_memory) return e;
    engine_close(e);
    return NULL;
}

void engine_close(Engine *e) {
    if (e->c) {
        JS_UpdateStackTop(e->rt);
        JS_FreeValue(e->c, JS_GetException(e->c));
        JSValue all[] = { e->held, e->spaces, e->readers, e->reading, e->host };
        for (size_t i = 0; i < sizeof all / sizeof *all; i++) JS_FreeValue(e->c, all[i]);
        JS_FreeContext(e->c);
    }
    JS_FreeRuntime(e->rt);
    for (int i = 0; i < LABELS; i++) free(e->labels[i]);
    free(e->reads);
    free(e);
}

int engine_space(Engine *e, const char *name, const char *source, size_t len, int ms) {
    begin(e, ms);
    JSValue space = with_host(e, source, len, name);
    e->ms = 0;
    if (!JS_IsObject(space)) { JS_FreeValue(e->c, space); JS_FreeValue(e->c, JS_GetException(e->c)); return -1; }
    if (JS_SetPropertyStr(e->c, e->spaces, name, space) < 0) { JS_FreeValue(e->c, JS_GetException(e->c)); return -1; }
    return e->out_of_memory ? -1 : 0;
}

static JSValue call(Engine *e, const char *space, const char *method, int reader, const char *args, size_t len) {
    JSContext *c = e->c;
    JSValue r = JS_EXCEPTION, f = JS_UNDEFINED, a = JS_UNDEFINED, s = JS_GetPropertyStr(c, e->spaces, space);
    if (!JS_IsObject(s)) goto done;
    f = JS_GetPropertyStr(c, s, method);
    a = JS_ParseJSON(c, args, len, "args");
    if (!JS_IsFunction(c, f) || JS_IsException(a)) goto done;
    e->reading = JS_GetPropertyUint32(c, e->readers, (uint32_t)reader);
    if (JS_IsUndefined(e->reading)) {
        e->reading = JS_NewObjectProto(c, JS_NULL);
        if (JS_IsException(e->reading) || JS_SetPropertyUint32(c, e->readers, (uint32_t)reader, JS_DupValue(c, e->reading)) < 0) goto done;
    }
    JSValue id = JS_NewInt32(c, reader);
    JSValueConst argv[] = { id, a };
    r = JS_Call(c, f, s, 2, argv);
    // What a script put off (`.then`) is its own work too, and ends with it.
    JSContext *of_job;
    for (int more = 1; more > 0 && !JS_IsException(r) && !over_time(c, e);) {
        more = JS_ExecutePendingJob(e->rt, &of_job);
        if (more < 0) { JS_FreeValue(of_job, JS_GetException(of_job)); more = 1; }
    }
done:
    JS_FreeValue(c, s); JS_FreeValue(c, f); JS_FreeValue(c, a);
    JS_FreeValue(c, e->reading);
    e->reading = JS_UNDEFINED;
    return r;
}

void engine_call(Engine *e, const char *space, const char *method, int reader, const char *args, size_t len, int ms, EngineAnswer *out) {
    memset(out, 0, sizeof *out);
    begin(e, ms);
    e->reads_len = 0;
    JSValue r = call(e, space, method, reader, args, len);
    out->status = JS_IsString(r) ? ENGINE_OK : ENGINE_THREW;
    if (out->status == ENGINE_OK) {
        const char *s = JS_ToCStringLen(e->c, &out->text_len, r);
        if (s && out->text_len <= TEXT_MAX && (out->text = malloc(out->text_len + 1))) memcpy(out->text, s, out->text_len + 1);
        else { out->status = ENGINE_LEFT; out->what = "size"; }
        JS_FreeCString(e->c, s);
    }
    JS_FreeValue(e->c, r);
    JSValue x = JS_GetException(e->c);
    // One no script can catch, and not ours: the engine's own, when a size is past what it can hold.
    if (JS_IsUncatchableError(x) && !e->left && !e->timed_out) e->out_of_memory = 1;
    JS_FreeValue(e->c, x);
    e->ms = 0;
    // Whatever it answered: it saw something it shouldn't rest on.
    if (e->left) { out->status = ENGINE_LEFT; out->what = e->left; }
    if (e->timed_out) out->status = ENGINE_TIME;
    if (e->out_of_memory) out->status = ENGINE_MEMORY;
    out->spent = e->out_of_memory || JS_IsJobPending(e->rt);
    if (out->status != ENGINE_OK) { free(out->text); out->text = NULL; out->text_len = 0; }
    if (e->reads_len && (out->reads = malloc(e->reads_len))) { memcpy(out->reads, e->reads, e->reads_len); out->reads_len = e->reads_len; }
}

void engine_answer_free(EngineAnswer *a) { free(a->text); free(a->reads); memset(a, 0, sizeof *a); }

void engine_forget(Engine *e, int reader) {
    JS_UpdateStackTop(e->rt);
    JSAtom p = JS_NewAtomUInt32(e->c, (uint32_t)reader);
    if (JS_DeleteProperty(e->c, e->readers, p, 0) < 0) JS_FreeValue(e->c, JS_GetException(e->c));
    JS_FreeAtom(e->c, p);
}

size_t engine_bytes(Engine *e) { return e->used; }
void engine_fail_alloc(Engine *e, long n) { e->fail = n; }
