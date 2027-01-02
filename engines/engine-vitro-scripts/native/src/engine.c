/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

#include "engine.h"

#include <pthread.h>
#include <setjmp.h>
#include <stdatomic.h>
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
#define READS_MAX (64 << 10)
#define ID_MAX 255 // Home Assistant's own limit
#define DEPTH 64   // of lists and objects in a state
#define CALLS 2    // into the engine at once: one, and the home's as it gives its states in the middle of it

// What a script asked for that isn't here, in our words.
typedef struct { const char *text; size_t len; } Label;
#define LABEL(name, said) static const Label name = { said, sizeof said - 1 }
LABEL(MORE, "more");
LABEL(SIZE, "size");
LABEL(STATE, "state");
LABEL(STATES, "states");
LABEL(WITHHELD, "withheld");

struct Engine {
    JSRuntime *rt;
    JSContext *c;
    EngineHome home;
    size_t limit, used;
    long fail;            // tests: allocations left before they fail
    jmp_buf out[CALLS];   // where each call under way ends when there is no memory
    int calls;            // how many are
    int dead;             // it happened: nothing of QuickJS may be touched any more
    JSClassID states_class, guard_class;
    JSValue held;         // id -> state, of those there are
    JSValue missing;      // ids the home has none for, asked in this run: a script can make up any number of them
    JSValue withheld;     // the one getter of every part that's withheld
    JSValue spaces;       // name -> what the space returned
    JSValue readers;      // reader -> the ids it has read
    JSValue reading;      // the set of the reader that runs now, or undefined
    JSValue given;        // reader -> the arguments of its last call
    int reads_all;        // "*" is in it
    JSValue host;
    int all_held;         // `held` has every state, in the home's order
    int running;          // JavaScript is on the stack
    int unread;           // a state came that the stack had no room for
    int homes_turn;       // it waits for the home: no script's time
    int ms;               // of the call under way; 0: none
    double began;         // on this thread's processor clock
    int timed_out;
    const Label *left;    // one of ours, or of labels
    Label labels[LABELS];
    char *reads;
    size_t reads_len, reads_cap;
    // For [engine_busy], on another thread.
    clockid_t clock;
    _Atomic long long since; // of `clock`, in ms; 0: no script runs, or the home's turn
};

static double cpu_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_THREAD_CPUTIME_ID, &t);
    return t.tv_sec * 1e3 + t.tv_nsec / 1e6;
}

// ---- Memory ----

// `n` bytes to `to`, which has room for `room`. 0: they don't fit, and nothing was copied.
static int put(char *to, size_t room, const char *from, size_t n) {
    if (n > room) return 0;
    memmove(to, from, n);
    return 1;
}

// `n` bytes and a \0 after them, from malloc.
static char *copy_of(const char *s, size_t n) {
    char *made = malloc(n + 1);
    if (made && put(made, n, s, n)) made[n] = 0;
    return made;
}

// Counted here. An allocation that can't be had ends the call on the spot, and the engine with it: QuickJS never goes down the paths it
// has for that, where a script that fills the memory first and then picks what fails has found bug after bug (quickjs-ng #1917). What the
// engine held stays behind; its process ends.
static void *no_memory(Engine *e) {
    e->dead = 1;
    atomic_store(&e->since, 0);
    if (e->calls) _longjmp(e->out[e->calls - 1], 1);
    return NULL;
}

// Before anything that gets into QuickJS. In the middle of a run it's the home that gives its states: then only that part ends here.
#define OR_WHEN_IT_DIES(e, ...) \
    if ((e)->dead || (e)->calls == CALLS) { __VA_ARGS__; } \
    (e)->calls++; \
    if (_setjmp((e)->out[(e)->calls - 1])) { (e)->calls--; __VA_ARGS__; }
#define DONE(e) ((e)->calls--)

static void room_for(Engine *e, size_t more) {
    if (e->fail > 0 && --e->fail == 0) e->fail = -1;
    if (e->fail < 0 || more > e->limit || e->used > e->limit - more) no_memory(e);
}

static void *counted(Engine *e, void *p) {
    if (!p) return no_memory(e);
    e->used += malloc_usable_size(p);
    return p;
}

static void *m_calloc(void *o, size_t n, size_t size) {
    size_t all;
    if (__builtin_mul_overflow(n, size, &all)) return no_memory(o);
    room_for(o, all);
    return counted(o, calloc(n, size));
}

