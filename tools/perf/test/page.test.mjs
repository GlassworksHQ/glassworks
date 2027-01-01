// node --test tools/perf/test/  (no dependencies)
import { runInNewContext } from "node:vm";
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { createRequire } from "node:module";

const require = createRequire(import.meta.url);
const S = require("../page/stats.js");
const W = require("../page/workload.js");
const cases = JSON.parse(readFileSync(new URL("./stats-cases.json", import.meta.url)));
const bandCases = JSON.parse(readFileSync(new URL("./band-cases.json", import.meta.url)));
const rubric = JSON.parse(readFileSync(new URL("../page/rubric.json", import.meta.url)));

for (const c of cases) {
  test(`frameStats matches perflib.frame_stats: ${c.name}`, () => {
    assert.deepEqual(S.frameStats(c.intervals, c.vsync_ms), c.expect);
  });
}

test("a frame that missed one vsync counts as jank; jitter around one vsync does not", () => {
  assert.equal(S.frameStats([17.4, 15.9, 16.2, 17.1], 1000 / 60).jank_pct, 0);
  assert.equal(S.frameStats([16.7, 16.7, 33.4, 16.7], 1000 / 60).jank_pct, 25);
});

test("intervals are differences of consecutive timestamps", () => {
  assert.deepEqual(S.intervals([0, 16, 33, 66]), [16, 17, 33]);
});

test("the seeded states payload depends only on the seed and the tick", () => {
  const a = W.makeStates(89, 150, 3);
  assert.equal(a, W.makeStates(89, 150, 3));
  assert.notEqual(a, W.makeStates(89, 150, 4));
  assert.equal(JSON.parse(a).length, 150);
});

test("a burst reports only entities whose text changed", () => {
  const first = W.burst(W.makeStates(89, 150, 0), new Map());
  assert.equal(first.changed.length, 150);
  const again = W.burst(W.makeStates(89, 150, 0), first.next);
  assert.equal(again.changed.length, 0);
  const next = W.burst(W.makeStates(89, 150, 1), first.next);
  assert.ok(next.changed.length > 0 && next.changed.length < 150);
});

test("the JS workload checksum is pinned (the page reports it; a mismatch means the work changed)", () => {
  assert.equal(W.expectedChecksum(W.JS_SPEC), 4197945554);
});

for (const c of bandCases) {
  test(`the ladder stops on the grader's rule (grade.frame_band): ${c.name}`, () => {
    assert.equal(S.frameBand(c.stats, rubric), c.band);
  });
}

test("the measured window leaves SurfaceFlinger's history room for the read after it", () => {
  assert.equal(S.measureMs(1000 / 60), 1666);
  assert.equal(S.measureMs(1000 / 90), 1111);
  assert.equal(S.measureMs(1000 / 120), 833);
  for (const hz of [50, 60, 75, 90, 120, 144]) {
    assert.ok(127 - S.measureMs(1000 / hz) / (1000 / hz) >= 26, `${hz} Hz`);
  }
});

// page/tiers.json: the one source for the fake HA (dashboards.py) and the harness.
const T = JSON.parse(readFileSync(new URL("../page/tiers.json", import.meta.url)));
// A camera card, or a grid of them, is one card (#174).
// A view without its cameras (PLAIN, rubric v10) has its base view's counts, a still picture per camera.
const base = (t) => (T.PLAIN || {})[t] || t;
T.cardCount = (t) => { const s = T.TIERS[base(t)]; return s.tiles + s.entities + s.glances + s.longLists + s.sensors + s.histories + s.pictures + 1 + T.CAMERAS[base(t)].length; };

test("the reference dashboards are fixed: light, typical without and with its camera, heavy", () => {
  assert.deepEqual(T.ORDER, ["light", "typical-nocam", "typical", "heavy"]);
  assert.deepEqual(T.PLAIN, { "typical-nocam": "typical" });
  assert.deepEqual(T.TIERS.light, { tiles: 12, entities: 4, glances: 1, rows: 5, longLists: 0, longRows: 0, sensors: 2, histories: 0, pictures: 0 });
  assert.deepEqual(T.TIERS.typical, { tiles: 26, entities: 11, glances: 2, rows: 6, longLists: 0, longRows: 0, sensors: 6, histories: 2, pictures: 1 });
  assert.deepEqual(T.TIERS.heavy, { tiles: 50, entities: 22, glances: 4, rows: 8, longLists: 4, longRows: 20, sensors: 16, histories: 8, pictures: 13 });
  // #174: the camera cards take pictures' places. Light none; typical one 720p; heavy one 720p and a
  // grid of three 360p (a main stream and sub-streams), at 15 fps.
  assert.deepEqual(T.CAMERAS, { start: ["360p"], light: [], typical: ["720p"], "typical-nocam": [], heavy: ["720p", ["360p", "360p", "360p"]] });
  assert.equal(T.CAMERA.fps, 15);
  assert.equal(T.GLANCE_ENTITIES, 5);
  assert.deepEqual(T.LIVE, { updatesPerS: 5, flipEveryMs: 2000, clockEveryMs: 1000, tileTransitionMs: 180 });
});

test("every page has the same first screen, so every page gets the same update stream", () => {
  assert.deepEqual(T.HEAD, { sensorTiles: 4, switchTiles: 3, rows: 5 });
  for (const t of T.ORDER) {
    assert.ok(T.TIERS[base(t)].tiles >= 1 + T.HEAD.sensorTiles + T.HEAD.switchTiles, `${t} has the toggle and the head's tiles`);
    assert.ok(T.TIERS[base(t)].entities >= 1, `${t} has the head's entities card`);
  }
});

test("about 20, 50 and 120 cards", () => {
  assert.deepEqual(T.ORDER.map(T.cardCount), [20, 50, 50, 120]);
});

test("each reference dashboard has at least everything the one below it has", () => {
  for (const [lo, hi] of [["light", "typical"], ["typical", "heavy"]]) {
    for (const [k, v] of Object.entries(T.TIERS[lo])) assert.ok(T.TIERS[hi][k] >= v, `${hi}.${k} >= ${lo}.${k}`);
  }
});

