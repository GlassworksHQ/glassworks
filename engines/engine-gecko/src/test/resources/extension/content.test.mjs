/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// content.js's "ready" for the connecting screen (#63, round 4 panel run), run under node:test with
// the browser, the DOM, frames and timers stubbed. Run by ContentScriptReadyTest (or by hand:
// CONTENT_JS=engines/engine-gecko/src/main/assets/extension/content.js node --test this file).
// Touches nothing outside this process.
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import vm from "node:vm";

const SOURCE = readFileSync(process.env.CONTENT_JS, "utf8");

/**
 * content.js in a fresh page: [launchScreen] in the body or not, [externalAuth] in the URL or not. [hui]: HA's
 * dashboard is drawn, `hui-root` behind home-assistant's shadow roots, its own shadow root stubbed ([editing]: in edit
 * mode): the styles content.js puts in it are `huiStyles`. [haPanel]: a function giving what partial-panel-resolver
 * shows now (null: nothing yet), in place of [hui].
 */
function page({ launchScreen = true, externalAuth = true, search = null, origin = "https://homeassistant.local", pathname = "/", hass = null, vars = {}, storage = null, frame = false, hui = false, panel = "ha-panel-lovelace", editing = false, clone = (x) => x, sidebar = null, haPanel = undefined, innerHeight = 800, activeElement = null } = {}) {
  const posted = [];
  const timers = [];
  let frames = [];
  let tasks = []; // what runs once a frame is painted (a MessageChannel's messages)
  let busy = false; // a thread with no room for timers or posted messages, as HA's page keeps it ([thread])
  let now = 0;
  let observer = null;
  // HA's launch screen: what its info box holds, by selector ([launchHolds]).
  const launchHolds = {};
  let launch = launchScreen ? { id: "ha-launch-screen", parentNode: {}, querySelector: (sel) => launchHolds[sel] ?? null } : null;
  const domListeners = {};
  const toPage = [];
  const appended = [];
  const events = [];
  const fromApp = [];
  const toBackground = [];
  const winListeners = {};
  // The page's localStorage ([storage]: its items, changed by the test as it goes).
  const items = storage ?? {};
  let storageReads = 0;
  const gets = [];

  // home-assistant > home-assistant-main > ha-panel-lovelace > hui-root, each behind its shadow root.
  const huiStyles = [];
  const huiRoot = {
    querySelector: (sel) => sel.startsWith("style#") ? huiStyles.find((st) => !st.removed && "style#" + st.id === sel) ?? null
      : (editing && /edit-mode/.test(sel) ? {} : null),
    appendChild: (el) => { huiStyles.push(el); },
  };
  const shadowOf = (name, inner) => ({ shadowRoot: { querySelector: (sel) => (sel === name ? inner : null) } });
  const huiElement = { shadowRoot: huiRoot, wrappedJSObject: { hass } };
  // What ha-panel-lovelace shows, by selector: hui-root unless the test puts something else there ([panelHolds]).
  const panelHolds = { "hui-root": huiElement };
  const lovelace = { localName: panel, shadowRoot: { querySelector: (sel) => sel.split(", ").map((s) => panelHolds[s]).find(Boolean) ?? null }, wrappedJSObject: {} };
  // [sidebar]: home-assistant-main's ha-sidebar, beside the panel.
  const main = { shadowRoot: { querySelector: (sel) => (sel.split(", ").includes(panel) ? lovelace : sel === "ha-sidebar" ? sidebar
    : sel === "partial-panel-resolver" ? { lastElementChild: haPanel ? haPanel() : lovelace } : null) } };
  main.dispatchEvent = (event) => events.push(event);
  // What else home-assistant's shadow root holds, by selector (its dialogs).
  const haHolds = { "home-assistant-main": main };
  const haElement = { wrappedJSObject: { hass }, dispatchEvent: (e) => events.push(e), shadowRoot: { querySelector: (sel) => haHolds[sel] ?? null } };

  const window = {
    innerHeight,
    wrappedJSObject: { externalBus: (m) => toPage.push(m), history: { state: null } },
    dispatchEvent: (e) => events.push(e),
    addEventListener: (type, fn) => { (winListeners[type] ||= []).push(fn); },
  };
  window.top = frame ? {} : window;
  const created = [];
  const CSS_PROBE_COLORS = {
    red: "rgb(255, 0, 0)",
    rebeccapurple: "rgb(102, 51, 153)",
    "rgb(255 152 0)": "rgb(255, 152, 0)",
    "hsl(200 50% 50%)": "rgb(64, 149, 191)",
    transparent: "rgba(0, 0, 0, 0)",
  };
  const makeElement = (tag) => {
    let colorVal = "";
    const style = {
      display: "",
      get color() { return colorVal; },
      set color(v) {
        const s = String(v ?? "").trim().toLowerCase();
        if (s === "") { colorVal = ""; return; }
        if (s in CSS_PROBE_COLORS) colorVal = s;
      },
    };
    const el = { tag, style, isConnected: false, removed: false, remove() { this.removed = true; this.isConnected = false; } };
    created.push(el);
    return el;
  };
  const document = {
    activeElement,
    readyState: "loading",
    hidden: false,
    addEventListener: (type, fn) => { (domListeners[type] ||= []).push(fn); },
    getElementById: (id) => (id === "ha-launch-screen" ? launch : null),
    // <home-assistant> with the frontend's hass object, when the test gives one.
    querySelector: (sel) => (sel !== "home-assistant" ? null : hui || haPanel ? haElement : hass ? { wrappedJSObject: { hass }, dispatchEvent: (e) => events.push(e) } : null),
    createElement: makeElement,
    head: null, // document_start: no <head> yet
    documentElement: { appendChild: (el) => { el.isConnected = true; appended.push(el); } },
  };
  const ctx = {
    window, document, console,
    history: {
      pushState: (state, _, path) => { steps.push(path); goTo(path); },
      replaceState: (state, _, path) => { steps[steps.length - 1] = path; goTo(path); },
    },
    location: { origin, pathname, search: search ?? (externalAuth ? "?external_auth=1" : "") },
    URL, URLSearchParams,
    TextEncoder,
    localStorage: {
      get length() { storageReads++; return Object.keys(items).length; },
      key: (i) => Object.keys(items)[i] ?? null,
      getItem: (k) => { gets.push(k); return k in items ? items[k] : null; },
      setItem: (k, v) => { items[k] = String(v); },
      removeItem: (k) => { delete items[k]; },
    },
    CustomEvent: class { constructor(t, o) { this.type = t; Object.assign(this, o); } },
    browser: { runtime: { sendMessage: async (message) => { toBackground.push({ ...message }); return true; }, connectNative: () => ({
      postMessage: (m) => posted.push(JSON.parse(JSON.stringify(m))),
      onMessage: { addListener: (fn) => fromApp.push(fn) },
      onDisconnect: { addListener() {} },
    }) } },
    MutationObserver: class {
      constructor(cb) { this.cb = cb; observer = this; }
      observe() {}
      disconnect() { observer = null; }
    },
    createObjectIn: (target, { defineAs } = {}) => defineAs ? (target[defineAs] = {}) : {},
    exportFunction: (fn, target, opts) => { if (opts?.defineAs) target[opts.defineAs] = fn; return fn; },
    cloneInto: clone,
    setTimeout: (fn, ms = 0) => { timers.push({ at: now + ms, fn }); return timers.length; },
    clearTimeout() {},
    setInterval: () => 0,
    requestAnimationFrame: (fn) => { frames.push(fn); return frames.length; },
    performance: { now: () => now },
    MessageChannel: class {
      constructor() {
        this.port1 = { onmessage: null, close() {} };
        this.port2 = { postMessage: () => tasks.push(() => this.port1.onmessage?.()) };
      }
    },
    // The theme variables Home Assistant puts on the document ([vars], changed by the test as it goes).
    getComputedStyle: (el) => ({
      getPropertyValue: (name) => vars[name] ?? "",
      overflowY: el?.overflowY ?? "visible",
      color: el?.style?.color ? (CSS_PROBE_COLORS[el.style.color] ?? "") : "",
    }),
  };
  // The page's history, by path, and where it is now.
  const steps = [ctx.location.pathname + ctx.location.search];
  const goTo = (path) => {
    const at = new URL(path, origin);
    Object.assign(ctx.location, { pathname: at.pathname, search: at.search, hash: at.hash, href: at.href });
  };
  goTo(steps[0]);
  vm.runInNewContext(SOURCE, ctx);

  return {
    steps, launchHolds, posted, toBackground, toPage, window, appended, created, events, items, gets, huiRoot, huiElement, panelHolds, haHolds, lovelace, document,
    location: ctx.location,
    resize(height) {
      window.innerHeight = height;
      (winListeners.resize || []).forEach((f) => f());
    },
    edit(on) { editing = on; },
    emit(type, detail, source) {
      const path = Array.isArray(source) ? source : [{ localName: source }];
      for (const fn of winListeners[type] || []) fn({ wrappedJSObject: { detail }, composedPath: () => path });
    },
    /** The styles in hui-root's shadow root, not removed. */
    huiStyles: () => huiStyles.filter((st) => !st.removed),
    /** How often the script looked at localStorage. */
    storageReads: () => storageReads,
    storage: () => posted.filter((m) => m.type === "pageStorage").map((m) => JSON.parse(m.json)),
    /** The page goes away (pagehide). */
    pagehide() { (winListeners.pagehide || []).forEach((f) => f()); },
    /** The app sends [m] over the native port. */
    send(m) { fromApp.forEach((f) => f(m)); },
    fire(type, detail) {
      const delivered = [];
      const target = { dispatchEvent(event) {
        let stopped = false;
        event.stopImmediatePropagation = () => { stopped = true; };
        for (const f of winListeners[type] || []) {
          f(event);
          if (stopped) return;
        }
        delivered.push(event.wrappedJSObject.detail);
      } };
      target.dispatchEvent({ wrappedJSObject: { detail }, composedPath: () => [target] });
      return delivered;
    },
    ready: () => posted.filter((m) => m.type === "ready"),
    domContentLoaded() { document.readyState = "interactive"; (domListeners.DOMContentLoaded || []).forEach((f) => f()); },
    /** HA's frontend removes its launch screen. */
    removeLaunchScreen() { launch = null; observer?.cb([]); },
    /** Something the script watches changed on the page. */
    mutated() { observer?.cb([]); },
    /** Home Assistant works on: frames are drawn, and nothing else gets a turn, neither timers nor posted messages. */
    thread(full) { busy = full; },
    /** The panel says its first render is done. */
    panelReady() { (domListeners["hass-panel-ready"] || []).forEach((f) => f()); },
    /** One painted frame: the requestAnimationFrame callbacks queued before it run, [beforePaint], then what waited for it. */
    frame(beforePaint) {
      const due = frames; frames = []; due.forEach((f) => f());
      beforePaint?.();
      now += 16;
      if (busy) return;
      const after = tasks; tasks = []; after.forEach((f) => f());
    },
    /** Time passes: due timers run. */
    advance(ms) {
      now += ms;
      if (busy) return;
      for (;;) {
        const i = timers.findIndex((t) => t.at <= now);
        if (i < 0) break;
        timers.splice(i, 1)[0].fn();
      }
    },
  };
}

test("no ready while Home Assistant's launch screen is up; it says launch", () => {
  const p = page();
  p.domContentLoaded();
  p.advance(5_000);
  p.frame(); p.frame();
  assert.deepEqual(p.ready(), []);
  assert.ok(p.posted.some((m) => m.type === "launch"));
});

test("after the launch screen goes, ready waits for a painted frame, and asks the app for the margin", () => {
  // Round 4: "ready" went out on the DOM change, and the app faded over a frame Gecko hadn't
  // repainted yet, with the white splash still in it.
  const p = page();
  p.domContentLoaded();
  p.removeLaunchScreen();
  p.advance(1_000);
  assert.deepEqual(p.ready(), [], "not before a frame is painted");
  p.frame(() => assert.deepEqual(p.ready(), [], "not as the frame starts: it isn't painted yet"));
  assert.deepEqual(p.ready(), [{ type: "ready", why: "removed", settleMs: 150 }]);
});

test("ready comes with the first painted frame, however busy Home Assistant keeps the page", () => {
  // The Shelly XL: cards on screen after 10 s, "ready" after 18, once the thread had time for a 150 ms timer.
  const p = page();
  p.domContentLoaded();
  p.window.externalApp.externalBus(JSON.stringify({ id: 7, type: "frontend/loaded" }));
  p.removeLaunchScreen();
  p.thread(true);
  p.frame(() => assert.deepEqual(p.ready(), []));
  p.frame();
  assert.deepEqual(p.ready().map((m) => m.why), ["frontend/loaded"], "the next frame says the last one is painted");
});

/** An element with [children], and what its shadow root holds. */
function el(localName, { children = [], shadow = null, height = 0, shown = true } = {}) {
  const find = (nodes, name) => { for (const n of nodes) { if (n.localName === name) return n; const f = find(n.children, name); if (f) return f; } return null; };
  return {
    localName, children, firstElementChild: children[0] ?? null, offsetHeight: height, getClientRects: () => (shown ? [{}] : []),
    querySelector: (sel) => find(children, sel),
    shadowRoot: shadow && { children: shadow, querySelector: (sel) => find(shadow, sel) },
  };
}
/** A dashboard panel whose sections view has [cards]; null: no view yet. */
const dashboard = (cards) => el("ha-panel-home", { shadow: [el("style"), el("hui-root", { shadow: [el("div", { children: cards
  ? [el("hui-view", { children: [el("hui-sections-view", { shadow: [el("div", { children: [
    el("hui-section", { children: [el("hui-grid-section", { shadow: cards })] })] })] })] })] : [] })] })] });
/** A card [height] high; [defined]: its code is here. */
const card = (height, { shown = true, defined = true, name = "hui-tile-card" } = {}) => el("hui-card", { shown, children: [Object.assign(el(name, { height }), { matches: (sel) => sel === ":defined" && defined })] });

test("an empty page is never ready: it waits for the panel, its data and its cards", () => {
  // HA drops its launch screen 5 s into a slow panel's start, drawn or not.
  const blank = {
    "no panel yet": null,
    "HA's spinner": el("hass-loading-screen"),
    "a panel's own spinner": el("ha-panel-lovelace", { shadow: [el("hass-loading-screen")] }),
    "a panel that drew nothing": el("ha-panel-home", { shadow: [el("style")] }),
    "no view": dashboard(null),
    "no cards": dashboard([]),
    "cards with nothing to show": dashboard([card(40), card(0), card(0)]),
    "cards whose code isn't here, in a grid of fixed rows": dashboard([card(40), card(56, { defined: false }), card(56, { defined: false })]),
    "cards without an element": dashboard([el("hui-card"), el("hui-card")]),
    "only cards its conditions hide": dashboard([card(0, { shown: false })]),
  };
  const drawn = [dashboard([card(40), card(120), card(0), card(0, { shown: false }), card(0, { shown: false })]), el("ha-panel-history", { shadow: [el("style"), el("div")] }), el("ha-panel-app")];
  for (const [what, before] of Object.entries(blank)) {
    for (const after of drawn) {
      let shown = before;
      const p = page({ haPanel: () => shown });
      p.domContentLoaded();
      p.removeLaunchScreen();
      for (let i = 0; i < 100; i++) p.frame();
      assert.deepEqual(p.ready(), [], what);
      shown = after;
      p.frame(() => assert.deepEqual(p.ready(), [], what));
      assert.equal(p.ready().length, 1, `${what}, then ${after.localName}`);
    }
  }
});

test("once the panel is ready, cards with nothing to show don't hold the page, and code still to come does", () => {
  const styles = card(0, { name: "kiosk-styles" }); // a custom card that only styles the view
  const late = card(56, { defined: false });
  const missing = card(0, { name: "hui-error-card" }); // HA's stand-in for a custom card, unseen for 2 s
  const cases = [
    [[card(40), styles, styles, styles], true, "one card and three that never show anything"],
    [[card(40), late, late, late], false, "built-in cards whose code is still to come"],
    [[card(40), missing, missing], false, "custom cards whose file is still to come"],
    [[card(40), card(80, { name: "hui-error-card" }), card(80, { name: "hui-error-card" })], true, "a missing file, once HA says so"],
    [[styles, styles], false, "nothing at all to see"],
  ];
  for (const [cards, ready, what] of cases) {
    const p = page({ haPanel: () => dashboard(cards) });
    p.domContentLoaded();
    p.removeLaunchScreen();
    p.panelReady();
    p.frame();
    assert.equal(p.ready().length, ready ? 1 : 0, what);
  }
});