static void *m_malloc(void *o, size_t size) { room_for(o, size); return counted(o, malloc(size)); }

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
    if (size > was) room_for(e, size - was);
    void *q = realloc(p, size);
    if (!q) return no_memory(e);
    e->used = e->used - was + malloc_usable_size(q);
    return q;
}

static size_t m_size(const void *p) { return malloc_usable_size((void *)p); }

static const JSMallocFunctions MEMORY = { m_calloc, m_malloc, m_free, m_realloc, m_size };

// ---- Ending a script: errors it can't catch ----

static Engine *of(JSContext *c) { return JS_GetRuntimeOpaque(JS_GetRuntime(c)); }

static int over_time(JSContext *c, void *o) {
    Engine *e = o;
    if (e->ms && !e->homes_turn && cpu_ms() - e->began > e->ms) e->timed_out = 1;
    return e->timed_out || e->left; // one that left goes no further either, whatever it caught
}

static JSValue leave(JSContext *c, const Label *label) {
    Engine *e = of(c);
    if (!e->left) e->left = label;
    JS_ThrowInternalError(c, "left");
    JSValue x = JS_GetException(c);
    JS_SetUncatchableError(c, x);
    return JS_Throw(c, x);
}

// Only the sandbox and the spaces make labels, a handful each. Kept for good: a guard points at its own.
static const Label *label_of(Engine *e, JSValueConst v) {
    size_t n;
    const char *s = JS_ToCStringLen(e->c, &n, v);
    if (!s) return NULL;
    const Label *found = &MORE;
    for (int i = 0; i < LABELS; i++) {
        Label *l = &e->labels[i];
        if (!l->text && (l->text = copy_of(s, n))) l->len = n;
        if (!l->text) break;
        if (l->len == n && !memcmp(l->text, s, n)) { found = l; break; }
    }
    JS_FreeCString(e->c, s);
    return found;
}

static JSValue host_leave(JSContext *c, JSValueConst this_val, int argc, JSValueConst *argv) {
    const Label *label = label_of(of(c), argv[0]);
    return label ? leave(c, label) : JS_EXCEPTION;
}

// ---- Guards: an object that has what was put on it, and leaves when asked for anything else ----

static const Label *guard_label(Engine *e, JSValueConst o) { const Label *l = JS_GetOpaque(o, e->guard_class); return l ? l : &MORE; }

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
    const Label *label = label_of(e, argv[0]);
    if (!label) return JS_EXCEPTION;
    JSValue o = JS_NewObjectClass(c, e->guard_class);
    if (!JS_IsException(o)) JS_SetOpaque(o, (void *)label);
    return o;
}

// ---- States ----

static void note_read(Engine *e, JSAtom p, const char *id, size_t n) {
    if (JS_IsUndefined(e->reading) || e->reads_all) return; // after "*" each id says nothing new
    int had = JS_HasProperty(e->c, e->reading, p);
    if (had) { if (had < 0) JS_FreeValue(e->c, JS_GetException(e->c)); return; }
    if (e->reads_len + n + 1 > READS_MAX) { if (!e->left) e->left = &SIZE; return; } // the interrupt handler ends it
    if (JS_SetProperty(e->c, e->reading, p, JS_TRUE) < 0) JS_FreeValue(e->c, JS_GetException(e->c));
    if (e->reads_len + n + 1 > e->reads_cap) {
        size_t cap = (e->reads_len + n + 1) * 2;
        char *more = realloc(e->reads, cap);
        if (!more) { no_memory(e); return; }
        e->reads = more; e->reads_cap = cap;
    }
    if (!put(e->reads + e->reads_len, e->reads_cap - e->reads_len - 1, id, n)) return;
    e->reads[e->reads_len + n] = '\n';
    e->reads_len += n + 1;
    if (n == 1 && *id == '*') e->reads_all = 1;
}

// What the home withholds from a state ({"withheld":{"state":[…],"attributes":[…]}}) is there, and leaves when it's read:
// a script that gets `undefined` for it would answer wrongly.
static JSValue withheld_get(JSContext *c, JSValueConst this_val) { return leave(c, &WITHHELD); }