// Execute the harness's view driver and positioning code with synthetic card rectangles.
// Only the tasks themselves are stubs. The trace pins the order on main before the viewport fix.
async function viewTrace(width, height, view, { touch = true, disappear = false, sheet = null } = {}) {
  const source = readFileSync(new URL("../page/harness.js", import.meta.url), "utf8");
  const tasks = [];
  let y = 0;
  const box = (top, h) => ({
    isConnected: true,
    getBoundingClientRect: () => ({ top: top - y, bottom: top + h - y, height: h, left: 8, right: 128, width: 120 }),
  });
  const narrow = width === 500;
  const toggle = box(narrow ? 110 : 8, 56);
  const live = Array.from({ length: 7 }, (_, i) => box(narrow ? 174 + i * 64 : 8 + (i % 3) * 64, 56));
  live.push(box(narrow ? 622 : 160, 310));
  const path = T.FALLBACK[view] ? "hls" : "web_rtc";
  const count = T.CAMERAS[T.FALLBACK[view] || view].flat().length;
  const videos = Array.from({ length: count }, (_, i) => ({
    first: 1, el: box((narrow ? 950 : 80) + (i ? 270 : 0), i ? 80 : 260),
  }));
  const cams = { expected: videos.length, path, list: videos.map((r) => ({ recs: { [path]: r } })) };
  const noop = () => {};
  const env = {
    C: { ...T, HEAD_ENTITIES: { sensors: [], rows: [], switches: [] } }, S, V: {}, frames: {}, cams,
    innerWidth: width, innerHeight: height, getComputedStyle: () => ({ visibility: "visible" }),
    scrollBy: ({ top }) => { y += top; tasks.push(`scroll ${top}`); },
    sleep: async (ms) => {
      if (ms !== 30000) return;
      await new Promise((resolve) => setImmediate(resolve));
      if (disappear) {
        y += 2000;
        cams.check();
        y -= 2000;
      }
    },
    performance, lastFired: [], dialogAsks: [],
    settleDialogs: () => sheet?.settle() ?? { clean: true },
    startTicks: noop, unwatch: noop, syncClock: noop, roomToFlick: noop, settleView: noop,
    log: (m) => { if (m.t === "swipe-sheet") sheet.note(m); },
    navigate: () => tasks.push("navigate"), trackCameras: () => { if (count) tasks.push("first picture"); },
    reportUsable: () => ({ interactive_ms: 0 }), watch: () => new Map(live.map((el, i) => [i, el])),
    toggleCard: () => toggle, stream: noop, within: noop,
    updatesWindow: (_, group) => {
      assert.equal(group.length, 9);
      assert.ok(group.includes(toggle) && group.every(env.inView));
      tasks.push("updates");
    },
    input: () => tasks.push("tap"), openDialog: () => sheet?.open ?? false,
    swipe: (i) => { sheet?.swipe(i); tasks.push("swipe"); },
    dialogs: (entities) => { if (entities.length) tasks.push("dialogs"); },
    camerasStart: () => { if (count) tasks.push("camera start"); }, camerasEnd: () => tasks.push("camera end"),
  };
  const functions = [
    /^  (?:async )?function inView\([^]*?^  }/m,
    /^  (?:async )?function positionGroup\([^]*?^  }/m,
    /^  (?:async )?function positionLive\([^]*?^  }/m,
    /^  (?:async )?function cameraWindow\([^]*?^  }/m,
    /^  (?:async )?function openView\([^]*?^  }/m,
  ];
  runInNewContext(functions.map((re) => source.match(re)[0]).join("\n"), env);
  // perfrun.open: the Mirror has no swipes and HLS copies stop after playback.
  await env.openView({ view, taps: 10, ...(T.FALLBACK[view] ? { swipes: 0, dialogs: 0 } : touch ? {} : { swipes: 0 }) });
  return { tasks, hidden: videos.filter((v) => v.occluded).length };
}

test("a sheet opened by a swipe is closed and noted, and stops the view before the next swipe and timed More Info", async () => {
  for (const clean of [true, false]) {     // false: HA still holds it at the deadline
    const did = [];
    const sheet = {
      open: false,
      swipe(i) { did.push(`swipe ${i}`); this.open = i === 1; },
      settle() {
        if (!this.open) return { clean: true, closed: 0 };      // the check before the view opens
        did.push("close");
        this.open = !clean;
        return { clean, closed: 1 };
      },
      note(m) { did.push([m.n, m.closed, m.clean].join()); },
    };
    await assert.rejects(viewTrace(1024, 600, "light", { sheet }), /invalid swipe: unexpected dialog/);
    assert.deepEqual(did, ["swipe 0", "swipe 1", "close", `1,1,${clean}`]);
  }
});

test("protocol 1 keeps camera playback concurrent on the published layouts", async () => {
  for (const [frame, width, height] of [["S1", 960, 480], ["Shelly XL", 1280, 800], ["Mirror", 720, 1280], ["Pixel Tablet", 1280, 800]]) {
    const touch = frame !== "Mirror";
    for (const view of [...T.ORDER, ...Object.keys(T.FALLBACK)]) {
      const { tasks, hidden } = await viewTrace(width, height, view, { touch });
      const expected = ["navigate"];
      const camera = !["light", "typical-nocam"].includes(view);
      if (camera) expected.push("first picture", "camera start");
      expected.push("updates", "tap");
      if (camera) expected.push("camera end");
      if (!T.FALLBACK[view]) {
        if (touch) expected.push(...Array(6).fill("swipe"));
        expected.push("dialogs");
      }
      assert.deepEqual(tasks, expected, frame + " " + view);
      assert.equal(hidden, 0);
    }
  }
});

test("500 × 889 fits the live group first, then the visible camera group before swipes", async () => {
  for (const view of ["typical", "heavy", "typical-hls", "heavy-hls"]) {
    const { tasks, hidden } = await viewTrace(500, 889, view);
    assert.deepEqual(tasks, ["navigate", "first picture", "scroll 43", "updates", "tap",
      view.startsWith("heavy") ? "scroll 368" : "scroll 278", "camera start", "camera end",
      ...(T.FALLBACK[view] ? [] : [...Array(6).fill("swipe"), "dialogs"])]);
    assert.equal(hidden, 0);
  }
  assert.equal((await viewTrace(500, 889, "heavy", { disappear: true })).hidden, 4);
  assert.equal((await viewTrace(960, 480, "typical", { disappear: true })).hidden, 1);
});

test("the pages' protocol is the one rubric.json's rules are for", () => {
  assert.equal(T.PROTOCOL, rubric.protocol_version);
  // The pages and the rules carry the same version marker.
  assert.equal(T.CLARITY, rubric.clarity);
  // Clarity v1, the version Glassworks 1.0.0 ships with (2026-11-19): the numbers started again at 1. Rubric 2
  // (2026-11-23): a frame without touch isn't graded on scrolling; the pages didn't change.
  assert.deepEqual([T.CLARITY, T.PROTOCOL, rubric.version], [1, 1, 3]);
  assert.match(rubric.clarity_measured_since, /^\d{4}-\d{2}-\d{2}$/);
});

test("page lines fit the 1023 bytes the S1 keeps of a console line (smoke7)", () => {
  assert.deepEqual(S.consoleLines("GWPERF", "n:1", '{"t":"done"}'), ['GWPERF {"t":"done"}']);
  const text = JSON.stringify({ t: "step", changes: Array.from({ length: 60 }, (_, k) => [k * 20, k * 20 + 0.4, 0, 0, k * 20 + 9]) });
  const lines = S.consoleLines("GWPERF", "abcdef12:42", text);
  assert.ok(text.length > 1023 && lines.length >= 2);
  for (const l of lines) assert.ok(Buffer.byteLength(l) <= 1023, `${Buffer.byteLength(l)} bytes`);
  const parts = lines.map((l) => l.match(/^GWPERF\+ abcdef12:42 (\d+)\/(\d+) (.*)$/s));
  assert.ok(parts.every((m, k) => m && Number(m[1]) === k && Number(m[2]) === lines.length));
  assert.equal(parts.map((m) => m[3]).join(""), text);
});

function hue(hex) {
  const [r, g, b] = [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16) / 255);
  const max = Math.max(r, g, b), d = max - Math.min(r, g, b);
  const h = max === r ? ((g - b) / d) % 6 : max === g ? (b - r) / d + 2 : (r - g) / d + 4;
  return Math.round(((h * 60 + 360) % 360) * 10) / 10;
}

test("generated hues stay between the brand's sky and violet (no status colours, no ember)", () => {
  // glassworks.dev src/app/globals.css: --sky #38bdf8, --violet #a78bfa.
  const sky = hue("#38bdf8"), violet = hue("#a78bfa");
  assert.deepEqual([sky, violet], [198.4, 255.1]);
  assert.equal(S.skyToViolet(0), sky);
  for (const r of [0.25, 0.5, 0.999, 0.99999]) {
    const h = S.skyToViolet(r);
    assert.ok(h >= sky && h <= violet, `${r} -> ${h}`);
  }
});

test("non-ASCII lines split on bytes, never inside a character, and still fit 1023 bytes", () => {
  const text = JSON.stringify({ names: Array.from({ length: 200 }, (_, i) => `Küche ${i} 🌡 Wohnzimmer`) });
  assert.ok(text.length < 7000 && Buffer.byteLength(text) > text.length);   // multi-byte
  const lines = S.consoleLines("GWPERF", "k:1", text);
  for (const l of lines) assert.ok(Buffer.byteLength(l) <= 1023, `${Buffer.byteLength(l)} bytes`);
  const chunks = lines.map((l) => l.replace(/^GWPERF\+ k:1 \d+\/\d+ /, ""));
  for (const c of chunks) assert.ok(!c.includes("�"), "a character was cut");
  assert.equal(chunks.join(""), text);
});

