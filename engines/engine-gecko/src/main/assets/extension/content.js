/* global browser, cloneInto, exportFunction, continueMoreInfo */
/* Glassworks helper content script (MIT).
 *
 * - Kiosk mode for Home Assistant: hides the dashboard header (toolbar) and the sidebar.
 *   Disable per page with ?kiosk=0, while editing (?edit=1 or edit mode), or globally in the app settings.
 * - Exposes panel state to the page as `window.glassworks` and a `glassworks-state` DOM event.
 *   `window.s1kiosk` and `s1kiosk-state` stay, the same object and event, for dashboards written before (#22).
 * - External auth bridge (only on pages the app loaded with ?external_auth=1, i.e. once the panel
 *   is signed in with the QR code): `window.externalApp` with getExternalAuth / revokeExternalAuth /
 *   externalBus, the "V1" interface the HA frontend uses for the Android Companion app
 *   (frontend src/external_app/external_auth.ts, external_messaging.ts; src/data/external.ts).
 *   Tokens come from the app over native messaging; the app checks the page origin.
 * - Reports the Lovelace dashboard list (`lovelace/dashboards/list` over the page's own HA
 *   connection) to the app on load and every 10 min, for the ESPHome "Dashboard" select.
 */
(() => {
  "use strict";
  const APP = "glassworks";
  const maxRecorderValueBytes = 64 * 1024;
  const recorderKeys = ["historySourceFilters", "logbookSourceFilters", "historyPickedValue", "logbookPickedValue"];

  // Only native messages reach this handler. Validate the entire change before touching storage.
  function recorderPatch(m) {
    const patch = m.patch;
    if (!Number.isInteger(m.seq) || !patch || typeof patch !== "object") return null;
    const keys = Object.keys(patch);
    if (!keys.length || !keys.every(k => recorderKeys.includes(k))) return null;
    if (keys.some(k => k.startsWith("history") !== keys[0].startsWith("history"))) return null;
    for (const k of keys) {
      const raw = patch[k];
      if (typeof raw !== "string" || raw.length > maxRecorderValueBytes) return null;
      if (new TextEncoder().encode(raw).length > maxRecorderValueBytes) return null;
      const value = JSON.parse(raw);
      if (!value || typeof value !== "object" || Array.isArray(value)) return null;
    }
    return keys;
  }

  function handleRecorder(reader, m) {
    if (window !== window.top || m?.origin !== location.origin) return;
    const writing = m.type === "writeRecorder";
    if (!writing && m.type !== "readRecorder") return;
    const reply = { type: "recorder" };
    if (Number.isInteger(m.seq)) reply.seq = m.seq;
    try {
      const keys = writing ? recorderPatch(m) : [];
      if (!keys) return;
      for (const k of keys) localStorage.setItem(k, m.patch[k]);
      const values = {};
      for (const k of recorderKeys) {
        const value = localStorage.getItem(k);
        if (value !== null) values[k] = value;
      }
      if (writing) reply.written = keys.every(k => values[k] === m.patch[k]);
      reply.json = JSON.stringify(values);
    } catch (_) { /* No json means storage was unavailable. */ }
    reader.postMessage(reply);
  }

  // A warm session uses this exact document. Stop before the kiosk code touches sidebar preferences.
  if (location.pathname === "/static/icons/favicon-16x16.png" && location.search === "?glassworks_recorder=1") {
    if (window !== window.top) return;
    try {
      const reader = browser.runtime.connectNative(APP);
      reader.onMessage.addListener((m) => handleRecorder(reader, m));
    } catch (_) { /* A missing port times out to the frontend. */ }
    return;
  }
  const params = new URLSearchParams(location.search);
  const kioskDisabled = params.get("kiosk") === "0";
  const disabledByUrl = kioskDisabled || params.get("edit") === "1";

  let cfg = { hideHeader: true, hideSidebar: true, pageStorage: false };

  // ---- Home Assistant's launch screen, at night (#63 round 5) ----------------------------------------
  // HA's index.html starts with its own launch screen on #fafafa: the logo (.ha-lockup), an info box
  // (#ha-launch-screen-info-box, empty during a normal load; the frontend writes why it couldn't start
  // there) and the Open Home Foundation attribution (.ohf-logo). However the app times the end of its
  // connecting screen, on the S1 that splash could still be what Gecko last painted (round 5 panel run:
  // one white frame in two cold starts). So it draws at night: the background is the night colour, the
  // logo and the attribution are hidden, and the info box stays readable in a light colour, so a failed
  // start still says why. Every rule is scoped to the launch screen being there (:has), and the style is
  // removed once the frontend has removed it. Not on a page the person opened with ?kiosk=0 or ?edit=1.
  const LAUNCH_CSS = `
    html:has(#ha-launch-screen), html:has(#ha-launch-screen) body { background: #0a0b0f !important; }
    #ha-launch-screen { background: #0a0b0f !important; }
    #ha-launch-screen .ha-lockup, #ha-launch-screen .ohf-logo { visibility: hidden !important; }
    #ha-launch-screen #ha-launch-screen-info-box { color: #f4f4f5 !important; }
  `;
  let launchStyle = null;
  if (!disabledByUrl) {
    try {
      launchStyle = document.createElement("style");
      launchStyle.id = "glassworks-launch";
      launchStyle.textContent = LAUNCH_CSS;
      (document.head || document.documentElement).appendChild(launchStyle);
    } catch (e) { launchStyle = null; /* not fatal: the connecting screen still covers it */ }
  }
  function dropLaunchStyle() {
    if (!launchStyle) return;
    try { launchStyle.remove(); } catch (e) { /* gone with the page */ }
    launchStyle = null;
  }

  // With the header hidden, its height is 0 for everything under hui-root too: cards that size
  // themselves as `calc(100vh - var(--header-height))` otherwise end 56 CSS px short and leave a
  // blank strip at the bottom of the screen (issue #7).
  //
  // A subview keeps HA's toolbar, its back arrow and title, so a panel that opens one can always
  // leave it (#1001). hui-root (frontend 20261125.1) marks a subview only by what it draws: a
  // `ha-icon-button-arrow-prev` in its `.header` where a view has the menu button. So every rule
  // that hides the header is scoped to hui-root's top `div` not holding that arrow (:has, Gecko 121+;
  // the legacy engine's GeckoView 144 has it too), and HA's own header height and view padding stay
  // on a subview. Its search, Assist and menu buttons stay hidden: the kiosk keeps HA's menus away.
  // The same string is in tools/vitro-parity/capture.mjs, the parity extension
  // (engines/engine-vitro/src/androidTest/assets/parity-extension/content.js) and
  // tools/showcase/render.mjs; Vitro draws the subview's toolbar to match (subviewBackRow).
  const HUI_CSS = `
    :host > div:not(:has(.header ha-icon-button-arrow-prev)) { --header-height: 0px !important; }
    :host > div:not(:has(.header ha-icon-button-arrow-prev)) .header { display: none !important; }
    :host > div:not(:has(.header ha-icon-button-arrow-prev)) #view { padding-top: 0 !important; min-height: 100vh !important; }
    .header .action-items { display: none !important; }
  `;

  function sr(el) { return el && el.shadowRoot; }

  function addStyle(root, id, css) {
    if (!root || root.querySelector("style#" + id)) return;
    const s = document.createElement("style");
    s.id = id;
    s.textContent = css;
    root.appendChild(s);
  }

  function removeStyle(root, id) {
    const s = root && root.querySelector("style#" + id);
    if (s) s.remove();
  }

  function dockSidebar(main, dock) {
    const clone = globalThis.cloneInto;
    const detail = typeof clone === "function" ? clone({}, window) : globalThis.createObjectIn(window);
    detail.dock = dock;
    main.dispatchEvent(new CustomEvent("hass-dock-sidebar", { detail, bubbles: true, composed: true }));
  }

  function isEditing(panel, huiRoot) {
    return new URLSearchParams(location.search).get("edit") === "1" ||
      Boolean(panel?.wrappedJSObject?.lovelace?.editMode) ||
      Boolean(sr(panel)?.querySelector("hui-editor")) ||
      Boolean(huiRoot && huiRoot.querySelector(".edit-mode, hui-editor, .header.edit-mode"));
  }

  function currentEditing() {
    const ha = document.querySelector("home-assistant");
    const main = sr(ha) && sr(ha).querySelector("home-assistant-main");
    const panel = sr(main) && sr(main).querySelector("ha-panel-lovelace");
    const huiRoot = sr(sr(panel) && sr(panel).querySelector("hui-root"));
    return isEditing(panel, huiRoot);
  }

  // The dock HA's running page is still to be told: "always_hidden" while the kiosk hides the sidebar, or the
  // dock it hid once Hide sidebar is off again (#2890).
  let dockWhenReady = null;
  let configApplied = false;
  let onConfig = [];
  /** Runs [run] once the app's settings are here, or after [ms] without them. Never before the caller is done. */
  function onceConfigured(run, ms) {
    let done = false;
    const go = () => { if (!done) { done = true; run(); } };
    if (!configApplied) onConfig.push(go);
    setTimeout(go, configApplied ? 0 : ms);
  }
  let lastEditing = false;
  function apply() {
    const ha = document.querySelector("home-assistant");
    if (!ha) return;
    const main = sr(ha) && sr(ha).querySelector("home-assistant-main");
    const panel = sr(main) && sr(main).querySelector("ha-panel-lovelace");
    const hui = sr(panel) && sr(panel).querySelector("hui-root");
    const huiRoot = sr(hui);
    // Don't hide the toolbar or sidebar while the dashboard is being edited, and re-apply kiosk hiding once
    // editing ends (or when ?edit=1 couldn't enter edit mode).
    const editing = isEditing(panel, huiRoot);
    if (configApplied && editing !== lastEditing) hideSidebar(editing);
    // HA can read its stored preference before the app replies. Its sidebar
    // mixin listens on the running page, including on non-Lovelace panels.
    if (dockWhenReady && main) {
      dockSidebar(main, dockWhenReady);
      dockWhenReady = null;
    }
    if (cfg.hideHeader && !kioskDisabled && !editing) addStyle(huiRoot, "glassworks-hui", HUI_CSS);
    else removeStyle(huiRoot, "glassworks-hui");
  }

  // What HA held before the kiosk hid the sidebar ("none": no key), so turning Hide sidebar off can put it back. Only
  // the kiosk's own always_hidden is undone: a user who chose "Always hide the sidebar" in HA keeps it (#2890).
  const KIOSK_DOCK = "glassworksDockedSidebar";
  const HIDDEN = '"always_hidden"';
  const DOCKS = ['"docked"', '"auto"'];
  // Set by the first run of this code on the page's origin, whatever it found.
  const MIGRATED = "glassworksDockMigrated";

  function hideSidebar(editing = currentEditing()) {
    lastEditing = editing;
    if (window !== window.top) return;
    try {
      // HA stores UI prefs as JSON strings in localStorage; it reads this at startup.
      const now = localStorage.getItem("dockedSidebar");
      // Before the marker, the kiosk rewrote always_hidden on every load while Hide sidebar was on, so the first run
      // finding it unmarked with the setting on takes it as the kiosk's. With the setting off, whose it is can't be
      // told: it stays, and HA's menu button still opens the sidebar. After that, an unmarked always_hidden is the user's.
      if (localStorage.getItem(MIGRATED) === null) {
        if (cfg.hideSidebar && now === HIDDEN) localStorage.setItem(KIOSK_DOCK, "none");
        localStorage.setItem(MIGRATED, "1");
      }
      // A page opened with ?kiosk=0 runs without the kiosk, and ?edit=1 / edit mode suspends it while editing:
      // what it hid comes back then, and hides again once editing ends (or on the next kiosk page).
      if (cfg.hideSidebar && !kioskDisabled && !editing) {
        dockWhenReady = "always_hidden";
        if (now === HIDDEN) return;
        localStorage.setItem(KIOSK_DOCK, now === null ? "none" : now);
        localStorage.setItem("dockedSidebar", HIDDEN);
        return;
      }
      // Off: a hide the page hasn't been told yet is no longer wanted.
      if (dockWhenReady === "always_hidden") dockWhenReady = null;
      const before = localStorage.getItem(KIOSK_DOCK);
      if (before === null) return;
      localStorage.removeItem(KIOSK_DOCK);
      // Changed since the kiosk hid it (by the user, or by HA): theirs now.
      if (now !== HIDDEN) return;
      if (DOCKS.includes(before)) localStorage.setItem("dockedSidebar", before);
      else localStorage.removeItem("dockedSidebar");
      dockWhenReady = DOCKS.includes(before) ? JSON.parse(before) : "docked";
    } catch (e) { /* storage unavailable */ }
  }

  function publishState(state) {
    try {
      const detail = cloneInto(state, window);
      window.wrappedJSObject.glassworks = detail;
      window.wrappedJSObject.s1kiosk = detail;
      window.dispatchEvent(new CustomEvent("glassworks-state", { detail }));
      window.dispatchEvent(new CustomEvent("s1kiosk-state", { detail }));
    } catch (e) { /* not fatal */ }
  }

  // ---- native port: request/response ------------------------------------------------------------
  // Replies to browser.runtime.sendNativeMessage don't reach the page in this GeckoView build (the
  // parent logs "Invalid event data for callback" and the promise rejects with undefined), so every
  // app <-> page exchange goes over one long-lived native port: requests carry an id, the app answers
  // with {type: "reply", id, ...} on the same port. The app also pushes state/config on it.
  let port = null;
  let nextId = 1;
  const pending = new Map();
  const portListeners = [];
  portListeners.push((m) => {
    // Live requests share a port and can overlap, so each needs a sequence number.
    // Only a single read on the dedicated favicon port can omit the sequence number.
    if (port && Number.isInteger(m?.seq)) handleRecorder(port, m);
  });
  try {
    port = browser.runtime.connectNative(APP);
    port.onMessage.addListener((m) => {
      if (m?.type === "stopCapture") {
        const reply = ok => port?.postMessage({ type: "captureStopped", request: m.request, ok });
        browser.runtime.sendMessage({ type: "stopCapture", request: m.request })
          .then(stopped => reply(stopped === true), () => reply(false));
        return;
      }
      if (m && m.type === "reply" && pending.has(m.id)) {
        const done = pending.get(m.id);
        pending.delete(m.id);
        done(m);
        return;
      }
      portListeners.forEach((l) => { try { l(m); } catch (e) { /* ignore */ } });
    });
    port.onDisconnect.addListener(() => {
      port = null;
      pending.forEach((done) => done(null));
      pending.clear();
    });
  } catch (e) { port = null; }

  // HA restores the view URL before firing dialog-closed (ha-more-info-dialog.ts).
  // Plain GeckoView never requests this listener, even on a More Info deep link.
  if (port && window === window.top && params.has("more-info-entity-id")) {
    let watching = false;
    let stop;
    let visit;
    // A late native message must not replace an edit made before the port connected.
    let untouched = true;
    const touched = () => { untouched = false; };
    const inputs = params.get("more-info-entity-id").startsWith("script.") ? ["pointerdown", "keydown", "input"] : [];
    for (const name of inputs) window.addEventListener(name, touched, { capture: true, once: true });
    const stopWatchingInput = () => {
      for (const name of inputs) window.removeEventListener(name, touched, true);
    };
    port.onDisconnect.addListener(() => { stopWatchingInput(); stop?.(); });
    portListeners.push((m) => {
      if (m?.type === "cancelMoreInfo" && visit === m.visit) stop?.();
      if (watching || visit !== undefined || m?.type !== "watchMoreInfo") return;
      watching = true;
      visit = m.visit;
      stopWatchingInput();
      if (!untouched && m.continuation) delete m.continuation.scriptFields;
      if (Number.isInteger(visit) && m.continuation?.entityId === params.get("more-info-entity-id")) {
        stop = continueMoreInfo(m.continuation);
      }
      window.addEventListener("dialog-closed", (event) => {
        if (!watching || event.wrappedJSObject?.detail?.dialog !== "ha-more-info-dialog") return;
        // ha-more-info-dialog.ts fires from the dialog itself. A card can send the same detail.
        if (event.composedPath()[0]?.localName !== "ha-more-info-dialog") return;
        stop?.();
        watching = false;
        // Closed, or on the way to another page? HA closes its dialog first, looks after every turn of the event loop whether its
        // history entry is gone (500 ms at most), and then goes (navigate.ts, ensureDialogsClosed). So look as it does, and a
        // little longer: `to` is the path it went to, null for a dialog that was only closed.
        const from = location.pathname;
        const until = performance.now() + 600;
        const TURN_MS = 4; // what a browser makes of a timer in a timer
        let quiet = 0;
        let said = false;
        const say = (to) => {
          if (said) return;
          said = true;
          port?.postMessage({ type: "moreInfoClosed", visit, to });
        };
        const moved = () => { if (location.pathname !== from) say(location.pathname); };
        window.addEventListener("location-changed", moved, true);
        const look = () => {
          moved();
          if (said) return;
          if (window.wrappedJSObject?.history?.state?.dialog && performance.now() < until) quiet = 0;
          else if (++quiet > 3) return say(null);
          setTimeout(look, TURN_MS);
        };
        setTimeout(look, TURN_MS);
      }, true);
    });
  }

  // From 2027.1 Security, Lights, Climate and Maintenance (ha-home-summary-panel-base.ts) have an editor on the page itself:
  // the header's pencil gives way to a button, "Done", for as long as it's on. Before that the slot only ever has a pencil.
  const summaryEditing = (panel) => !!sr(panel)?.querySelector('ha-button[slot="actionItems"]');
  /** What was changed there and isn't at Home Assistant yet: a page that goes takes it along. */
  const summarySaving = (panel) => panel?.wrappedJSObject?._pendingSaves > 0;

  // Someone edited the dashboard on this page, and Vitro can draw it now: the app asks when HA's page can go. The address
  // doesn't say by itself that something is open. Take control (hui-dialog-save-config.ts) saves first and opens the editor after that, and a
  // strategy dashboard's YAML editor (ha-panel-lovelace.ts) is never in it. So look at the page, and answer once, when
  // nothing of the user's is open. What can't be told counts as open: an edit lost is worse than a page that stays. So it
  // can say "open" too long (a dialog whose code never loads, a field the user left the focus in, a custom card's field that
  // keeps its text once it's sent), until that view is gone or the page moves on.
  if (port && window === window.top) {
    const IDLE_CHECK_MS = 500;
    // HA's dashboards, all the ones Vitro draws. Only the first three have a hui-root, the others a view alone. And Map,
    // which can be the user's default panel: a map alone, with nothing in it to edit.
    const PANELS = ["lovelace", "home", "energy", "light", "climate", "security", "maintenance", "map"].map((p) => "ha-panel-" + p).join(", ");
    const dialogs = new Set();
    const seen = new Set();
    const typed = new Set();
    let asked = false;
    const opened = (tag) => {
      // make-dialog-manager.ts's one dialog that isn't: it never says it closed.
      if (!tag || tag === "notification-manager") return;
      seen.delete(tag); // the last one's
      dialogs.add(tag);
      up.set(tag, performance.now() + DIALOG_LOADS_MS);
      tell();
      if (!following) { following = true; setTimeout(follow, IDLE_CHECK_MS); }
    };
    // What the app lays over the page waits while a dialog is open, and hears of it at once. One whose code never came, or
    // that went without a word, doesn't hold it for good: HA keeps a closed dialog's element, with nothing in it.
    const DIALOG_LOADS_MS = 10_000;
    const up = new Map(); // until when each may still be loading. 0: it has been there
    let told = false;
    let following = false;
    const tell = () => {
      if (told === up.size > 0) return;
      told = !told;
      port?.postMessage({ type: "dialog", open: told });
    };
    const follow = () => {
      const ha = sr(document.querySelector("home-assistant"));
      for (const [tag, until] of up) {
        const el = ha?.querySelector(tag);
        if (el && (sr(el) ?? el).firstElementChild) up.set(tag, 0);
        else if (performance.now() > until) up.delete(tag);
      }
      tell();
      following = up.size > 0;
      if (following) setTimeout(follow, IDLE_CHECK_MS);
    };
    window.addEventListener("show-dialog", (e) => opened(e.wrappedJSObject?.detail?.dialogTag), true);
    // The older way (dialog-manager-mixin.ts), which Take control still uses: a dialog registered with the event that shows it.
    window.addEventListener("register-dialog", (e) => {
      const { dialogShowEvent, dialogTag } = e.wrappedJSObject?.detail ?? {};
      if (typeof dialogShowEvent === "string") window.addEventListener(dialogShowEvent, () => opened(dialogTag), true);
    }, true);
    window.addEventListener("dialog-closed", (e) => {
      const path = e.composedPath();
      const tag = e.wrappedJSObject?.detail?.dialog ?? path[0]?.localName;
      // From the dialog itself: a card can send the same detail.
      if (!path.some((el) => el?.localName === tag)) return;
      dialogs.delete(tag);
      up.delete(tag);
      tell();
    }, true);
    const textField = (el) => el.localName === "input" ? !["checkbox", "radio", "range", "button"].includes(el.type)
      : el.localName === "textarea" || !!el.isContentEditable;
    /** Text typed and not sent, wherever the focus is now: a to-do list's next item keeps it when the user taps elsewhere. */
    const unsent = () => {
      for (const el of typed) if (!(el.value ?? el.textContent) || !(el.isConnected || keptAside(el))) typed.delete(el);
      return typed.size > 0;
    };
    /** On a view hui-root took off the page but keeps (_viewCache), to put back as it was when its tab is chosen. */
    const keptAside = (el) => {
      let view = el;
      while (view && view.localName !== "hui-view") view = view.parentNode ?? view.host;
      const root = sr(panelShown())?.querySelector("hui-root");
      return !!view && Object.values(root?.wrappedJSObject?._viewCache ?? {}).includes(view.wrappedJSObject);
    };
    window.addEventListener("input", (e) => {
      const path = e.composedPath();
      unsent();
      // An entity's row sends its text as the field is left, and shows it from then on.
      if (path[0] && textField(path[0]) && !path.some((el) => el?.localName?.endsWith("-entity-row"))) typed.add(path[0]);
    }, true);
    const typing = () => {
      let el = document.activeElement;
      while (sr(el)?.activeElement) el = sr(el).activeElement;
      return !!el && (textField(el) || ["select", "iframe"].includes(el.localName));
    };
    const panelShown = () => sr(sr(document.querySelector("home-assistant"))?.querySelector("home-assistant-main"))?.querySelector(PANELS);
    const dialogOpen = (ha) => {
      // One taken off the page without closing says it closed once it's off, where nothing here hears it.
      for (const tag of dialogs) {
        if (ha.querySelector(tag)) seen.add(tag);
        else if (seen.delete(tag)) dialogs.delete(tag);
      }
      return dialogs.size > 0 || !!window.wrappedJSObject.history?.state?.dialog;
    };
    const energyBusy = (panel, root) => {
      // The setup wizard is the only view. HA can build it before it replaces the address.
      if (location.pathname.split("/")[2] === "setup" ||
          panel.wrappedJSObject?._lovelace?.config?.views?.[0]?.path === "setup") return true;
      const view = root?.querySelector("hui-view");
      if (!view) return true;
      // ha-date-range-picker mounts its own sheet or popover only while open, outside the dialog manager.
      return cardsIn(view, []).some((card) => {
        const date = card.firstElementChild;
        if (date?.localName !== "hui-energy-date-selection-card") return false;
        const period = sr(date)?.querySelector("hui-energy-period-selector");
        const picker = sr(period)?.querySelector("ha-date-range-picker");
        return sr(picker)?.querySelector("ha-bottom-sheet") || sr(picker)?.querySelector("wa-popover");
      });
    };
    const somethingOpen = () => {
      const ha = sr(document.querySelector("home-assistant"));
      if (!ha || dialogOpen(ha) || new URLSearchParams(location.search).has("edit")) return true;
      const panel = panelShown();
      const shown = sr(panel);
      if (!shown || shown.querySelector("hui-editor") || panel.wrappedJSObject?.lovelace?.editMode) return true;
      if (summaryEditing(panel) || summarySaving(panel)) return true;
      const root = sr(shown.querySelector("hui-root"));
      // ha-panel-energy renders a plain alert instead of hui-root if loading preferences fails.
      if (!root && panel.localName === "ha-panel-energy") {
        return !shown.querySelector('ha-alert[alert-type="error"]') || typing() || unsent();
      }
      const drawn = panel.localName === "ha-panel-map" ? "ha-map" : "hui-view, hass-error-screen";
      if (root ? root.querySelector(".edit-mode") : !shown.querySelector(drawn)) return true;
      if (panel.localName === "ha-panel-energy" && energyBusy(panel, root)) return true;
      return typing() || unsent();
    };
    const answer = () => {
      if (!port) return;
      let open = true;
      try { open = somethingOpen(); } catch (e) { /* HA's page changed under it: look again */ }
      if (open) { setTimeout(answer, IDLE_CHECK_MS); return; }
      asked = false;
      port.postMessage({ type: "frontendIdle" });
    };
    portListeners.push((m) => {
      if (asked || m?.type !== "whenIdle") return;
      asked = true;
      answer();
    });
  }

  // Native hui-root toolbar. Only a command from the app's port can request an action, never a
  // link. Use the rendered controls: HA decides which ones exist for this user and dashboard.
  if (port && window === window.top) {
    let requested = false;
    const mainElement = () => sr(document.querySelector("home-assistant"))?.querySelector("home-assistant-main");
    portListeners.push((m) => {
      if (m?.type === "sidebarDock" && (m.dock === "auto" || m.dock === "docked")) {
        // Before HA starts, its preference reader picks this up. On an already mounted
        // document sidebar-mixin listens for hass-dock-sidebar and persists the change.
        localStorage.setItem("dockedSidebar", JSON.stringify(m.dock));
        const main = mainElement();
        if (main) dockSidebar(main, m.dock);
        return;
      }
      if (requested || m?.type !== "headerAction" || typeof m.key !== "string") return;
      requested = true;
      const dialogs = new Set();
      let finished = false;
      let editing = false;
      let attempts = 0;
      const root = () => {
        const ha = document.querySelector("home-assistant");
        const main = sr(ha)?.querySelector("home-assistant-main");
        const panel = sr(main)?.querySelector("ha-panel-lovelace, ha-panel-home, ha-panel-energy");
        return sr(panel)?.querySelector("hui-root");
      };
      let stays = () => false; // a panel's own editor ([watchEditor])
      let unsaved = ""; // what Home Assistant would have said about a change it couldn't save, for Vitro to say
      const close = () => {
        if (finished || dialogs.size || stays() || sr(root())?.querySelector(".edit-mode")) return;
        finished = true;
        port?.postMessage(unsaved ? { type: "headerClosed", message: unsaved } : { type: "headerClosed" });
      };
      // A nested dialog may replace the one that just closed (e.g. Add -> Create area).
      const afterClose = () => requestAnimationFrame(() => requestAnimationFrame(close));
      window.addEventListener("show-dialog", (e) => {
        const tag = e.wrappedJSObject?.detail?.dialogTag;
        if (tag) dialogs.add(tag);
      }, true);
      window.addEventListener("dialog-closed", (e) => {
        if (dialogs.delete(e.wrappedJSObject?.detail?.dialog)) afterClose();
      }, true);
      if (m.key === "ui.sidebar.sidebar_toggle") window.addEventListener("hass-drawer-closed", afterClose, true);
      // The welcome's dialog has a link to the dashboard settings. It closes the dialog, and the page changes only after that
      // (navigate.ts, ensureDialogsClosed): somebody who follows it wants to go there, not back.
      if (m.key === "ui.panel.home.banner.learn_more") window.addEventListener("click", (e) => {
        if (dialogs.size && e.composedPath().some((node) => node.localName === "a" && node.getAttribute("href"))) finished = true;
      }, true);

      // From 2027.1 a panel's editor is on its page, and Security's opens dialogs of its own there: the page goes back only
      // once "Done" has ended it and every change is saved. Before that Security's editor is a dialog like any other.
      function watchEditor(panel) {
        const FRESH_MS = 5_000;
        const SHOWN_MS = 1_000; // Home Assistant has a message on its page long before
        let used = false;
        let was = false; // editing, when last looked
        let failed = false;
        let error = null; // the last one: its text, when it came, whether it was dismissed
        const errors = new Set(); // the texts of all of them
        const textOf = (toast) => toast?.wrappedJSObject?.labelText;
        const toasts = () => [...(sr(sr(document.querySelector("home-assistant"))?.querySelector("notification-manager"))?.querySelectorAll("ha-toast") ?? [])];
        // The page ends its editor itself when it can't read the settings again, a moment before the button goes.
        const editing = () => summaryEditing(panel) && panel.wrappedJSObject?._editMode !== false;
        const update = () => {
          if (editing()) {
            if (!was) error = null; // another try
            used = was = true; failed = false; unsaved = "";
          }
          else if (was) {
            // "Done": an error from before it that's still on the page stays there, and one from just now counts.
            was = false;
            if (error && (toasts().some((toast) => textOf(toast) === error.text) || !error.closed && performance.now() - error.at < FRESH_MS)) keep();
          }
          return used;
        };
        // The page stays for an error somebody can read there. Home Assistant (20260930.5 to 20261223.0) sends the ones about
        // saving with `duration: 0`, which its notification-manager takes for "close the last message", so it shows nothing:
        // without a trace of the message on the page there's nothing to stay for, and Vitro says it instead.
        let kept = 0; // each one has its own second: a second try's isn't cut short by the first one's
        const keep = () => { failed = true; const mine = ++kept; setTimeout(() => { if (mine === kept) unseen(); }, SHOWN_MS); };
        const unseen = () => {
          if (finished || !update() || !failed) return;
          const texts = toasts().map(textOf);
          const told = typeof error?.text !== "string" ? texts.length > 0 : texts.includes(error.text);
          if (!told && typeof error?.text === "string") unsaved = error.text;
          // An earlier one that's still there is read there too: this one's words go along once that's closed.
          if (told || texts.some((text) => errors.has(text))) return;
          failed = false;
          ended();
        };
        stays = () => update() && (editing() || summarySaving(panel) || failed || panel.isConnected === false);
        const ended = () => {
          if (finished || !update() || editing()) return;
          if (summarySaving(panel)) setTimeout(ended, 50);
          else afterClose();
        };
        window.addEventListener("hass-notification", (e) => {
          // Only what couldn't be read or saved stays until it's dismissed. After "Done", going back would hide it.
          const detail = e.wrappedJSObject?.detail;
          if (!update() || e.composedPath()[0]?.localName !== panel.localName || !(detail?.duration <= 0)) return;
          errors.add(detail.message);
          error = { text: detail.message, at: performance.now(), closed: false };
          if (!editing()) keep();
        }, true);
        window.addEventListener("toast-closed", (e) => {
          // Dismissed, or its time is over. One Home Assistant took away itself, for the next one, wasn't read.
          const closed = e.composedPath()[0];
          if (!errors.has(textOf(closed))) return;
          if (e.wrappedJSObject?.detail?.reason === "programmatic") { if (failed) keep(); return; }
          if (error?.text === textOf(closed)) error.closed = true;
          if (!update() || !failed || toasts().some((toast) => toast !== closed && errors.has(textOf(toast)))) return;
          failed = false;
          ended();
        }, true);
        new MutationObserver(ended).observe(sr(panel), { childList: true, subtree: true });
        update(); // it may be on already
      }

      // The page it was asked for on. Whoever goes on to another one meanwhile wants nothing pressed there.
      const pageName = () => location.pathname.split("/")[1];
      const askedOn = pageName();
      const left = () => m.key === "ui.common.edit" && pageName() !== askedOn;

      function invoke() {
        if (m.key === "ui.panel.lovelace.menu.search_home_assistant" && m.quickBarKey !== undefined) {
          const main = mainElement();
          const hass = document.querySelector("home-assistant")?.wrappedJSObject?.hass;
          if (!main || !hass) return false;
          // Mushroom 5.3.0 quickbar-chip.ts. HA checks enableShortcuts, and effectiveQuickBarMode
          // opens unscoped search for a non-admin's command or device tap. Never synthesize a keydown.
          if (hass.enableShortcuts && ["e", "c", "d"].includes(m.quickBarKey)) {
            const path = cloneInto([main], window, { wrapReflectors: true });
            const detail = cloneInto({
              key: m.quickBarKey, defaultPrevented: false, composedPath: () => path, preventDefault: () => {},
            }, window, { cloneFunctions: true });
            window.dispatchEvent(new CustomEvent("hass-quick-bar-trigger", { detail }));
          }
          // show-dialog fires synchronously. If HA ignored the shortcut, go straight back.
          if (!dialogs.size) afterClose();
          return true;
        }
        if (m.key === "ui.notification_drawer.title") {
          const main = mainElement();
          if (!main) return false;
          main.dispatchEvent(new CustomEvent("hass-show-notifications"));
          return true;
        }
        if (m.key === "ui.sidebar.edit_sidebar") {
          // ha-sidebar.ts: a hold on .menu opens showEditSidebarDialog, for any user. Send it the action its own
          // action handler sends, on whatever panel this is (the sidebar is mounted even while the drawer is shut).
          const menu = sr(sr(mainElement())?.querySelector("ha-sidebar"))?.querySelector(".menu");
          if (!menu) return false;
          const clone = globalThis.cloneInto;
          const detail = typeof clone === "function" ? clone({}, window) : globalThis.createObjectIn(window);
          detail.action = "hold";
          menu.dispatchEvent(new CustomEvent("action", { detail }));
          return true;
        }
        if (m.key === "ui.common.edit") {
          // ha-panel-security.ts, and from 2027.1 the other three: a header of its own, whose one action is an
          // administrator's pencil. It comes once the panel has read its settings, and never when it couldn't.
          if (left() || !["security", "light", "climate", "maintenance"].includes(askedOn)) return false;
          const panel = sr(mainElement())?.querySelector("ha-panel-" + askedOn);
          const pencil = sr(panel)?.querySelector('ha-icon-button[slot="actionItems"]');
          // Whoever was quicker and pressed the pencil on the page is in the editor already: never press "Done" for them.
          if (!pencil && !summaryEditing(panel)) return false;
          watchEditor(panel);
          pencil?.click();
          return true;
        }
        if (m.key === "ui.panel.home.banner.learn_more") {
          // ha-panel-home.ts, _renderBanner: its one button opens the welcome's dialog at once, and closing that saves it as
          // seen. No banner any more: somebody dismissed it elsewhere, so the page goes back in the end.
          const learn = sr(sr(mainElement())?.querySelector("ha-panel-home"))?.querySelector(".banner ha-button");
          if (!learn) return false;
          learn.click();
          return dialogs.size > 0;
        }
        const hui = root();
        const bar = sr(hui);
        if (!bar) return false;
        if (m.key === "ui.panel.lovelace.strategy.home-other-devices.assign_area") {
          // home-other-devices-view-strategy.ts: a device's button fires this event, which ha-panel-home.ts answers
          // with its device dialog. It looks the device up as the event comes, so wait until the page knows it.
          if (location.pathname !== "/home/other-devices" || typeof m.device !== "string") return false;
          const devices = hui.wrappedJSObject?.hass?.devices;
          if (!devices || !Object.keys(devices).includes(m.device)) return false;
          const clone = globalThis.cloneInto;
          const pageObject = () => typeof clone === "function" ? clone({}, window) : globalThis.createObjectIn(window);
          const event = pageObject();
          event.type = "assign_area";
          event.device_id = m.device;
          const detail = pageObject();
          detail.action = "fire-dom-event";
          detail.home_panel = event;
          hui.dispatchEvent(new CustomEvent("ll-custom", { detail }));
          // HA fires show-dialog before the dispatch returns. Without one, its panel doesn't know the device yet (from
          // 2027.1 it has a registry of its own) and did nothing: ask again, or the page would never go back.
          return dialogs.size > 0;
        }
        if (m.key === "ui.sidebar.sidebar_toggle") {
          const menu = sr(bar.querySelector("ha-menu-button"))?.querySelector("ha-icon-button");
          // On wide screens HA already shows the sidebar and renders no button. Keep that
          // page available for a panel selection or Back instead of timing out the handoff.
          if (!menu) {
            const dashboard = hui.wrappedJSObject;
            return dashboard?.narrow === false && ["auto", "docked"].includes(dashboard.hass?.dockedSidebar);
          }
          menu.click();
          return true;
        }
        // hui-root.ts:393-464,1445-1475. A wide Add item carries action, an overflow
        // item carries overflowAction. Narrow Add itself opens HA's list-items sheet.
        for (const el of bar.querySelectorAll(".action-items ha-dropdown-item")) {
          const item = el.wrappedJSObject;
          if (item?.value !== m.key || !item.data) continue;
          if (item.data.subItems) {
            const dropdown = el.closest("ha-dropdown");
            // HA reads the item from the page realm, even without Gecko's cloning helper.
            const clone = globalThis.cloneInto;
            const detail = typeof clone === "function" ? clone({}, window) : globalThis.createObjectIn(window);
            detail.item = item;
            dropdown.dispatchEvent(new CustomEvent("wa-select", { detail }));
          } else if (item.data.action) item.data.action();
          else if (item.data.overflowAction) item.data.overflowAction();
          else return false;
          return true;
        }
        const label = document.querySelector("home-assistant")?.wrappedJSObject?.hass?.localize(m.key);
        if (!label) return false;
        for (const button of bar.querySelectorAll(".action-items ha-icon-button")) {
          const text = button.wrappedJSObject?.label?.trim();
          if (text !== label && !text?.startsWith(label + " (")) continue;
          button.click();
          return true;
        }
        return false;
      }

      // The page's ready message can precede hui-root's first render.
      function run() {
        if (!invoke()) {
          if (!left() && ++attempts < 100) setTimeout(run, 50);
          else close();
          return;
        }
        if (m.key === "ui.panel.lovelace.menu.configure_ui") {
          const bar = sr(root());
          const observer = new MutationObserver(() => {
            if (bar.querySelector(".edit-mode")) editing = true;
            else if (editing) { observer.disconnect(); afterClose(); }
          });
          observer.observe(bar, { childList: true, subtree: true, attributes: true, attributeFilter: ["class"] });
        }
      }
      run();
    });
  }

  // Only Vitro's temporary page waits for options. hui-root clears ?conversation before it fires
  // show-dialog, so identify the document at document_start, before either side can win the race.
  if (port && window === window.top && params.get("glassworks_assist") === "1" && params.get("conversation") === "1") {
    const dialog = "ha-voice-command-dialog";
    const held = [];
    let timer;
    let options; // undefined while waiting, null to keep HA's defaults after the deadline.
    let opened = false;
    const prepareDialog = (detail) => {
      if (opened) {
        // Another buffered request keeps its pipeline, but must not start a second microphone.
        detail.dialogParams.start_listening = false;
      } else if (options) {
        detail.dialogParams.pipeline_id = options.pipeline_id;
        detail.dialogParams.start_listening = options.start_listening === true;
      }
      if (!opened) tellShown(performance.now());
      opened = true;
    };
    // Vitro keeps the page out of sight until the dialog is on it. HA loads the dialog's code first, then puts it behind
    // home-assistant's shadow root. On a first start HA's launch screen can still lie over it. Two frames after that has
    // gone, the dialog is on the glass. Frames, not a timer: Gecko runs a loading page's timers last (see "ready").
    const tellShown = (since) => {
      const el = document.querySelector("home-assistant")?.shadowRoot?.querySelector(dialog);
      if (el?.shadowRoot?.firstElementChild && !document.getElementById("ha-launch-screen")) {
        requestAnimationFrame(() => requestAnimationFrame(() => port?.postMessage({ type: "assistOpened" })));
      } else if (performance.now() - since < 30000) requestAnimationFrame(() => tellShown(since));
    };
    const release = (message) => {
      if (options !== undefined) return;
      options = message;
      clearTimeout(timer);
      for (const { target, event, detail } of held) {
        prepareDialog(detail);
        target.dispatchEvent(event);
      }
      held.length = 0;
    };
    window.addEventListener("show-dialog", (event) => {
      const detail = event.wrappedJSObject?.detail;
      if (opened || detail?.dialogTag !== dialog) return;
      if (options === undefined) {
        event.stopImmediatePropagation();
        // A lost port must not strand the tap. Later requests share the first deadline.
        if (!held.length) timer = setTimeout(() => release(null), 3000);
        // Preserve HA's original target inside its shadow roots and its dialogImport function.
        held.push({ target: event.composedPath()[0], event, detail });
        return;
      }
      prepareDialog(detail);
    }, true);
    window.addEventListener("dialog-closed", (event) => {
      if (opened && event.wrappedJSObject?.detail?.dialog === dialog) port?.postMessage({ type: "assistClosed" });
    }, true);
    portListeners.push((m) => {
      if (m?.type === "assist") release(m);
    });
  }

  /** Sends {type, ...extra} to the app; resolves with the reply object, or null on failure/timeout. */
  function request(type, extra, timeoutMs) {
    return new Promise((resolve) => {
      if (!port) { resolve(null); return; }
      const id = nextId++;
      const t = setTimeout(() => { if (pending.delete(id)) resolve(null); }, timeoutMs || 15000);
      pending.set(id, (m) => { clearTimeout(t); resolve(m); });
      try { port.postMessage(Object.assign({ type, id }, extra || {})); }
      catch (e) { pending.delete(id); clearTimeout(t); resolve(null); }
    });
  }

  // ---- external auth bridge ------------------------------------------------------------------
  // The frontend computes `isExternal` once at startup from window.externalApp / ?external_auth=1,
  // so the object must exist before its module scripts run: install it synchronously here
  // (document_start), never after an async round trip.
  // Callbacks the frontend installs on window and asks us to call (external_auth.ts constants).
  const AUTH_CALLBACKS = ["externalAuthSetToken", "externalAuthRevokeToken"];

  function callPage(name, ...args) {
    try {
      const fn = window.wrappedJSObject[name];
      if (typeof fn !== "function") return;
      fn(...args.map((a) => (a !== null && typeof a === "object" ? cloneInto(a, window) : a)));
    } catch (e) { console.warn("glassworks: page callback " + name + " failed", e); }
  }

  function parsePayload(payload) {
    try { return typeof payload === "string" ? JSON.parse(payload) : null; } catch (e) { return null; }
  }

  function installExternalApp() {
    const ext = createObjectIn(window, { defineAs: "externalApp" });

    // getExternalAuth('{"callback":"externalAuthSetToken","force":true}')
    // -> window.externalAuthSetToken(true, {access_token, expires_in}) or (false)
    exportFunction(function (payload) {
      const p = parsePayload(payload);
      if (!p || !AUTH_CALLBACKS.includes(p.callback)) return;
      request("getExternalAuth", { force: !!p.force }).then((r) => {
        if (r && r.success) callPage(p.callback, true, { access_token: r.access_token, expires_in: r.expires_in });
        else { dropLaunchStyle(); callPage(p.callback, false); }
      });
    }, ext, { defineAs: "getExternalAuth" });

    // revokeExternalAuth('{"callback":"externalAuthRevokeToken"}'): the user logged out in HA.
    exportFunction(function (payload) {
      const p = parsePayload(payload);
      if (!p || !AUTH_CALLBACKS.includes(p.callback)) return;
      request("revokeExternalAuth").then((r) => callPage(p.callback, !!(r && r.success)));
    }, ext, { defineAs: "revokeExternalAuth" });

    // externalBus(JSON): with this method present the frontend creates ExternalMessaging and
    // *awaits* `config/get` before it finishes loading, so that one must be answered. Replies go to
    // window.externalBus({id, type: "result", success, result|error}) and must be async: the
    // frontend registers the pending id right after calling us.
    const CONFIG = {
      hasSettingsScreen: false, hasSidebar: false, canWriteTag: false, hasExoPlayer: false,
      canCommissionMatter: false, canImportThreadCredentials: false, hasAssist: false,
      hasBarCodeScanner: 0, canSetupImprov: false, hasEntityAddTo: false, appVersion: "Glassworks",
      // The app covers the frontend with its connecting screen until it has drawn: the frontend then
      // drops its own launch screen at once and sends frontend/loaded (partial-panel-resolver.ts).
      hasSplashscreen: true,
    };
    // Messages that expect an answer (EMOutgoingMessageWithAnswer); everything else is fire-and-forget.
    const NEEDS_ANSWER = ["entity/add_to/get_actions", "matter/share_device", "webrtc/stream/start"];
    exportFunction(function (raw) {
      const msg = parsePayload(raw);
      if (!msg || typeof msg.id !== "number" || msg.type === "result") return;
      let reply = null;
      if (msg.type === "frontend/loaded") readyAfterPaint("frontend/loaded"); // fire-and-forget
      // Home Assistant's row for the app's own settings.
      if (msg.type === "config_screen/show") { try { port?.postMessage({ type: "settings" }); } catch (e) { /* the app is gone */ } }
      if (msg.type === "config/get") {
        // The app's settings are normally here long before the frontend asks. If not, it waits a moment for them.
        onceConfigured(() => callPage("externalBus", { id: msg.id, type: "result", success: true,
          result: Object.assign({}, CONFIG, { hasSettingsScreen: cfg.settingsScreen === true }) }), 500);
      } else if (NEEDS_ANSWER.includes(msg.type)) {
        reply = { id: msg.id, type: "result", success: false,
          error: { code: "not_supported", message: "Not supported by Glassworks" } };
      }
      if (reply) setTimeout(() => callPage("externalBus", reply), 0);
    }, ext, { defineAs: "externalBus" });
  }

  if (params.get("external_auth") === "1") {
    try { installExternalApp(); } catch (e) { console.warn("glassworks: external auth bridge failed", e); }
  }

  // Wait for the app's settings before writing HA's sidebar preference. The startup
  // default would overwrite a user's saved dock even when the kiosk is disabled.
  function applyConfig(config) {
    if (!config || typeof config !== "object") return;
    cfg = Object.assign(cfg, config);
    configApplied = true;
    const waiting = onConfig;
    onConfig = [];
    for (const run of waiting) setTimeout(run, 0);
    hideSidebar(currentEditing());
    apply();
    watchStorageIfWanted();
  }
  request("config", null, 5000).then((r) => applyConfig(r?.config));

  // Live pushes from the app (presence, lux, screen state; config changes) on the same port.
  portListeners.push((m) => {
    if (m && m.type === "state") publishState(m.state);
    if (m && m.type === "config") applyConfig(m.config);
    if (m && m.type === "revealLaunch") dropLaunchStyle();
  });

  // ---- Notifications (#118): open a Home Assistant view in place ---------------------------------
  // As the frontend's own navigate() does (history.pushState, then "location-changed"), so the S1
  // doesn't load the whole frontend again for a doorbell view and again for the way back. Only on this
  // page's own origin; the app checked the URL already (HaUrls). The app opens a notification's view
  // and goes back with `replace`, so the view doesn't stay in the history for Back to find later. The address the page
  // is at already is no new step either, as when a browser follows a link to its own page (#3919).
  portListeners.push((m) => {
    if (!m || m.type !== "navigate" || window !== window.top) return;
    let target;
    try { target = new URL(m.url, location.href); } catch (e) { return; }
    if (target.origin !== location.origin) return;
    const path = target.pathname + target.search + target.hash;
    if (document.querySelector("home-assistant")) {
      if (m.replace) history.replaceState(null, "", path);
      else if (path !== location.pathname + location.search + location.hash) history.pushState(null, "", path);
      window.dispatchEvent(new CustomEvent("location-changed"));
    } else if (m.replace) {
      location.replace(path);
    } else {
      location.assign(path);
    }
  });

  // ---- Notifications: More Info of an entity (a live activity's badge or card) ---------------------
  // Home Assistant's own `hass-more-info` event, which its more-info mixin listens for on <home-assistant>: the dialog
  // opens over whatever shows. An address with ?more-info-entity-id= opens it too, but needs the page's path and
  // leaves one more step in the history for Back (measured on the 2026.11 and 2026.12 frontends).
  // Only on the panel's own Home Assistant (`base`): another site may have a <home-assistant> of its own.
  portListeners.push((m) => {
    if (!m || m.type !== "moreInfo" || window !== window.top || typeof m.entityId !== "string" || !m.entityId) return;
    try { if (new URL(m.base).origin !== location.origin) return; } catch (e) { return; }
    const ha = document.querySelector("home-assistant");
    if (!ha) return;
    try {
      ha.dispatchEvent(new CustomEvent("hass-more-info", { bubbles: true, composed: true, detail: cloneInto({ entityId: m.entityId }, window) }));
    } catch (e) { /* not fatal */ }
  });

  // ---- Lovelace dashboards for the panel's ESPHome "Dashboard" select ------------------------------
  // Asked through the page's own HA connection (`hass.callWS`), so it works with the cookie session
  // and with external auth alike. Sent fire-and-forget on the port as a JSON string (no GeckoBundle
  // typing issues); the app only believes the top-level page on the HA it uses.
  const DASH_RETRY_MS = 5000, DASH_REFRESH_MS = 10 * 60 * 1000, DASH_MAX_TRIES = 36;
  let dashTries = 0;

  function reportDashboards() {
    let hass = null;
    try {
      const ha = document.querySelector("home-assistant");
      hass = ha && ha.wrappedJSObject && ha.wrappedJSObject.hass;
    } catch (e) { hass = null; }
    if (!port || !hass || !hass.connected || typeof hass.callWS !== "function") return false;
    let isAdmin = false;
    try { isAdmin = !!(hass.user && hass.user.is_admin); } catch (e) { /* ignore */ }
    const onResult = (res) => {
      let list;
      try { list = JSON.parse(window.wrappedJSObject.JSON.stringify(res)); } catch (e) { return; }
      if (!Array.isArray(list)) return;
      const out = list
        .filter((d) => d && typeof d.url_path === "string" && d.url_path && (isAdmin || !d.require_admin))
        .map((d) => ({ url_path: d.url_path, title: typeof d.title === "string" ? d.title : "" }));
      try { port.postMessage({ type: "dashboards", json: JSON.stringify(out) }); } catch (e) { /* port gone */ }
    };
    try {
      hass.callWS(cloneInto({ type: "lovelace/dashboards/list" }, window))
        .then(exportFunction(onResult, window), exportFunction(() => {}, window));
    } catch (e) { return false; }
    return true;
  }

  function scheduleDashboards() {
    // Not a Home Assistant page (its index.html has <home-assistant> from the start): stop.
    if (!document.querySelector("home-assistant") && document.readyState === "complete") return;
    const ok = reportDashboards();
    dashTries++;
    if (ok) setTimeout(scheduleDashboards, DASH_REFRESH_MS);
    else if (dashTries < DASH_MAX_TRIES) setTimeout(scheduleDashboards, DASH_RETRY_MS);
  }
  setTimeout(scheduleDashboards, DASH_RETRY_MS);

  // ---- Home Assistant's theme, for the panel's own screens (#691) ------------------------------------
  // The panel's overlays (voice, timers) can follow HA's light or dark (Appearance, "Follow Home Assistant's
  // dark mode") or take HA's own colors (the "Home Assistant" theme). Read from the page every 2 s: the
  // dark mode from the frontend's hass object (`hass.themes.darkMode`), the colors from the theme variables
  // it puts on the document (`--primary-color`, `--accent-color`, `--primary-background-color`), each as
  // `#rrggbb` when it is a plain color. Sent only when something changes; the app only believes the
  // top-level page on the Home Assistant it uses, as with the dashboards.
  const THEME_CHECK_MS = 2000;
  let sentTheme = "";

  /** A CSS color as `#rrggbb`: `#rgb`, `#rrggbb(aa)`, `rgb()`/`rgba()`; null for anything else or fully transparent. */
  function hexColor(v) {
    const s = String(v || "").trim().toLowerCase();
    if (/^#[0-9a-f]+$/.test(s)) {
      if (s.length === 4) return "#" + s.slice(1).split("").map((c) => c + c).join("");
      if (s.length === 7) return s;
      return s.length === 9 && !s.endsWith("00") ? s.slice(0, 7) : null;
    }
    const open = ["rgb(", "rgba("].find((f) => s.startsWith(f));
    if (!open || !s.endsWith(")")) return null;
    // Spaces and commas part the numbers. A slash can only come before the alpha.
    const inside = s.slice(open.length, -1).trim();
    const slash = inside.indexOf("/");
    const parts = (slash < 0 ? inside : inside.slice(0, slash)).split(/[\s,]+/);
    if (slash >= 0) {
      if (parts[parts.length - 1] === "") parts.pop();
      if (parts.length !== 3) return null;
      parts.push(inside.slice(slash).replace(/^[\s,/]+/, ""));
    }
    const [r, g, b, alpha] = parts;
    const c = [r, g, b];
    if (parts.length > 4 || c.some((n) => !/^\d{1,3}$/.test(n) || Number(n) > 255)) return null;
    if (alpha !== undefined) {
      const a = alpha.endsWith("%") ? alpha.slice(0, -1) : alpha;
      if (!/^[\d.]+$/.test(a) || Number(a) === 0) return null;
    }
    return "#" + c.map((n) => Number(n).toString(16).padStart(2, "0")).join("");
  }

  let colorProbe = null;
  /** Resolves any CSS color (named, hsl(), oklch(), etc.) to `#rrggbb` via one reused hidden probe element. */
  function resolveColor(v) {
    const direct = hexColor(v);
    if (direct) return direct;
    const s = String(v || "").trim();
    if (!s || s.toLowerCase() === "transparent" || typeof document.createElement !== "function") return null;
    try {
      if (!colorProbe) {
        colorProbe = document.createElement("span");
        colorProbe.style.display = "none";
      }
      if (!colorProbe.isConnected && document.documentElement) document.documentElement.appendChild(colorProbe);
      colorProbe.style.color = "";
      colorProbe.style.color = s;
      if (!colorProbe.style.color) return null;
      const computed = getComputedStyle(colorProbe)?.color;
      return computed ? hexColor(computed) : null;
    } catch (e) { return null; }
  }

  /** True when the active Home Assistant theme, profile, or recovery/safe mode explicitly chose an accent color. */
  function accentChosen(hass) {
    if (hass.config?.recovery_mode || hass.config?.safe_mode) return true;
    const name = hass.themes?.theme;
    const def = name && name !== "default" ? hass.themes?.themes?.[name] : null;
    const mode = def?.modes?.[hass.themes?.darkMode ? "dark" : "light"];
    if (def && (def["accent-color"] || mode?.["accent-color"])) return true;
    const picked = hass.selectedTheme?.accentColor;
    return typeof picked === "string" && picked.trim().length > 0;
  }

  // Pocket can change addresses when HA loses its socket. Reuse the theme check and send
  // only state changes from the dashboard itself, with no new timer or network request.
  let sentConnection;
  function reportTheme() {
    const theme = { type: "haTheme" };
    try {
      const ha = document.querySelector("home-assistant");
      const hass = ha && ha.wrappedJSObject && ha.wrappedJSObject.hass;
      if (port && cfg.watchConnection && window === window.top && typeof hass?.connected === "boolean" &&
          hass.connected !== sentConnection) {
        port.postMessage({ type: "dashboardConnection", connected: hass.connected });
        sentConnection = hass.connected;
      }
      if (hass && hass.themes && typeof hass.themes.darkMode === "boolean") theme.dark = hass.themes.darkMode;
      if (hass) {
        const css = getComputedStyle(document.documentElement);
        const read = (name) => resolveColor(css.getPropertyValue(name));
        const primary = read("--primary-color"), accent = read("--accent-color"), background = read("--primary-background-color");
        if (primary && background) {
          Object.assign(theme, { primary, accent: accent || primary, background, accentChosen: Boolean(accent) && accentChosen(hass) });
        }
      }
    } catch (e) { /* not ready */ }
    const text = JSON.stringify(theme);
    if (port && Object.keys(theme).length > 1 && text !== sentTheme) {
      try { port.postMessage(theme); sentTheme = text; } catch (e) { /* port gone */ }
    }
    // Not a Home Assistant page (its index.html has <home-assistant> from the start): stop.
    if (!document.querySelector("home-assistant") && document.readyState === "complete") return;
    setTimeout(reportTheme, THEME_CHECK_MS);
  }
  setTimeout(reportTheme, THEME_CHECK_MS);

  // ---- Home Assistant's localStorage, for cards drawn outside it (#881) ----------------------------
  // Cards keep UI state in localStorage (a snoozed row, a collapsed section, the selected tab). Vitro's web
  // islands run a card on the app's own loopback origin, so the app keeps a copy of this origin's storage and
  // starts the islands from it. Read every 5 s and when the page goes away, sent only when it changed. Keys
  // that may hold a credential (HA's own `hassTokens` among them) never leave the page; the app checks the
  // sender as with the theme, and leaves out the same keys again. Only while the app asks for it (its config's
  // `pageStorage`, which it sets only when Vitro draws the dashboard): with Vitro off, nothing is read or sent.
  const STORAGE_CHECK_MS = 5000;
  const STORAGE_SECRET = /token|passw|secret|auth|credential|session|cookie/i;
  let sentStorage = "";

  function storageCopy() {
    const items = {};
    const keys = [];
    for (let i = 0; i < localStorage.length; i++) {
      const k = localStorage.key(i);
      if (typeof k === "string" && !STORAGE_SECRET.test(k)) keys.push(k);
    }
    keys.sort();
    for (const k of keys) {
      const v = localStorage.getItem(k);
      if (typeof v === "string") items[k] = v;
    }
    return JSON.stringify(items);
  }

  function reportStorage() {
    if (!port || !cfg.pageStorage || window !== window.top || !document.querySelector("home-assistant")) return;
    let json;
    try { json = storageCopy(); } catch (e) { return; /* storage unavailable */ }
    if (json === sentStorage) return;
    try { port.postMessage({ type: "pageStorage", json, at: Date.now() }); sentStorage = json; } catch (e) { /* port gone */ }
  }

  function watchStorage() {
    reportStorage();
    // Not a Home Assistant page (its index.html has <home-assistant> from the start): stop.
    if (!document.querySelector("home-assistant") && document.readyState === "complete") return;
    setTimeout(watchStorage, STORAGE_CHECK_MS);
  }
  let storageWatched = false;
  /** Starts the copy once the app's config asks for it (Vitro on); called on every config the app sends. */
  function watchStorageIfWanted() {
    if (storageWatched || !cfg.pageStorage || window !== window.top) return;
    storageWatched = true;
    setTimeout(watchStorage, STORAGE_CHECK_MS);
    window.addEventListener("pagehide", reportStorage);
    document.addEventListener("visibilitychange", () => { if (document.hidden) reportStorage(); });
  }

  // ---- ready: the page is drawn (#63 round 2) ----------------------------------------------------
  // Home Assistant's index.html starts with its own launch screen (#ha-launch-screen: the logo, an info
  // box and the attribution) and the frontend removes it once it has drawn. The app keeps its connecting
  // screen up until then and cross-fades into the dashboard. A page
  // without that launch screen (the sign-in page, any other page) is ready once its document is.
  // The app fades its screen out over what Gecko last painted, and on the S1 the paint without the
  // launch screen can come well after the DOM change (round 4 panel run: the white splash showed
  // through the fade). So "ready" waits until a frame with the panel's cards in it is painted, and asks
  // the app for a little more (settleMs) while that frame reaches the glass.
  //
  // No timer here: Home Assistant keeps this thread full long after its cards are on screen, and Gecko
  // runs a loading page's timers last. A 150 ms one cost 3.5 s on the S1 and 8 s on the Shelly XL.
  const PAINT_MARGIN_MS = 150;
  // The launch screen goes 5 s into a slow panel's start whether it has drawn or not
  // (partial-panel-resolver.ts): what it left is an empty page. This long at most for the cards.
  const BLANK_MAX_MS = 5000;
  let readySent = false;
  let readyPending = false; // one chain of frames at a time
  function sendReady(why) {
    if (readySent || !port) return;
    readySent = true;
    try { port.postMessage({ type: "ready", why, settleMs: PAINT_MARGIN_MS }); } catch (e) { /* port gone */ }
  }
  function readyAfterPaint(why) {
    if (readySent || readyPending) return;
    readyPending = true;
    const since = performance.now();
    const frame = () => {
      if (stillBlank() && performance.now() - since < BLANK_MAX_MS) { requestAnimationFrame(frame); return; }
      // Gecko paints this frame right after these callbacks: the next task, or the next frame, comes once it has.
      requestAnimationFrame(() => sendReady(why));
      const painted = new MessageChannel();
      painted.port1.onmessage = () => { painted.port1.close(); sendReady(why); };
      painted.port2.postMessage(0);
    };
    try { requestAnimationFrame(frame); } catch (e) { sendReady(why); }
  }
  // A panel says when its first render is done (panel-ready.ts; not every older frontend does).
  let panelSaidReady = false;
  document.addEventListener("hass-panel-ready", () => { panelSaidReady = true; }, true);
  /** Whether Home Assistant's page has nothing to show yet: no panel, its spinner, or a dashboard without its cards. */
  function stillBlank() {
    try {
      const ha = document.querySelector("home-assistant");
      if (!ha) return false; // the sign-in page, or another site
      const panel = sr(sr(ha)?.querySelector("home-assistant-main"))?.querySelector("partial-panel-resolver")?.lastElementChild;
      if (!panel || panel.localName === "hass-loading-screen") return true;
      const inside = sr(panel);
      if (!inside) return false; // an add-on's or a custom panel, which draws itself its own way
      if (inside.querySelector("hass-loading-screen")) return true;
      const hui = inside.querySelector("hui-root");
      if (!hui) return !panelSaidReady && !Array.from(inside.children).some((el) => el.localName !== "style");
      const view = sr(hui)?.querySelector("hui-view");
      // HA adds a card before its code is here (create-element-base.ts), with a height too where the grid gives it one:
      // it's drawn once it's defined. One its conditions hide isn't waited for.
      const cards = view ? cardsIn(view, []).filter((card) => card.getClientRects().length) : [];
      if (!cards.length) return !panelSaidReady; // a view may have none
      const visible = cards.filter(drawn).length;
      if (!visible) return true;
      // Once the panel is ready, a card without a height has none to show (one that only styles the view, say): only
      // code still to come is waited for. HA's error card takes a custom card's place, unseen for its first 2 s.
      return panelSaidReady ? cards.filter(codeToCome).length * 2 > cards.length : visible * 2 < cards.length;
    } catch (e) { return false; }
  }
  function drawn(card) {
    const own = card.firstElementChild;
    return !!own && own.matches(":defined") && own.offsetHeight > 0;
  }
  function codeToCome(card) {
    const own = card.firstElementChild;
    return !own || !own.matches(":defined") || (own.localName === "hui-error-card" && !own.offsetHeight);
  }
  /** The dashboard's cards under [node], through the shadow roots of its view and sections. */
  function cardsIn(node, found) {
    for (const el of node.children) {
      if (el.localName === "hui-card") { found.push(el); continue; }
      if (sr(el)) cardsIn(sr(el), found);
      cardsIn(el, found);
    }
    return found;
  }
  // A start HA can't finish by itself says why on its launch screen, and waits there: no connection (with its retry), a
  // database upgrade, or an old browser it asks about. Whatever covers the page has to go then. Only that it happened is
  // said, never the text.
  const START_CHECK_MS = 500;
  function startStuck(ls) {
    try {
      const info = ls.querySelector("ha-init-page");
      const page = info && (info.wrappedJSObject || info);
      return !!(page && (page.error || page.migration)) || !!ls.querySelector(".ha-launch-screen-actions");
    } catch (e) { return false; }
  }
  function watchStart() {
    const ls = document.getElementById("ha-launch-screen");
    if (!ls || readySent) return;
    if (!startStuck(ls)) { setTimeout(watchStart, START_CHECK_MS); return; }
    try { if (port) port.postMessage({ type: "startFailed" }); } catch (e) { /* port gone */ }
  }
  function watchLaunchScreen() {
    const ls = document.getElementById("ha-launch-screen");
    if (!ls || !ls.parentNode) { dropLaunchStyle(); readyAfterPaint("page"); return; }
    // Home Assistant's frontend is loading: the app waits longer for it before giving up (a cold load
    // on the S1 can take well over 15 s).
    try { if (port) port.postMessage({ type: "launch" }); } catch (e) { /* port gone */ }
    setTimeout(watchStart, START_CHECK_MS);
    const obs = new MutationObserver(() => {
      if (!document.getElementById("ha-launch-screen")) { obs.disconnect(); dropLaunchStyle(); readyAfterPaint("removed"); }
    });
    obs.observe(ls.parentNode, { childList: true });
  }
  if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", watchLaunchScreen);
  else watchLaunchScreen();

  // ---- keep a focused field in view when the keyboard shrinks the page (#5569) -------------------
  // On a full-screen panel the keyboard opens after a field has taken focus at full height, and
  // GeckoView then pads its bottom (#4204). Gecko resizes the viewport without scrolling an already-
  // focused field inside an inner scroll container (such as more-info-conversation's ha-assist-chat,
  // whose min-height: 400px overflows ha-more-info-dialog's body) into view. When the viewport gets
  // shorter, bring a focused editable field that fell out of the visible area back into view.
  const NON_TEXT_INPUTS = new Set([
    "button", "checkbox", "color", "file", "hidden", "image", "radio", "range", "reset", "submit",
  ]);
  function focusedEditable() {
    let el = document.activeElement;
    while (el) {
      const next = sr(el)?.activeElement;
      if (!next || next === el) break;
      el = next;
    }
    if (!el) return null;
    if (el.localName === "textarea" || el.isContentEditable) return el;
    if (el.localName === "input") return NON_TEXT_INPUTS.has((el.type || "text").toLowerCase()) ? null : el;
    return null;
  }
  function composedParent(node) {
    if (node.assignedSlot) return node.assignedSlot;
    if (node.parentElement) return node.parentElement;
    const root = node.getRootNode && node.getRootNode();
    return root && root.host ? root.host : null;
  }
  function viewportHeight() {
    return typeof window.innerHeight === "number" && window.innerHeight > 0 ? window.innerHeight : 0;
  }
  function revealFocusedField() {
    try {
      const el = focusedEditable();
      const h = viewportHeight();
      if (!el || !(h > 0) || typeof el.getBoundingClientRect !== "function" || typeof el.scrollIntoView !== "function") return;
      const r = el.getBoundingClientRect();
      if (!r || !(r.height > 0 || r.width > 0)) return;
      let top = 0;
      let bottom = h;
      if (typeof getComputedStyle === "function") {
        for (let p = composedParent(el); p; p = composedParent(p)) {
          if (p.scrollHeight > p.clientHeight + 1) {
            const oy = getComputedStyle(p)?.overflowY;
            if (oy === "auto" || oy === "scroll") {
              const pr = typeof p.getBoundingClientRect === "function" ? p.getBoundingClientRect() : null;
              if (pr) {
                top = Math.max(top, pr.top);
                bottom = Math.min(bottom, pr.bottom);
              }
            }
          }
        }
      }
      const visible = bottom - top;
      if (!(visible > 0)) return;
      const tall = r.height > visible * 0.6;
      const pad = tall ? 0 : Math.min(24, Math.floor(visible / 6));
      const hidden = tall ? (r.bottom <= top || r.top >= bottom) : (r.top < top || r.bottom > bottom - pad);
      if (hidden) el.scrollIntoView({ block: tall ? "nearest" : "center", inline: "nearest" });
    } catch (e) { /* element detached or cross-origin */ }
  }
  let lastViewportHeight = viewportHeight();
  let revealQueued = false;
  function onViewportResize() {
    const h = viewportHeight();
    if (!(h > 0)) return;
    const shrank = lastViewportHeight > 0 && h < lastViewportHeight;
    lastViewportHeight = h;
    if (!shrank || revealQueued) return;
    revealQueued = true;
    const run = () => { revealQueued = false; revealFocusedField(); };
    if (typeof requestAnimationFrame === "function") requestAnimationFrame(run);
    else run();
  }
  window.addEventListener("resize", onViewportResize);

  // HA renders lazily and re-renders on navigation; re-apply cheaply.
  setInterval(apply, 1000);
  document.addEventListener("DOMContentLoaded", apply);
})();
