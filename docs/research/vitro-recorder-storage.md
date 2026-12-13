---
topic: android
evidence: verified
---

# Can Vitro read the filters HA saved for History and Activity?

**Status (2026-12-12): working.** A hidden GeckoView session can read the same four
preferences as HA's panels before the user has ever opened HA's frontend.
A successful write and readback only establish what the running session sees.

Android 10 (API 29) x86_64 emulator, 2 GB RAM. Glassworks GeckoEngine,
AndroidJUnitRunner, the Vitro parity fake HA and HA frontend 20261125.1.

## Question

Can the native panels apply HA's saved sources on their first query, including on
a cold start and when switching between homes?

## How we got here

Storage belongs to the page's origin. A blank session has no HA origin. Loading
the dashboard would also start the whole frontend. HA's small, public
`/static/icons/favicon-16x16.png` gives Gecko a top-level document on the
right origin without starting the dashboard.

## What we tried

All runs used disposable emulator data and two fake homes (verified 2026-12-12).

1. A blank session produced no HA port in 300 ms. The first test extension,
   with a separate native app name and array messages, also gave no usable
   connection. We changed the name to the helper's `glassworks`, retried the
   handshake and sent the payload as a JSON string together. This run did not
   isolate which change mattered.
2. A test content script on the favicon used a native port in a non-private
   session. It read `historySourceFilters`, `logbookSourceFilters`,
   `historyPickedValue` and `logbookPickedValue` before the first HA load and
   again afterwards. We seeded distinct selections on the two origins. Both
   real panels showed them on a fresh mount. An already mounted panel kept
   its old filters, consistent with HA's `subscribe: false`. A mismatched
   origin was refused. Ten alternating fresh sessions kept the homes separate.
3. We timed the read with the Android elapsed realtime clock across 14
   instrumentation processes. We also read back each changed pair immediately
   and then restarted the process after varying delays.

## Result

| Measurement | Observation |
| --- | --- |
| Cold first read, including startup | Median 1.54 s, range 0.73–2.09 s |
| First read on a second origin in the same process | Median 72 ms |
| A read or a write with readback on an open session | About 1 ms per operation |
| Immediate readback of changed values | Matched in 13 of 13 trials |

Forced process exit at 0 or 2 seconds lost changes in these trials. All seven
changed writes tested with a 6.5 second delay survived. These are observations.
There is no guaranteed flush time. Acknowledgements only cover the running
session.

## What Vitro uses

A dashboard load does no recorder work. The existing Gecko helper reads
only the four keys above from HA's top-level document. Both ends check
the exact origin. A web island runs on its own loopback origin, so it
cannot supply HA's preferences.

Vitro requests a snapshot when the page connects, on HA router changes,
when the existing storage watcher reports changes and before the fallback
session restarts. That last read covers edits made since the watcher's
last check. Same-page writes do not fire a storage event there. An absent answer
invalidates the snapshot. The reader keeps successful snapshots in memory
for this Vitro page, keyed by origin, and clears them on sign-out. It never
uses the islands' storage copy. A second durable store could get ahead of
Gecko after a forced exit.

A cold miss opens the original URL directly in HA. A miss with Gecko
already running can use one hidden favicon document. Cancellation or
timeout closes it. A panel waits at most 250 ms for preferences before
handing off to HA. There is no speculative native query.

## Opening a panel

We first measured an earlier build that started reading storage on
dashboard load. On eight cold opens racing that read, Vitro handed off
after a median **251 ms**. HA's first updated panel took **3.47 s** from
navigation, including the handoff, sampled on an animation frame.

Across 88 warm opens, median cache lookup was **0.03 ms** and navigation to
the native panel's first draw was **25.4 ms**. The first draw measures the
panel shell. We checked the finished chart or list and the single matching
stream separately. Warm opens used recorded responses. These timings
describe this emulator and fixture. A live home's network latency will vary.

## When to read

We repeated the first-open test on a 4 GiB API 29 AVD with the device
runner's 576 MB app heap. Each trial started a fresh app process, waited
four seconds after a native Markdown dashboard was ready, opened History,
visited HA's frontend, returned to the dashboard and waited the same four
seconds before opening Activity. We counted the route and timed navigation
to native readiness or the request to load HA.

| Strategy | First History open native | First Activity open after HA native |
| --- | --- | --- |
| Read on intent only | 0/6, median handoff 258 ms | 0/6, median handoff 255.5 ms |
| Deferred background read | 6/6, median ready 90.5 ms | 6/6, median ready 59.5 ms |
| Live page, cold Gecko | 0/6, 88 ms to HA | 6/6, 45.5 ms to ready |
| Live page, warm Gecko without a snapshot | 1/6, 264 ms to ready, median 259 ms for the five handoffs | 6/6, 38.5 ms to ready |

The 250 ms deadline covers waiting for preferences. Native readiness also
includes panel construction. One deferred trial took 985 ms to report ready.
The first two strategies left HA at first contentful paint, which can be
the splash screen. The live-page rows waited for HA's ready signal. The
warm trials held a separate blank Gecko page open from the start. It had
never visited HA.