// ---- "usable" (F1): each clause has a test that fails without it

function usableAfter(frames, headCards = 2) {
  let st = { last: "", stable: 0, done: false };
  for (const f of frames) {
    st = S.usableStep(f, st, headCards);
    if (st.done) return true;
  }
  return false;
}
const drawn = (top) => ({ rendered: true, top });
const ok = { launch: false, viewIndex: 2, wantIndex: 2, head: [{ rendered: true }, { rendered: true }], onScreen: [drawn(0), drawn(120)] };

test("usable: two frames in a row with everything drawn and nothing moving", () => {
  assert.equal(usableAfter([ok]), false);                 // one frame isn't enough
  assert.equal(usableAfter([ok, ok]), true);
});

test("usable: not while HA's launch screen is up", () => {
  const f = { ...ok, launch: true };
  assert.equal(usableAfter([f, f, f]), false);
});

test("usable: not before hui-root shows the view that was asked for", () => {
  const f = { ...ok, viewIndex: 1 };
  assert.equal(usableAfter([f, f, f]), false);
});

test("usable: not while a head card is missing or not drawn, even if every card on screen is", () => {
  const missing = { ...ok, head: [{ rendered: true }] };
  assert.equal(usableAfter([missing, missing, missing]), false);
  const blank = { ...ok, head: [{ rendered: true }, { rendered: false }] };
  assert.equal(usableAfter([blank, blank, blank]), false);
});

test("usable: not while a card on the screen isn't drawn, or there are none", () => {
  const blank = { ...ok, onScreen: [drawn(0), { rendered: false, top: 120 }] };
  assert.equal(usableAfter([blank, blank, blank]), false);
  const none = { ...ok, onScreen: [] };
  assert.equal(usableAfter([none, none, none]), false);
});

test("usable: not while the layout moves", () => {
  const moved = { ...ok, onScreen: [drawn(0), drawn(160)] };
  assert.equal(usableAfter([ok, moved, ok, moved]), false);
  const more = { ...ok, onScreen: [drawn(0), drawn(120), drawn(240)] };
  assert.equal(usableAfter([ok, more, more]), true);      // stable again from the second `more`
});

test("free: every probe within 50 ms for the whole window, from when the stretch began", () => {
  // A long probe (80 ms), a short one that starts a stretch, a long one that ends it, then short
  // probes of 40 ms from 305 on: free from 305, done once 500 ms of them have run.
  const probes = [[0, 80], [80, 85], [85, 300], [300, 305]];
  for (let t = 305; t < 900; t += 40) probes.push([t, t + 40]);
  let st = { start: null, done: false };
  const seen = [];
  for (const [p, r] of probes) {
    st = S.freeStep(p, r, st.start, 500);
    seen.push(st.start);
    if (st.done) break;
  }
  assert.deepEqual(seen.slice(0, 5), [null, 85, null, 305, 305]);
  assert.equal(st.done, true);
  assert.equal(st.start, 305);
  assert.ok(probes.findIndex(([, r]) => r - 305 >= 500) === seen.length - 1);   // done at the first probe 500 ms on
  assert.equal(S.freeStep(0, 51, 0, 1).done, false);       // a probe over 50 ms is never free
});

// ---- the camera streams' HLS fetches (smoke-cam1): where a late segment comes from

test("hlsFetches: segments and playlists apart, queueing, the longest gap per stream", () => {
  const e = (path, start, req, first, end, size = 0) =>
    ({ name: `http://127.0.0.1:8089${path}`, startTime: start, fetchStart: start, requestStart: req, responseStart: first, responseEnd: end, transferSize: size });
  const out = S.hlsFetches([
    e("/api/hls/clarity000001/segment/3.m4s", 0, 5, 20, 40, 2048),
    e("/api/hls/clarity000001/segment/4.m4s", 1000, 1900, 1910, 1950, 2048),   // waited 900 ms for a connection
    e("/api/hls/clarity000002/segment/9.m4s", 500, 501, 510, 520, 1024),
    e("/api/hls/clarity000001/playlist.m3u8", 900, 901, 905, 906, 300),
    e("/api/websocket", 0, 1, 2, 3),                                            // not a stream's
  ]);
  assert.equal(out.streams, 2);
  assert.equal(out.segment.n, 3);
  assert.equal(out.playlist.n, 1);
  assert.deepEqual(out.segment.queued_ms, { median: 5, p95: 900, max: 900 });
  assert.equal(out.segment.arrival_gap_max_ms, 1910);   // stream 1: 40 -> 1950; stream 2 has one segment
  assert.equal(out.segment.kb, 5);
  // requestStart 0 (no detailed timing): not counted as 0 ms of queueing.
  assert.equal(S.hlsFetches([e("/api/hls/a/segment/1.m4s", 0, 0, 0, 10)]).segment.queued_ms, null);
});

// ---- a card made of cards (#174's grid of camera sub-streams): drawn when it and every card in it is

function el({ height = 0, shadow = null } = {}) {
  return { offsetHeight: height, shadowRoot: shadow, firstElementChild: null };
}
function root(children) {   // a shadow root holding these elements
  return {
    querySelectorAll: (sel) => children.filter((c) => c.tag === sel),
    querySelector: (sel) => children.find((c) => c.tag === sel) || null,
  };
}
function card(inner) { return { tag: "hui-card", firstElementChild: inner }; }
function plain(drawn) { return card(el({ height: 50, shadow: root([{ tag: "ha-card", offsetHeight: drawn ? 40 : 0 }]) })); }
function grid(height, kids) { return card(el({ height, shadow: root(kids) })); }

test("cardRendered: a card is drawn when its ha-card is laid out", () => {
  assert.equal(S.cardRendered(plain(true)), true);
  assert.equal(S.cardRendered(plain(false)), false);
  assert.equal(S.cardRendered(card(el({ height: 50 }))), false);           // no shadow root yet
  assert.equal(S.cardRendered(card(null)), false);
});

test("cardRendered: a card of cards needs itself laid out and every card in it drawn", () => {
  assert.equal(S.cardRendered(grid(120, [plain(true), plain(true), plain(true)])), true);
  assert.equal(S.cardRendered(grid(120, [plain(true), plain(false), plain(true)])), false);   // one not drawn
  assert.equal(S.cardRendered(grid(0, [plain(true), plain(true)])), false);                   // the grid not laid out
  assert.equal(S.cardRendered(grid(120, [grid(60, [plain(true)]), plain(true)])), true);       // nested grids
  assert.equal(S.cardRendered(grid(120, [grid(60, [plain(false)])])), false);
});

// ---- a stream's gaps (#174), and presentedFrames as a cross-check on the stalls (#182's verifier)

test("videoGaps: the longest gap and the stalls, the window's edges included", () => {
  const times = [100, 166, 233, 1300, 1366];                 // a 1067 ms gap between 233 and 1300
  const g = S.videoGaps(times, null, 0, 1500);
  assert.equal(g.max_gap_ms, 1067);
  assert.equal(g.stall_total_ms, 1067);
  assert.equal(g.stall_presented, null);                       // without rVFC's counts, no cross-check
  assert.equal(S.videoGaps([50, 900], null, 0, 1000).stall_total_ms, 850);   // the gap from 50 to 900
});

