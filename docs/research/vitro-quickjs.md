---
topic: perf
evidence: verified
---

# QuickJS in Vitro: can it run button-card's JavaScript templates, and is it worth it?

**Status (2026-12-23): working outside the app, not built in.** QuickJS runs every template in our sample, fast enough
for the S1 Plus and inside hard limits. It would take only 2 of 316 sample views out of the web view, for about 353 KB
on each ABI and a C interpreter in the app's process. The recommendation is to wait.

Device: Aqara S1 Plus, Android 10, 32-bit ARM. Tools: quickjs-ng 0.19.0, quickjs-kt 1.1.4, NDK 27.2, button-card 7.1.1.

## Question

button-card's `[[[ … ]]]` options are JavaScript, so Vitro sends those cards to the web view (#3213; Bubble Card's `${…}`
is #3388). Could a small JavaScript engine evaluate them natively? What does it cost in size and time, what could a
template reach, and how many dashboards would gain?

## How we got here

- button-card compiles each template once with `new Function`, and calls it with `states`, `entity`, `user`, `hass`,
  `variables`, `html` and `helpers` (read in its source). No page is needed unless the template asks for one.
- card-mod 4.2.1 runs no JavaScript (read), so it gains nothing.
- We compared the two ways to ship QuickJS: quickjs-kt, a ready Kotlin library, and quickjs-ng with a thin JNI layer of
  our own.
- The answer that decides it isn't speed. It's how many views have JavaScript as their only obstacle.

## What we tried

1. **Coverage** (2026-12-23, verified on a PC). The 80 sample dashboards have 71 different `[[[ ]]]` templates. Each ran
   with six made-up sets of states in Node (V8) and in QuickJS, and the answers were compared.
   ```
   71 templates; the same answer in all six states: 71
   ```
   Two of them throw a `TypeError` in both, as our made-up states lack something they read. None uses `html`, `helpers`,
   timers, `fetch` or the DOM.
2. **Size** (2026-12-23, verified by building). The S1 app's libraries are compressed in the APK.

   | | armeabi-v7a, APK / unpacked | arm64-v8a, APK / unpacked | Also |
   |---|---|---|---|
   | quickjs-ng and a thin JNI layer, `-Os` | 353 KB / 680 KB | 354 KB / 721 KB | our own C to look after |
   | The same, `-O2` | 456 KB / 935 KB | 439 KB / 931 KB | |
   | quickjs-kt's library | 421 KB / 730 KB | 442 KB / 991 KB | 215 KB of classes before shrinking, and coroutines, which our builds don't declare |

   The JNI layer in this build only opens, evaluates and closes. A real one also hands over states, so it's a bit larger.
3. **Speed on the S1** (2026-12-23, verified). `jsbench` is a program of its own, built with `-O2`. One entity changes, and
   every card evaluates five templates again. Eight runs: three with the screen off, three on a page standing still, two
   while fingers scrolled it.

   | | Half of the runs within | 90% within | Slowest |
   |---|---|---|---|
   | 20 cards | 1.1 to 1.3 ms | 1.2 to 1.7 ms | 5.0 ms |
   | 100 cards | 5.9 to 6.4 ms | 6.1 to 7.2 ms | 13.4 ms |

   A template takes 0.011 to 0.013 ms, compiling one 0.13 to 0.17 ms, and starting the engine 1.3 to 4.4 ms. With 100 cards
   it holds 460 KB. Calls between Java and C aren't in these numbers.
4. **Calls between Java and QuickJS, on the S1** (2026-12-23, verified). `jnibench` runs the same templates through JNI, built
   with `-Os`. The states stay in Java, and QuickJS asks for one when a template reads it. Five runs: three on a page standing
   still, two while it was scrolled.

   | | Page standing still | Being scrolled |
   |---|---|---|
   | An empty call | 0.0002 ms | 0.0002 ms |
   | One template, its text back | 0.0023 to 0.0024 ms | 0.0025 and 0.0030 ms |
   | The same, with its entity handed over anew | 0.048 to 0.049 ms | 0.050 and 0.066 ms |
   | 20 cards, one change: half of the runs within | 1.5 to 1.6 ms | 1.7 and 1.8 ms |
   | 100 cards, one change: half of the runs within | 7.5 to 7.7 ms, slowest 10.2 | 8.1 and 8.3 ms, slowest 23.2 |

   The calls cost next to nothing. What costs is handing over an entity that changed, about 0.046 ms: its JSON is made, copied
   and read. One call for each card is no faster than one for each template. Opening the engine and compiling 500 templates
   takes 58 to 65 ms.
5. **Limits** (2026-12-23, verified on the S1). Each ran in an engine of its own, with 50 ms and 4 MB.

   | A template that… | Ends |
   |---|---|
   | loops forever | after 50 ms, "interrupted" |
   | has a runaway regular expression | after 51 ms, "interrupted" |
   | sorts a large list forever | after 53 to 57 ms, "interrupted" |
   | keeps taking memory | after 83 to 91 ms, "out of memory" |
   | calls itself forever | after 0.5 to 0.8 ms, "Maximum call stack size exceeded" |

   The engine still answers `1 + 1` after each of them.