The six cold trials opened zero hidden sessions. Each warm miss opened
one. All 12 completed HA visits produced live replies. None needed another
session on return. The test shard was running during this sample. Even
with Gecko running, a read could miss the deadline.

We repeated the first-paint exit on the final build. History opened
natively in 0/6 cold and 2/6 warm trials. Activity then opened natively
in 1/6 and 5/6 respectively. Eight of those 12 returns needed a hidden
read after an unconfirmed final snapshot. Across both samples the first
History open was native 0/12 times cold and 3/12 times warm.

An earlier version hid Gecko's surface before the final read and left at
first paint. All six returns after a cold start missed the snapshot. The
reader now asks while the native view covers the still-attached surface.

### Memory

On this AVD we sampled proportional set size (PSS) for the test app and all
its child processes before opening the hidden page, while it was open and
shortly after closing it. We held each phase for two seconds for sampling.

- The first session also started Gecko. Total PSS went from 96.6 to 501.6
  to 344.4 MiB in that single trial. Starting the runtime cost much more than
  an incremental session, and closing the page left Gecko running.
- The next nine sessions added a median **8.8 MiB** while open (5.9–10.2 MiB)
  and **1.7 MiB** after close, each relative to its own initial sample.
- Repeating the probe with the revised helper gave **9.3 MiB** median
  while warm (5.8–11.6 MiB over nine sessions) and **0.9 MiB** after close.
  The probe deliberately started a cold runtime once for comparison. It
  added 338.7 MiB while open and 292.4 MiB after close.

We dropped dashboard prewarming. Even a deferred read on an all-native
dashboard could start Gecko for four keys, adding **405.0 MiB** during
that cold sample and leaving **247.8 MiB** after close. Reading the visible
HA page or using a snapshot adds no hidden session. The visible frontend
still costs memory when it opens.

These are point samples on an emulator. They cannot establish a peak or the
memory available on a physical panel.

### Device parity

The parity extension cannot answer recorder reads. We compared the previous
dashboard-load read, intent only, deferred read and the final design.
We counted the hidden opens and timed them through close with the Android
elapsed clock. In each build we drew the four cases below in a single batch
(which the runner split), separately with `--max-cards 1` and in two
separate control captures. That made 11 Vitro captures per build.

- `s-auto-entities-card-unset`, `s-auto-entities-unique-false`,
  `s-auto-entities-unique-true`, `x-census-vertical-stack-markdown-mushroom-cardmod`
- Controls were `bubble-card-button` and `x-census-auto-entities-glob-titled`.