test("videoGaps: frames presented inside a stall say the callbacks stalled, not the stream", () => {
  const times = [100, 166, 233, 1300, 1366];
  // The compositor went on: 16 frames presented between the callbacks at 233 and 1300.
  assert.equal(S.videoGaps(times, [10, 11, 12, 28, 29], 0, 1500).stall_presented, 15);
  // The stream really stopped: presentedFrames moved by one.
  assert.equal(S.videoGaps(times, [10, 11, 12, 13, 14], 0, 1500).stall_presented, 0);
  // The graded numbers don't change with the cross-check.
  assert.equal(S.videoGaps(times, [10, 11, 12, 28, 29], 0, 1500).stall_total_ms, 1067);
});

// ---- a WebRTC camera's receiver counts (#202): getStats samples over the camera window, every receiver

const rx = (id, ssrc, n, extra = {}) => ({ id, ssrc, type: "inbound-rtp", kind: "video", framesReceived: n + 1, framesDecoded: n,
                                           framesDropped: Math.floor(n / 50), freezeCount: Math.floor(n / 100), ...extra });
const at = (t, ...pcs) => ({ t, pcs: pcs.map(([pc, reports]) => ({ pc, reports })) });

test("webrtcWindow: one receiver over the window, its decoder, codec and candidate pair", () => {
  const end = [
    rx("IT1", 7, 128, { codecId: "C1", jitterBufferDelay: 7, jitterBufferEmittedCount: 129, freezeCount: 1, totalFreezesDuration: 0.4,
                        decoderImplementation: "ExternalDecoder", powerEfficientDecoder: true }),
    { id: "IA1", type: "inbound-rtp", kind: "audio", framesDecoded: 999 },
    { id: "C1", type: "codec", mimeType: "video/H264", sdpFmtpLine: "packetization-mode=1;profile-level-id=42e01f" },
    { id: "T1", type: "transport", selectedCandidatePairId: "P1" },
    { id: "P1", type: "candidate-pair", localCandidateId: "L1", state: "succeeded" },
    { id: "L1", type: "local-candidate", candidateType: "relay", relayProtocol: "tcp", protocol: "udp" },
  ];
  const w = S.webrtcWindow([at(0, ["a", [rx("IT1", 7, 8, { jitterBufferDelay: 1, jitterBufferEmittedCount: 9, freezeCount: 0, totalFreezesDuration: 0 })]]),
                            at(8000, ["a", end])]);
  assert.deepEqual([w.frames_received, w.frames_decoded, w.frames_dropped, w.freezes, w.freeze_s], [120, 120, 2, 1, 0.4]);
  assert.equal(w.jitter_buffer_ms, 50);                    // 6 s over 120 frames
  assert.deepEqual([w.decoder, w.power_efficient, w.codec, w.sessions, w.receivers, w.no_video_ms],
                   ["ExternalDecoder", true, "video/H264", 1, 1, 0]);
  assert.deepEqual(w.candidate, { local: "relay", relay: "tcp", protocol: "udp" });
  // Fields an engine leaves out: null, never 0.
  const bare = S.webrtcWindow([at(0, ["a", [{ id: "I", type: "inbound-rtp", mediaType: "video", framesDecoded: 5 }]]),
                               at(1000, ["a", [{ id: "I", type: "inbound-rtp", mediaType: "video", framesDecoded: 20 }]])]);
  assert.deepEqual([bare.frames_decoded, bare.freezes, bare.decoder, bare.power_efficient, bare.candidate], [15, null, null, null, null]);
  assert.equal(S.webrtcWindow([]), null);
  assert.deepEqual(S.webrtcWindow([at(0, ["a", [{ id: "A", type: "inbound-rtp", kind: "audio" }]])]), { inbound: false, sessions: 0, receivers: 0 });
});

test("webrtcWindow: a second session mid-window counts from 0, and two receivers are never subtracted", () => {
  // The S1's heavy view (smoke3): the first connection's ICE failed, HA's player made a new session;
  // in Gecko the new receiver's stats can even reuse the old id. The old diff read -189 frames.
  const w = S.webrtcWindow([
    at(0, ["pc1", [rx("IT01V", 11, 300)]]),
    at(1000, ["pc1", [rx("IT01V", 11, 315)]]),
    at(2000, ["pc1", [rx("IT01V", 11, 315)]]),          // ICE failed: nothing decoded
    at(3000),                                          // no connection carries the video
    at(4000, ["pc2", [rx("IT01V", 22, 6)]]),           // the new session, same stats id, from 0
    at(5000, ["pc2", [rx("IT01V", 22, 21)]]),
  ]);
  assert.equal(w.frames_decoded, 15 + 21);
  assert.equal(w.sessions, 2);
  assert.equal(w.receivers, 2);
  assert.equal(w.no_video_ms, 2000);                   // 1 to 2 s and 2 to 3 s; 3 to 4 s decoded 6
  // The same connection renegotiated (restartIce): same key, counters back to low values.
  const reneg = S.webrtcWindow([at(0, ["pc1", [rx("IT01V", 11, 300)]]), at(1000, ["pc1", [rx("IT01V", 11, 330)]]),
                                at(2000, ["pc1", [rx("IT01V", 11, 12)]])]);
  assert.deepEqual([reneg.frames_decoded, reneg.sessions], [30 + 12, 1]);
});

test("webrtcWindow: a receiver gone by the window's end keeps what it counted", () => {
  const w = S.webrtcWindow([at(0, ["pc1", [rx("IT1", 1, 10)]]), at(1000, ["pc1", [rx("IT1", 1, 25)]]), at(2000), at(3000)]);
  assert.deepEqual([w.inbound, w.frames_decoded, w.no_video_ms], [true, 15, 2000]);
});

test("webrtcWindow: no count is ever negative, whatever the receivers do", () => {
  let seed = 7;
  const rnd = (n) => { seed = (seed * 1103515245 + 12345) % 2147483648; return seed % n; };
  for (let trial = 0; trial < 200; trial++) {
    const samples = [];
    for (let i = 0; i < 12; i++) {
      const pcs = [];
      for (const pc of ["pc1", "pc2", "pc3"]) if (rnd(3)) pcs.push([pc, [rx(rnd(2) ? "X" : "Y", rnd(3), rnd(500))]]);
      samples.push(at(i * 1000, ...pcs));
    }
    const w = S.webrtcWindow(samples);
    for (const k of ["frames_received", "frames_decoded", "frames_dropped", "freezes", "no_video_ms"]) {
      assert.ok(w[k] === null || w[k] === undefined || w[k] >= 0, `${k} ${w[k]} in trial ${trial}`);
    }
  }
});

// ---- frames shown (#202's verifier): Gecko's getVideoPlaybackQuality reads 0 for a MediaStream video

test("shownFrames: WebRTC's own counts first; a quality that reads 0 while frames came is not reported", () => {
  const gecko = { quality: { decoded: 0, dropped: 0 }, callbacks: 70, rvfc: true };
  // GeckoView with the receiver's counts: frames decoded (its dropped ones never were), never the zeroed quality.
  assert.deepEqual(S.shownFrames({ ...gecko, webrtc: { frames_decoded: 75, frames_dropped: 2 } }), { frames: 75, source: "webrtc" });
  // Without them: the 0 is "not reported", and rVFC's callbacks count instead.
  assert.deepEqual(S.shownFrames({ ...gecko, webrtc: null }), { frames: 70, source: "rvfc" });
  assert.deepEqual(S.shownFrames({ ...gecko, webrtc: { inbound: false } }), { frames: 70, source: "rvfc" });
  // The S1's heavy, smoke 4: 1090 decoded and 690 dropped are 1090 shown, not 400.
  assert.deepEqual(S.shownFrames({ quality: null, webrtc: { frames_decoded: 1090, frames_dropped: 690 }, callbacks: 0, rvfc: true }),
                   { frames: 1090, source: "webrtc" });
  // HLS: the decoder's count, as before; a real 0 (nothing came either) stays 0, never rVFC's.
  assert.deepEqual(S.shownFrames({ quality: { decoded: 77, dropped: 1 }, webrtc: null, callbacks: 60, rvfc: true }), { frames: 76, source: "quality" });
  assert.deepEqual(S.shownFrames({ quality: { decoded: 0, dropped: 0 }, webrtc: null, callbacks: 0, rvfc: true }), { frames: 0, source: "quality" });
  assert.deepEqual(S.shownFrames({ quality: null, webrtc: null, callbacks: 0, rvfc: false }), { frames: null, source: "none" });
  // More dropped than decoded (a stream that hardly decoded): the decoded ones, never fewer than 0.
  assert.deepEqual(S.shownFrames({ quality: null, webrtc: { frames_decoded: 10, frames_dropped: 40 }, callbacks: 3, rvfc: true }),
                   { frames: 10, source: "webrtc" });
});

