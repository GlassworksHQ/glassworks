/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// One JavaScript engine (QuickJS) for scripts nobody here wrote. It has no way out: no file, network, timer or page, and
// no service call. What a script may see comes in as JSON, what it says goes out as text.
//
// It knows nothing of who uses it. A user brings a *space*: a script of its own (trusted, from the app) that gets the
// `host` below and returns an object whose methods [engine_call] runs. README.md has the whole picture.
#pragma once
#include <stddef.h>

typedef struct Engine Engine;

// How a call ended. Only ENGINE_OK has an answer.
enum {
    ENGINE_OK = 0,
    ENGINE_THREW = 1,  // the space itself threw: it catches what its scripts throw
    ENGINE_LEFT = 2,   // the script asked for something only a browser page has (`what` names it, in our words)
    ENGINE_TIME = 3,   // over its time
    ENGINE_MEMORY = 4, // over the engine's memory, or asked for more than it can count
};

// Where states come from. Both may be called during [engine_call], on its thread.
typedef struct {
    void *opaque;
    // The state called `id`, `id_len` bytes and a \0, as JSON, from malloc, its length in `len`; NULL when there is none.
    char *(*state)(void *opaque, const char *id, size_t id_len, size_t *len);
    // Gives every state there is through [engine_put], in the home's order. 0, or -1 when it can't.
    int (*all)(void *opaque, Engine *engine);
} EngineHome;

typedef struct {
    int status;
    int spent;         // this engine has to be replaced: it ran out of memory and nothing runs in it any more, or the script's own work (`.then`) would go on in the next call
    const char *what;  // ENGINE_LEFT: what the script asked for
    size_t what_len;
    char *text;        // ENGINE_OK: the answer, UTF-8, from malloc
    size_t text_len;
    char *reads;       // ids this reader hadn't read before, each followed by \n, from malloc; NULL for none. `*`: it went through all of them
    size_t reads_len;
} EngineAnswer;

// `memory` is the most the engine may hold, in bytes. `sandbox` is sandbox.js. NULL when it can't start.
Engine *engine_open(size_t memory, const EngineHome *home, const char *sandbox, size_t sandbox_len);
void engine_close(Engine *e); // one that ran out of memory leaves that memory behind: its process has to end

// Adds the space `name`, whose script starts within `ms` of processor time. Text given to the engine ends in \0, which its length leaves out. 0, or -1.
int engine_space(Engine *e, const char *name, const char *source, size_t len, int ms);

// A state that is new or has changed; json NULL: it's gone. 0, or ENGINE_MEMORY.
int engine_put(Engine *e, const char *id, const char *json, size_t len);

// Runs space.method(reader, args) within `ms` of processor time. `reader` is who reads states in it. `args` NULL: those of its last call.
// An engine that has none of it ends the call as one without memory does, and is spent.
void engine_call(Engine *e, const char *space, const char *method, int reader, const char *args, size_t len, int ms, EngineAnswer *out);
void engine_answer_free(EngineAnswer *a);

// The reader is gone, with what it has read and its arguments.
void engine_forget(Engine *e, int reader);

// Processor time, in ms, the run under way has had; 0 when none is or it waits for the home. From any thread: a loop inside the
// engine's own code goes past `ms` without an end.
int engine_busy(Engine *e);

// Bytes held now.
size_t engine_bytes(Engine *e);

// Tests: the allocation `n` from now fails, and each after it (0: none does).
void engine_fail_alloc(Engine *e, long n);