test("a dashboard without cards is ready when it says so, and nothing waits for ever", () => {
  for (const haPanel of [() => dashboard([]), () => el("ha-panel-calendar", { shadow: [el("style")] })]) {
    const p = page({ haPanel });
    p.domContentLoaded();
    p.removeLaunchScreen();
    p.frame();
    assert.deepEqual(p.ready(), []);
    p.panelReady();
    p.frame();
    assert.equal(p.ready().length, 1);
  }
  const p = page({ haPanel: () => dashboard([card(0)]) });
  p.domContentLoaded();
  p.removeLaunchScreen();
  p.panelReady();
  p.frame();
  p.advance(4_900);
  p.frame();
  assert.deepEqual(p.ready(), [], "its cards still have nothing to show");
  p.advance(100);
  p.frame();
  assert.equal(p.ready().length, 1, "5 s: the page as it is");
});

test("the frontend's own frontend/loaded says ready the same way, once", () => {
  const p = page();
  p.domContentLoaded();
  p.window.externalApp.externalBus(JSON.stringify({ id: 7, type: "frontend/loaded" }));
  p.frame(); p.frame(); p.advance(150);
  assert.deepEqual(p.ready().map((m) => m.why), ["frontend/loaded"]);
  p.removeLaunchScreen();
  p.frame(); p.frame(); p.advance(500);
  assert.equal(p.ready().length, 1);
});

test("config/get tells the frontend the app has its own splash screen", () => {
  const p = page();
  p.window.externalApp.externalBus(JSON.stringify({ id: 1, type: "config/get" }));
  p.send({ type: "config", config: {} });
  p.advance(0);
  const reply = p.toPage.find((m) => m.id === 1);
  assert.equal(reply.success, true);
  assert.equal(reply.result.hasSplashscreen, true);
  assert.equal(reply.result.hasSettingsScreen, false); // a wall panel has its own way to them
});

test("config/get waits for the app's settings, but not for long", () => {
  const p = page();
  p.window.externalApp.externalBus(JSON.stringify({ id: 1, type: "config/get" }));
  p.advance(400);
  assert.equal(p.toPage.length, 0);
  p.advance(100);
  assert.deepEqual(p.toPage.map((m) => m.id), [1]);
  p.send({ type: "config", config: {} });
  p.advance(1000);
  assert.equal(p.toPage.length, 1); // answered once
});

test("Glassworks Pocket's settings open from Home Assistant's own row for them", () => {
  const p = page();
  p.send({ type: "config", config: { settingsScreen: true } });
  p.window.externalApp.externalBus(JSON.stringify({ id: 1, type: "config/get" }));
  p.advance(0);
  assert.equal(p.toPage.find((m) => m.id === 1).result.hasSettingsScreen, true);
  p.window.externalApp.externalBus(JSON.stringify({ id: 2, type: "config_screen/show" }));
  assert.equal(p.posted.filter((m) => m.type === "settings").length, 1);
});

test("a start Home Assistant can't finish says so once, and never why", () => {
  const stuck = {
    "ha-init-page": [{ wrappedJSObject: { error: true } }, { wrappedJSObject: { migration: true } }],
    ".ha-launch-screen-actions": [{}],
  };
  for (const [selector, states] of Object.entries(stuck)) {
    for (const state of states) {
      const p = page();
      p.domContentLoaded();
      // A normal start has the same element, still loading.
      p.launchHolds["ha-init-page"] = { wrappedJSObject: { error: false, migration: false } };
      p.advance(5000);
      const failed = () => p.posted.filter((m) => m.type === "startFailed");
      assert.equal(failed().length, 0);
      p.launchHolds[selector] = state;
      p.advance(500);
      p.advance(5000);
      assert.deepEqual(failed(), [{ type: "startFailed" }]);
      // It went on after all: ready as ever.
      p.removeLaunchScreen(); p.frame(); p.frame(); p.advance(150);
      assert.equal(p.ready().length, 1);
    }
  }
});

test("a finished start never says it failed", () => {
  const p = page();
  p.domContentLoaded();
  p.removeLaunchScreen(); p.frame(); p.frame(); p.advance(150);
  p.launchHolds["ha-init-page"] = { wrappedJSObject: { error: true } };
  p.advance(60_000);
  assert.equal(p.posted.filter((m) => m.type === "startFailed").length, 0);
});

test("a page without a launch screen is ready once it has painted", () => {
  const p = page({ launchScreen: false, externalAuth: false });
  p.domContentLoaded();
  assert.deepEqual(p.ready(), []);
  p.frame(); p.frame(); p.advance(150);
  assert.deepEqual(p.ready().map((m) => m.why), ["page"]);
});