// ---- protocol 8 (#202, s1rtc4): a WebRTC camera's gaps and stalls are the receiver's own

const steady = (t, n, freezes = 0, frozen = 0, extra = {}) =>
  at(t, ["pc1", [{ id: "IT1", ssrc: 1, type: "inbound-rtp", kind: "video", framesDecoded: n, freezeCount: freezes,
                   totalFreezesDuration: frozen, ...extra }]]);

test("webrtcWindow: steady decoding with no freeze has no stall, and its longest gap is the freeze rule's bound", () => {
  // 30 s at 15 fps, sampled each second.
  const w = S.webrtcWindow(Array.from({ length: 31 }, (_, k) => steady(k * 1000, 15 * k)));
  assert.equal(w.stall_ms, 0);
  assert.equal(w.max_gap_bound, true);
  assert.equal(w.max_gap_ms, 216.67);              // max(3 x 66.7, 66.7 + 150): every gap was under it
  assert.equal(w.span_ms, 30000);
});

test("webrtcWindow: a freeze is a stall at its full length, and the longest gap", () => {
  const smp = [steady(0, 0), steady(1000, 15), steady(2000, 25, 1, 0.8), steady(3000, 40, 1, 0.8)];
  const w = S.webrtcWindow(smp);
  assert.equal(w.stall_ms, 800);
  assert.equal(w.max_gap_ms, 800);
  assert.equal(w.max_gap_bound, false);
  // A pause (the stream inactive) counts the same way.
  const p = S.webrtcWindow([steady(0, 0, 0, 0, { pauseCount: 0, totalPausesDuration: 0 }),
                            steady(1000, 5, 0, 0, { pauseCount: 1, totalPausesDuration: 0.6 })]);
  assert.equal(p.stall_ms, 600);
});

test("webrtcWindow: time with nothing decoded is a stall, and a freeze ending it isn't counted twice", () => {
  // Nothing from 1 s to 3 s, then the first frame ends a 2.2 s freeze.
  const w = S.webrtcWindow([steady(0, 0), steady(1000, 15), steady(2000, 15), steady(3000, 15), steady(4000, 30, 1, 2.2)]);
  assert.equal(w.no_video_ms, 2000);
  assert.equal(w.stall_ms, 2200);                  // 2000 with nothing, and the 200 ms of the freeze before them
  assert.equal(w.max_gap_ms, 2200);
});

test("s1rtc4's heavy: frame callbacks starved by a busy page, the receiver decoding steadily: graded as playing", async () => {
  // The page's frame callbacks: one every 1.2 s for 147 s (127 of them, as on the S1), while the
  // compositor presented every frame (presentedFrames moved by 18 each time) ...
  const times = Array.from({ length: 123 }, (_, k) => 1000 + k * 1200), pfs = times.map((_, k) => 18 * k);
  const cb = S.videoGaps(times, pfs, 0, 147500);
  assert.ok(cb.stall_total_ms > 140000, "the callbacks alone read as a 2-minute stall");
  assert.ok(cb.stall_presented > 2000, "but the compositor presented frames inside it");
  // ... and the receiver decoded 15 a second, with 2 freezes, 0.49 s in all (s1rtc4 run 2, camera 0).
  const smp = Array.from({ length: 31 }, (_, k) => steady(k * 1000, 15 * k, k >= 20 ? 2 : k >= 10 ? 1 : 0, k >= 20 ? 0.49 : k >= 10 ? 0.25 : 0));
  const w = S.webrtcWindow(smp);
  assert.equal(w.stall_ms, 490);
  assert.equal(w.max_gap_ms, 250);
  const shown = S.shownFrames({ quality: { decoded: 0, dropped: 0 }, webrtc: w, callbacks: times.length, rvfc: true });
  assert.equal(shown.source, "webrtc");
  // The camera bars (rubric.json camera_levels): playing, not stalled.
  const run = { first_frame_ms: 2281, shown_pct: Math.min(100, (100 * shown.frames) / (15 * w.span_ms / 1000)),
                max_gap_ms: w.max_gap_ms, stall_total_ms: w.stall_ms };
  const G = await import("../grade.ts");
  assert.notEqual(G.cameraLevel(run, rubric), rubric.grade.below);
  assert.equal(G.cameraLevel(Object.assign({}, run, { max_gap_ms: cb.max_gap_ms, stall_total_ms: cb.stall_total_ms }), rubric),
               rubric.grade.below, "graded on the callbacks it would have failed");
});

test("webrtcWindow: two samples a moment apart (the window's end) aren't a gap", () => {
  const w = S.webrtcWindow([steady(0, 0), steady(1000, 15), steady(1000.4, 15)]);
  assert.equal(w.stall_ms, 0);
  assert.equal(w.max_gap_bound, true);
});

test("pacedSleep: a wait ends on the first frame past its time when the timers are held back", async () => {
  // s1rtc4's heavy: the page's timers queued behind the frontend's work, its frames kept coming.
  let t = 0;
  const frames = [];
  const env = { now: () => t, setTimeout: () => {}, requestAnimationFrame: (f) => frames.push(f) };
  let done = false;
  S.pacedSleep(1000, env).then(() => { done = true; });
  for (let k = 0; k < 8 && !done; k++) {         // a frame every 200 ms; the timer never fires
    t += 200;
    frames.splice(0).forEach((f) => f());
    await Promise.resolve();
  }
  assert.equal(done, true);
  assert.equal(t, 1000);
  // No frames (a hidden page): the timer ends it.
  let fired = null;
  const quiet = { now: () => 0, setTimeout: (f, ms) => { fired = ms; f(); }, requestAnimationFrame: () => {} };
  await S.pacedSleep(500, quiet);
  assert.equal(fired, 500);
});

// ---- #205's verifier: freezes and pauses, late answers, receivers without freeze counts

test("webrtcWindow: one outage reported as both a freeze and a pause counts once", () => {
  const w = S.webrtcWindow([steady(0, 0, 0, 0, { pauseCount: 0, totalPausesDuration: 0 }),
                            steady(1000, 15, 0, 0, { pauseCount: 0, totalPausesDuration: 0 }),
                            steady(3000, 30, 1, 2.0, { pauseCount: 1, totalPausesDuration: 2.0 })]);
  assert.equal(w.stall_ms, 2000);                  // was 4000: the sum of the two counters
  assert.equal(w.max_gap_ms, 2000);
  assert.equal(w.gaps, 1);
  // Two receivers' outages still add up.
  const two = (t, n, f, fd) => at(t, ["pc1", [
    { id: "A", ssrc: 1, type: "inbound-rtp", kind: "video", framesDecoded: n, freezeCount: f, totalFreezesDuration: fd },
    { id: "B", ssrc: 2, type: "inbound-rtp", kind: "video", framesDecoded: n, freezeCount: f, totalFreezesDuration: fd }]]);
  assert.equal(S.webrtcWindow([two(0, 0, 0, 0), two(1000, 15, 1, 0.5)]).stall_ms, 1000);
});