// Whether `list` of `lists` has `p`: -1 with an exception.
static int withholds(JSContext *c, JSValueConst lists, const char *list, JSAtom p) {
    JSValue names = JS_IsObject(lists) ? JS_GetPropertyStr(c, lists, list) : JS_UNDEFINED;
    int is = JS_IsException(names) ? -1 : 0;
    uint32_t n = 0;
    if (JS_IsArray(names)) {
        JSValue len = JS_GetPropertyStr(c, names, "length");
        JS_ToUint32(c, &n, len);
        JS_FreeValue(c, len);
    }
    for (uint32_t i = 0; i < n && !is; i++) {
        JSValue name = JS_GetPropertyUint32(c, names, i);
        JSAtom a = JS_ValueToAtom(c, name);
        JS_FreeValue(c, name);
        is = a == JS_ATOM_NULL ? -1 : a == p;
        if (a != JS_ATOM_NULL) JS_FreeAtom(c, a);
    }
    JS_FreeValue(c, names);
    return is;
}

static int withhold(JSContext *c, JSValueConst object, JSValueConst lists, const char *list) {
    JSValue names = JS_IsObject(lists) ? JS_GetPropertyStr(c, lists, list) : JS_UNDEFINED;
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
        bad = p == JS_ATOM_NULL || JS_DefinePropertyGetSet(c, object, p, JS_DupValue(c, of(c)->withheld), JS_UNDEFINED, JS_PROP_ENUMERABLE) < 0;
        if (p != JS_ATOM_NULL) JS_FreeAtom(c, p);
    }
    JS_FreeValue(c, names);
    return bad ? -1 : 0;
}

// A short text, as the one there is of it: most states say the same few words.
static JSValue one_of(JSContext *c, JSValue v) {
    size_t len;
    const char *s = JS_ToCStringLen(c, &len, v);
    if (!s) { JS_FreeValue(c, v); return JS_EXCEPTION; }
    JSAtom a = len <= 64 ? JS_NewAtomLen(c, s, len) : JS_ATOM_NULL;
    JS_FreeCString(c, s);
    if (a == JS_ATOM_NULL) return v;
    JS_FreeValue(c, v);
    v = JS_AtomToString(c, a);
    JS_FreeAtom(c, a);
    return v;
}

// `v` (taken) as it's held: every script gets the same objects, so none may change them. One that tries gets a TypeError, which its
// space turns into leaving. Made again with each property as it stays, and not frozen: objects with the same names then share their
// shape, which a frozen one has to itself.
static JSValue lasting(JSContext *c, JSValue v, int depth, JSValueConst lists) {
    if (JS_IsString(v)) return one_of(c, v);
    if (!JS_IsObject(v)) return v;
    JSPropertyEnum *names = NULL;
    uint32_t n = 0;
    int list = JS_IsArray(v), bad = depth > DEPTH;
    if (bad) leave(c, &STATE);
    JSValue o = bad ? JS_EXCEPTION : list ? JS_NewArray(c) : JS_NewObject(c);
    bad = JS_IsException(o) || JS_GetOwnPropertyNames(c, &names, &n, v, JS_GPN_STRING_MASK | JS_GPN_ENUM_ONLY) < 0;
    for (uint32_t i = 0; i < n && !bad; i++) {
        const char *name = depth ? NULL : JS_AtomToCString(c, names[i].atom);
        int kept = depth || (name && strcmp(name, "withheld")), attributes = name && !strcmp(name, "attributes");
        if (name) JS_FreeCString(c, name);
        // One that's there all the same isn't taken over: its getter is what a script finds.
        int secret = kept && !list && depth <= 1 ? withholds(c, lists, depth ? "attributes" : "state", names[i].atom) : 0;
        if (secret < 0) bad = 1;
        if (!kept || secret) continue;
        JSValue part = lasting(c, JS_GetProperty(c, v, names[i].atom), depth + 1, attributes ? lists : JS_UNDEFINED);
        bad = JS_IsException(part) || (list ? JS_SetPropertyUint32(c, o, i, part) : JS_DefinePropertyValue(c, o, names[i].atom, part, JS_PROP_ENUMERABLE)) < 0;
    }
    JS_FreePropertyEnum(c, names, n);
    JS_FreeValue(c, v);
    if (!bad && !list && depth <= 1) bad = withhold(c, o, lists, depth ? "attributes" : "state");
    if (!bad) bad = (list ? JS_FreezeObject(c, o) : JS_PreventExtensions(c, o)) < 0;
    if (!bad) return o;
    JS_FreeValue(c, o);
    return JS_EXCEPTION;
}