Immediate reads opened 11 sessions (median 5,007 ms to close). Intent only
and the final design opened none. The deferred build opened one on the
all-native control. The island control drew both slots and the native
auto-entities control drew four in all four builds. No native capture missed a slot. The other nine
dumps per build recorded a frontend handoff. HA drew the cover rows at all
four widths. In the final build, the largest mean absolute RGB difference
in a cover-row region was 0.46 on a 255-point scale. The Mushroom stack's
fallback capture was blank even without
prewarming ([#2047](https://github.com/GlassworksHQ/glassworks/issues/2047#issuecomment-7656632302)).
This reproduces the extra session cost. The CI missing-card finding remains
unconfirmed locally.

## How to reproduce

The opt-in [RecorderStorageProbe](../../engines/engine-vitro/src/androidTest/java/dev/glassworks/engine/vitro/device/RecorderStorageProbe.kt)
uses the production helper. It reports ten read times from fresh, alternating
sessions and skips without the two ports. It never prints or writes preferences.

On a disposable emulator, run two instances of the parity harness's fake HA
with `startFake` from `tools/vitro-parity/lib/fake.mjs`. Use the pinned
frontend. Install the device parity test APK and set `PORT_A` and `PORT_B`
to the two temporary server ports. On the host, run

```sh
for port in "$PORT_A" "$PORT_B"; do
  "$ADB" -s "$AVD" reverse "tcp:$port" "tcp:$port"
done
"$ADB" -s "$AVD" shell am instrument -w -r \
  -e class dev.glassworks.engine.vitro.device.RecorderStorageProbe \
  -e recorder_probe "$PORT_A,$PORT_B" \
  dev.glassworks.engine.vitro.test/androidx.test.runner.AndroidJUnitRunner
```

Session zero includes startup. Session one is the second origin. Repeat
in a fresh process for each cold sample.

For memory samples, add `-e recorder_pss true` to the command above. On the
rooted disposable emulator, sample during each two-second `recorder_phase`
pause. About 650 ms into each pause, list the test package and its child
processes with `ps -A -o PID,NAME`. Sum the `Pss:` lines from each process's
`/proc/$pid/smaps_rollup`. Compare each open sample with its own preceding
sample. Keep the cold runtime separate from the later reads.

For first opens, give `startFake` the view id `probe` with one plain Markdown
card. Run [RecorderPanelOpenProbe](../../engines/engine-vitro/src/androidTest/java/dev/glassworks/engine/vitro/device/RecorderPanelOpenProbe.kt)
in a fresh instrumentation process for each trial. It opens History four
seconds after the dashboard is ready. If that opens natively, a device
target then forces an HA visit. Once HA signals readiness, the probe
returns to the dashboard, waits the same four seconds and opens Activity.
Add `-e recorder_early true` to leave at first contentful paint instead.

```sh
"$ADB" -s "$AVD" shell am instrument -w -r \
  -e class dev.glassworks.engine.vitro.device.RecorderPanelOpenProbe \
  -e recorder_visit "$PORT_A" \
  dev.glassworks.engine.vitro.test/androidx.test.runner.AndroidJUnitRunner
```

For a warm runtime without a snapshot, add `-e recorder_warm true`. The
probe reports the route, elapsed milliseconds and cumulative counts of
live replies and hidden sessions at each decision.

The original write and forced-exit checks are manual. On each fake origin
open HA in the same emulator profile, pick different entities and filters
in each panel and reopen both panels. Check the four JSON values in
Gecko's storage inspector and compare the two panels with their own origin's
values. To test forced exit, change the selection, read it back immediately,
end the process after each delay and compare the next process's first read.
Discard the data image and stop the fake homes when finished.

## Open questions

How long does persistence take on other Android builds and under memory
pressure? A future editor needs to distinguish an in-session response from a
durable save.

## Native edits and HA's next mount

A native panel already has a confirmed snapshot from Gecko in this process.
Send one change at a time to the connected top-level HA page for that exact
origin. Without a live page, borrow a session on the same favicon URL only
when Gecko is running. Panel mounts keep the 250 ms limit. An explicit
edit has four seconds for the entire operation, including any session startup
and the readback. A cold runtime stays cold until the user needs HA's frontend.

On the loaded 1024 × 600 AVD (verified 2026-12-12), the first two writes
through warm sessions took 1,385 and 1,429 ms. The next four on live HA pages
took 547, 100, 395 and 60 ms. The mount deadline would have cut four of the six
short. With two seconds, HA requested only the light on each first mount
and both entities after each filter clear. These are observations from one
instrumented run with the original two-second edit limit.

The project instrumentation APK also passed on the dedicated AVD at 1024,
672, 498, 324 and 150 px. The first 150 px run missed the second warm
acknowledgement. A new run on a fresh data image passed, with the first
warm write taking 1,897 ms. That left only 103 ms of headroom, so the edit
limit is now four seconds. On the 1024 × 600 rerun with that limit, warm
writes took 1,997 and 1,026 ms. The four live writes took 75, 222, 240 and
165 ms. S1 timing still needs measurement on hardware.
The probe aborts on a missing acknowledgement without replaying the edit.

HA's `@storage` decorator reads preferences during mount. Replaying a pending
change when the next page connects can miss that read, overwrite a newer HA
edit or lose a change that Vitro already showed if Android ends the process.
While the edit is pending, the Sources header shows a spinner. The pane
keeps its last confirmed selection and disables edits and date navigation
until HA answers. The helper rejects any patch value over 64 KiB in UTF-8 and
writes only the affected panel's picked value or source filters. Clearing
sources sets both to empty objects. The helper reads all four keys back, and
Vitro checks the changed values against the request before showing them.
A handoff requested during an edit waits for its result. A failed or missing
answer invalidates the snapshot and opens HA with the date range alone.
Both panels prefer URL targets on mount, so including the earlier targets
could hide a successful edit. Loading a URL does not itself save its targets.
The operation may already have taken effect, so Vitro never resends it.
The two writes for Clear sources are independent localStorage operations.
If only one succeeds, HA shows the actual state. Acknowledgement says nothing
about survival across a forced exit.

### Reproduce the round trip

Use a fresh disposable AVD and the debug instrumentation APK. Run
`python3 tools/vitro-parity/recorder_probe.py` at the repository root.
It prints a loopback port. Forward that port to the AVD and pass it as
`-e recorder_write "$port"` to
`dev.glassworks.engine.vitro.device.RecorderWriteProbe` with AndroidJUnitRunner.
Stop the fake server and remove the forward after the test.

The probe writes two targets and a type filter for each panel, then opens
the pinned HA frontend at plain `/history` and `/logbook` on the same origin.
Only HA's frontend subscribes to the fake HA's streams. First it must request
the selected light alone. The Type list model then selects the sensor class
without a device class (`sensor/none`) by its search result key. On the next
mount HA must request only the sensor. Deselecting that class must restore
both the light and the sensor on the following mount. The probe then adds a
second sensor to the targets and selects the Group integration. HA must ask
for just the light and the second sensor, then all three targets when the
integration is deselected. Each step has a distinct expected set. The fake reports
only which expected requests arrived. No preference values leave the test.