test("webrtcWindow: intervals run on the reports' own timestamps, so a late answer counts nothing past them", () => {
  // Asked at 0 and 1000 ms; the second answer came late, but its counts were taken at 1000 ms
  // (Gecko reads them on its call thread). The ask times say so, and so do the reports.
  const stamped = (t, ts, n) => at(t, ["pc1", [{ id: "IT1", ssrc: 1, type: "inbound-rtp", kind: "video", framesDecoded: n,
                                                  freezeCount: 0, totalFreezesDuration: 0, timestamp: ts }]]);
  const w = S.webrtcWindow([stamped(0, 5_000_000, 0), stamped(1000, 5_002_000, 30)]);
  assert.equal(w.clock, "stats");
  assert.equal(w.span_ms, 2000);                   // the reports' span, not the asks'
  const shown = S.shownFrames({ quality: null, webrtc: w, callbacks: 0, rvfc: true });
  assert.equal(Math.round((100 * shown.frames) / (15 * w.span_ms / 1000)), 100);   // 30 frames in 2 s at 15 fps
  // Without timestamps on every sample: the ask times.
  assert.equal(S.webrtcWindow([steady(0, 0), steady(1000, 15)]).clock, "asked");
});

test("webrtcWindow: a receiver without freeze counts has stalls n/a, not 0", () => {
  const bare = (t, n) => at(t, ["pc1", [{ id: "IT1", ssrc: 1, type: "inbound-rtp", kind: "video", framesDecoded: n }]]);
  const w = S.webrtcWindow([bare(0, 0), bare(1000, 15), bare(2000, 30)]);
  assert.equal(w.stalls_reported, false);
  assert.equal(w.stall_ms, null);
  assert.equal(w.max_gap_ms, null);
  assert.equal(w.max_gap_bound, false);
});

// ---- rubric 2 (Clarity v2): the main thread's blocking from the first screen drawn to usable

test("frameBlocking: each frame interval past 50 ms counts, as TBT counts a long task's", () => {
  // Drawn at 1000, usable at 1480: frames 16 ms apart, but one 300 ms late (250 blocking) and one
  // 120 ms late (70 blocking).
  const b = S.frameBlocking([1016, 1032, 1332, 1348, 1468], 1000, 1480);
  assert.deepEqual(b, { blocking_ms: 320, long_frames: 2, longest_ms: 300 });
  // Short frames only: none.
  assert.equal(S.frameBlocking([1016.7, 1033.4, 1050.1], 1000, 1060).blocking_ms, 0);
  // The edges count: nothing drawn between draw and usable for 400 ms is 350 ms of blocking.
  assert.equal(S.frameBlocking([], 1000, 1400).blocking_ms, 350);
  assert.equal(S.frameBlocking([1], null, 2), null);
  assert.equal(S.frameBlocking([1], 1, null), null);
  // Free in the frame it was drawn (a zero window): no blocking, and frames outside it don't count.
  assert.deepEqual(S.frameBlocking([900, 1100], 1000, 1000), { blocking_ms: 0, long_frames: 0, longest_ms: 0 });
  // Free before the draw (clocks crossed): no window to measure, not 0.
  assert.equal(S.frameBlocking([1016], 1000, 999), null);
  // Exactly 50 ms isn't long (TBT counts past 50); 50.5 ms is, by 0.5.
  assert.equal(S.frameBlocking([], 1000, 1050).long_frames, 0);
  assert.deepEqual(S.frameBlocking([], 1000, 1050.5), { blocking_ms: 0.5, long_frames: 1, longest_ms: 50.5 });
});

// ---- Clarity v3 (#211): HA's more-info dialog, against a fake dialog's events and frames

// A fake more-info dialog, frame by frame (60 Hz from t0 = 1000): HA says `opened` before frame
// `openedAt`, `after-show` before frame `shownAt`, the graph is drawn from frame `graphAt` (null: it
// has none; Infinity: never). Returns dialogStep's state after each frame, as the harness's loop runs.
function fakeDialog({ openedAt, shownAt, graphAt, frames = 60, every = 1000 / 60, slow = {} }) {
  let st = { opened: null, shown: null, graph: null, settled: null, done: false }, t = 1000;
  const stamps = [];
  for (let k = 1; k <= frames && !st.done; k++) {
    t += slow[k] || every;
    stamps.push(t);
    st = S.dialogStep({ opened: k >= openedAt, shown: k >= shownAt,
                        graph: graphAt === null ? null : (st.graph !== null || k >= graphAt) }, t, st);
  }
  return { st, stamps };
}

test("dialogStep: settled at the first frame shown, its graph drawn if it has one", () => {
  // A light: opened in frame 1, its 300 ms sheet done in frame 19, no graph: settled there.
  let { st, stamps } = fakeDialog({ openedAt: 1, shownAt: 19, graphAt: null });
  assert.deepEqual([st.opened, st.shown, st.graph, st.settled, st.done], [stamps[0], stamps[18], null, stamps[18], true]);
  // A sensor whose graph is drawn in frame 3, before the sheet is done: settled when shown.
  ({ st, stamps } = fakeDialog({ openedAt: 1, shownAt: 19, graphAt: 3 }));
  assert.deepEqual([st.graph, st.settled], [stamps[2], stamps[18]]);
  // A slow history graph, drawn in frame 40, after the sheet: settled then.
  ({ st, stamps } = fakeDialog({ openedAt: 1, shownAt: 19, graphAt: 40 }));
  assert.deepEqual([st.shown, st.settled], [stamps[18], stamps[39]]);
  // A graph that never comes: shown, never settled.
  ({ st } = fakeDialog({ openedAt: 1, shownAt: 19, graphAt: Infinity }));
  assert.deepEqual([st.shown !== null, st.settled, st.done], [true, null, false]);
  // Never opened: no mark at all.
  ({ st } = fakeDialog({ openedAt: Infinity, shownAt: Infinity, graphAt: null }));
  assert.deepEqual([st.opened, st.shown, st.settled], [null, null, null]);
  // A mark is never moved by later frames.
  const a = S.dialogStep({ opened: true, shown: false, graph: false }, 5, {});
  const b = S.dialogStep({ opened: true, shown: false, graph: false }, 9, a);
  assert.equal(b.opened, 5);
});

test("dialogTimes: the timing points after the tile's event, the open animation's frames and the close", () => {
  // Built for 50 ms (frames 1 to 3 at 16.7 ms: no `opened` yet), then a 300 ms sheet with one frame
  // 50 ms long in it (two refreshes missed), shown, and closed in 300 ms.
  const slow = { 10: 50 };
  const { st, stamps } = fakeDialog({ openedAt: 4, shownAt: 22, graphAt: 6, slow });
  const t0 = 1000;
  const closeFrames = [3000, 3016.7, 3033.3, 3300];
  const d = S.dialogTimes({ t0, frames: stamps, opened: st.opened, shown: st.shown, graph: st.graph, settled: st.settled,
                            c0: 2990, closed: 3300, closeFrames }, 1000 / 60);
  const r1 = (x) => Math.round(x * 10) / 10;
  assert.equal(d.opened, true);
  assert.equal(d.open_ms, r1(stamps[3] - t0));          // the first frame of the open: the response
  assert.equal(d.shown_ms, r1(stamps[21] - t0));
  assert.equal(d.graph_ms, r1(stamps[5] - t0));
  assert.equal(d.settled_ms, stamps[21] - t0);         // graded: unrounded
  assert.equal(r1(d.settled_ms), d.shown_ms);
  // The animation runs from the frame it started in to the frame it finished in: 18 intervals.
  assert.equal(d.anim.n, 18);
  assert.equal(d.anim_intervals.length, 18);
  assert.equal(d.dropped, 2);                            // the 50 ms frame: three refreshes, two missed
  assert.equal(d.anim.max_ms, 50);
  assert.equal(d.longest_frame_ms, 50);
  assert.equal(d.close_ms, 310);
  assert.equal(d.close_longest_ms, 266.7);
});