test("from the start, HA's launch screen draws at night, and only while it is there", () => {
  // Round 5 panel run: one fully white frame in two cold starts, timing alone can't rule it out.
  const p = page();
  const style = p.appended.find((el) => el.tag === "style" && el.id === "glassworks-launch");
  assert.ok(style, "the style is added at document_start, before anything is drawn");
  const css = style.textContent;
  assert.match(css, /#ha-launch-screen\s*\{[^}]*background:\s*#0a0b0f/);
  // Every selector names the launch screen, so HA's theme is untouched once the frontend removes it.
  const rules = css.split("}").map((r) => r.split("{")).filter((r) => r[0].trim());
  const selectors = rules.flatMap(([sel]) => sel.split(","));
  assert.ok(selectors.length >= 4);
  for (const sel of selectors) assert.match(sel, /ha-launch-screen/, `unscoped rule: ${sel.trim()}`);
  // ... and the style goes with it (verifier d7acb506, F3).
  p.domContentLoaded();
  assert.equal(style.removed, false);
  p.removeLaunchScreen();
  assert.equal(style.removed, true);
});

test("only the logo and the attribution are hidden: a failed start still says why", () => {
  // Verifier d7acb506, F1: HA writes "Could not load Home Assistant…" into the info box, inside the
  // launch screen. Hiding everything in it turned a failed start into a black screen.
  const css = page().appended.find((el) => el.id === "glassworks-launch").textContent;
  const rules = css.split("}").map((r) => r.split("{")).filter((r) => r[0].trim());
  const hidden = rules.filter(([, decl]) => /visibility:\s*hidden|display:\s*none|opacity:\s*0/.test(decl))
    .flatMap(([sel]) => sel.split(",").map((x) => x.trim()));
  assert.deepEqual(hidden.sort(), ["#ha-launch-screen .ha-lockup", "#ha-launch-screen .ohf-logo"]);
  assert.ok(!/#ha-launch-screen \*/.test(css), "no rule for everything inside the launch screen");
  const info = rules.find(([sel]) => /ha-launch-screen-info-box/.test(sel));
  assert.ok(info, "the info box has its own rule");
  assert.match(info[1], /color:\s*#f4f4f5/);
});

test("not on a page opened with ?kiosk=0 or ?edit=1", () => {
  // Verifier d7acb506, F2: like the header and sidebar rules.
  for (const search of ["?kiosk=0", "?edit=1"]) {
    assert.equal(page({ search }).appended.filter((el) => el.id === "glassworks-launch").length, 0, search);
  }
});

test("a page without a launch screen drops the style at once", () => {
  const p = page({ launchScreen: false, externalAuth: false });
  const style = p.appended.find((el) => el.id === "glassworks-launch");
  p.domContentLoaded();
  assert.equal(style.removed, true);
});

test("getExternalAuth failure drops the launch style so HA's error is visible", async () => {
  const p = page();
  const style = p.appended.find((el) => el.id === "glassworks-launch");
  const callbacks = [];
  p.window.wrappedJSObject.externalAuthSetToken = (...args) => callbacks.push(args);
  p.domContentLoaded();
  assert.equal(style.removed, false);

  // A successful reply leaves the launch style in place until the frontend removes #ha-launch-screen.
  p.window.externalApp.getExternalAuth(JSON.stringify({ callback: "externalAuthSetToken", force: false }));
  const okReq = p.posted.find((m) => m.type === "getExternalAuth");
  p.send({ type: "reply", id: okReq.id, success: true, access_token: "tok", expires_in: 1800 });
  await Promise.resolve();
  assert.equal(style.removed, false);
  assert.equal(callbacks.length, 1);
  assert.equal(callbacks[0][0], true);

  // A failed reply drops the launch style immediately so the launch screen isn't left solid dark.
  p.window.externalApp.getExternalAuth(JSON.stringify({ callback: "externalAuthSetToken", force: true }));
  const failReq = p.posted.filter((m) => m.type === "getExternalAuth").at(-1);
  p.send({ type: "reply", id: failReq.id, success: false });
  await Promise.resolve();
  assert.equal(style.removed, true);
  assert.deepEqual(callbacks[1], [false]);
});

test("revealLaunch from the app drops the launch style on fallback", () => {
  const p = page();
  const style = p.appended.find((el) => el.id === "glassworks-launch");
  p.domContentLoaded();
  assert.equal(style.removed, false);
  p.send({ type: "revealLaunch" });
  assert.equal(style.removed, true);
});

test("only one ready, however many signals come", () => {
  const p = page();
  p.domContentLoaded();
  p.window.externalApp.externalBus(JSON.stringify({ id: 7, type: "frontend/loaded" }));
  p.removeLaunchScreen();
  p.window.externalApp.externalBus(JSON.stringify({ id: 8, type: "frontend/loaded" }));
  p.frame(); p.frame(); p.advance(500);
  assert.equal(p.ready().length, 1);
});

test("panel state reaches the page as window.glassworks, and as window.s1kiosk for older dashboards", () => {
  const p = page();
  const state = { presence: true, proximityRaw: 3, lux: 120, screenOn: true, voice: "idle" };
  p.send({ type: "state", state });
  assert.deepEqual(p.window.wrappedJSObject.glassworks, state);
  assert.equal(p.window.wrappedJSObject.s1kiosk, p.window.wrappedJSObject.glassworks, "one object, two names");
  assert.deepEqual(p.events.map((e) => e.type), ["glassworks-state", "s1kiosk-state"]);
  assert.ok(p.events.every((e) => e.detail === p.window.wrappedJSObject.glassworks));
});

test("Pocket hears connection changes only from the top-level dashboard", () => {
  const hass = { connected: true };
  const dashboard = page({ launchScreen: false, hass });
  const frame = page({ launchScreen: false, hass, frame: true });
  const panel = page({ launchScreen: false, hass });
  for (const p of [dashboard, frame]) p.send({ type: "config", config: { watchConnection: true } });
  for (const state of [true, false, false, true]) {
    hass.connected = state;
    for (const p of [dashboard, frame, panel]) p.advance(2000);
  }
  const connections = (p) => p.posted.filter((m) => m.type === "dashboardConnection").map((m) => m.connected);
  assert.deepEqual(connections(dashboard), [true, false, true]);
  assert.deepEqual(connections(frame), []);
  assert.deepEqual(connections(panel), []);
});

test("Home Assistant's dark mode is sent when it is known, and again only when it changes", () => {
  const hass = { themes: { darkMode: true } };
  const p = page({ launchScreen: false, hass });
  const theme = () => p.posted.filter((m) => m.type === "haTheme");
  assert.deepEqual(theme(), [], "nothing before the first check");
  p.advance(2000);
  assert.deepEqual(theme(), [{ type: "haTheme", dark: true }]);
  p.advance(6000);
  assert.equal(theme().length, 1, "the same mode isn't sent again");
  hass.themes.darkMode = false;
  p.advance(2000);
  assert.deepEqual(theme().at(-1), { type: "haTheme", dark: false });
  assert.equal(theme().length, 2);
});

test("no dark mode is sent before the frontend has one", () => {
  const hass = { themes: {} };
  const p = page({ launchScreen: false, hass });
  p.advance(10000);
  assert.deepEqual(p.posted.filter((m) => m.type === "haTheme"), []);
  hass.themes.darkMode = true;
  p.advance(2000);
  assert.deepEqual(p.posted.filter((m) => m.type === "haTheme"), [{ type: "haTheme", dark: true }]);
});

test("Home Assistant's colors are sent as #rrggbb with its mode, and again when they change", () => {
  const hass = { themes: { darkMode: true } };
  const vars = { "--primary-color": " #03A9F4", "--accent-color": "rgb(255, 152, 0)", "--primary-background-color": "#111" };
  const p = page({ launchScreen: false, hass, vars });
  const theme = () => p.posted.filter((m) => m.type === "haTheme");
  p.advance(2000);
  assert.deepEqual(theme(), [{ type: "haTheme", dark: true, primary: "#03a9f4", accent: "#ff9800", background: "#111111", accentChosen: false }]);
  p.advance(4000);
  assert.equal(theme().length, 1);
  vars["--primary-color"] = "rgba(76, 175, 80, 0.9)";
  p.advance(2000);
  assert.equal(theme().at(-1).primary, "#4caf50");
  assert.equal(theme().at(-1).accentChosen, false);
});

test("a theme color is read in every plain form, and nothing else is taken for one", () => {
  const vars = { "--primary-color": "#000000", "--accent-color": "#ff9800", "--primary-background-color": "#111111" };
  const p = page({ launchScreen: false, hass: { themes: { darkMode: true } }, vars });
  const read = (color) => {
    vars["--primary-color"] = color;
    p.advance(2000);
    return p.posted.filter((m) => m.type === "haTheme").at(-1).primary ?? null;
  };
  const colors = {
    "#1aF": "#11aaff", "#4CAF50": "#4caf50", "#4caf50cc": "#4caf50",
    "rgb(76,175,80)": "#4caf50", "rgb( 76 , 175 , 81 )": "#4caf51", "rgb(76 175 82)": "#4caf52", "rgb(76 175 83 / 0.5)": "#4caf53",
    "rgb(76 175 84/50%)": "#4caf54", "rgba(76, 175, 85, .5)": "#4caf55", "RGBA(76,175,86,100%)": "#4caf56", "rgb(0,0,255)": "#0000ff",
  };
  for (const [css, hex] of Object.entries(colors)) assert.equal(read(css), hex, css);
  for (const css of [
    "#4caf5000", "#4caf5", "#4cafx0", "#", "rgba(76, 175, 80, 0)", "rgb(76 175 80 / 0%)", "rgba(76,175,80,0.0)", "rgb(256,0,0)", "rgb(1234,0,0)",
    "rgb(76,175)", "rgb(76,175,)", "rgb(,76,175,80)", "rgb(76,175,80,)", "rgb(76 175 80 /)", "rgb(76/175/80)", "rgb(76 175 80 0.5 / 1)", "rgb(76,175,80,1,1)",
    "rgb(76,175,80) x", "rgb(76,175,80))", "rgb (76,175,80)", "rgb(76,175,80", "rgb(-1,0,0)", "rgb(76,175,80,x)", "rgb()",
  ]) {
    assert.equal(read("#010203"), "#010203");
    assert.equal(read(css), null, css);
  }
});

test("accentChosen distinguishes picked profile accents, custom themes, and recovery/safe mode from untouched stock", () => {
  const vars = { "--primary-color": "#2e9e5b", "--accent-color": "#ff9800", "--primary-background-color": "#111111" };
  const hass = { themes: { darkMode: true, theme: "default", themes: { Partial: { "primary-color": "#2e9e5b" }, Full: { "accent-color": "#7c3aed" }, Mode: { modes: { light: { "accent-color": "#7c3aed" }, dark: {} } } } }, selectedTheme: { primaryColor: "#2e9e5b" } };
  const p = page({ launchScreen: false, hass, vars });
  const last = () => p.posted.filter((m) => m.type === "haTheme").at(-1);

  p.advance(2000);
  assert.equal(last().accentChosen, false, "profile primaryColor alone leaves accent unchosen");

  hass.selectedTheme = { primaryColor: "#2e9e5b", accentColor: "#ff9800" };
  p.advance(2000);
  assert.equal(last().accentChosen, true, "explicitly picked stock orange counts as chosen");

  hass.selectedTheme = {};
  hass.themes.theme = "Partial";
  p.advance(2000);
  assert.equal(last().accentChosen, false, "custom theme without accent-color leaves accent unchosen");

  hass.themes.theme = "Full";
  p.advance(2000);
  assert.equal(last().accentChosen, true, "custom theme defining accent-color counts as chosen");

  hass.themes.theme = "Mode";
  p.advance(2000);
  assert.equal(last().accentChosen, false, "dark mode without accent-color leaves accent unchosen");

  hass.themes.darkMode = false;
  p.advance(2000);
  assert.equal(last().accentChosen, true, "light mode defining accent-color counts as chosen");

  hass.themes.theme = "default";
  hass.config = { recovery_mode: true };
  p.advance(2000);
  assert.equal(last().accentChosen, true, "recovery_mode counts as chosen");
});

test("named and functional CSS colors resolve through one reused probe element and keep accentChosen", () => {
  const vars = { "--primary-color": "#009ac7", "--accent-color": "red", "--primary-background-color": "#111111" };
  const hass = { themes: { darkMode: true, theme: "Crimson", themes: { Crimson: { "accent-color": "red" } } } };
  const p = page({ launchScreen: false, hass, vars });
  const last = () => p.posted.filter((m) => m.type === "haTheme").at(-1);

  p.advance(2000);
  assert.deepEqual(last(), { type: "haTheme", dark: true, primary: "#009ac7", accent: "#ff0000", background: "#111111", accentChosen: true });

  vars["--accent-color"] = "hsl(200 50% 50%)";
  p.advance(2000);
  assert.equal(last().accent, "#4095bf");
  assert.equal(last().accentChosen, true);

  vars["--accent-color"] = "rgb(255 152 0)";
  p.advance(2000);
  assert.equal(last().accent, "#ff9800");
  assert.equal(last().accentChosen, true);

  assert.equal(p.created.filter((el) => el.tag === "span").length, 1, "one probe element reused across checks");
});

test("colors that aren't plain are left out, and a missing accent takes the primary", () => {
  const hass = { themes: { darkMode: false } };
  const p = page({ launchScreen: false, hass, vars: { "--primary-color": "#fafafa", "--primary-background-color": "#ffffff" } });
  p.advance(2000);
  assert.deepEqual(p.posted.filter((m) => m.type === "haTheme").at(-1), { type: "haTheme", dark: false, primary: "#fafafa", accent: "#fafafa", background: "#ffffff", accentChosen: false });
  const q = page({ launchScreen: false, hass, vars: { "--primary-color": "linear-gradient(red, blue)", "--primary-background-color": "#fff" } });
  q.advance(2000);
  assert.deepEqual(q.posted.filter((m) => m.type === "haTheme"), [{ type: "haTheme", dark: false }]);
});


/** The app's config with Vitro on: it asks for the page's storage. */
const VITRO_CONFIG = { type: "config", config: { pageStorage: true } };

test("with Vitro off (no pageStorage in the app's config), localStorage is never read or sent", () => {
  const p = page({ hass: { themes: {} }, storage: { thc_snooze: '{"h_1":99}' } });
  p.advance(20_000);
  p.items.thc_snooze = '{"h_1":100}';
  p.pagehide();
  p.send({ type: "config", config: { hideHeader: false } });
  p.advance(20_000);
  p.pagehide();
  assert.deepEqual(p.storage(), []);
  assert.equal(p.storageReads(), 0, "no 5 s walk over the page's storage either");
});

test("the copy starts when the app's config asks for it, from the reply or a later push", async () => {
  const p = page({ hass: { themes: {} }, storage: { a: "1" } });
  const ask = p.posted.find((m) => m.type === "config");
  p.send({ type: "reply", id: ask.id, config: { pageStorage: true } });
  await new Promise((r) => setImmediate(r)); // the reply's promise settles
  p.advance(5_000);
  assert.deepEqual(p.storage(), [{ a: "1", dockedSidebar: '"always_hidden"', glassworksDockedSidebar: "none", glassworksDockMigrated: "1" }]);
  p.send(VITRO_CONFIG); // a second config doesn't start a second watch
  p.items.a = "2";
  p.advance(5_000);
  assert.equal(p.storage().length, 2);
  // When the page was read: a pick on the panel after that is the later one, whenever the app stores this.
  assert.ok(p.posted.filter((m) => m.type === "pageStorage").every((m) => typeof m.at === "number" && m.at > 0));
});

test("Home Assistant's localStorage is sent without credentials, and again only when it changes", () => {
  const p = page({ hass: { themes: {} }, storage: { thc_snooze: '{"h_1":99}', hassTokens: '{"access_token":"x"}', selectedTheme: '"dark"' } });
  p.send(VITRO_CONFIG);
  p.advance(5_000);
  // The helper's own dockedSidebar is there too: HA's page holds it, so an island sees it as well. So is what HA held
  // before the kiosk hid it (here nothing), which Vitro reads to bring the sidebar back with Hide sidebar off (#2890),
  // and the one-time flag for sidebars hidden before that marker.
  assert.deepEqual(p.storage(), [{ dockedSidebar: '"always_hidden"', glassworksDockedSidebar: "none", glassworksDockMigrated: "1", selectedTheme: '"dark"', thc_snooze: '{"h_1":99}' }]);
  p.advance(5_000);
  assert.equal(p.storage().length, 1, "nothing new: nothing sent");
  p.items.thc_snooze = '{"h_1":99,"h_2":120}';
  p.items.my_card_auth = "secret";
  p.advance(5_000);
  assert.equal(p.storage().length, 2);
  assert.equal(p.storage()[1].thc_snooze, '{"h_1":99,"h_2":120}');
  assert.ok(!("my_card_auth" in p.storage()[1]), "a key that names auth stays in the page");
  assert.ok(!("hassTokens" in p.storage()[1]));
});

test("a change is sent as the page goes away, before the next check", () => {
  const p = page({ hass: { themes: {} }, storage: {} });
  p.send(VITRO_CONFIG);
  p.advance(5_000);
  p.items.thc_kiosk = "1";
  p.pagehide();
  assert.equal(p.storage().at(-1).thc_kiosk, "1");
});

test("storage is never sent from a frame or from a page that isn't Home Assistant", () => {
  const f = page({ hass: { themes: {} }, storage: { a: "1" }, frame: true });
  f.send(VITRO_CONFIG);
  f.advance(20_000);
  f.pagehide();
  assert.deepEqual(f.storage(), []);
  const other = page({ storage: { a: "1" } });
  other.send(VITRO_CONFIG);
  other.advance(20_000);
  assert.deepEqual(other.storage(), []);
});

// ---- the kiosk's header, and a subview's way back (#1001) -------------------------------------------------
// Home Assistant's toolbar is hidden on a kiosk, but a subview keeps it: its back arrow is the only way out where the
// panel has no Back key. hui-root (frontend 20261125.1) marks a subview only by drawing `ha-icon-button-arrow-prev` in
// its `.header`, so the rules are scoped to its top div not holding one. Node has no CSS engine: these read the rules.
const SUBVIEW_ARROW = ":not(:has(.header ha-icon-button-arrow-prev))";
const KIOSK = { type: "config", config: { hideHeader: true } };

/** [css]'s rules as [selector, declarations]. */
const rulesOf = (css) => css.split("}").map((r) => r.split("{")).filter((r) => r[0].trim()).map(([sel, decl]) => [sel.trim(), decl.trim()]);

/** The kiosk's style in hui-root, on a page whose dashboard is drawn. */
function kioskCss(opts = {}) {
  const p = page({ hass: { themes: {} }, hui: true, ...opts });
  p.send(KIOSK);
  return p.huiStyles().filter((st) => st.id === "glassworks-hui").map((st) => st.textContent);
}

test("the kiosk hides HA's header on a view, and keeps a subview's, back arrow and title", () => {
  const [css] = kioskCss();
  assert.ok(css, "the kiosk's style is in hui-root");
  const rules = rulesOf(css);
  // Every rule that hides the header, zeroes its height or takes the view's room for it holds only off a subview.
  const hiding = rules.filter(([sel, decl]) => /\.header\b/.test(sel) && /display:\s*none/.test(decl) && !/action-items/.test(sel)
    || /--header-height:\s*0/.test(decl) || /#view/.test(sel));
  assert.equal(hiding.length, 3, css);
  for (const [sel] of hiding) assert.ok(sel.includes(SUBVIEW_ARROW), `holds on a subview too: ${sel}`);
  // On a subview, HA's search, Assist and menu stay hidden: the arrow and the title are all the kiosk shows.
  assert.ok(rules.some(([sel, decl]) => /\.header \.action-items/.test(sel) && /display:\s*none/.test(decl)));
  for (const [sel, decl] of rules) {
    if (sel.includes(SUBVIEW_ARROW)) continue;
    assert.ok(!/display:\s*none|visibility:\s*hidden/.test(decl) || /action-items/.test(sel), `hides more than HA's menus on a subview: ${sel}`);
    assert.ok(!/arrow-prev|main-title|--header-height|padding-top/.test(sel + decl), `touches a subview's toolbar: ${sel}`);
  }
});

test("the kiosk's header style stays off in edit mode and on a page opened with ?kiosk=0", () => {
  assert.deepEqual(kioskCss({ editing: true }), []);
  assert.deepEqual(kioskCss({ search: "?kiosk=0" }), []);
});

test("a page opened with ?edit=1 hides both header and sidebar again once editing ends", () => {
  const storage = { dockedSidebar: '"always_hidden"', glassworksDockedSidebar: '"auto"', glassworksDockMigrated: "1" };
  const p = page({ search: "?edit=1", hui: true, editing: true, storage, hass: { dockedSidebar: "always_hidden" } });
  p.send({ type: "config", config: { hideHeader: true, hideSidebar: true } });
  assert.deepEqual(p.huiStyles(), [], "header visible while editing");
  assert.equal(p.items.dockedSidebar, '"auto"', "sidebar restored while editing");
  assert.deepEqual(docks(p), ["auto"]);

  // HA's strip-and-restore during editing: search clears briefly while lovelace.editMode stays true.
  p.location.search = "";
  p.lovelace.wrappedJSObject.lovelace = { editMode: true };
  p.edit(false);
  p.domContentLoaded();
  assert.deepEqual(p.huiStyles(), [], "header stays visible while editMode is true");
  assert.equal(p.items.dockedSidebar, '"auto"', "sidebar stays visible while editMode is true");

  // Strategy / raw YAML editor (hui-editor) also keeps kiosk off even without ?edit=1.
  p.lovelace.wrappedJSObject.lovelace = { editMode: false };
  p.panelHolds["hui-editor"] = {};
  p.domContentLoaded();
  assert.deepEqual(p.huiStyles(), [], "header stays visible while hui-editor is open");
  assert.equal(p.items.dockedSidebar, '"auto"', "sidebar stays visible while hui-editor is open");

  // Once editing ends (or never started for non-admin/YAML), both header and sidebar re-hide together.
  delete p.panelHolds["hui-editor"];
  p.domContentLoaded();
  assert.equal(p.huiStyles().length, 1, "header hidden again after editing");
  assert.equal(p.items.dockedSidebar, '"always_hidden"', "sidebar hidden again after editing");
  assert.equal(p.items.glassworksDockedSidebar, '"auto"', "restorable dock recorded again");
  assert.deepEqual(docks(p), ["auto", "always_hidden"]);
});

test("?kiosk=0 keeps both header and sidebar visible even if location.search clears", () => {
  const storage = { dockedSidebar: '"always_hidden"', glassworksDockedSidebar: '"auto"', glassworksDockMigrated: "1" };
  const p = page({ search: "?kiosk=0", hui: true, storage, hass: { dockedSidebar: "always_hidden" } });
  p.send({ type: "config", config: { hideHeader: true, hideSidebar: true } });
  p.location.search = "";
  p.domContentLoaded();
  assert.deepEqual(p.huiStyles(), [], "header stays visible for ?kiosk=0");
  assert.equal(p.items.dockedSidebar, '"auto"', "sidebar stays visible for ?kiosk=0");
});

test("the parity harness, its device extension and the showcase hide the header with the kiosk's own CSS", () => {
  // Vitro's references are HA as the kiosk shows it: a copy that kept the old rule would capture subviews without
  // their toolbar, and Vitro's would then differ from its references (#1001).
  const [css] = kioskCss();
  const norm = (x) => x.replace(/\s+/g, " ").trim();
  const root = resolve(dirname(process.env.CONTENT_JS), "../../../../../..");
  for (const file of ["tools/vitro-parity/capture.mjs", "engines/engine-vitro/src/androidTest/assets/parity-extension/content.js", "tools/showcase/render.mjs"]) {
    const copy = readFileSync(resolve(root, file), "utf8").match(/['"`]([^'"`]*--header-height[^'"`]*)['"`]/);
    assert.ok(copy, `${file} has the kiosk's header CSS`);
    assert.equal(norm(copy[1]), norm(css), file);
  }
});

test("recorder preferences are read only for the exact top-level HA origin and only from four keys", () => {
  const origin = "https://homeassistant.local";
  const pathname = "/static/icons/favicon-16x16.png";
  const search = "?glassworks_recorder=1";
  const ask = { type: "readRecorder", origin, keys: ["unrelated"] };
  const prefs = { historyPickedValue: "{}", logbookPickedValue: "{}", historySourceFilters: "{}", logbookSourceFilters: "{}" };
  const storage = { ...prefs, unrelated: "leave alone", dockedSidebar: '"always_hidden"' };
  for (const opts of [{ frame: true }, { origin: origin + ":8123" }, { origin: "http://homeassistant.local" },
    { origin: origin + ".example" }, { pathname: "/history", origin: origin + ":8123" }]) {
    const p = page({ storage, pathname, search, ...opts });
    const before = p.gets.length;
    p.send({ ...ask, seq: 1 });
    assert.equal(p.gets.length, before);
    assert.equal(p.posted.some(m => m.type === "recorder"), false);
  }
  const p = page({ storage, pathname, search });
  const before = p.gets.length;
  p.send(ask);
  assert.deepEqual(p.gets.slice(before).sort(), Object.keys(prefs).sort());
  const reply = p.posted.find(m => m.type === "recorder");
  assert.deepEqual(JSON.parse(reply.json), prefs);
  assert.deepEqual(storage, { ...prefs, unrelated: "leave alone", dockedSidebar: '"always_hidden"' });
});

test("HA's live recorder read requires a top-level matching origin and returns fresh values for just the four keys", () => {
  const origin = "https://homeassistant.local";
  const request = { type: "readRecorder", seq: 1, origin };
  for (const opts of [{ frame: true }, { origin: origin + ":8123" }]) {
    const p = page({ origin, pathname: "/history", ...opts });
    const n = p.gets.length;
    p.send(request);
    assert.equal(p.gets.length, n);
    assert.ok(!p.posted.some(m => m.type === "recorder"));
  }
  const storage = { historyPickedValue: "before", unrelated: "ignored" };
  const p = page({ origin, pathname: "/history", storage });
  const n = p.gets.length;
  p.send({ ...request, seq: undefined });
  assert.equal(p.gets.length, n);
  p.send(request);
  assert.deepEqual(p.gets.slice(n).sort(), ["historyPickedValue", "historySourceFilters", "logbookPickedValue", "logbookSourceFilters"]);
  storage.historyPickedValue = "after";
  p.send({ ...request, seq: 2 });
  const replies = p.posted.filter(m => m.type === "recorder");
  assert.deepEqual(replies.map(m => [m.seq, JSON.parse(m.json)]), [
    [1, { historyPickedValue: "before" }], [2, { historyPickedValue: "after" }],
  ]);
});

const assistSearch = "?conversation=1&glassworks_assist=1";

test("Assist replays HA's original request after three seconds without options", () => {
  const p = page({ search: assistSearch });
  const dialog = "ha-voice-command-dialog";
  const detail = { dialogTag: dialog, dialogParams: { pipeline_id: "last_used", start_listening: false } };
  const shown = p.fire("show-dialog", detail);
  p.advance(2999);
  assert.equal(shown.length, 0);
  p.advance(1);
  assert.deepEqual(shown, [detail]);
  p.send({ type: "assist", pipeline_id: "office", start_listening: true });
  assert.equal(shown.length, 1);
  assert.deepEqual(detail.dialogParams, { pipeline_id: "last_used", start_listening: false });
  p.fire("dialog-closed", { dialog });
  assert.equal(p.posted.filter((m) => m.type === "assistClosed").length, 1);
});

test("Assist says its dialog shows once it's on the glass, and once", () => {
  const p = page({ search: assistSearch, hass: {} });
  const dialog = "ha-voice-command-dialog";
  const opened = () => p.posted.filter((m) => m.type === "assistOpened").length;
  p.send({ type: "assist", pipeline_id: "office", start_listening: false });
  p.fire("show-dialog", { dialogTag: dialog, dialogParams: {} });
  const query = p.document.querySelector;
  let element = {};
  p.document.querySelector = (sel) => (sel === "home-assistant" ? { shadowRoot: { querySelector: (s) => (s === dialog ? element : null) } } : query(sel));
  p.advance(500);
  p.frame(); p.frame();
  assert.equal(opened(), 0, "its code is still loading");
  element = { shadowRoot: { firstElementChild: {} } };
  p.frame(); p.frame();
  p.advance(12000);
  p.frame(); p.frame();
  assert.equal(opened(), 0, "HA's launch screen still lies over it");
  p.removeLaunchScreen();
  p.frame(); p.frame();
  assert.equal(opened(), 0, "not painted yet");
  p.frame();
  assert.equal(opened(), 1);
  p.fire("show-dialog", { dialogTag: dialog, dialogParams: {} });
  p.advance(500);
  p.frame(); p.frame();
  assert.equal(opened(), 1);
});

test("a second early Assist event reaches its own target and only the first gets native options", () => {
  const p = page({ search: assistSearch });
  const dialogTag = "ha-voice-command-dialog";
  const first = p.fire("show-dialog", { dialogTag, dialogParams: {} });
  const second = p.fire("show-dialog", { dialogTag, dialogParams: { pipeline_id: "kitchen", start_listening: true } });
  assert.equal(first.length, 0);
  assert.equal(second.length, 0);
  p.send({ type: "assist", pipeline_id: "office", start_listening: true });
  p.advance(3000);
  assert.deepEqual(first, [{ dialogTag, dialogParams: { pipeline_id: "office", start_listening: true } }]);
  assert.deepEqual(second, [{ dialogTag, dialogParams: { pipeline_id: "kitchen", start_listening: false } }]);
});

test("an Assist timeout silences all later replays but leaves new requests alone", () => {
  const p = page({ search: assistSearch });
  const dialogTag = "ha-voice-command-dialog";
  const request = (pipeline_id) => p.fire("show-dialog", { dialogTag, dialogParams: { pipeline_id, start_listening: true } });
  const first = p.fire("show-dialog", { dialogTag, dialogParams: {} });
  p.advance(2999);
  const second = request("kitchen");
  const third = request("office");
  p.advance(1);
  assert.deepEqual(first, [{ dialogTag, dialogParams: {} }]);
  assert.deepEqual(second, [{ dialogTag, dialogParams: { pipeline_id: "kitchen", start_listening: false } }]);
  assert.deepEqual(third, [{ dialogTag, dialogParams: { pipeline_id: "office", start_listening: false } }]);
  assert.deepEqual(request("new"), [{ dialogTag, dialogParams: { pipeline_id: "new", start_listening: true } }]);
});

test("an early Assist waits for native options and immediately reports a fast dismissal", () => {
  const p = page({ search: assistSearch });
  const dialog = "ha-voice-command-dialog";
  const detail = { dialogTag: dialog, dialogParams: {} };
  const shown = p.fire("show-dialog", detail);
  assert.equal(shown.length, 0);
  p.send({ type: "assist", pipeline_id: "office", start_listening: true });
  assert.deepEqual(shown, [{ dialogTag: dialog, dialogParams: { pipeline_id: "office", start_listening: true } }]);
  p.fire("dialog-closed", { dialog });
  assert.equal(p.posted.filter((m) => m.type === "assistClosed").length, 1);
  p.send({ type: "assist", pipeline_id: "other", start_listening: true });
  assert.equal(shown.length, 1);
});

test("ordinary conversation links and frames do not intercept Assist", () => {
  for (const opts of [{ search: "?conversation=1" }, { search: assistSearch, frame: true }]) {
    const p = page(opts);
    const dialog = "ha-voice-command-dialog";
    const detail = { dialogTag: dialog, dialogParams: {} };
    p.send({ type: "assist", pipeline_id: "office", start_listening: true });
    assert.deepEqual(p.fire("show-dialog", detail), [detail]);
    assert.deepEqual(detail.dialogParams, {});
    p.fire("dialog-closed", { dialog });
    assert.equal(p.posted.filter((m) => m.type === "assistClosed").length, 0);
  }
});

test("only the temporary Assist page overrides HA's first voice dialog and reports its dismissal", () => {
  const p = page({ search: assistSearch });
  const dialog = "ha-voice-command-dialog";
  const params = { pipeline_id: "last_used", start_listening: false };
  const show = (dialogTag) => p.fire("show-dialog", { dialogTag, dialogParams: params });
  const closes = () => p.posted.filter((m) => m.type === "assistClosed").length;
  assert.equal(closes(), 0);
  p.send({ type: "assist", pipeline_id: "preferred", start_listening: true });
  show("ha-more-info-dialog");
  assert.equal(params.start_listening, false);
  show(dialog);
  assert.deepEqual(params, { pipeline_id: "preferred", start_listening: true });
  params.start_listening = false;
  show(dialog);
  assert.equal(params.start_listening, false, "a second dialog can't restart the mic");
  p.fire("dialog-closed", { dialog: "ha-more-info-dialog" });
  assert.equal(closes(), 0);
  p.fire("dialog-closed", { dialog });
  assert.equal(closes(), 1);
});

test("a recorder edit writes only its panel, then reads back the four preferences", () => {
  const origin = "https://homeassistant.local";
  const patch = { historyPickedValue: '{"entity_id":"light.porch"}', historySourceFilters: "{}" };
  for (const [pathname, search] of [["/history", ""], ["/static/icons/favicon-16x16.png", "?glassworks_recorder=1"]]) {
    const storage = { logbookSourceFilters: '{"causes":["other"]}', unrelated: "unchanged" };
    const p = page({ origin, pathname, search, storage });
    p.send({ type: "writeRecorder", origin, seq: 8, patch });
    const reply = p.posted.find(m => m.type === "recorder");
    assert.equal(reply?.seq, 8);
    assert.equal(reply.written, true);
    assert.deepEqual(JSON.parse(reply.json), { ...patch, logbookSourceFilters: storage.logbookSourceFilters });
    assert.equal(storage.historyPickedValue, patch.historyPickedValue);
    assert.equal(storage.historySourceFilters, "{}");
    assert.equal(storage.unrelated, "unchanged");
  }
});

test("each recorder value is limited to 64 KiB of UTF-8 before any key is written", () => {
  const origin = "https://homeassistant.local";
  const limit = 64 * 1024;
  for (const extra of [0, 1]) {
    const value = JSON.stringify({ name: "é".repeat((limit - 12) / 2) + "x".repeat(1 + extra) });
    assert.equal(new TextEncoder().encode(value).length, limit + extra);
    const storage = {};
    const p = page({ origin, pathname: "/static/icons/favicon-16x16.png", search: "?glassworks_recorder=1", storage });
    const patch = { historySourceFilters: "{}", historyPickedValue: value };
    p.send({ type: "writeRecorder", origin, seq: 4, patch });
    assert.equal(p.posted.some(m => m.type === "recorder"), extra === 0);
    assert.deepEqual(storage, extra ? {} : patch);
  }
});

test("a recorder edit cannot cross origins, frames, panels or the four-key allowlist", () => {
  const origin = "https://homeassistant.local";
  const patch = { logbookSourceFilters: "{}" };
  const request = { type: "writeRecorder", origin, seq: 2, patch };
  for (const [opts, changes] of [
    [{ frame: true }, {}], [{ origin: origin + ":8123" }, {}], [{}, { seq: undefined }],
    [{}, { patch: { ...patch, unrelated: "{}" } }], [{}, { patch: { ...patch, historyPickedValue: "{}" } }],
    [{}, { patch: { logbookSourceFilters: "invalid" } }],
  ]) {
    const storage = { unrelated: "unchanged" };
    const p = page({ origin, pathname: "/logbook", storage, ...opts });
    p.send({ ...request, ...changes });
    assert.equal(storage.unrelated, "unchanged");
    assert.equal(storage.logbookSourceFilters, undefined);
    assert.equal(storage.historyPickedValue, undefined);
    assert.ok(!p.posted.some(m => m.written));
  }
});

test("a failed or ignored storage write gets no successful acknowledgement", () => {
  const origin = "https://homeassistant.local";
  for (const set of [() => true, () => { throw new Error("unavailable"); }]) {
    const storage = new Proxy({ historySourceFilters: "{}" }, { set });
    const p = page({ origin, pathname: "/history", storage });
    p.send({ type: "writeRecorder", origin, seq: 3, patch: { historySourceFilters: '{"types":["light"]}' } });
    assert.ok(!p.posted.some(m => m.written));
  }
});

test("More Info reports Close only for a Vitro hand-off in the top document", () => {
  const search = "?more-info-entity-id=person.alex";
  const signal = { type: "watchMoreInfo" };
  const close = (p, source = "ha-more-info-dialog") => p.emit("dialog-closed", { dialog: "ha-more-info-dialog" }, source);
  const plain = page({ search });
  const before = plain.posted.slice();
  close(plain);
  assert.deepEqual(plain.posted, before, "plain GeckoView has no Vitro request");
  for (const p of [page({ search, frame: true }), page({ search: "" })]) {
    p.send(signal);
    close(p);
    assert.equal(p.posted.some((m) => m.type === "moreInfoClosed"), false);
  }
  const p = page({ search });
  p.send(signal);
  p.send(signal);
  const reports = () => p.posted.filter((m) => m.type === "moreInfoClosed");
  p.emit("dialog-closed", { dialog: "ha-other-dialog" }, "ha-more-info-dialog");
  assert.equal(reports().length, 0);
  close(p, "custom-card");
  assert.equal(reports().length, 0, "a card cannot close a dialog that is still loading");
  close(p);
  close(p);
  for (let i = 0; i < 5; i++) p.advance(4);
  assert.deepEqual(reports(), [{ type: "moreInfoClosed", to: null }]);
});

test("a closed More Info says whether Home Assistant goes on to another page", () => {
  const start = () => {
    const p = page({ search: "?more-info-entity-id=light.desk", pathname: "/wall/0" });
    p.send({ type: "watchMoreInfo", visit: 7 });
    return p;
  };
  const close = (p) => p.emit("dialog-closed", { dialog: "ha-more-info-dialog" }, "ha-more-info-dialog");
  const pass = (p, ms) => { for (let t = 0; t < ms; t += 4) p.advance(4); };
  const said = (p) => p.posted.filter((m) => m.type === "moreInfoClosed");
  const go = (p, path) => { p.location.pathname = path; p.fire("location-changed", {}); };
  // HA's own entry for the dialog goes a moment after it closed (navigate.ts, ensureDialogsClosed).
  const entry = (p, dialog) => { p.window.wrappedJSObject.history.state = dialog ? { dialog: "ha-more-info-dialog" } : null; };

  const plain = start();
  entry(plain, true);
  close(plain);
  pass(plain, 20);
  assert.deepEqual(said(plain), [], "HA hasn't decided yet");
  entry(plain, false);
  pass(plain, 20);
  assert.deepEqual(said(plain), [{ type: "moreInfoClosed", visit: 7, to: null }]);
  go(plain, "/config/devices/device/a");
  assert.equal(said(plain).length, 1, "what comes later is no part of it");

  const on = start();
  entry(on, true);
  close(on);
  pass(on, 20);
  go(on, "/wall/0"); // the dialog's query goes: the same page
  assert.deepEqual(said(on), []);
  entry(on, false);
  go(on, "/config/devices/device/a");
  pass(on, 1_000);
  assert.deepEqual(said(on), [{ type: "moreInfoClosed", visit: 7, to: "/config/devices/device/a" }]);

  const silent = start();
  entry(silent, true);
  close(silent);
  silent.location.pathname = "/history";
  pass(silent, 20);
  assert.equal(said(silent)[0].to, "/history", "seen without the event too");

  const stuck = start();
  entry(stuck, true);
  close(stuck);
  pass(stuck, 700);
  pass(stuck, 20);
  assert.deepEqual(said(stuck), [{ type: "moreInfoClosed", visit: 7, to: null }], "an entry that never goes doesn't hold it for ever");
});

test("the app hears at once when one of Home Assistant's dialogs opens and when the last is gone", () => {
  const start = () => page({ hui: true, search: "" });
  const said = (p) => p.posted.filter((m) => m.type === "dialog").map((m) => m.open);
  const open = { shadowRoot: { firstElementChild: {} } };
  const info = "ha-more-info-dialog";

  const p = start();
  assert.deepEqual(said(p), []);
  p.emit("show-dialog", { dialogTag: info });
  assert.deepEqual(said(p), [true], "before its code is even here");
  p.haHolds[info] = open;
  p.advance(60_000);
  p.emit("show-dialog", { dialogTag: "dialog-box" });
  p.haHolds["dialog-box"] = open;
  p.emit("dialog-closed", { dialog: info }, "custom-card");
  p.emit("dialog-closed", { dialog: info }, info);
  assert.deepEqual(said(p), [true], "another is still open");
  p.emit("dialog-closed", { dialog: "dialog-box" }, "dialog-box");
  assert.deepEqual(said(p), [true, false]);

  const never = start();
  never.emit("show-dialog", { dialogTag: info });
  never.advance(5_000);
  assert.deepEqual(said(never), [true], "a slow start");
  never.advance(6_000);
  never.advance(600);
  assert.deepEqual(said(never), [true, false], "its code never came");

  const gone = start();
  gone.emit("show-dialog", { dialogTag: info });
  gone.haHolds[info] = open;
  gone.advance(600);
  gone.haHolds[info] = { shadowRoot: { firstElementChild: null } };
  gone.advance(600);
  assert.deepEqual(said(gone), [true, false], "closed without a word: Home Assistant keeps the empty element");
});

test("the app may take the page back only once nothing of the user's is open in it", () => {
  const start = () => page({ hui: true, search: "" });
  const idle = (p) => p.posted.filter((m) => m.type === "frontendIdle").length;
  const field = (localName, more) => ({ localName, ...more });
  // What each opens, and what closes it.
  const cases = {
    "nothing": [() => {}, null],
    "HA's edit mode": [(p) => p.edit(true), (p) => p.edit(false)],
    "edit mode not drawn yet": [(p) => { p.lovelace.wrappedJSObject.lovelace = { editMode: true }; }, (p) => { p.lovelace.wrappedJSObject.lovelace.editMode = false; }],
    "the address's editor": [(p) => { p.location.search = "?edit=1"; }, (p) => { p.location.search = ""; }],
    "a strategy dashboard's YAML editor": [
      (p) => { p.panelHolds["hui-editor"] = {}; delete p.panelHolds["hui-root"]; },
      (p) => { delete p.panelHolds["hui-editor"]; p.panelHolds["hui-root"] = p.huiElement; }],
    // show-save-config-dialog.ts never fires show-dialog: it registers an event of its own that shows it.
    "Take control's dialog": [
      (p) => {
        p.emit("register-dialog", { dialogShowEvent: "show-save-config", dialogTag: "hui-dialog-save-config" });
        p.emit("show-save-config", { mode: "storage" });
      },
      (p) => {
        p.emit("dialog-closed", { dialog: "hui-dialog-save-config" }, "custom-card");
        p.advance(600);
        assert.equal(idle(p), 0, "a card can't close HA's dialog");
        p.emit("dialog-closed", { dialog: "hui-dialog-save-config" }, "hui-dialog-save-config");
      }],
    "a dialog HA's history says is open": [
      (p) => { p.window.wrappedJSObject.history.state = { dialog: "hui-dialog-save-config" }; }, (p) => { p.window.wrappedJSObject.history.state = {}; }],
    "a dialog": [
      (p) => p.emit("show-dialog", { dialogTag: "ha-more-info-dialog" }), (p) => p.emit("dialog-closed", { dialog: "ha-more-info-dialog" }, "ha-more-info-dialog")],
    "a dialog that closes without its name": [
      (p) => p.emit("show-dialog", { dialogTag: "dialog-box" }), (p) => p.emit("dialog-closed", {}, "dialog-box")],
    "a page HA is still loading": [(p) => { delete p.panelHolds["hui-root"]; delete p.panelHolds["hass-error-screen"]; }, (p) => { p.panelHolds["hass-error-screen"] = {}; }],
    "a text field": [
      (p) => { p.document.activeElement = field("home-assistant", { shadowRoot: { activeElement: field("textarea") } }); },
      (p) => { p.document.activeElement = field("home-assistant", { shadowRoot: { activeElement: null } }); }],
    "a text input": [(p) => { p.document.activeElement = field("input", { type: "text" }); }, (p) => { p.document.activeElement = field("input", { type: "checkbox" }); }],
  };
  for (const [name, [open, close]] of Object.entries(cases)) {
    const p = start();
    open(p);
    p.advance(60_000);
    assert.equal(idle(p), 0, "nobody asked: " + name);
    p.send({ type: "whenIdle" });
    if (close) {
      p.send({ type: "whenIdle" }); // asked twice, it still answers once
      p.advance(60_000);
      assert.equal(idle(p), 0, name);
      close(p);
      p.advance(600);
    }
    assert.equal(idle(p), 1, "one answer: " + name);
    p.advance(60_000);
    assert.equal(idle(p), 1, "and no more by itself: " + name);
    // Asked again later, it looks again.
    open(p);
    p.send({ type: "whenIdle" });
    assert.equal(idle(p), close ? 1 : 2, "again: " + name);
  }
});

test("the user's own Take control never leaves a moment to take the page back", () => {
  // hui-dialog-save-config.ts: the save goes out (and every page hears lovelace_updated), then its answer comes, then the
  // editor opens, and the dialog closes last.
  const p = page({ hui: true, search: "" });
  const idle = () => p.posted.filter((m) => m.type === "frontendIdle").length;
  p.emit("register-dialog", { dialogShowEvent: "show-save-config", dialogTag: "hui-dialog-save-config" });
  p.emit("show-save-config", {});
  p.send({ type: "whenIdle" });
  p.advance(3_000);
  p.lovelace.wrappedJSObject.lovelace = { editMode: true };
  p.advance(3_000);
  p.edit(true);
  p.emit("dialog-closed", { dialog: "hui-dialog-save-config" }, "hui-dialog-save-config");
  p.advance(60_000);
  assert.equal(idle(), 0, "saved, and editing");
  p.lovelace.wrappedJSObject.lovelace = { editMode: false };
  p.edit(false);
  p.advance(600);
  assert.equal(idle(), 1, "Done");
  // Shown again later, it's registered already.
  p.emit("show-save-config", {});
  p.send({ type: "whenIdle" });
  p.advance(3_000);
  assert.equal(idle(), 1);
});

test("HA's own dashboards can go too: Home, and the panels without an editor", () => {
  for (const [panel, holds] of [["ha-panel-home", "hui-root"], ...["light", "climate", "security", "maintenance"].map((p) => ["ha-panel-" + p, "hui-view"])]) {
    const p = page({ hui: true, search: "", panel });
    const drawn = holds === "hui-root" ? p.huiElement : {};
    delete p.panelHolds["hui-root"];
    p.send({ type: "whenIdle" });
    p.advance(5_000);
    const idle = () => p.posted.filter((m) => m.type === "frontendIdle").length;
    assert.equal(idle(), 0, panel + " still loading");
    p.panelHolds[holds] = drawn;
    p.advance(600);
    assert.equal(idle(), 1, panel);
  }
});

// It can be the user's default panel, and has nothing to edit: only a dialog over it (a zone's More Info) is somebody's.
test("the Map panel can go too, once its map is there and nothing is open over it", () => {
  const p = page({ hui: true, search: "", panel: "ha-panel-map", pathname: "/map" });
  const idle = () => p.posted.filter((m) => m.type === "frontendIdle").length;
  delete p.panelHolds["hui-root"];
  p.send({ type: "whenIdle" });
  p.advance(600);
  assert.equal(idle(), 0, "still loading");
  p.emit("show-dialog", { dialogTag: "ha-more-info-dialog" });
  p.panelHolds["ha-map"] = {};
  p.advance(600);
  assert.equal(idle(), 0, "a dialog over it");
  p.emit("dialog-closed", { dialog: "ha-more-info-dialog" }, "ha-more-info-dialog");
  p.advance(600);
  assert.equal(idle(), 1);
});

// What somebody has open in a panel of another integration can't be told.
test("a custom panel keeps the page", () => {
  const p = page({ hui: true, search: "", panel: "ha-panel-custom", pathname: "/my-panel" });
  delete p.panelHolds["hui-root"];
  p.panelHolds["my-panel"] = {};
  p.send({ type: "whenIdle" });
  p.advance(5_000);
  assert.equal(p.posted.filter((m) => m.type === "frontendIdle").length, 0);
});

test("only Energy's load error can answer whenIdle without a view", () => {
  for (const panel of ["ha-panel-light", "ha-panel-energy"]) {
    const p = page({ hui: true, search: "", panel, pathname: panel === "ha-panel-energy" ? "/energy" : "/light" });
    const answers = () => p.posted.filter((m) => m.type === "frontendIdle").length;
    delete p.panelHolds["hui-root"];
    p.panelHolds["ha-spinner"] = {};
    p.send({ type: "whenIdle" });
    p.advance(600);
    assert.equal(answers(), 0, "still loading");
    delete p.panelHolds["ha-spinner"];
    p.panelHolds['ha-alert[alert-type="error"]'] = {};
    p.emit("show-dialog", { dialogTag: "ha-more-info-dialog" });
    p.advance(600);
    assert.equal(answers(), 0, "a dialog over the error stays open");
    p.emit("dialog-closed", {}, "ha-more-info-dialog");
    p.advance(600);
    assert.equal(answers(), panel === "ha-panel-energy" ? 1 : 0, panel);
  }
});

test("Energy answers whenIdle from hui-root, after setup, dialogs, edits and the date picker close", () => {
  const p = page({ hui: true, panel: "ha-panel-energy", pathname: "/energy/electricity", search: "?historyBack=1" });
  const picker = el("ha-date-range-picker", { shadow: [] });
  const period = el("hui-energy-period-selector", { shadow: [picker] });
  const date = el("hui-energy-date-selection-card", { shadow: [period] });
  const footer = el("hui-view-footer", { shadow: [el("hui-card", { children: [date] })] });
  const view = el("hui-view", { children: [el("hui-sections-view", { shadow: [footer] })] });
  const query = p.huiRoot.querySelector;
  p.huiRoot.querySelector = (sel) => sel === "hui-view" ? view : query(sel);
  const answers = () => p.posted.filter((m) => m.type === "frontendIdle").length;
  const waitFor = (why, close) => {
    const before = answers();
    p.send({ type: "whenIdle" });
    p.advance(1000);
    assert.equal(answers(), before, why);
    close();
    p.advance(600);
    assert.equal(answers(), before + 1, "idle after " + why);
  };
  p.send({ type: "whenIdle" });
  assert.equal(answers(), 1, "Energy is idle");
  p.emit("show-dialog", { dialogTag: "ha-more-info-dialog" });
  waitFor("More Info", () => p.emit("dialog-closed", {}, "ha-more-info-dialog"));
  p.edit(true);
  waitFor("edit mode", () => p.edit(false));
  const input = { localName: "input", type: "text", value: "Meter", isConnected: true };
  p.emit("input", null, [input]);
  waitFor("unsent text", () => { input.value = ""; });
  for (const tag of ["ha-bottom-sheet", "wa-popover"]) {
    picker.shadowRoot.children.push(el(tag));
    waitFor(tag, () => picker.shadowRoot.children.pop());
  }
  p.location.pathname = "/energy/setup";
  waitFor("setup", () => { p.location.pathname = "/energy/gas"; });
  // HA builds the wizard before replacing the address.
  const first = { path: "setup" };
  p.lovelace.wrappedJSObject._lovelace = { config: { views: [first] } };
  waitFor("wizard before navigation", () => { first.path = "gas"; });
});

test("text typed and left in a field holds the page until it's sent, cleared or gone", () => {
  const p = page({ hui: true, search: "" });
  const idle = () => p.posted.filter((m) => m.type === "frontendIdle").length;
  const ask = () => { const before = idle(); p.send({ type: "whenIdle" }); p.advance(5_000); return idle() - before; };
  const add = { localName: "input", type: "text", value: "Milk", isConnected: true };
  // A to-do card's add field: a tap elsewhere takes the focus and leaves the text.
  p.emit("input", null, [add, { localName: "ha-input" }, { localName: "hui-todo-list-card" }]);
  assert.equal(ask(), 0, "typed, not added");
  add.value = ""; // Enter: HA clears it
  p.advance(600);
  assert.equal(idle(), 1);
  add.value = "Eggs";
  p.emit("input", null, [add, { localName: "hui-todo-list-card" }]);
  assert.equal(ask(), 0);
  add.isConnected = false;
  p.advance(600);
  assert.equal(idle(), 2, "the card went");
  // An entity's row saves as the field is left, and a slider has no text.
  p.emit("input", null, [{ localName: "input", type: "text", value: "Kitchen", isConnected: true }, { localName: "hui-input-text-entity-row" }]);
  p.emit("input", null, [{ localName: "input", type: "range", value: "40", isConnected: true }]);
  assert.equal(ask(), 1);
});

test("text typed on a view HA keeps aside holds the page from the other tabs too", () => {
  // hui-root.ts keeps the views it showed (_viewCache) and puts the same element back, its text with it.
  const p = page({ hui: true, search: "" });
  const idle = () => p.posted.filter((m) => m.type === "frontendIdle").length;
  const waived = {};
  const view = { localName: "hui-view", wrappedJSObject: waived, parentNode: null };
  const card = { localName: "hui-todo-list-card", parentNode: { host: undefined, parentNode: view } };
  const add = { localName: "input", type: "text", value: "Milk", isConnected: true, parentNode: { parentNode: null, host: card } };
  p.huiElement.wrappedJSObject._viewCache = { 0: waived, 1: {} };
  p.emit("input", null, [add]);
  add.isConnected = false; // tab B
  p.send({ type: "whenIdle" });
  p.advance(5_000);
  assert.equal(idle(), 0, "kept on the view aside");
  add.isConnected = true; // back on tab A
  p.advance(5_000);
  assert.equal(idle(), 0, "and still there");
  add.isConnected = false;
  p.huiElement.wrappedJSObject._viewCache = { 1: {} }; // the dashboard changed: HA dropped it
  p.advance(600);
  assert.equal(idle(), 1);
});

test("a dialog opened again is not taken for the one that went", () => {
  const p = page({ hui: true, search: "" });
  const idle = () => p.posted.filter((m) => m.type === "frontendIdle").length;
  p.haHolds["dialog-box"] = {};
  p.emit("show-dialog", { dialogTag: "dialog-box" });
  p.send({ type: "whenIdle" });
  p.advance(600);
  p.emit("dialog-closed", { dialog: "dialog-box" }, "dialog-box");
  delete p.haHolds["dialog-box"];
  p.emit("show-dialog", { dialogTag: "dialog-box" }); // its new element comes a moment later
  p.advance(600);
  assert.equal(idle(), 0);
});

test("a dialog taken off the page without closing doesn't hold it for good", () => {
  const p = page({ hui: true, search: "" });
  const idle = () => p.posted.filter((m) => m.type === "frontendIdle").length;
  p.emit("show-dialog", { dialogTag: "ha-dialog-x" });
  p.send({ type: "whenIdle" });
  p.advance(5_000);
  assert.equal(idle(), 0, "still being fetched");
  p.haHolds["ha-dialog-x"] = {};
  p.advance(5_000);
  assert.equal(idle(), 0, "open");
  delete p.haHolds["ha-dialog-x"];
  p.advance(600);
  assert.equal(idle(), 1);
});

test("a frame or a page that isn't HA's never says it can go, and HA's toasts don't hold it", () => {
  for (const p of [page({ hui: true, frame: true, search: "" }), page({ search: "" }), page({ hass: {}, search: "" })]) {
    p.send({ type: "whenIdle" });
    p.advance(60_000);
    assert.equal(p.posted.filter((m) => m.type === "frontendIdle").length, 0);
  }
  // Shown as a dialog, but not one: HA never says it closed.
  const p = page({ hui: true, search: "" });
  p.emit("show-dialog", { dialogTag: "notification-manager" });
  p.send({ type: "whenIdle" });
  assert.equal(p.posted.filter((m) => m.type === "frontendIdle").length, 1);
});

test("Mushroom quickbar sends HA its own shortcut, even with no toolbar button", () => {
  for (const quickBarKey of ["e", "c", "d"]) {
    const p = page({ hui: true, hass: { enableShortcuts: true, user: { is_admin: false } } });
    const msg = { type: "headerAction", key: "ui.panel.lovelace.menu.search_home_assistant", quickBarKey };
    p.send(msg);
    p.send(msg);
    assert.equal(p.events.length, 1);
    const [event] = p.events;
    assert.equal(event.type, "hass-quick-bar-trigger");
    assert.equal(event.detail.key, quickBarKey);
    assert.equal(event.detail.defaultPrevented, false);
    assert.equal(event.detail.composedPath()[0], p.haHolds["home-assistant-main"]);
    event.detail.preventDefault();
    p.emit("show-dialog", { dialogTag: "ha-quick-bar" });
    p.frame(); p.frame();
    const closes = () => p.posted.filter((m) => m.type === "headerClosed").length;
    assert.equal(closes(), 0);
    p.emit("dialog-closed", { dialog: "ha-quick-bar" });
    p.frame(); p.frame();
    assert.equal(closes(), 1);
  }
});

test("a disabled or unhandled quickbar shortcut returns to Vitro without clicking Search", () => {
  for (const enableShortcuts of [false, true]) {
    const p = page({ hui: true, hass: { enableShortcuts } });
    p.send({ type: "headerAction", key: "ui.panel.lovelace.menu.search_home_assistant", quickBarKey: "e" });
    p.frame(); p.frame();
    assert.equal(p.events.length, enableShortcuts ? 1 : 0);
    assert.equal(p.posted.filter((m) => m.type === "headerClosed").length, 1);
  }
});

test("a native header tap invokes HA's matching overflow action once and waits for nested dialogs", () => {
  const key = "ui.panel.lovelace.menu.search_home_assistant";
  const p = page({ hui: true, hass: { localize: () => "Search" } });
  const hits = [];
  const overflow = (value) => ({ wrappedJSObject: { value, data: { overflowAction: () => hits.push(value) } } });
  p.huiRoot.querySelectorAll = (sel) => sel.includes("ha-dropdown-item") ? [overflow("wrong"), overflow(key)] : [];
  p.send({ type: "headerAction", key });
  p.frame();
  p.send({ type: "headerAction", key });
  assert.deepEqual(hits, [key]);
  p.emit("show-dialog", { dialogTag: "ha-quick-bar" });
  p.emit("show-dialog", { dialogTag: "ha-more-info-dialog" });
  p.emit("dialog-closed", { dialog: "ha-quick-bar" });
  p.frame(); p.frame();
  const closes = () => p.posted.filter((m) => m.type === "headerClosed");
  assert.equal(closes().length, 0);
  p.emit("dialog-closed", { dialog: "ha-more-info-dialog" });
  p.frame(); p.frame();
  assert.equal(closes().length, 1);
});

test("an Energy header tap reaches the generated dashboard", () => {
  const key = "ui.panel.lovelace.menu.search_home_assistant";
  const p = page({ hui: true, panel: "ha-panel-energy", pathname: "/energy/electricity", hass: { localize: () => "Search" } });
  const hits = [];
  const item = { wrappedJSObject: { value: key, data: { overflowAction: () => hits.push(key) } } };
  p.huiRoot.querySelectorAll = (sel) => sel.includes("ha-dropdown-item") ? [item] : [];
  p.send({ type: "headerAction", key });
  p.frame();
  assert.deepEqual(hits, [key]);
});

test("Security's pencil is pressed once HA has read the settings, and the page goes back when its editor closes", () => {
  const p = page({ hui: true, panel: "ha-panel-security", pathname: "/security" });
  delete p.panelHolds["hui-root"]; // ha-panel-security has none
  let clicks = 0;
  p.send({ type: "headerAction", key: "ui.common.edit" });
  p.advance(500);
  assert.equal(clicks, 0, "still reading");
  p.panelHolds['ha-icon-button[slot="actionItems"]'] = { click: () => clicks++ };
  p.advance(100);
  p.advance(5_000);
  assert.equal(clicks, 1);
  p.emit("show-dialog", { dialogTag: "dialog-edit-security" });
  const closes = () => p.posted.filter((m) => m.type === "headerClosed").length;
  p.frame(); p.frame();
  assert.equal(closes(), 0, "the editor is open");
  p.emit("dialog-closed", { dialog: "dialog-edit-security" });
  p.frame(); p.frame();
  assert.equal(closes(), 1);
});

/** HA 2027.1's Security page, or another [name] of the four (ha-home-summary-panel-base.ts): the pencil turns on an editor that "Done" ends, both in the header's slot. */
function securityFrom2027(name = "security") {
  const p = page({ hui: true, panel: "ha-panel-" + name, pathname: "/" + name });
  delete p.panelHolds["hui-root"];
  const PENCIL = 'ha-icon-button[slot="actionItems"]', DONE = 'ha-button[slot="actionItems"]';
  const clicks = { pencil: 0, done: 0 };
  const toasts = [];
  p.haHolds["notification-manager"] = { shadowRoot: { querySelectorAll: () => toasts } };
  const panel = p.lovelace.wrappedJSObject = { _editMode: false, _pendingSaves: 0 };
  const render = () => {
    delete p.panelHolds[PENCIL]; delete p.panelHolds[DONE];
    if (panel._editMode) p.panelHolds[DONE] = { click: () => { clicks.done++; } };
    else p.panelHolds[PENCIL] = { click: () => { clicks.pencil++; panel._editMode = true; render(); p.mutated(); } };
  };
  render();
  const frames = () => { for (let i = 0; i < 4; i++) p.frame(); };
  return {
    p, panel, clicks, render, frames,
    closes: () => p.posted.filter((m) => m.type === "headerClosed").length,
    dialog(open) {
      if (open) p.emit("show-dialog", { dialogTag: "dialog-edit-security" });
      else p.emit("dialog-closed", { dialog: "dialog-edit-security" });
      frames();
    },
    edit(on) { panel._editMode = on; render(); p.mutated(); frames(); },
    // Home Assistant's notification-manager takes a duration of 0 for "close the last message" and shows none.
    toast(duration = 0) {
      p.emit("hass-notification", { message: "Failed", duration, dismissable: true }, "ha-panel-" + name);
      if (duration !== 0) toasts.push({ wrappedJSObject: { labelText: "Failed" } });
    },
    unsaved: () => p.posted.filter((m) => m.type === "headerClosed").map((m) => m.message),
  };
}

test("from 2027.1 Security's editor stays through its own dialogs and goes back when Done ends it", () => {
  const s = securityFrom2027();
  s.p.send({ type: "headerAction", key: "ui.common.edit" });
  s.p.advance(6_000); s.frames();
  assert.deepEqual(s.clicks, { pencil: 1, done: 0 }, "one press, and never Done");
  for (let i = 0; i < 2; i++) { // Favorites, then alerts
    s.dialog(true); s.dialog(false);
    assert.equal(s.closes(), 0, "still editing");
  }
  s.p.send({ type: "whenIdle" });
  s.p.advance(2_000);
  assert.equal(s.p.posted.filter((m) => m.type === "frontendIdle").length, 0, "a reconnect doesn't take the editor away");
  s.edit(false);
  s.p.mutated(); s.frames();
  assert.equal(s.closes(), 1);
  assert.deepEqual(s.clicks, { pencil: 1, done: 0 });
});

test("Done waits for the last change to be saved before the page goes", () => {
  const s = securityFrom2027();
  s.p.send({ type: "headerAction", key: "ui.common.edit" });
  s.panel._pendingSaves = 2;
  s.edit(false);
  s.p.advance(500); s.frames();
  assert.equal(s.closes(), 0, "two changes on their way");
  s.panel._pendingSaves = 0;
  s.p.advance(100); s.frames();
  assert.equal(s.closes(), 1);
});

test("a change that fails to save after Done keeps HA's page, which says so, until it's edited again", () => {
  const s = securityFrom2027();
  s.p.send({ type: "headerAction", key: "ui.common.edit" });
  s.panel._pendingSaves = 1;
  s.edit(false);
  s.panel._pendingSaves = 0;
  s.toast(-1);
  s.p.advance(5_000); s.frames();
  assert.equal(s.closes(), 0, "the message would go with the page");
  s.edit(true);
  s.edit(false);
  assert.deepEqual(s.unsaved(), [undefined], "a second try that works goes back, and says nothing");
});

test("an error Home Assistant never shows takes the page back, and Vitro gets its words", () => {
  for (const name of ["security", "maintenance"]) for (const early of [true, false]) {
    const what = `${name}, ${early ? "before" : "after"} Done`;
    const s = securityFrom2027(name);
    s.p.send({ type: "headerAction", key: "ui.common.edit" });
    s.panel._pendingSaves = 1;
    if (early) s.toast();
    s.edit(false);
    if (!early) s.toast();
    s.p.advance(500); s.frames();
    assert.equal(s.closes(), 0, `${what}: it may still come`);
    s.p.advance(2_000); s.frames();
    assert.equal(s.closes(), 0, `${what}: another change is being saved`);
    s.panel._pendingSaves = 0;
    s.p.advance(100); s.frames();
    assert.deepEqual(s.unsaved(), ["Failed"], what);
  }
  // Edited again and saved: there's nothing to say any more.
  const s = securityFrom2027();
  s.p.send({ type: "headerAction", key: "ui.common.edit" });
  s.toast(); s.edit(false); s.edit(true);
  s.p.advance(6_000); s.edit(false); s.frames();
  assert.deepEqual(s.unsaved(), [undefined]);
  // A visible one that Home Assistant takes away for one it doesn't show.
  const taken = securityFrom2027();
  let toasts = [{ wrappedJSObject: { labelText: "Failed" } }];
  taken.p.haHolds["notification-manager"] = { shadowRoot: { querySelectorAll: () => toasts } };
  taken.p.send({ type: "headerAction", key: "ui.common.edit" });
  taken.toast(-1); taken.edit(false);
  taken.p.advance(5_000); taken.frames();
  assert.equal(taken.closes(), 0);
  const [last] = toasts; toasts = [];
  taken.p.emit("toast-closed", { reason: "programmatic" }, [last]);
  taken.p.advance(1_000); taken.frames();
  assert.deepEqual(taken.unsaved(), ["Failed"]);
});

test("a save that fails inside the editor changes nothing: its dialog stays, and Done still goes back", () => {
  const s = securityFrom2027();
  s.p.send({ type: "headerAction", key: "ui.common.edit" });
  s.dialog(true);
  s.toast(); s.frames();
  assert.equal(s.closes(), 0);
  s.dialog(false); // given up
  assert.equal(s.closes(), 0, "still editing");
  s.p.advance(6_000);
  s.edit(false);
  assert.equal(s.closes(), 1);
});

test("settings HA can't read again end its editor, and the page stays with the message", () => {
  const s = securityFrom2027();
  s.p.send({ type: "headerAction", key: "ui.common.edit" });
  s.panel._editMode = false; // the button is drawn away a moment later
  s.toast(-1);
  s.p.mutated(); s.frames();
  s.edit(false);
  s.p.advance(1_000); s.frames();
  assert.equal(s.closes(), 0);
});

test("a save that fails while the editor is on keeps the page if its message is still there at Done", () => {
  for (const name of ["security", "light"]) for (const duration of [0, -1]) {
    const start = () => {
      const s = securityFrom2027(name);
      s.p.send({ type: "headerAction", key: "ui.common.edit" });
      s.toast(duration);
      return s;
    };
    const toast = { wrappedJSObject: { labelText: "Failed" } };
    const showing = (s, toasts) => { s.p.haHolds["notification-manager"] = { shadowRoot: { querySelectorAll: () => toasts } }; };
    const done = (s) => { s.edit(false); s.p.advance(1_000); s.frames(); return s.closes(); };

    const stays = start();
    showing(stays, [toast]);
    stays.p.advance(60_000);
    assert.equal(done(stays), 0, `${name}: it stays until somebody dismisses it`);

    const dismissed = start();
    dismissed.p.emit("toast-closed", { reason: "dismiss" }, [toast]);
    showing(dismissed, [{ wrappedJSObject: { labelText: "Saved" } }]);
    assert.equal(done(dismissed), 1, `${name}: dismissed`);

    // One Home Assistant doesn't show: Vitro says it if it's from right before Done, and nobody does later.
    if (duration !== 0) continue;
    const fresh = start();
    fresh.p.advance(4_000);
    done(fresh);
    assert.deepEqual(fresh.unsaved(), ["Failed"], `${name}: just now`);
    const old = start();
    old.p.advance(6_000);
    done(old);
    assert.deepEqual(old.unsaved(), [undefined], `${name}: a while ago`);
  }
});

test("an error that kept the page after Done lets it go once it's dismissed or its time is over", () => {
  for (const name of ["security", "climate"]) for (const reason of ["dismiss", "timeout"]) for (const early of [true, false]) {
    const what = `${name}, ${reason}, ${early ? "before" : "after"} Done`;
    const s = securityFrom2027(name);
    const toast = { wrappedJSObject: { labelText: "Failed" } }, another = { wrappedJSObject: { labelText: "Failed" } };
    let toasts = [toast];
    s.p.haHolds["notification-manager"] = { shadowRoot: { querySelectorAll: () => toasts } };
    const closed = (el, why, text) => { s.p.emit("toast-closed", { reason: why }, [el ?? { wrappedJSObject: { labelText: text } }]); s.frames(); };
    s.p.send({ type: "headerAction", key: "ui.common.edit" });
    if (early) s.toast();
    else s.panel._pendingSaves = 1; // Done while the last change is still being saved
    s.edit(false);
    if (!early) { s.toast(); s.panel._pendingSaves = 0; }
    s.p.advance(60_000); s.frames();
    assert.equal(s.closes(), 0, `${what}: it's still there`);
    closed(null, reason, "Saved");
    assert.equal(s.closes(), 0, `${what}: another message`);
    toasts = [toast, another];
    closed(another, reason);
    assert.equal(s.closes(), 0, `${what}: one of two`);
    toasts = [toast];
    closed(toast, "programmatic"); // HA's own doing: nobody has read it
    assert.equal(s.closes(), 0, `${what}: not by itself`);
    closed(toast, reason);
    assert.equal(s.closes(), 1, what);
  }
  // Editing again, dismissing the old message is no way back.
  const s = securityFrom2027();
  const toast = { wrappedJSObject: { labelText: "Failed" } };
  s.p.haHolds["notification-manager"] = { shadowRoot: { querySelectorAll: () => [toast] } };
  s.p.send({ type: "headerAction", key: "ui.common.edit" });
  s.toast(); s.edit(false); s.edit(true);
  s.p.emit("toast-closed", { reason: "dismiss" }, [toast]); s.frames();
  assert.equal(s.closes(), 0);
});

test("an earlier error that's still on the page keeps it, and the later one nobody saw is told on the way back", () => {
  for (const reason of ["dismiss", "timeout"]) {
    const s = securityFrom2027();
    const first = { wrappedJSObject: { labelText: "First" } };
    let toasts = [first];
    s.p.haHolds["notification-manager"] = { shadowRoot: { querySelectorAll: () => toasts } };
    const fails = (message, duration) => s.p.emit("hass-notification", { message, duration, dismissable: true }, "ha-panel-security");
    s.p.send({ type: "headerAction", key: "ui.common.edit" });
    fails("First", -1); fails("Second", 0);
    s.edit(false);
    s.p.advance(5_000); s.frames();
    assert.equal(s.closes(), 0, "somebody may be reading it");
    toasts = [];
    s.p.emit("toast-closed", { reason }, [first]); s.frames();
    assert.deepEqual(s.unsaved(), ["Second"], reason);
  }
});

test("a second try after a failed save has the message's whole second again", () => {
  const s = securityFrom2027();
  s.p.send({ type: "headerAction", key: "ui.common.edit" });
  s.toast(); s.edit(false);
  s.p.advance(500); s.frames();
  s.edit(true);
  s.p.advance(100);
  s.toast(); s.edit(false);
  s.p.advance(200); s.frames(); // the first try's second is over
  assert.equal(s.closes(), 0, "this one's message may still come");
  s.p.advance(900); s.frames();
  assert.deepEqual(s.unsaved(), ["Failed"]);
});

test("a panel somebody moved on to while the pencil was awaited is left alone", () => {
  for (const [from, to] of [["light", "climate"], ["security", "light"]]) {
    const s = securityFrom2027(to); // the panel that's there in the end, its pencil ready
    s.p.location.pathname = "/" + from;
    s.p.send({ type: "headerAction", key: "ui.common.edit" });
    s.p.advance(500);
    assert.equal(s.closes(), 0, `${from}: still waiting`);
    s.p.location.pathname = "/" + to;
    s.p.advance(100);
    assert.deepEqual(s.clicks, { pencil: 0, done: 0 }, `${from} to ${to}`);
    assert.equal(s.closes(), 1, "given up at once");
    s.p.advance(6_000);
    assert.deepEqual(s.clicks, { pencil: 0, done: 0 });
    assert.equal(s.closes(), 1);
  }
});

test("an editor somebody opened on the page before the app asked is left as it is, Done unpressed", () => {
  const s = securityFrom2027();
  s.panel._editMode = true; s.render();
  s.p.send({ type: "headerAction", key: "ui.common.edit" });
  s.p.advance(6_000); s.frames();
  assert.deepEqual(s.clicks, { pencil: 0, done: 0 });
  assert.equal(s.closes(), 0);
  s.edit(false);
  assert.equal(s.closes(), 1);
});

test("leaving Security while its editor is on is no way back", () => {
  const s = securityFrom2027();
  s.p.send({ type: "headerAction", key: "ui.common.edit" });
  s.p.lovelace.isConnected = false;
  s.edit(false);
  s.dialog(true); s.dialog(false);
  s.p.advance(1_000); s.frames();
  assert.equal(s.closes(), 0);
});

test("Lights, Climate and Maintenance have the same editor from 2027.1, pressed on their own page only", () => {
  for (const name of ["light", "climate", "maintenance"]) {
    const s = securityFrom2027(name);
    s.p.send({ type: "headerAction", key: "ui.common.edit" });
    s.panel._pendingSaves = 1;
    s.edit(false);
    assert.equal(s.closes(), 0, `${name}: a device is being hidden`);
    s.panel._pendingSaves = 0;
    s.toast(-1);
    s.p.advance(1_000); s.frames();
    assert.equal(s.closes(), 0, `${name}: that failed, and the page says so`);
    s.edit(true); s.edit(false);
    assert.equal(s.closes(), 1, name);
    assert.deepEqual(s.clicks, { pencil: 1, done: 0 }, name);
    // Somebody moved on before the page was ready.
    const other = securityFrom2027(name);
    other.p.location.pathname = "/security";
    other.p.send({ type: "headerAction", key: "ui.common.edit" });
    other.p.advance(6_000);
    assert.deepEqual(other.clicks, { pencil: 0, done: 0 }, name);
  }
});

test("before 2027.1 a failed save keeps Security's dialog open, and closing that goes back", () => {
  const p = page({ hui: true, panel: "ha-panel-security", pathname: "/security" });
  delete p.panelHolds["hui-root"];
  p.panelHolds['ha-icon-button[slot="actionItems"]'] = { click: () => p.emit("show-dialog", { dialogTag: "dialog-edit-security" }) };
  p.send({ type: "headerAction", key: "ui.common.edit" });
  p.emit("hass-notification", { message: "Failed", duration: 0, dismissable: true }, "ha-panel-security");
  p.mutated();
  p.frame(); p.frame();
  const closes = () => p.posted.filter((m) => m.type === "headerClosed").length;
  assert.equal(closes(), 0);
  p.emit("dialog-closed", { dialog: "dialog-edit-security" });
  p.frame(); p.frame();
  assert.equal(closes(), 1);
});

test("a Security page without a pencil goes back by itself, and no other page's button is taken for it", () => {
  for (const panel of ["ha-panel-security", "ha-panel-lovelace"]) {
    const p = page({ hui: true, panel, pathname: "/security" });
    let clicks = 0;
    if (panel === "ha-panel-lovelace") p.panelHolds['ha-icon-button[slot="actionItems"]'] = { click: () => clicks++ };
    p.send({ type: "headerAction", key: "ui.common.edit" });
    for (let i = 0; i < 110; i++) p.advance(50);
    assert.equal(clicks, 0);
    assert.equal(p.posted.filter((m) => m.type === "headerClosed").length, 1);
  }
});

test("the welcome's Learn more is Home Assistant's own button, pressed once, and its dialog goes back when it closes", () => {
  const key = "ui.panel.home.banner.learn_more";
  for (const there of [true, false]) {
    const p = page({ hui: true, panel: "ha-panel-home", pathname: "/home/overview" });
    const closes = () => p.posted.filter((m) => m.type === "headerClosed").length;
    let clicks = 0;
    p.send({ type: "headerAction", key });
    p.advance(500);
    assert.equal(closes(), 0, "the page is still coming");
    if (there) p.panelHolds[".banner ha-button"] = { click: () => { clicks++; p.emit("show-dialog", { dialogTag: "dialog-new-overview" }); } };
    for (let i = 0; i < 110; i++) p.advance(50);
    assert.equal(clicks, there ? 1 : 0);
    assert.equal(closes(), there ? 0 : 1, "dismissed elsewhere: nothing to open");
    if (!there) continue;
    p.emit("dialog-closed", { dialog: "dialog-new-overview" });
    p.frame(); p.frame();
    assert.equal(closes(), 1);
  }
});

test("the dashboard settings link in the welcome's dialog leads there, and isn't overtaken by the way back", () => {
  for (const href of ["/config/lovelace/dashboards", null]) {
    const p = page({ hui: true, panel: "ha-panel-home", pathname: "/home/overview" });
    p.panelHolds[".banner ha-button"] = { click: () => p.emit("show-dialog", { dialogTag: "dialog-new-overview" }) };
    p.send({ type: "headerAction", key: "ui.panel.home.banner.learn_more" });
    p.advance(500);
    // Any other place in the dialog, or its button: that only closes it.
    p.emit("click", {}, [{ localName: "span" }, { localName: "a", getAttribute: () => href }, { localName: "ha-dialog" }]);
    p.emit("dialog-closed", { dialog: "dialog-new-overview" });
    for (let i = 0; i < 4; i++) p.frame();
    p.advance(2_000);
    assert.equal(p.posted.filter((m) => m.type === "headerClosed").length, href ? 0 : 1);
  }
});

test("Assign area fires the Home panel's own event once the page knows the device, and goes back when the dialog closes", () => {
  const key = "ui.panel.lovelace.strategy.home-other-devices.assign_area";
  for (const available of [true, false]) {
    const hass = { devices: { porch: {} } };
    const p = page({ hui: true, panel: "ha-panel-home", pathname: "/home/other-devices", hass, clone: available ? (x) => x : null });
    const fired = [];
    p.huiElement.dispatchEvent = (e) => {
      fired.push([e.type, JSON.parse(JSON.stringify(e.detail))]);
      p.emit("show-dialog", { dialogTag: "dialog-device-registry-detail" }); // ha-panel-home.ts opens it in the handler
    };
    p.send({ type: "headerAction", key, device: "desk" });
    p.advance(500);
    assert.deepEqual(fired, [], "the device isn't there yet");
    hass.devices.desk = {};
    p.advance(100);
    p.send({ type: "headerAction", key, device: "porch" });
    p.advance(1_000);
    assert.deepEqual(fired, [["ll-custom", { action: "fire-dom-event", home_panel: { type: "assign_area", device_id: "desk" } }]]);
    p.emit("show-dialog", { dialogTag: "dialog-area-registry-detail" }); // the area picker's "Add new area"
    p.emit("dialog-closed", { dialog: "dialog-area-registry-detail" });
    p.frame(); p.frame();
    const closes = () => p.posted.filter((m) => m.type === "headerClosed").length;
    assert.equal(closes(), 0, "the device's own dialog is open");
    p.emit("dialog-closed", { dialog: "dialog-device-registry-detail" });
    p.frame(); p.frame();
    assert.equal(closes(), 1);
  }
});

test("Assign area waits for the Home panel's own registry, and goes back once if it never knows the device", () => {
  // 2027.1's ha-panel-home.ts looks the device up in a registry of its own and does nothing without it, even when hass has it.
  const key = "ui.panel.lovelace.strategy.home-other-devices.assign_area";
  for (const late of [true, false]) {
    const p = page({ hui: true, panel: "ha-panel-home", pathname: "/home/other-devices", hass: { devices: { desk: {} } } });
    let known = false;
    let events = 0;
    let opened = 0;
    p.huiElement.dispatchEvent = () => {
      events++;
      if (!known) return;
      opened++;
      p.emit("show-dialog", { dialogTag: "dialog-device-registry-detail" });
    };
    const closes = () => p.posted.filter((m) => m.type === "headerClosed").length;
    const wait = (ms) => { for (let t = 0; t < ms; t += 50) p.advance(50); };
    p.send({ type: "headerAction", key, device: "desk" });
    wait(1_000);
    assert.equal(closes(), 0, "still waiting");
    known = late;
    wait(6_000);
    assert.equal(opened, late ? 1 : 0);
    assert.equal(closes(), late ? 0 : 1);
    const asked = events;
    if (late) {
      p.emit("dialog-closed", { dialog: "dialog-device-registry-detail" });
      p.frame(); p.frame();
    }
    wait(6_000);
    assert.equal(events, asked, "never asked again");
    assert.equal(closes(), 1);
  }
});

test("Assign area does nothing for a device that's gone, without one, or away from Other devices, and goes back", () => {
  const key = "ui.panel.lovelace.strategy.home-other-devices.assign_area";
  for (const [device, pathname] of [["gone", "/home/other-devices"], ["constructor", "/home/other-devices"], [undefined, "/home/other-devices"],
    ["desk", "/home/overview"], ["desk", "/lovelace/other-devices"]]) {
    const p = page({ hui: true, panel: "ha-panel-home", pathname, hass: { devices: { desk: {} } } });
    p.huiElement.dispatchEvent = () => assert.fail(`${device} on ${pathname}`);
    p.send({ type: "headerAction", key, device });
    for (let i = 0; i < 110; i++) p.advance(50);
    assert.equal(p.posted.filter((m) => m.type === "headerClosed").length, 1);
  }
});

test("wide dashboard buttons use HA's own translated label, only in the top document", () => {
  for (const frame of [false, true]) {
    const p = page({ hui: true, frame, hass: { localize: () => "Rechercher" } });
    const hits = [];
    const button = (label) => ({ wrappedJSObject: { label }, click: () => hits.push(label) });
    p.huiRoot.querySelectorAll = (sel) => sel.includes("ha-icon-button")
      ? [button("Wrong"), button("Rechercher ")] : [];
    p.send({ type: "headerAction", key: "ui.panel.lovelace.menu.search_home_assistant" });
    p.frame();
    assert.deepEqual(hits, frame ? [] : ["Rechercher "]);
  }
});

test("Add opens HA's mobile list or calls its wide child action, and the drawer closes separately", () => {
  const key = "ui.panel.lovelace.menu.add";
  const p = page({ hui: true });
  const hits = [];
  const item = { value: key, data: { subItems: [{}] } };
  const dropdown = { dispatchEvent: (event) => {
    assert.equal(event.type, "wa-select");
    assert.equal(event.detail.item, item);
    hits.push("sheet");
  } };
  p.huiRoot.querySelectorAll = () => [{ wrappedJSObject: item, closest: () => dropdown }];
  p.send({ type: "headerAction", key });
  const q = page({ hui: true });
  const child = { value: "ui.panel.lovelace.menu.create_area", data: { action: () => hits.push("area") } };
  q.huiRoot.querySelectorAll = () => [{ wrappedJSObject: child }];
  q.send({ type: "headerAction", key: child.value });
  const drawer = page({ hui: true });
  drawer.huiRoot.querySelector = (sel) => sel === "ha-menu-button" ? {
    shadowRoot: { querySelector: () => ({ click: () => hits.push("sidebar") }) },
  } : null;
  drawer.send({ type: "headerAction", key: "ui.sidebar.sidebar_toggle" });
  drawer.emit("hass-drawer-closed");
  drawer.frame(); drawer.frame();
  assert.deepEqual(hits, ["sheet", "area", "sidebar"]);
  assert.equal(drawer.posted.filter((m) => m.type === "headerClosed").length, 1);
});

test("mobile Add uses Gecko's clone when available and a page object otherwise", () => {
  const key = "ui.panel.lovelace.menu.add";
  for (const available of [true, false]) {
    const detail = {};
    let delivered;
    const clone = available ? () => detail : null;
    const p = page({ hui: true, clone });
    const item = { value: key, data: { subItems: [{}] } };
    const dropdown = { dispatchEvent: (event) => { delivered = event.detail; } };
    p.huiRoot.querySelectorAll = () => [{ wrappedJSObject: item, closest: () => dropdown }];
    p.send({ type: "headerAction", key });
    assert.equal(delivered.item, item);
    assert.equal(delivered === detail, available);
  }
});

test("a late kiosk setting hides the dock on HA's already running page", () => {
  const p = page({ hui: true, hass: { dockedSidebar: "docked" } });
  p.send({ type: "config", config: { hideSidebar: true } });
  assert.equal(p.items.dockedSidebar, '"always_hidden"');
  assert.deepEqual(p.events.filter((e) => e.type === "hass-dock-sidebar").map((e) => e.detail.dock), ["always_hidden"]);
});

test("opening a non-kiosk page keeps the browser's own sidebar preference", async () => {
  for (const value of ['"auto"', '"always_hidden"', '"docked"', undefined]) {
    const p = page({ hui: true, storage: value ? { dockedSidebar: value } : {} });
    assert.equal(p.items.dockedSidebar, value, "before the app sends its settings");
    const ask = p.posted.find((m) => m.type === "config");
    p.send({ type: "reply", id: ask.id, config: { hideSidebar: false } });
    await new Promise((r) => setImmediate(r));
    assert.equal(p.items.dockedSidebar, value);
  }
});

// #2890: turning Hide sidebar off brings back the dock the kiosk hid, and only that one.
const docks = (p) => p.events.filter((e) => e.type === "hass-dock-sidebar").map((e) => e.detail.dock);

test("turning Hide sidebar off brings back the dock the kiosk hid", () => {
  const p = page({ hui: true, hass: { dockedSidebar: "auto" }, storage: { dockedSidebar: '"auto"' } });
  p.send({ type: "config", config: { hideSidebar: true } });
  assert.equal(p.items.dockedSidebar, '"always_hidden"');
  assert.equal(p.items.glassworksDockedSidebar, '"auto"', "what HA held before");
  p.send({ type: "config", config: { hideSidebar: false } });
  assert.equal(p.items.dockedSidebar, '"auto"');
  assert.equal(p.items.glassworksDockedSidebar, undefined);
  assert.deepEqual(docks(p), ["always_hidden", "auto"]);
});

test("with no dock stored before, turning it off goes back to HA's default", () => {
  const p = page({ hui: true, hass: {}, storage: {} });
  p.send({ type: "config", config: { hideSidebar: true } });
  assert.equal(p.items.glassworksDockedSidebar, "none");
  p.send({ type: "config", config: { hideSidebar: false } });
  assert.equal(p.items.dockedSidebar, undefined, "no key, as before");
  assert.equal(p.items.glassworksDockedSidebar, undefined);
  assert.deepEqual(docks(p), ["always_hidden", "docked"]);
});

test("a user's own Always hide the sidebar stays theirs", () => {
  // Past the one-time pass below: an always_hidden the kiosk didn't mark is the user's.
  const p = page({ hui: true, hass: { dockedSidebar: "always_hidden" }, storage: { dockedSidebar: '"always_hidden"', glassworksDockMigrated: "1" } });
  p.send({ type: "config", config: { hideSidebar: true } });
  assert.equal(p.items.glassworksDockedSidebar, undefined, "the kiosk didn't hide it: nothing of its own to undo");
  p.send({ type: "config", config: { hideSidebar: false } });
  assert.equal(p.items.dockedSidebar, '"always_hidden"');
  assert.deepEqual(docks(p), ["always_hidden"]);
});

test("a dock changed since the kiosk hid it stays as it is", () => {
  const p = page({ hui: true, hass: { dockedSidebar: "auto" }, storage: { dockedSidebar: '"auto"' } });
  p.send({ type: "config", config: { hideSidebar: true } });
  p.items.dockedSidebar = '"docked"'; // the user, or HA, since
  p.send({ type: "config", config: { hideSidebar: false } });
  assert.equal(p.items.dockedSidebar, '"docked"');
  assert.equal(p.items.glassworksDockedSidebar, undefined, "the marker goes either way");
  assert.deepEqual(docks(p), ["always_hidden"]);
});

test("on, off and on again hides it again, and off again brings it back", () => {
  const p = page({ hui: true, hass: { dockedSidebar: "auto" }, storage: { dockedSidebar: '"auto"' } });
  for (const hide of [true, false, true, false]) p.send({ type: "config", config: { hideSidebar: hide } });
  assert.equal(p.items.dockedSidebar, '"auto"');
  assert.equal(p.items.glassworksDockedSidebar, undefined);
  assert.deepEqual(docks(p), ["always_hidden", "auto", "always_hidden", "auto"]);
});

test("a page opened after Hide sidebar was turned off brings the dock back from the app's reply", async () => {
  const p = page({ hui: true, hass: {}, storage: { dockedSidebar: '"always_hidden"', glassworksDockedSidebar: '"docked"' } });
  const ask = p.posted.find((m) => m.type === "config");
  p.send({ type: "reply", id: ask.id, config: { hideSidebar: false } });
  await new Promise((r) => setImmediate(r));
  assert.equal(p.items.dockedSidebar, '"docked"');
  assert.equal(p.items.glassworksDockedSidebar, undefined);
  assert.deepEqual(docks(p), ["docked"]);
});

test("a sidebar the kiosk hid before this update comes back too", () => {
  // The kiosk used to rewrite always_hidden on every load while Hide sidebar was on, without a marker. The first run of
  // this code finding it unmarked with the setting on takes it as the kiosk's, once.
  const p = page({ hui: true, hass: { dockedSidebar: "always_hidden" }, storage: { dockedSidebar: '"always_hidden"' } });
  p.send({ type: "config", config: { hideSidebar: true } });
  assert.equal(p.items.glassworksDockedSidebar, "none", "HA's default before the old kiosk hid it: nothing older is known");
  assert.equal(p.items.glassworksDockMigrated, "1");
  p.send({ type: "config", config: { hideSidebar: false } });
  assert.equal(p.items.dockedSidebar, undefined);
  assert.equal(p.items.glassworksDockedSidebar, undefined);
  assert.deepEqual(docks(p), ["always_hidden", "docked"]);
});

test("a first run with Hide sidebar off leaves an unmarked always_hidden alone, for good", () => {
  // Whose it is can't be told, and HA's menu button still opens the sidebar.
  const p = page({ hui: true, hass: { dockedSidebar: "always_hidden" }, storage: { dockedSidebar: '"always_hidden"' } });
  p.send({ type: "config", config: { hideSidebar: false } });
  assert.equal(p.items.dockedSidebar, '"always_hidden"');
  assert.equal(p.items.glassworksDockedSidebar, undefined);
  assert.equal(p.items.glassworksDockMigrated, "1", "the one-time pass is spent");
  p.send({ type: "config", config: { hideSidebar: true } });
  assert.equal(p.items.glassworksDockedSidebar, undefined, "turning it on later doesn't claim it");
  p.send({ type: "config", config: { hideSidebar: false } });
  assert.equal(p.items.dockedSidebar, '"always_hidden"');
  assert.deepEqual(docks(p), ["always_hidden"]);
});

test("a page opened with ?kiosk=0 or ?edit=1 brings back the dock the kiosk hid", () => {
  for (const search of ["?kiosk=0", "?edit=1"]) {
    const storage = { dockedSidebar: '"always_hidden"', glassworksDockedSidebar: '"auto"', glassworksDockMigrated: "1" };
    const p = page({ search, hui: true, hass: { dockedSidebar: "always_hidden" }, storage });
    p.send({ type: "config", config: { hideSidebar: true } });
    assert.equal(p.items.dockedSidebar, '"auto"', search);
    assert.equal(p.items.glassworksDockedSidebar, undefined, search);
    assert.deepEqual(docks(p), ["auto"], search);
  }
});

test("sidebar notifications open HA's drawer once, and the dock command only accepts native modes", () => {
  const p = page({ hui: true, hass: {} });
  p.send({ type: "config", config: { hideSidebar: false } });
  p.send({ type: "sidebarDock", dock: "bad" });
  p.send({ type: "sidebarDock", dock: "auto" });
  p.send({ type: "headerAction", key: "ui.notification_drawer.title" });
  p.send({ type: "headerAction", key: "ui.notification_drawer.title" });
  assert.equal(p.items.dockedSidebar, '"auto"');
  assert.deepEqual(p.events.filter((e) => e.type.startsWith("hass-")).map((e) => e.type),
    ["hass-dock-sidebar", "hass-show-notifications"]);
  const frame = page({ hui: true, frame: true });
  frame.send({ type: "sidebarDock", dock: "auto" });
  assert.notEqual(frame.items.dockedSidebar, '"auto"');
});

test("the wide sidebar handoff stays on HA when the drawer is already docked", () => {
  for (const dockedSidebar of ["auto", "docked"]) {
    const p = page({ hui: true, hass: { dockedSidebar } });
    p.huiElement.wrappedJSObject.narrow = false;
    p.send({ type: "headerAction", key: "ui.sidebar.sidebar_toggle" });
    for (let i = 0; i < 105; i++) p.advance(50);
    assert.equal(p.posted.filter((m) => m.type === "headerClosed").length, 0);
  }
});

test("a native sidebar hold sends ha-sidebar's menu its own hold once, then waits for HA's editor to close", () => {
  for (const clone of [(x) => x, null]) {
    const actions = [];
    const menu = { dispatchEvent: (event) => actions.push([event.type, event.detail.action]) };
    const sidebar = { shadowRoot: { querySelector: (sel) => (sel === ".menu" ? menu : null) } };
    const p = page({ hui: true, sidebar, clone });
    p.send({ type: "headerAction", key: "ui.sidebar.edit_sidebar" });
    p.send({ type: "headerAction", key: "ui.sidebar.edit_sidebar" });
    assert.deepEqual(actions, [["action", "hold"]]);
    const closes = () => p.posted.filter((m) => m.type === "headerClosed").length;
    p.emit("show-dialog", { dialogTag: "dialog-edit-sidebar" });
    p.frame(); p.frame();
    assert.equal(closes(), 0);
    p.emit("dialog-closed", { dialog: "dialog-edit-sidebar" });
    p.frame(); p.frame();
    assert.equal(closes(), 1);
  }
});

test("the sidebar hold waits for ha-sidebar to render, and a frame never sends it", () => {
  const actions = [];
  const menu = { dispatchEvent: (event) => actions.push(event.detail.action) };
  let rendered = null;
  const sidebar = { shadowRoot: { querySelector: (sel) => (sel === ".menu" ? rendered : null) } };
  const p = page({ hui: true, sidebar });
  p.send({ type: "headerAction", key: "ui.sidebar.edit_sidebar" });
  p.advance(200);
  assert.deepEqual(actions, []);
  rendered = menu;
  p.advance(50);
  assert.deepEqual(actions, ["hold"]);
  const frame = page({ hui: true, frame: true, sidebar: { shadowRoot: { querySelector: () => menu } } });
  frame.send({ type: "headerAction", key: "ui.sidebar.edit_sidebar" });
  frame.advance(500);
  assert.deepEqual(actions, ["hold"]);
});

test("navigate opens a view in place, and the one that shows is no new step for Back", () => {
  const p = page({ hui: true, search: "", pathname: "/lovelace/0" });
  const go = (path, replace = false) => p.send({ type: "navigate", url: "https://homeassistant.local" + path, replace });
  go("/lovelace/0");
  assert.deepEqual(p.steps, ["/lovelace/0"]);
  // Asked for one after another, before the app hears of either: the last one is where the page ends up.
  go("/lovelace/1");
  go("/lovelace/0");
  go("/lovelace/0");
  assert.deepEqual(p.steps, ["/lovelace/0", "/lovelace/1", "/lovelace/0"]);
  p.location.search = "?edit=1";
  go("/lovelace/0");
  assert.equal(p.steps.length, 4, "the same view behind a query is another address");
  go("/lovelace/2", true);
  assert.deepEqual(p.steps.slice(3), ["/lovelace/2"]);
  assert.equal(p.events.filter((e) => e.type === "location-changed").length, 6, "Home Assistant hears of each");
  p.send({ type: "navigate", url: "https://example.com/lovelace/3" });
  assert.equal(p.location.pathname, "/lovelace/2");
});

test("moreInfo opens the entity's dialog with Home Assistant's own event", () => {
  const p = page({ hui: true });
  p.send({ type: "moreInfo", entityId: "sensor.washer_state", base: "https://homeassistant.local" });
  const e = p.events.find((x) => x.type === "hass-more-info");
  assert.ok(e, "the event Home Assistant's more-info mixin listens for");
  assert.deepEqual({ ...e.detail }, { entityId: "sensor.washer_state" });
  assert.equal(e.bubbles, true);
  assert.equal(e.composed, true);
});

test("moreInfo does nothing before Home Assistant is on the page, in a frame, or without an entity", () => {
  const early = page();
  early.send({ type: "moreInfo", entityId: "sensor.washer_state", base: "https://homeassistant.local" });
  assert.deepEqual(early.events.filter((x) => x.type === "hass-more-info"), []);
  const inFrame = page({ hui: true, frame: true });
  inFrame.send({ type: "moreInfo", entityId: "sensor.washer_state", base: "https://homeassistant.local" });
  assert.deepEqual(inFrame.events.filter((x) => x.type === "hass-more-info"), []);
  const none = page({ hui: true });
  none.send({ type: "moreInfo", base: "https://homeassistant.local" });
  none.send({ type: "moreInfo", entityId: "", base: "https://homeassistant.local" });
  assert.deepEqual(none.events.filter((x) => x.type === "hass-more-info"), []);
});

test("moreInfo is for the panel's own Home Assistant only", () => {
  const opened = (opts, base) => {
    const p = page({ hui: true, ...opts });
    p.send({ type: "moreInfo", entityId: "sensor.washer_state", ...(base === undefined ? {} : { base }) });
    return p.events.filter((x) => x.type === "hass-more-info").length;
  };
  assert.equal(opened({}, "https://homeassistant.local/lovelace/0"), 1);
  assert.equal(opened({ origin: "https://example.com" }, "https://homeassistant.local"), 0);
  assert.equal(opened({}, "https://homeassistant.local:8123"), 0);
  assert.equal(opened({}, undefined), 0);
  assert.equal(opened({}, "not an address"), 0);
});

test("viewport shrink scrolls a shadow-DOM focused input back into view (#5569)", () => {
  const scrolls = [];
  const input = {
    localName: "input",
    type: "text",
    getBoundingClientRect: () => ({ top: 470, bottom: 494, height: 24, width: 400 }),
    scrollIntoView: (opts) => scrolls.push({ ...opts }),
  };
  const haInput = { shadowRoot: { activeElement: input } };
  const chat = { shadowRoot: { activeElement: haInput } };
  const scroller = {
    overflowY: "auto",
    scrollHeight: 448,
    clientHeight: 354,
    getBoundingClientRect: () => ({ top: 68, bottom: 422 }),
    shadowRoot: { activeElement: chat },
  };
  input.getRootNode = () => ({ host: haInput });
  haInput.getRootNode = () => ({ host: chat });
  chat.parentElement = scroller;
  const p = page({ launchScreen: false, innerHeight: 800, activeElement: scroller });

  p.resize(422);
  p.frame();
  assert.deepEqual(scrolls, [{ block: "center", inline: "nearest" }]);

  // Growing the viewport again (keyboard dismissed) does not scroll.
  p.resize(800);
  p.frame();
  assert.equal(scrolls.length, 1);

  // A second shrink (keyboard suggestion bar grows taller) scrolls again if covered.
  p.resize(422);
  p.frame();
  p.resize(390);
  p.frame();
  assert.equal(scrolls.length, 3);
});

test("viewport shrink respects an ancestor scroll container's own bottom clip (#5569)", () => {
  const scrolls = [];
  // Centered modal ends at y=470 inside a 510px viewport; input at y=480..504 is inside window but clipped by modal.
  const input = {
    localName: "input",
    type: "text",
    getBoundingClientRect: () => ({ top: 480, bottom: 504, height: 24, width: 400 }),
    scrollIntoView: (opts) => scrolls.push({ ...opts }),
  };
  const scroller = {
    overflowY: "auto",
    scrollHeight: 448,
    clientHeight: 362,
    getBoundingClientRect: () => ({ top: 108, bottom: 470 }),
  };
  input.parentElement = scroller;
  const p = page({ launchScreen: false, innerHeight: 900, activeElement: input });

  p.resize(510);
  p.frame();
  assert.deepEqual(scrolls, [{ block: "center", inline: "nearest" }]);
});

test("viewport shrink follows assignedSlot into a host shadow-DOM scroller (#5569)", () => {
  const scrolls = [];
  // Light-DOM child of <ha-dialog> is projected into <slot> inside the dialog's shadow-root scroller
  // ending at y=420 inside a 510px viewport; input at y=430..454 is inside window (510 - 24 = 486)
  // but clipped below the shadow-DOM scroller's bottom (420).
  const host = { overflowY: "visible", scrollHeight: 420, clientHeight: 420 };
  const scroller = {
    overflowY: "auto",
    scrollHeight: 520,
    clientHeight: 320,
    getBoundingClientRect: () => ({ top: 100, bottom: 420 }),
    getRootNode: () => ({ host }),
  };
  const slot = { parentElement: scroller };
  const input = {
    localName: "input",
    type: "text",
    parentElement: host,
    assignedSlot: slot,
    getBoundingClientRect: () => ({ top: 430, bottom: 454, height: 24, width: 400 }),
    scrollIntoView: (opts) => scrolls.push({ ...opts }),
  };
  const p = page({ launchScreen: false, innerHeight: 900, activeElement: input });

  p.resize(510);
  p.frame();
  assert.deepEqual(scrolls, [{ block: "center", inline: "nearest" }]);
});

test("viewport shrink leaves already-visible inputs and non-text inputs alone (#5569)", () => {
  const scrolls = [];
  // Assist dialog input at y=354..376 inside a 422px viewport: plenty of room above keyboard.
  const visibleInput = {
    localName: "input",
    type: "text",
    getBoundingClientRect: () => ({ top: 354, bottom: 376, height: 22, width: 400 }),
    scrollIntoView: (opts) => scrolls.push({ ...opts }),
  };
  const p = page({ launchScreen: false, innerHeight: 800, activeElement: visibleInput });
  p.resize(422);
  p.frame();
  assert.deepEqual(scrolls, []);

  // Button input never scrolls.
  const button = {
    localName: "input",
    type: "button",
    getBoundingClientRect: () => ({ top: 500, bottom: 540, height: 40, width: 100 }),
    scrollIntoView: (opts) => scrolls.push({ ...opts }),
  };
  p.document.activeElement = button;
  p.resize(380);
  p.frame();
  assert.deepEqual(scrolls, []);

  // Tall textarea uses block: "nearest" only when completely outside the viewport.
  const tall = {
    localName: "textarea",
    getBoundingClientRect: () => ({ top: 50, bottom: 450, height: 400, width: 400 }),
    scrollIntoView: (opts) => scrolls.push({ ...opts }),
  };
  p.document.activeElement = tall;
  p.resize(350);
  p.frame();
  assert.deepEqual(scrolls, [], "partially visible tall textarea keeps caret position");

  tall.getBoundingClientRect = () => ({ top: 400, bottom: 800, height: 400, width: 400 });
  p.resize(300);
  p.frame();
  assert.deepEqual(scrolls, [{ block: "nearest", inline: "nearest" }]);
});

test("only the native port asks the helper to stop capture, without a page-supplied target", async () => {
  const p = page();
  p.emit("stopCapture", {});
  assert.deepEqual(p.toBackground, []);
  p.send({ type: "stopCapture", request: 3, tabId: 42 });
  assert.deepEqual(p.toBackground, [{ type: "stopCapture", request: 3 }]);
  await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(p.posted.find(m => m.type === "captureStopped"), { type: "captureStopped", request: 3, ok: true });
});

test("the helper only revokes in the sending tab, including nested frames", async () => {
  const script = name => readFileSync(resolve(dirname(process.env.CONTENT_JS), name), "utf8");
  const calls = [];
  const frame = (id, children = []) => ({
    children,
    currentWindowGlobal: { getActor: () => ({ sendQuery: name => calls.push([id, name]) }) },
  });
  const tree = frame(1, [frame(2, [frame(3)]), frame(4)]);
  const tab = { browser: { browsingContext: tree } };
  const context = { extension: { tabManager: { get(id) {
    assert.equal(id, 7);
    return tab;
  } } } };
  const parent = { ExtensionAPI: class {}, ChromeUtils: { registerWindowActor() {} } };
  vm.runInNewContext(script("capture.js"), parent);
  const api = new parent.glassworksCapture();
  const browser = api.getAPI(context);
  let receive, installed;
  browser.runtime = {
    onInstalled: { addListener: fn => { installed = fn; } },
    onMessage: { addListener: fn => { receive = fn; } },
  };
  vm.runInNewContext(script("background.js"), { browser });
  installed();
  const sender = { tab: { id: 7 }, frameId: 0 };
  const stop = { type: "stopCapture", request: 1, tabId: 8 };
  await receive({ tabId: 8 }, sender);
  await receive(stop, { ...sender, frameId: 1 });
  await receive(stop, {});
  assert.deepEqual(calls, []);
  const pending = receive(stop, sender);
  assert.equal(receive(stop, sender), pending);
  assert.equal(await pending, true);
  browser.glassworksCapture = api.getAPI(context).glassworksCapture;
  assert.equal(receive(stop, sender), pending, "a late retry must leave a new stream alone");
  assert.deepEqual(calls.sort(), [1, 2, 3, 4].map(id => [id, "Stop"]));
  calls.length = 0;
  const next = { ...stop, request: 2 };
  const child = tree.children[0];
  child.currentWindowGlobal.getActor = () => { throw new Error("actor unavailable"); };
  await assert.rejects(receive(next, sender), /actor unavailable/);
  assert.deepEqual(calls.sort(), [1, 3, 4].map(id => [id, "Stop"]));
  child.currentWindowGlobal.getActor = () => ({
    sendQuery() { child.currentWindowGlobal = null; throw new Error("gone"); },
  });
  assert.equal(await receive(next, sender), true);
  calls.length = 0;
  assert.equal(await receive(stop, sender), true);
  assert.deepEqual(calls, []);
});