6. **What a template can reach** (2026-12-23, verified). With QuickJS's `std` and `os` modules left out, there is no
   `fetch`, timer, file, `require`, `document` or `window`. `import()` gives a promise that comes to nothing. It needs the
   Promise built-in to be there: without it, `import()` leaked and stopped the PC build with a failed assertion.
7. **What dashboards would gain** (2026-12-23, verified with the site's checker, with #4014 in it). Each template was
   replaced by a plain value of the kind its option takes, and the checker ran before and after.

   | Sample views | |
   |---|---|
   | In all | 316 |
   | With something in the web view | 196 |
   | With a JavaScript button-card there | 9 |
   | **With nothing left there if QuickJS ran them** | **2** |

   Of those views' 26 JavaScript cards, 23 would be native. The other three also have a style Vitro doesn't draw.

   In Bubble Card's `styles`, the sample has 25 different `${…}` pieces, and 18 of them would run. Seven reach into the page
   (`card.querySelector(…)`, `icon.setAttribute(…)`). No view would leave the web view for them: all 10 of those cards also
   have something else Vitro doesn't draw.

## Result

| Question | Answer |
|---|---|
| Size | About 353 KB more in the S1's APK. A build with both ARM ABIs grows by twice that |
| Fit | quickjs-ng is MIT, quickjs-kt Apache-2.0. Both can target Android 6 and 32-bit ARM. A thin layer needs no coroutines |
| Speed | Fine for 20 cards on the main thread. 100 cards take 7 to 8 ms of a 16.7 ms frame with the calls from Java, so they'd need another thread or several frames |
| Safety | Time, memory and reach can be limited. The engine is still C code in the process that holds the Home Assistant token: a memory bug in it would matter more than one in the web view, which has a process of its own |
| Coverage | All 71 button-card templates. 18 of Bubble Card's 25 pieces don't touch the page |
| Gain | 2 of 196 views leave the web view |

**Recommendation: don't build it now.** Two views don't pay for C code in the process that holds the token.

**What would change that:** more views where JavaScript is the last obstacle. The other seven of the nine views still have
other cards or options in the web view. Count again once Vitro's gaps in the core cards are closed.

If it's built, use quickjs-ng with a thin layer: it's smaller, brings no coroutines, and leaves us in charge of what's in the
engine. Then:

- One engine for each page, with a time limit for each template and for each update, and a memory limit. A template that hits
  one sends its card to the web view, or shows button-card's error.
- `hass` holds a copy of the states, the user's name and the language. It never holds the token, the connection or a way to call
  a service.
- The checker compiles each template before drawing. One that names `html`, `helpers`, `document`, `window`, timers or `fetch`
  goes to the web view.

## How to reproduce

Everything runs on a PC, but for the two S1 programs, which only compute and print. They were copied to `/data/local/tmp`, run
and deleted.

The three test programs aren't in the repo. All use quickjs-ng 0.19.0 (SHA-256 of the source archive:
`99e20b45dc75293abad3a795957de1a5302e16bdbc707c93550aaf20c9891baf`) and NDK 27.2, with `quickjs.c`, `libregexp.c`,
`libunicode.c` and `dtoa.c` compiled in. The context has the base objects and Date, eval, RegExp, JSON, Map and Set, and
Promise.

1. **Coverage:** a script wraps each template in `new Function('states', 'entity', 'user', 'hass', 'variables', 'html',
   'helpers', …)`, calls it with six sets of made-up states (`on`, `off`, a number, `unavailable`, a date, `heat`) and a fixed
   clock, and prints the answers. Run it with `node` and with quickjs-ng's `qjs`, and compare. The templates were the
   sample's.
2. **Speed and limits:** a C program of its own. It has 400 lights and up to 100 cards with five short templates each: a color
   by state, a text with a rounded number, another entity's attribute, a loop over 12 entities, and minutes as hours. For each
   of 300 rounds, one light changes and every card runs its five again. The limits then run one by one.
   ```
   $ armv7a-linux-androideabi23-clang -O2 -D_GNU_SOURCE -DQUICKJS_NG_BUILD -I<quickjs-ng> -pie -s <program and QuickJS files> -lm
   ```
3. **Calls:** the same cards and templates in a shared library (`-Os -fPIC -shared`) behind JNI, called by a small Java class
   that holds the states. Built with `javac` and `d8`, it runs without being installed:
   ```
   $ CLASSPATH=/data/local/tmp/bench.jar app_process /data/local/tmp Bench /data/local/tmp/libjnibench.so
   ```

## Open questions

- Whether both libraries run on Android 6. They were built for it (read), not run there.
- The memory of a real home's states: `jsbench` read 100 small ones.
- The sample is 80 dashboards people shared. A fan of button-card may have far more JavaScript.