test("dialogTimes: a dialog that never opened, one whose graph never came, and a frame under way at the event", () => {
  const never = S.dialogTimes({ t0: 0, frames: [16.7, 33.3], opened: null, shown: null, graph: null, settled: null,
                                c0: null, closed: null, closeFrames: [] }, 1000 / 60);
  assert.deepEqual([never.opened, never.open_ms, never.settled_ms, never.close_ms, never.anim.n, never.dropped], [false, null, null, null, 0, 0]);
  const noGraph = S.dialogTimes({ t0: 0, frames: [16.7, 33.3, 50, 66.7], opened: 16.7, shown: 50, graph: null, settled: null,
                                  c0: 100, closed: null, closeFrames: [116.7] }, 1000 / 60);
  assert.deepEqual([noGraph.shown_ms, noGraph.settled_ms, noGraph.close_ms], [50, null, null]);
  assert.equal(noGraph.anim.n, 2);                       // the animation's frames: opened to shown
  // Chrome (2026-11-16): a frame already under way when the event fired reads 0.4 ms before it.
  const early = S.dialogTimes({ t0: 100, frames: [99.6, 116.3], opened: 99.6, shown: 116.3, graph: null, settled: 116.3,
                                c0: null, closed: null, closeFrames: [] }, 1000 / 60);
  assert.equal(early.open_ms, 0);
});

test("dialogTimes: the graded settled time isn't rounded under a bar (#410's CodeRabbit)", () => {
  const d = S.dialogTimes({ t0: 0, frames: [2000.04], opened: 2000.04, shown: 2000.04, graph: null, settled: 2000.04,
                            c0: null, closed: null, closeFrames: [] }, 1000 / 60);
  assert.equal(d.settled_ms, 2000.04);                   // over fluid's 2000 ms; rounded it read 2000
});

test("missedRefreshes: each frame of k refreshes missed k - 1", () => {
  assert.equal(S.missedRefreshes([16.7, 16.6, 33.4, 50, 17.4], 1000 / 60), 3);
  assert.equal(S.missedRefreshes([], 1000 / 60), 0);
});

test("the more-info dialogs are a light, a thermostat and a sensor with its history graph (tiers.json DIALOG)", () => {
  assert.deepEqual(T.DIALOG.entities.map((e) => [e.kind, e.graph]), [["light", false], ["climate", false], ["sensor", true]]);
  // None of them is one the live stream or the taps change, so every view opens the same dialogs.
  const streamed = new Set([...Array(T.HEAD.sensorTiles + T.HEAD.rows).keys()].map((i) => `sensor.clarity_${i}`)
    .concat(["light.clarity_0", "switch.clarity_0", "light.clarity_1", "light.living_room"]));
  for (const e of T.DIALOG.entities) assert.ok(!streamed.has(e.entity), e.entity);
  assert.ok(T.DIALOG.waitMs >= 10000 && T.DIALOG.closeWaitMs > 0 && T.DIALOG.stillMs > 0);
});

// ---- #410: HA done with a view's dialogs before the next view (s1v3a: heavy's opened on light)

test("pendingShows: a dialog HA hasn't shown, by its open or HA's registry ask after its event", () => {
  const fired = [{ entity: "light.clarity_2", t0: 100, opened: true },
                 { entity: "climate.clarity_0", t0: 21000, opened: false },
                 { entity: "sensor.clarity_10", t0: 42000, opened: false }];
  // s1v3a's heavy: the thermostat and the sensor never opened and HA hadn't asked for either.
  assert.deepEqual(S.pendingShows(fired, [{ entity: "light.clarity_2", at: 150 }]), ["climate.clarity_0", "sensor.clarity_10"]);
  // An ask from before the event is an earlier dialog's, not this one's.
  assert.deepEqual(S.pendingShows(fired, [{ entity: "climate.clarity_0", at: 900 }]), ["climate.clarity_0", "sensor.clarity_10"]);
  // HA showed the thermostat late (on light, 82 s on): no longer pending; the sensor still is.
  assert.deepEqual(S.pendingShows(fired, [{ entity: "climate.clarity_0", at: 103000 }]), ["sensor.clarity_10"]);
  // Shown onto a sheet already open: no `opened`, but HA asked, so it isn't pending.
  assert.deepEqual(S.pendingShows(fired, [{ entity: "climate.clarity_0", at: 21001 }, { entity: "sensor.clarity_10", at: 42000 }]), []);
  assert.deepEqual(S.pendingShows([], null), []);
  assert.deepEqual(S.pendingShows(undefined, []), []);
});

test("settleStep: done when nothing is pending, open or in the history; one open is closed; not clean at the limit", () => {
  const idle = { pending: 0, open: false, history: false };
  let st = S.settleStep(idle, 5, { start: 5 }, 1000);
  assert.deepEqual([st.done, st.clean, st.close], [true, true, false]);
  // Each of the three keeps it waiting.
  for (const busy of [{ pending: 1 }, { open: true }, { history: true }]) {
    st = S.settleStep(Object.assign({}, idle, busy), 500, { start: 0 }, 1000);
    assert.deepEqual([st.done, st.clean], [false, false], JSON.stringify(busy));
    assert.equal(st.close, !!busy.open, JSON.stringify(busy));
  }
  // The S1's heavy: a show HA holds past the limit.
  st = S.settleStep({ pending: 2, open: false, history: true }, 1000, { start: 0 }, 1000);
  assert.deepEqual([st.done, st.clean], [true, false]);
  // One open at the limit is done waiting for, and still to be closed (the harness closes, then stops).
  st = S.settleStep({ pending: 0, open: true, history: true }, 1000, { start: 0 }, 1000);
  assert.deepEqual([st.done, st.clean, st.close], [true, false, true]);
  // The start is kept from the first look.
  st = S.settleStep({ pending: 1, open: false, history: false }, 40, {}, 1000);
  assert.equal(st.start, 40);
  st = S.settleStep({ pending: 1, open: false, history: false }, 1040, st, 1000);
  assert.deepEqual([st.done, st.clean], [true, false]);
});

test("the settle's limits are untimed waits within the runner's idle deadline (#410)", () => {
  const D = T.DIALOG, P = T.PHASES;
  assert.ok(D.settleMs >= D.waitMs && D.beforeMs > 0, JSON.stringify(D));
  // The longest the page can go without a line (perfrun.py STAGE_IDLE_S, 180 s), counted as if none
  // came between: the last dialog's close wait and still, the stream's stop, the view's own settle and
  // the one at the start view, the next view's check, and its navigation to its first line (drawn),
  // allowed 60 s (the S1's slowest, light after heavy in s1v3a, took 11.6 s).
  const navAllowanceMs = 60000;
  const silent = D.closeWaitMs + D.stillMs + P.endStreamWaitMs + 2 * D.settleMs + D.beforeMs + navAllowanceMs;
  assert.ok(silent < 180000, `${silent} ms`);
});