static JSValue parse_state(Engine *e, const char *json, size_t len) {
    JSContext *c = e->c;
    JSValue s = JS_ParseJSON(c, json, len, "state");
    if (!JS_IsObject(s)) return s;
    JSValue lists = JS_GetPropertyStr(c, s, "withheld");
    JSValue made = JS_IsException(lists) ? (JS_FreeValue(c, s), JS_EXCEPTION) : lasting(c, s, 0, lists);
    JS_FreeValue(c, lists);
    return made;
}

// 1: it's held, 0: there is none, -1 with an exception: the stack may be short in the middle of a run, which says nothing about the state.
static int hold(Engine *e, JSAtom p, const char *json, size_t len) {
    JSValue s = json ? parse_state(e, json, len) : JS_NULL;
    if (JS_IsException(s)) return -1;
    if (JS_IsObject(s)) return JS_SetProperty(e->c, e->held, p, s) < 0 ? -1 : 1;
    JS_FreeValue(e->c, s);
    return JS_DeleteProperty(e->c, e->held, p, 0) < 0 ? -1 : 0;
}

// One that can't be held, as too deep a one: every part of it is withheld, so a script that reads it leaves.
static const char UNREADABLE[] = "{\"attributes\":{},\"withheld\":{\"state\":[\"entity_id\",\"state\",\"attributes\",\"last_changed\",\"last_updated\",\"context\"]}}";

int engine_put(Engine *e, const char *id, const char *json, size_t len) {
    OR_WHEN_IT_DIES(e, return ENGINE_MEMORY)
    // In the middle of a run the stack's start stays where it was: moved here, each new state would give a script more stack than there is.
    if (!e->running) JS_UpdateStackTop(e->rt);
    JSAtom p = JS_NewAtom(e->c, id);
    if (hold(e, p, json, len) < 0) {
        JS_FreeValue(e->c, JS_GetException(e->c));
        if (e->running) e->unread = 1;
        else if (hold(e, p, UNREADABLE, sizeof UNREADABLE - 1) < 0) JS_FreeValue(e->c, JS_GetException(e->c));
    }
    JS_FreeAtom(e->c, p);
    DONE(e);
    return 0;
}

// The home's own time isn't the script's.
static double pause_clock(Engine *e) { e->homes_turn = 1; atomic_store(&e->since, 0); return cpu_ms() - e->began; }
static void resume_clock(Engine *e, double spent) {
    e->homes_turn = 0;
    e->began = cpu_ms() - spent;
    if (e->ms) atomic_store(&e->since, (long long)e->began + 1);
}

// The state `p` names (owned), JS_NULL for none. The home is asked for one it hasn't given yet, once in a run.
static JSValue state_of(JSContext *c, JSAtom p, int note) {
    Engine *e = of(c);
    size_t n;
    const char *id = JS_AtomToCStringLen(c, &n, p);
    if (!id) return JS_EXCEPTION;
    JSValue s = JS_NULL;
    if (n <= ID_MAX && memchr(id, '.', n) && !memchr(id, 0, n) && !memchr(id, '\n', n)) { // every entity's id has a dot
        if (note) note_read(e, p, id, n);
        s = JS_GetProperty(c, e->held, p);
        if (JS_IsUndefined(s)) {
            s = JS_NULL;
            int asked = e->all_held ? 1 : JS_HasProperty(c, e->missing, p); // -1 with an exception
            if (asked < 0) s = JS_EXCEPTION;
            if (!asked) {
                double spent = pause_clock(e);
                size_t len = 0;
                char *json = e->home.state(e->home.opaque, id, n, &len);
                int is = hold(e, p, json, len);
                free(json);
                if (!is && JS_SetProperty(c, e->missing, p, JS_TRUE) < 0) is = -1;
                resume_clock(e, spent);
                s = is < 0 ? JS_EXCEPTION : is ? JS_GetProperty(c, e->held, p) : JS_NULL;
            }
        }
    }
    JS_FreeCString(c, id);
    return s;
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
        e->unread = 0;
        int bad = e->home.all(e->home.opaque, e) || e->unread;
        if (e->dead) no_memory(e); // it died while it took them: so does the run
        JS_FreeValue(c, was);
        resume_clock(e, spent);
        if (bad) { leave(c, &STATES); return -1; }
        e->all_held = 1;
    }
    JSAtom every = JS_NewAtom(c, "*");
    if (every == JS_ATOM_NULL) return -1;
    note_read(e, every, "*", 1);
    JS_FreeAtom(c, every);
    if (JS_GetOwnPropertyNames(c, names, n, e->held, JS_GPN_STRING_MASK) < 0) return -1;
    return 0;
}
// A script's own writes to `states` go nowhere: they're Home Assistant's, and every script's.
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
    pthread_getcpuclockid(pthread_self(), &e->clock); // each call may come on another thread
    e->left = NULL; e->timed_out = 0; e->ms = ms; e->running = 1;
    resume_clock(e, 0);
}
static void end(Engine *e) { e->ms = 0; e->running = 0; atomic_store(&e->since, 0); }

Engine *engine_open(size_t memory, const EngineHome *home, const char *sandbox, size_t len) {
    Engine *e = calloc(1, sizeof *e);
    if (!e) return NULL;
    e->home = *home; e->limit = memory;
    e->held = e->missing = e->withheld = e->spaces = e->readers = e->reading = e->given = e->host = JS_UNDEFINED;
    OR_WHEN_IT_DIES(e, engine_close(e); return NULL)
    e->rt = JS_NewRuntime2(&MEMORY, e);
    if (!e->rt) no_memory(e);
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
        e->given = JS_NewObjectProto(c, JS_NULL);
        e->withheld = JS_NewCFunction2(c, (JSCFunction *)(void *)withheld_get, "", 0, JS_CFUNC_getter, 0);
        ok = JS_FreezeObject(c, e->withheld) >= 0 && !JS_IsException(e->held) && !JS_IsException(e->spaces) && !JS_IsException(e->readers) && !JS_IsException(e->given) && !add_host(e);
    }
    if (ok) {
        begin(e, 1000);
        JSValue r = with_host(e, sandbox, len, "sandbox");
        ok = !JS_IsException(r);
        JS_FreeValue(c, r);
        end(e);
    }
    DONE(e);
    if (ok) return e;
    engine_close(e);
    return NULL;
}

// What QuickJS held when it died is left as it is.
static void close_runtime(Engine *e) {
    OR_WHEN_IT_DIES(e, return)
    if (e->c) {
        JS_UpdateStackTop(e->rt);
        JS_FreeValue(e->c, JS_GetException(e->c));
        JSValue all[] = { e->held, e->missing, e->withheld, e->spaces, e->readers, e->reading, e->given, e->host };
        for (size_t i = 0; i < sizeof all / sizeof *all; i++) JS_FreeValue(e->c, all[i]);
        JS_FreeContext(e->c);
    }
    JS_FreeRuntime(e->rt);
    DONE(e);
}

void engine_close(Engine *e) {
    close_runtime(e);
    for (int i = 0; i < LABELS; i++) free((char *)e->labels[i].text);
    free(e->reads);
    free(e);
}

int engine_space(Engine *e, const char *name, const char *source, size_t len, int ms) {
    OR_WHEN_IT_DIES(e, return -1)
    begin(e, ms);
    JSValue space = with_host(e, source, len, name);
    end(e);
    int bad = !JS_IsObject(space);
    if (bad) JS_FreeValue(e->c, space); else bad = JS_SetPropertyStr(e->c, e->spaces, name, space) < 0;
    if (bad) JS_FreeValue(e->c, JS_GetException(e->c));
    DONE(e);
    return bad ? -1 : 0;
}