test("dialogEvent: a late show of an earlier dialog, opening while the next one is measured, isn't the next one's (#410's CodeRabbit)", () => {
  const sheetA = { id: "a" }, sheetB = { id: "b" }, empty = { opened: null, shown: null, closed: null, el: null };
  // s1v3a's shape: the thermostat's show, held by HA past its own wait, opens while the sensor is measured.
  let ev = S.dialogEvent(empty, "opened", { el: sheetA, entity: "climate.clarity_0", at: 100 }, "sensor.clarity_10");
  assert.deepEqual(ev, empty);
  ev = S.dialogEvent(ev, "shown", { el: sheetA, entity: "climate.clarity_0", at: 400 }, "sensor.clarity_10");
  ev = S.dialogEvent(ev, "closed", { el: sheetA, entity: "climate.clarity_0", at: 900 }, "sensor.clarity_10");
  assert.deepEqual(ev, empty);
  // The sensor's own dialog: its marks, its element.
  ev = S.dialogEvent(ev, "opened", { el: sheetB, entity: "sensor.clarity_10", at: 1000 }, "sensor.clarity_10");
  ev = S.dialogEvent(ev, "shown", { el: sheetB, entity: "sensor.clarity_10", at: 1300 }, "sensor.clarity_10");
  // A second opening doesn't move the first mark, nor another element's show or close count.
  ev = S.dialogEvent(ev, "opened", { el: sheetB, entity: "sensor.clarity_10", at: 1100 }, "sensor.clarity_10");
  ev = S.dialogEvent(ev, "closed", { el: sheetA, entity: "sensor.clarity_10", at: 1400 }, "sensor.clarity_10");
  assert.deepEqual(ev, { opened: 1000, shown: 1300, closed: null, el: sheetB });
  ev = S.dialogEvent(ev, "closed", { el: sheetB, entity: "sensor.clarity_10", at: 2000 }, "sensor.clarity_10");
  assert.equal(ev.closed, 2000);
  // A show or close before this dialog's own `opened` isn't its; nor one from no element.
  assert.deepEqual(S.dialogEvent(empty, "shown", { el: sheetB, entity: "sensor.clarity_10", at: 5 }, "sensor.clarity_10"), empty);
  assert.deepEqual(S.dialogEvent(empty, "opened", null, "sensor.clarity_10"), empty);
});

test("carriedShows: a view refused for a dialog HA hasn't shown carries it to the next check, for one wait and one settle (#410's CodeRabbit)", () => {
  const D = T.DIALOG, keep = D.waitMs + D.settleMs;
  const fired = [{ entity: "light.clarity_2", t0: 0, opened: true },
                 { entity: "climate.clarity_0", t0: 21000, opened: false },
                 { entity: "sensor.clarity_10", t0: 42000, opened: false }];
  // HA was done: nothing carried.
  assert.deepEqual(S.carriedShows(fired, [], 150000, true, keep), []);
  // Not done, the thermostat shown since (HA asked for it): only the sensor carried, to now + keep.
  const carried = S.carriedShows(fired, [{ entity: "climate.clarity_0", at: 140000 }], 150000, false, keep);
  assert.deepEqual(carried.map((f) => [f.entity, f.expires]), [["sensor.clarity_10", 150000 + keep]]);
  // The next view's check waits for it while it lasts...
  assert.deepEqual(S.pendingShows(carried, [], 150000 + keep - 1), ["sensor.clarity_10"]);
  // ...and catches it if HA shows it late, during the next view's check.
  assert.deepEqual(S.pendingShows(carried, [{ entity: "sensor.clarity_10", at: 160000 }], 165000), []);
  // Carried again by another refused view: its expiry stays the first one's, so it ends.
  const again = S.carriedShows(carried, [], 170000, false, keep);
  assert.equal(again[0].expires, 150000 + keep);
  // Once it has expired, a show HA never makes poisons no later view.
  assert.deepEqual(S.pendingShows(again, [], 150000 + keep + 1), []);
  assert.deepEqual(S.carriedShows(again, [], 150000 + keep + 1, false, keep), []);
  // Without a clock, nothing expires (the view's own wait never drops its dialogs).
  assert.deepEqual(S.pendingShows(again, []), ["sensor.clarity_10"]);
});

test("settleLoop: closes one open at the limit before it stops, and counts dialogs, not looks (#410's verifier)", async () => {
  // A fake clock and looks, one per 100 ms.
  const run = async (looks, limitMs) => {
    let t = 0, i = 0, closes = 0;
    const r = await S.settleLoop(() => looks[Math.min(i, looks.length - 1)], () => { closes++; }, limitMs,
                                 () => t, async () => { t += 100; i++; });
    return Object.assign(r, { closes });
  };
  const open = { pending: [], open: true, history: true }, gone = { pending: [], open: false, history: true };
  const idle = { pending: [], open: false, history: false };
  // Open throughout to the limit: asked to close at every look, the last at the limit too; one dialog.
  let r = await run([open], 300);
  assert.deepEqual([r.clean, r.closed, r.closes, r.ms, r.open], [false, 1, 4, 300, true]);
  // Open, closed, opened again (a held show landing), closed, then idle: two dialogs.
  r = await run([open, open, gone, open, gone, idle], 10000);
  assert.deepEqual([r.clean, r.closed, r.closes, r.ms], [true, 2, 3, 500]);
  // Idle at once: clean, nothing closed, no wait.
  r = await run([idle], 10000);
  assert.deepEqual([r.clean, r.closed, r.ms], [true, 0, 0]);
  // A show HA holds to the limit: not clean, its entity said.
  r = await run([{ pending: ["climate.clarity_0"], open: false, history: true }], 200);
  assert.deepEqual([r.clean, r.pending, r.closed], [false, ["climate.clarity_0"], 0]);
});

test("the rounded one-column start hits the gap at fractional pixel ratios", () => {
  const columns = {}, column = { parentElement: columns, classList: { contains: (c) => c === "column" } };
  const layout = { shadowRoot: { getElementById: () => columns,
    elementFromPoint: (x) => x >= 4 && x < 8 ? column : null } };
  for (const dpr of [1, 1.33, 1.5, 1.5625, 2, 2.625, 2.8125]) {
    const x = S.swipeX(480, dpr);
    assert.ok(S.swipeGutter({ elementFromPoint: () => layout }, layout, x / dpr, 408), dpr);
  }
});

test("swipes start in the same masonry gap as Vitro and reject cards and overlays", () => {
  for (const [width, dpr, expected] of [[360, 1, 6], [720, 1, 360], [960, 1.5, 482], [1024, 1, 343], [1280, 1, 640]]) {
    assert.equal(S.swipeX(width, dpr), expected);
  }
  const columns = {}, column = { parentElement: columns, classList: { contains: (c) => c === "column" } };
  let target = column;
  const layout = { shadowRoot: { getElementById: () => columns, elementFromPoint: () => target } };
  const doc = { elementFromPoint: () => layout };
  assert.ok(S.swipeGutter(doc, layout, 343, 510));
  target = { parentElement: column, localName: "hui-card" };
  assert.equal(S.swipeGutter(doc, layout, 343, 510), false);
  target = column;
  assert.equal(S.swipeGutter({ elementFromPoint: () => ({}) }, layout, 343, 510), false);
});

test("a stationary swipe records zero and leaves the next swipe measurable", async () => {
  const src = readFileSync(new URL("../page/harness.js", import.meta.url), "utf8");
  const lines = [];
  const noop = () => {};
  const env = {
    S: { ...S, swipeGutter: () => true }, C: { PHASES: { swipeWaitMs: 0 } }, V: { vsync: 16.67 },
    scrollTo: noop, scrollY: 0, document: { documentElement: { scrollHeight: 1800 } }, performance,
    innerHeight: 600, innerWidth: 1024, devicePixelRatio: 1, frames: {}, log: (o) => lines.push(o),
    addEventListener: noop, removeEventListener: noop, currentView: noop, openDialog: noop, sleep: noop,
  };
  runInNewContext(src.match(/^  async function swipe\(i\) [^]*?^  }/m)[0], env);
  await env.swipe(0);
  env.scrollY = 1200; // A fling left the view at its end despite the reset.
  await env.swipe(1);
  assert.deepEqual(lines.filter((l) => l.t === "step").map((l) => [l.scrolled_px, l.hit_edge]),
    [[0, false], [0, true]]);
});