// Runs space.method(reader, args). Without `args` it's those of the reader's last call, which needn't be read again.
static JSValue call(Engine *e, const char *space, const char *method, int reader, const char *args, size_t len) {
    JSContext *c = e->c;
    JSValue r = JS_EXCEPTION, f = JS_UNDEFINED, a = JS_UNDEFINED, s = JS_GetPropertyStr(c, e->spaces, space);
    if (!JS_IsObject(s)) goto done;
    f = JS_GetPropertyStr(c, s, method);
    a = args ? JS_ParseJSON(c, args, len, "args") : JS_GetPropertyUint32(c, e->given, (uint32_t)reader);
    if (!JS_IsFunction(c, f) || JS_IsException(a)) goto done;
    if (args && JS_SetPropertyUint32(c, e->given, (uint32_t)reader, JS_DupValue(c, a)) < 0) goto done;
    e->reading = JS_GetPropertyUint32(c, e->readers, (uint32_t)reader);
    if (JS_IsUndefined(e->reading)) {
        e->reading = JS_NewObjectProto(c, JS_NULL);
        if (JS_IsException(e->reading) || JS_SetPropertyUint32(c, e->readers, (uint32_t)reader, JS_DupValue(c, e->reading)) < 0) goto done;
    }
    JSAtom every = JS_NewAtom(c, "*");
    e->reads_all = JS_HasProperty(c, e->reading, every) > 0;
    JS_FreeAtom(c, every);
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

static void left_for(EngineAnswer *out, const Label *label) { out->what = label->text; out->what_len = label->len; }

static void call_in(Engine *e, const char *space, const char *method, int reader, const char *args, size_t len, int ms, EngineAnswer *out) {
    JSContext *c = e->c;
    begin(e, ms);
    JS_FreeValue(c, e->missing);
    e->missing = JS_NewObjectProto(c, JS_NULL);
    JSAtom who = JS_NewAtomUInt32(c, (uint32_t)reader);
    int known = args ? 1 : JS_HasProperty(c, e->given, who);
    JS_FreeAtom(c, who);
    // Somebody takes this engine for another one. It's as good as gone: the next gets everything anew.
    if (known <= 0) { out->status = ENGINE_MEMORY; end(e); out->spent = 1; return; }
    JSValue r = call(e, space, method, reader, args, len);
    if (JS_IsString(r)) {
        const char *s = JS_ToCStringLen(c, &out->text_len, r);
        if (s && out->text_len <= TEXT_MAX && (out->text = copy_of(s, out->text_len))) out->status = ENGINE_OK;
        else { out->status = ENGINE_LEFT; left_for(out, &SIZE); }
        if (s) JS_FreeCString(c, s);
    }
    JS_FreeValue(c, r);
    JSValue x = JS_GetException(c);
    // One no script can catch, and not ours: the engine's own, for a size past what it can count.
    if (JS_IsUncatchableError(x) && !e->left && !e->timed_out) out->status = ENGINE_MEMORY;
    JS_FreeValue(c, x);
    JS_FreeValue(c, e->missing);
    e->missing = JS_UNDEFINED;
    end(e);
    out->spent = JS_IsJobPending(e->rt);
}

static void no_answer(EngineAnswer *out, int status) { free(out->text); out->text = NULL; out->text_len = 0; out->status = status; }

void engine_call(Engine *e, const char *space, const char *method, int reader, const char *args, size_t len, int ms, EngineAnswer *out) {
    memset(out, 0, sizeof *out);
    out->status = ENGINE_THREW;
    e->reads_len = 0;
    OR_WHEN_IT_DIES(e, no_answer(out, ENGINE_MEMORY); out->spent = 1; end(e); return)
    call_in(e, space, method, reader, args, len, ms, out);
    DONE(e);
    // Whatever it answered: it saw something it shouldn't rest on.
    if (out->status != ENGINE_MEMORY && e->left) { no_answer(out, ENGINE_LEFT); left_for(out, e->left); }
    if (e->timed_out) no_answer(out, ENGINE_TIME);
    if (out->status != ENGINE_OK) no_answer(out, out->status);
    if (e->reads_len && (out->reads = copy_of(e->reads, e->reads_len))) out->reads_len = e->reads_len;
}

void engine_answer_free(EngineAnswer *a) { free(a->text); free(a->reads); memset(a, 0, sizeof *a); }

void engine_forget(Engine *e, int reader) {
    OR_WHEN_IT_DIES(e, return)
    JS_UpdateStackTop(e->rt);
    JSAtom p = JS_NewAtomUInt32(e->c, (uint32_t)reader);
    if (JS_DeleteProperty(e->c, e->readers, p, 0) < 0 || JS_DeleteProperty(e->c, e->given, p, 0) < 0) JS_FreeValue(e->c, JS_GetException(e->c));
    JS_FreeAtom(e->c, p);
    DONE(e);
}

int engine_busy(Engine *e) {
    long long since = atomic_load(&e->since);
    struct timespec t;
    if (!since || clock_gettime(e->clock, &t)) return 0;
    long long ms = (long long)t.tv_sec * 1000 + t.tv_nsec / 1000000 - since;
    return ms > 0 ? (int)ms : 0;
}

size_t engine_bytes(Engine *e) { return e->used; }
void engine_fail_alloc(Engine *e, long n) { e->fail = n; }
