/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// The device parity run's helper in HA's page (engine-vitro's androidTest, DeviceParityRun; tools/vitro-parity/device.mjs).
// Test only: it never ships in an app. On the parity harness's fake Home Assistant (127.0.0.1) it does what
// tools/vitro-parity/capture.mjs's init scripts do in Chromium, before HA's code runs:
//   - signs the page in with a made-up token (the fake accepts any) and docks the sidebar away;
//   - picks HA's default theme, dark or light as the URL's `gw_dark` says (1 or 0);
//   - starts HA's page in the screen's profile language, the URL's `gw_lang` (HA's own `selectedLanguage`, below);
//   - hides HA's header as the kiosk's own extension does, a subview's toolbar kept (HUI_CSS, the same string as engines/engine-gecko's content.js);
//   - gives the page the Inter Vitro bundles (from device.mjs), as capture.mjs gives it to Chromium's;
//   - has card-mod style a card made before card-mod arrived (below);
//   - has a media control card that kept a measure from before its section was laid out measure again (below);
//   - holds HA's page's wall clock (`Date`) at the instant the fake names for the screen, before any of the page's own
//     code runs (holdClock, below; Vitro's island pages get the same instant from Vitro itself);
//   - in Vitro's island pages, keeps the animations as the run's web probe leaves HA's for a capture (below);
//   - holds HA's marquee (`ha-marquee-text`) at its start from the moment it attaches (holdAtAttach, below);
//   - notes the window and the mode each time HA's More Info dialog connects, for the run's report (recordDialogMounts, below);
// and it answers the run's probe requests over HTTP: the URL's `gw_control` is device.mjs's control server (127.0.0.1,
// through adb reverse). The page asks it for a request every 300 ms, runs the probe it names
// (tools/vitro-parity/lib/devicepage.mjs) and posts the answer back. Plain HTTP rather than GeckoView's native port:
// a port from a content script never reached the app in this test APK, and every request shows in the driver's log.
"use strict";

(() => {
  // The fake Home Assistant only (the manifest's pattern can't name an address and leave the port open).
  if (window.top !== window || location.hostname !== "127.0.0.1") return;
  // The screen's clock, first: HA's page reads `Date` as it starts (holdClock, below). Not in a Vitro island's page:
  // Vitro writes the same instant into it (WebIslandCardView.heldClockScript, from VitroClock), with no request. The
  // synchronous one held every island page of a screen at its first line behind the card scripts it had already asked
  // the island server for (about 100 on CI's `b120`), for seconds.
  if (!location.pathname.includes("/__vitro/island/")) inject(holdClock());
  // Before HA defines its dialog: what each More Info dialog saw as it connected (#2884).
  if (!location.pathname.includes("/__vitro/island/")) inject(recordDialogMounts());
  // Hold the chart window and the marquee before Lit first updates, on both pages.
  inject(holdAtAttach());
  // HA's dashboard, given to its page once the page has the texts its cards keep (holdDashboardConfig, below).
  if (!location.pathname.includes("/__vitro/island/")) inject(holdDashboardConfig());
  // HA's Lights, Climate, Security or Maintenance panel, when it kept the cards of an older config (below).
  if (!location.pathname.includes("/__vitro/island/")) inject(rebuildStalePanel());
  // A Vitro island's page (VitroIslandServer's /__vitro/island/, a GeckoView page of its own inside Vitro): its endless
  // animations cancelled and its others finished, as the run's web probe does on HA's page before each capture
  // (`freeze` in tools/vitro-parity/lib/devicepage.mjs, the same steps). The probe never reaches an island's page, so a
  // Bubble Card's marquee in an island was caught at another point of its loop in every screenshot, and the card was
  // never judged. Canceled, an animation leaves its element as it stands without it, whenever that happens.
  //
  // Every 100 ms on a timer, never on animation frames: a frame loop that walked the page's tree and its shadow roots
  // kept every island page painting every frame, and on CI's software-drawn emulator a screen of twelve islands then
  // drew them seconds after their pages were done (PR #1419: all pages done at 3000 ms, all drawn at 8328 ms). Two wide
  // Mushroom lock islands were captured with their icons in the page but not yet on screen, still on two screenshots
  // in a row. A timer asks for no frame, so a page with nothing moving paints nothing. The walk through the shadow
  // roots stays: a few hundred elements, ten times a second, where it ran on every frame.
  if (location.pathname.includes("/__vitro/island/")) {
    inject(`(() => {
      const freeze = () => {
        const roots = [document];
        for (let i = 0; i < roots.length; i++) for (const el of roots[i].querySelectorAll('*')) if (el.shadowRoot) roots.push(el.shadowRoot);
        const seen = new Set();
        for (const root of roots) {
          for (const a of root.getAnimations ? root.getAnimations() : []) {
            if (seen.has(a)) continue;
            seen.add(a);
            try {
              const t = a.effect && a.effect.getComputedTiming();
              if (t && t.iterations === Infinity) a.cancel(); else a.finish();
            } catch (e) { /* not ours to stop */ }
          }
        }
      };
      freeze();
      setInterval(freeze, 100);
    })();`);
  }
  const params = new URLSearchParams(location.search);
  // HA's sign-in and router may drop the query: the values live on in this tab's session storage.
  const keep = (k) => {
    try {
      if (params.has(k)) sessionStorage.setItem("gw_" + k, params.get(k));
      return sessionStorage.getItem("gw_" + k);
    } catch (e) {
      return params.get(k);
    }
  };
  const dark = keep("gw_dark") !== "0";
  const control = keep("gw_control");
  // Vitro's island pages (WebIslandCardView's, on Vitro's own island server, also 127.0.0.1) report where they are
  // with their card to the run's control server. DeviceParityRun tags each island URL with `gw_control` (#4901) so
  // islands on a cached-web shard report before any live HA page loads; `browser.storage.local` stays as fallback.
  const island = /\/__vitro\/island\/([A-Za-z0-9]+)$/.exec(location.pathname);
  if (control && !island) browser.storage.local.set({ gw_control: control }).catch(() => {});
  if (island) {
    inject(cardErrorHook());
    if (control) {
      inject(islandReport(control, island[1]));
    } else {
      browser.storage.local.get("gw_control").then((got) => {
        if (got && got.gw_control) inject(islandReport(got.gw_control, island[1]));
      }, () => {});
    }
  }
  // The screen's profile language (DeviceParityRun's gw_lang), or none for a user with no profile.
  const lang = keep("gw_lang");
  // The current parity batch id (`gw_batch`), sent back on /probe/next so two /history panel variants cannot cross-talk (#2122).
  const batch = keep("gw_batch");
  // A panel case's recorder localStorage preferences (`gw_recorder`, JSON object or `{}` to clear all four keys, #2122).
  const recorder = keep("gw_recorder");
  // What HA's page has in localStorage for this screen's cases (`storage`, JSON object of strings).
  const kept = keep("gw_storage");
  // Chrome parity screens (`gw_chrome=1`, `gw_sidebar=docked|auto|always_hidden`, #2211) keep HA's header and sidebar visible.
  const chromeMode = keep("gw_chrome") === "1";
  const sidebarMode = keep("gw_sidebar") || "always_hidden";
  const origin = location.origin;
  // How many 50 ms looks for HA's Roboto faces before the page stops looking: 30 s.
  const ROBOTO_TICKS = 600;
  const HUI_CSS = ":host > div:not(:has(.header ha-icon-button-arrow-prev)) { --header-height: 0px !important; } :host > div:not(:has(.header ha-icon-button-arrow-prev)) .header { display: none !important; } :host > div:not(:has(.header ha-icon-button-arrow-prev)) #view { padding-top: 0 !important; min-height: 100vh !important; } .header .action-items { display: none !important; }";

  // In the page's own world, so HA's code sees it as its own state.
  const boot = `(() => {
    const origin = ${JSON.stringify(origin)};
    try {
      // HA's page starts in the language its storage last applied (selectedLanguage), else the browser's. HA stores the
      // profile's language there once it applies it, so a panel's page starts in it from its second load on: here,
      // from the first. On Gecko HA's number formats come from formatjs's Intl.NumberFormat polyfill (GeckoView lacks
      // trailingZeroDisplay "stripToMinimum"), which knows only the languages loaded into it, and HA loads the
      // profile's language after the page has started in the browser's English: a number HA formats in between
      // resolves to English, and HA's formatter cache keeps that formatter for good ("3.4 °C" in a German profile,
      // CI; docs/research/vitro-device-parity.md). No profile language: none, so no screen inherits the one before.
      // What an earlier screen's case kept goes first: it may be one of the keys this page sets below.
      let left = [];
      try { left = JSON.parse(localStorage.getItem('gwCaseStorage') || '[]'); } catch (e) { /* no list of ours */ }
      if (Array.isArray(left)) for (const key of left) localStorage.removeItem(key);
      localStorage.removeItem('gwCaseStorage');
      const lang = ${JSON.stringify(lang)};
      if (lang) localStorage.setItem('selectedLanguage', JSON.stringify(lang));
      else localStorage.removeItem('selectedLanguage');
      localStorage.setItem('hassTokens', JSON.stringify({ access_token: 'device-parity', token_type: 'Bearer', expires_in: 1e9, hassUrl: origin, clientId: origin + '/', expires: Date.now() + 1e12, refresh_token: 'x' }));
      localStorage.setItem('dockedSidebar', JSON.stringify(${JSON.stringify(sidebarMode)}));
      localStorage.setItem('selectedTheme', JSON.stringify({ theme: 'default', dark: ${dark} }));
      // The devices chart writes whether it's bars or a donut as it starts, and the next page would start from that.
      if (typeof Storage === 'function') {
        const { setItem } = Storage.prototype;
        Storage.prototype.setItem = function (key, value) { if (!String(key).startsWith('energy-devices-')) setItem.call(this, key, value); };
      }
      for (const key of ['energy-devices-graph-chart-type', 'energy-devices-pie-hidden-stats', 'energy-devices-hidden-stats']) localStorage.removeItem(key);
      // This case's own, over what's set above.
      const caseStorage = JSON.parse(${JSON.stringify(kept)} || '{}');
      if (Object.keys(caseStorage).length) localStorage.setItem('gwCaseStorage', JSON.stringify(Object.keys(caseStorage)));
      for (const [key, value] of Object.entries(caseStorage)) localStorage.setItem(key, value);
      const recorderRaw = ${JSON.stringify(recorder)};
      if (recorderRaw !== null) {
        let values = {};
        try { const parsed = JSON.parse(recorderRaw); if (parsed && typeof parsed === 'object') values = parsed; } catch (e) {}
        for (const key of ['historySourceFilters', 'logbookSourceFilters', 'historyPickedValue', 'logbookPickedValue']) {
          if (Object.prototype.hasOwnProperty.call(values, key) && values[key] !== undefined && values[key] !== null) {
            localStorage.setItem(key, JSON.stringify(values[key]));
          } else {
            localStorage.removeItem(key);
          }
        }
      }
      // HA's History and Activity panels show the back arrow for ?back=1 only when history.length > 1, as after
      // navigating from a dashboard (capture.mjs navigates from /). A fresh tab opened straight to /logbook?...&back=1
      // starts with length 1, so push one same-URL entry before HA boots.
      if (new URLSearchParams(location.search).get('back') === '1' && history.length <= 1) {
        history.pushState(null, '', location.href);
      }
    } catch (e) {}
    // card-mod is a Lovelace resource on the fake, which HA loads after the dashboard's config: a card made before
    // card-mod patched hui-card never gets its card_mod styles on that load (CI drew a \`position: fixed\` tile in the
    // flow), where a panel loads it first (\`frontend: extra_module_url\`) and the host capture does too. Loading it
    // first here moved a race in HA's number formats on a later screen, so the load order stays HA's: once card-mod is
    // in, a card that has a card_mod config and no card-mod attached gets card-mod's own hook (the one its patched
    // hui-card runs for every card made after it loads), once. The probe's cardModPending waits for it.
    // HA builds its number formatters asynchronously each time its locale changes (the profile's language and number
    // format arrive after the page starts), from the locale of that moment, and a page can keep the ones built for the
    // locale before: a German profile's page then formats "3.4 °C" while every other text is German (CI, and locally
    // 3 runs of 3 in one screen order: the page's locale read de and decimal_comma, its formatter "1,234.5 W"). When a
    // made-up sensor's 1234.5 W, formatted by HA, isn't what its own locale says (the probe's formatsPending, the same
    // check), HA's own rebuild runs again, at most once every 2 s. Timed by performance.now(): the run sets the clock
    // back to the fake's instant every 20 s, and a Date.now() throttle then held the rebuild off through a capture.
    let rebuilt = -1e9;
    setInterval(() => {
      const ha = document.querySelector('home-assistant');
      const h = ha && ha.hass;
      const loc = h && h.locale;
      if (!loc || loc.number_format === 'none' || typeof h.formatEntityState !== 'function' || typeof ha._updateFormatFunctions !== 'function') return;
      if (performance.now() - rebuilt < 2000) return;
      try {
        const byFormat = { comma_decimal: ['en-US', 'en'], decimal_comma: ['de', 'es', 'it'], space_comma: ['fr', 'sv', 'cs'], quote_decimal: ['de-CH'], system: undefined };
        const want = new Intl.NumberFormat(loc.number_format in byFormat ? byFormat[loc.number_format] : loc.language, { minimumFractionDigits: 1, maximumFractionDigits: 1 }).format(1234.5);
        const got = String(h.formatEntityState({ entity_id: 'sensor.gw_format_probe', state: '1234.5', attributes: { unit_of_measurement: 'W' }, last_changed: '', last_updated: '', context: { id: '' } }));
        if (got.includes(want)) return;
        rebuilt = performance.now();
        ha._updateFormatFunctions();
      } catch (err) { /* HA isn't up yet */ }
    }, 500);
    const modded = new WeakSet();
    setInterval(() => {
      if (!customElements.get('card-mod')) return;
      const roots = [document];
      for (let i = 0; i < roots.length; i++) {
        for (const e of roots[i].querySelectorAll('*')) {
          if (e.shadowRoot) roots.push(e.shadowRoot);
          if (e.localName !== 'hui-card' || modded.has(e) || typeof e._add_card_mod !== 'function' || !e._element) continue;
          const cfg = e._element.config || e._element._config || e.config;
          if (!cfg || !cfg.card_mod || (e._element._cardMod && e._element._cardMod.length)) continue;
          modded.add(e);
          try { e._add_card_mod(); } catch (err) { /* card-mod's to handle */ }
        }
      }
    }, 500);
    // HA's media control card measures itself (narrow under 350 px, very narrow under 300, the art as wide as the card
    // is tall) after its first draw, then on a ResizeObserver it attaches only to an ha-card it has drawn. One
    // measured while its section was still being laid out keeps that measure: CI drew a 498 px card "very narrow",
    // without its controls and progress bar. A fresh page that has its states before the card draws measures the
    // card it shows, so a card whose measure has disagreed with its size for a second is attached again, once
    // (its connectedCallback attaches the observer, as when HA shows a cached view again), as capture.mjs's
    // MEDIA_MEASURE_JS does in Chromium. The probe's mediaPending waits for the measure.
    const mediaSeen = new WeakMap();
    const mediaMoved = new WeakSet();
    setInterval(() => {
      const roots = [document];
      for (let i = 0; i < roots.length; i++) {
        for (const e of roots[i].querySelectorAll('*')) {
          if (e.shadowRoot) roots.push(e.shadowRoot);
          if (e.localName !== 'hui-media-control-card' || !e.shadowRoot || !e.isConnected || mediaMoved.has(e)) continue;
          const card = e.shadowRoot.querySelector('ha-card');
          const w = card ? card.offsetWidth : 0;
          const off = w > 0 && (e._narrow !== (w < 350) || e._veryNarrow !== (w < 300) || e._cardHeight !== card.offsetHeight);
          if (!off) { mediaSeen.delete(e); continue; }
          const since = mediaSeen.get(e);
          if (since === undefined) { mediaSeen.set(e, performance.now()); continue; }
          if (performance.now() - since < 1000) continue;
          mediaMoved.add(e);
          const parent = e.parentNode;
          const next = e.nextSibling;
          parent.removeChild(e);
          parent.insertBefore(e, next);
        }
      }
    }, 500);
    const css = ${JSON.stringify(HUI_CSS)};
    const chromeMode = ${JSON.stringify(chromeMode)};
    setInterval(() => {
      const sr = (el) => el && el.shadowRoot;
      const ha = document.querySelector('home-assistant');
      const main = sr(ha) && sr(ha).querySelector('home-assistant-main');
      const panel = sr(main) && sr(main).querySelector('ha-panel-lovelace');
      const hui = sr(sr(panel) && sr(panel).querySelector('hui-root'));
      if (!chromeMode && hui && !hui.querySelector('style#gw-kiosk')) {
        const st = document.createElement('style'); st.id = 'gw-kiosk'; st.textContent = css; hui.appendChild(st);
      }
      // Every screen opens a new tab on the same origin, so HA can read the theme the storage held for the screen
      // before, ahead of the line above; and when frontend/get_themes lands ahead of get_config, HA's _applyTheme
      // returns early and leaves hass.themes.darkMode undefined (Mushroom's toggleAttribute('dark-mode', undefined)
      // treats that as an omitted force and toggles dark-mode ON on a light screen). Once HA has its config and
      // themes, strict !== catches undefined as well as the wrong boolean and fires settheme to apply this screen's mode.
      const themes = ha && ha.hass && ha.hass.themes;
      if (themes && ha.hass.config && themes.darkMode !== ${dark}) {
        ha.dispatchEvent(new CustomEvent('settheme', { detail: { theme: 'default', dark: ${dark} }, bubbles: true, composed: true }));
      }
    }, 100);
    // HA's own Roboto loaded as soon as HA defines it, and HA's charts drawn again once it is in. HA's \`@font-face\`
    // rules (src/resources/roboto.ts) load a face when something first uses it, and ECharts never draws its labels again
    // when one arrives, so a chart drawn in the meantime keeps the next family of "Roboto, Noto, sans-serif": the system
    // Roboto by name, whose \`middle\` baseline GeckoView's canvas puts 0.2 of a device row higher than HA's own face's
    // (run 46832386994: 6 of 145 labels). The page's own faces, never faces of the run's own: copies of them added here
    // (the same sources, after the page's, so the ones every Roboto text and canvas took) had GeckoView draw every
    // chart's labels by the system Roboto's rule (runs 46891349949 and 46932897871: 142 charts, where HA's own faces drew
    // 139 of 145 labels by the other), a page no panel shows (docs/research/vitro-device-parity.md, "The media control's
    // join button and the charts' Roboto"). So the faces are HA's, loaded early, and every chart drawn before they were
    // in is drawn again (ha-chart-base's \`chart\`, ECharts' own \`resize()\`, which renders the whole chart again).
    try {
      let asked = false;
      const roboto = () => {
        const out = [];
        document.fonts.forEach((f) => { if (String(f.family).replace(/["']/g, '') === 'Roboto') out.push(f); });
        return out;
      };
      const redraw = () => {
        const roots = [document];
        for (let i = 0; i < roots.length; i++) {
          for (const el of roots[i].querySelectorAll('*')) {
            if (el.shadowRoot) roots.push(el.shadowRoot);
            if (el.localName === 'ha-chart-base' && el.chart && typeof el.chart.resize === 'function') {
              try { el.chart.resize(); } catch (err) { /* a chart being torn down */ }
            }
          }
        }
      };
      // A page that never defines HA's Roboto (an island page, a card's own page, a page that failed to load) stops
      // looking after 30 s of 50 ms ticks, where it kept a 50 ms timer for as long as it lived.
      let ticks = 0;
      const timer = setInterval(() => {
        const faces = roboto();
        if (!faces.length && ++ticks >= ${ROBOTO_TICKS}) { clearInterval(timer); return; }
        if (!faces.length || asked) return;
        asked = true;
        clearInterval(timer);
        Promise.all(faces.map((f) => (f.status === 'unloaded' ? f.load() : f.loaded).catch(() => null))).then(redraw);
      }, 50);
    } catch (e) {}
    const control = ${JSON.stringify(island ? null : control)};
    const batch = ${JSON.stringify(batch)};
    if (!control) return;
    // Inter, as Vitro bundles it, for a theme that names it (device.mjs serves the pinned file): Android has no
    // Inter, and the host capture gives Chromium's pages the same file (tools/vitro-parity/lib/inter.mjs).
    try {
      const inter = new FontFace('Inter', 'url(' + control + '/font/inter.ttf)', { weight: '100 900' });
      document.fonts.add(inter);
      inter.load().catch(() => {});
    } catch (e) {}
    // The probe loop: one request at a time, from the control server; the answer goes back the same way.
    let busy = false;
    setInterval(async () => {
      if (busy) return;
      busy = true;
      try {
        const r = await fetch(control + '/probe/next?url=' + encodeURIComponent(location.href) + (batch ? '&batch=' + encodeURIComponent(batch) : ''), { cache: 'no-store' });
        const want = r.ok ? await r.json() : null;
        if (want && want.id && want.src) {
          let out;
          try { out = { id: want.id, result: await (0, eval)(want.src) }; } catch (e) { out = { id: want.id, error: String(e && e.stack || e) }; }
          await fetch(control + '/probe/result', { method: 'POST', body: JSON.stringify(out), headers: { 'Content-Type': 'text/plain' } });
        }
      } catch (e) { /* the run's server is between batches */ }
      busy = false;
    }, 300);
  })();`;
  inject(boot);

  /**
   * The page's wall clock held at the instant the fake Home Assistant names for this screen (`GET /api/vitro-parity/held`,
   * which device.mjs sets as each engine's screen begins), before HA's code runs. HA reads the time as `new Date()` and
   * `Date.now()`: a timer's time left (`timerTimeRemaining`: `finishes_at` minus now), the clock card's digits and date,
   * "5 minutes ago", a graph's time axis and a playing media player's position (`media_position` plus the time since
   * `media_position_updated_at`, read every second). All of them then print the same text on every draw, so a card that
   * shows a running clock holds still between two captures. Vitro's own cards read the same instant from VitroClock
   * (DeviceParityRun sets it from the screen's `now`).
   *
   * One request, synchronous, so the clock is held before the page's first script: HA's page asks the fake on its own
   * origin. No answer, or none for the screen: the clock is the emulator's own (device.mjs pins it to the same instant
   * every 20 s). Vitro's island pages never ask: Vitro writes the instant into them (WebIslandCardView.heldClockScript,
   * the same clock). Asked through the island server, the request reached it only after the card scripts every island
   * page of the screen had preloaded from it, and each island page stood at its first line until it came back: 2.4 s on CI's `b120`, up to 10 s on a 12-island screen.
   *
   * Held, but never two reads at one millisecond: each read of the clock is 1 ms after the one before it, up to 999 ms
   * past the instant (a page reads it a few hundred times in all), so the second, the minute and every text printed
   * from them stay the instant's. A chart that asks for its history from "now - 6 h" and then sets its x-axis to start
   * at "now - 6 h" asks twice: on a live clock the request is a few ms before the axis, and the line's step up from the
   * point HA's chart puts before the window falls just outside the plot, where it is clipped. On a clock that stood
   * still both were the same millisecond, and that step stood on the plot's left edge, a vertical stub that is HA's
   * only because the clock never moved (`s-history-graph-hours_to_show-6` at 672 px, CI run 46917921912).
   *
   * A timer's tick reads the end of that second, 999 ms on, every time, and adds no read. A playing media player redraws
   * its position from the clock every second on a `setInterval` (HA's media control, mini-media-player's
   * `trackProgress`), and on a screen of two dozen cards the page read the clock about ten times a second (desktop
   * Firefox, `debug/firefox-held-clock.mjs`, b033's cases, 2026-12-02): it crept 951 ms in 90 s, so mini-media-player's
   * bar at 498 px grew 2.85 device px, a pixel every half minute, and its card moved between the run's screenshots
   * (#1297). Vitro's island page, one card that reads the clock far less often, stood a few ms past the instant, and
   * Vitro's own cards at 1 ms. Now every tick, here, in the island page (WebIslandCardView's `vitroHoldClock`) and in
   * Vitro (VitroClock, DeviceParityRun), reads the instant plus 999 ms: the bar stands at one place on every side, on
   * every draw. Reads outside a tick still creep as above, so a chart's request and its axis still differ, and a chart
   * redrawn by its timer (the history graph's, every 10 s to 5 min) draws its axis later than its request, as on a live
   * clock.
   *
   * Only the wall clock is held: `new Date(x)` with an argument, `Date.parse`, `Date.UTC`, `performance.now()`, timers,
   * `requestAnimationFrame` and every CSS animation still run, so the page keeps settling and redraws on its own timers
   * (to the same text). `Intl` formatters called without a date read the engine's own clock (HA always hands them one).
   */
  function holdClock() {
    return `(() => {
    let at = 0;
    try {
      const x = new XMLHttpRequest();
      x.open('GET', '/api/vitro-parity/held', false);
      x.send();
      if (x.status === 200) at = Number(JSON.parse(x.responseText).now) || 0;
    } catch (e) { /* not the run's fake */ }
    if (!(at > 0)) return;
    const RealDate = Date;
    // The instant, and then each later read 1 ms on from the one before, to 999 ms: the second never changes. A timer's
    // tick reads 999 ms on and counts no read.
    let reads = 0;
    let ticking = 0;
    const read = () => (ticking ? at + 999 : at + (reads < 999 ? reads++ : 999));
    const RealSetInterval = globalThis.setInterval;
    if (typeof RealSetInterval === 'function') {
      globalThis.setInterval = function setInterval(fn, ...rest) {
        if (typeof fn !== 'function') return RealSetInterval.call(this, fn, ...rest);
        return RealSetInterval.call(this, function (...a) {
          ticking++;
          try { return fn.apply(this, a); } finally { ticking--; }
        }, ...rest);
      };
    }
    // Date() without new returns a string of the time now, as the real one does.
    function HeldDate(...args) {
      if (!new.target) return new RealDate(read()).toString();
      return Reflect.construct(RealDate, args.length ? args : [read()], new.target);
    }
    HeldDate.prototype = RealDate.prototype;
    HeldDate.now = read;
    HeldDate.parse = RealDate.parse;
    HeldDate.UTC = RealDate.UTC;
    Object.defineProperty(HeldDate, 'name', { value: 'Date' });
    Object.defineProperty(HeldDate, '__gwHeld', { value: true });
    globalThis.Date = HeldDate;
  })();`;
  }

  /**
   * HA's marquee, `ha-marquee-text` (the clock card's date line, frontend 20261125.1), held at its start (0) on every
   * element. Its setup still runs as HA's does: it measures how far the text overflows (`_maxOffset`), puts the text at
   * 0 and cancels anything pending. Only its step does nothing: `_animate`, an arrow function each element holds, which
   * the setup calls, and then each animation frame, the pause's timeout and a touch's end. So the text never moves, and
   * stands where the capture's probe puts it (`freeze` in tools/vitro-parity/lib/devicepage.mjs) and where Vitro's
   * `DateLine` holds it.
   *
   * The step is replaced when the element attaches its shadow root, as Lit does when it connects: after the
   * constructor gave the element its own step, before Lit's first update runs the setup. Not through
   * `customElements.define`: HA installs the scoped custom element registry polyfill, which replaces
   * `window.customElements` and hands the native `define` a stand-in class, not HA's. Its own `attachShadow` calls
   * this one.
   *
   * Stopped by the probe alone, a marquee that had moved was captured where it had been: `locale-fr-clock`'s date at
   * 324 px sat 2 or 3 of the marquee's 1/6 px steps (0.5 or 0.75 device px) left of 0 in GeckoView's screenshots, while the
   * probe read it at 0 and three screenshots a second apart agreed (CI runs 47327904776 and 47334824023; the ink gate
   * failed on the first). The text fits that card, so the marquee should never have moved at all. Held from the start,
   * it never moves, so GeckoView draws what the probe reads (docs/research/vitro-device-parity.md, "The French clock's
   * date line").
   */
  function holdAtAttach() {
    return `(() => {
    const E = globalThis.Element;
    const attach = E && E.prototype && E.prototype.attachShadow;
    if (typeof attach !== 'function') return;
    const still = () => {};
    E.prototype.attachShadow = function (...a) {
      const root = attach.apply(this, a);
      // apexcharts-card 2.2.3 uses this one span for its history request and axis. Different
      // read counts shift the two pages by milliseconds, enough to change which 1 px columns
      // survive ApexCharts' corner rounding (#1431). Keep the full span and any configured
      // offset. Calendar boundaries are already independent of the read count.
      // HA marks its Date only after the fake returns a held instant. WebIslandPage writes
      // vitroHoldClock only for a frozen screen, after this hook loads but before attachment.
      if (this.localName === 'apexcharts-card' && typeof this._getSpanDates === 'function' &&
          (Date.__gwHeld || typeof globalThis.vitroHoldClock === 'function')) {
        const dates = this._getSpanDates;
        this._getSpanDates = function () {
          const range = dates.call(this);
          const span = this._config?.span;
          if (!span?.start && !span?.end) {
            const drift = (range.end.getTime() - (this._offset || 0)) % 1000;
            range.start.setTime(range.start.getTime() - drift);
            range.end.setTime(range.end.getTime() - drift);
          }
          return range;
        };
      }
      // Only where HA's step is there to replace, marked (\`__gwHeld\`, in the probe's dump as \`held\`): a frontend that
      // renamed it would otherwise scroll again unnoticed, since the probe's freeze puts the text back before it reads.
      if (this.localName === 'ha-marquee-text') {
        if (typeof this._animate === 'function') { this._animate = still; this.__gwHeld = true; }
        else if (globalThis.console) console.warn('vitro-parity: ha-marquee-text has no _animate to hold; it may scroll between screenshots');
      }
      return root;
    };
  })();`;
  }

  /**
   * What HA's More Info dialog saw each time it connected (#2884), for the probe's dump (`dialogMounts`): when, the
   * window's size (CSS px), HA's bottom-sheet query and the mode the dialog took. HA's `ha-adaptive-dialog` (frontend
   * 20261125.1) picks dialog or bottom-sheet once, as it connects, from that query (ADAPTIVE_DIALOG_MEDIA_QUERY), and
   * again only after a disconnect. CI's hand-off once drew a bottom-sheet on the 1080 x 5400 canvas, where the web drew
   * a dialog and METIS's three draws drew dialogs at 1080 x 5400 from the page's first line; DeviceParityReportTest
   * prints these when the two sides' modes differ. A note only: it changes nothing HA draws. The latest 20 are kept: a
   * reconnect late in a screen's wait is the one that can change the mode.
   */
  function recordDialogMounts() {
    return `(() => {
    const registry = globalThis.customElements;
    if (!registry || typeof registry.define !== 'function') return;
    const QUERY = '(max-width: 870px), (max-height: 500px)';
    const define = registry.define;
    registry.define = function (name, cls, ...rest) {
      if (name === 'ha-adaptive-dialog' && cls && cls.prototype) {
        const connect = cls.prototype.connectedCallback;
        cls.prototype.connectedCallback = function (...a) {
          // HA's own connect first: it picks the mode.
          const out = connect ? connect.apply(this, a) : undefined;
          try {
            const root = this.getRootNode();
            if (root && root.host && root.host.localName === 'ha-more-info-dialog') {
              const mounts = window.__gwDialogMounts || (window.__gwDialogMounts = []);
              mounts.push({ at: Math.round(performance.now()), w: innerWidth, h: innerHeight, sheetQuery: matchMedia(QUERY).matches, mode: String(this.mode) });
              if (mounts.length > 20) mounts.shift();
            }
          } catch (e) { /* a note, never the page's problem */ }
          return out;
        };
      }
      return define.call(this, name, cls, ...rest);
    };
  })();`;
  }

  /**
   * What an island page's card said when it couldn't be made: island-bridge.js tells the panel `cardError` over its
   * socket (what the card's setConfig threw, or the custom element it waits for) and `cardDefined` once that script came.
   * The page keeps the last one where its report reads it ([islandReport]'s `cardError`), so a missed island's report
   * line says why (#1599). Injected at document_start, before the bridge module opens its socket; every line still goes.
   */
  function cardErrorHook() {
    return `(() => {
    const WS = window.WebSocket;
    if (!WS || !WS.prototype || WS.prototype.__vitroParityHooked) return;
    const send = WS.prototype.send;
    WS.prototype.send = function (data) {
      if (typeof data === 'string') {
        for (const line of data.split('\\n')) {
          if (!line) continue;
          try {
            const m = JSON.parse(line);
            if (m && m.type === 'cardError') window.__vitroParityCardError = { message: String(m.message || ''), waiting: !!m.waiting };
            else if (m && m.type === 'cardDefined') window.__vitroParityCardError = null;
          } catch (e) {}
        }
      }
      return send.apply(this, arguments);
    };
    WS.prototype.__vitroParityHooked = true;
  })();`;
  }

  /**
   * HA's answer to `lovelace/config` held back until HA's page has the texts its cards keep, at most 5 s: its `lovelace`
   * strings (the translation fragment HA fetches for the panel, #1871), and, for a dashboard with no strategy, the
   * backend's words for the entities' states (#3777).
   *
   * Some cards make a text once, when their data arrives, and keep it: an energy chart's legend ("Solar" stayed empty,
   * and the grid's names were the entities' own, CI run 51315299057) and a history graph's timeline ("on" for "On").
   * HA's page draws no card before the entities' states are in, so those are never late.
   *
   * HA generates a strategy view once, from the `hass.localize` it has when it starts (frontend 20261125.1:
   * `generateDefaultViewConfig`'s `const { localize } = hass`), and again only when a registry changes, never when a
   * translation arrives. `original-states` titles its helpers card with a key of that fragment
   * (`ui.panel.lovelace.strategy.original-states.helpers`), and HA fetches the fragment at about the time it fetches the
   * dashboard. When the dashboard came first, HA generated the card with no title, a row shorter, and the next card went
   * to another masonry column than Vitro's (`view/original-states-view`, CI runs 48533414823 and 48546265051; 3 runs in 25
   * on METIS's emulator). Held, HA generates its first generation as it does when the fragment wins, which it usually
   * does: the same strings, and still without the backend's integration titles ("light", not "Light"), which HA's first
   * generation never has and Vitro models (OriginalStatesStrategy.Inputs.titlesInHass). Having HA generate the view
   * again afterwards gave it the titles too, the view of a later generation, which isn't what HA shows on a fresh load.
   *
   * So a strategy dashboard waits for the fragment alone. Nothing else waits: another answer on the socket goes on at
   * once. The page keeps how long it waited in `window.__gwConfigHold` (the probe's `configHold`). The `lovelace` fragment is in
   * once `hass.localize` gives the helpers title: HA's own `__loadedFragmentTranslations` isn't enough, since
   * `_loadFragmentTranslations` adds the fragment there in a `.finally` even when `_updateResources` gave up for a newer
   * load, with none of its strings in `hass` yet.
   */
  function holdDashboardConfig() {
    return `(() => {
    const WS = window.WebSocket;
    if (!WS || !WS.prototype || WS.prototype.__gwStrategyHold) return;
    WS.prototype.__gwStrategyHold = true;
    const LIMIT_MS = 5000;
    const asked = new WeakMap();
    // HA's requests for the backend's state words ("On", an integration's own), by id: null until answered, then one key of
    // the answer ('' for an empty one).
    const words = new Map();
    const items = (data) => { try { const m = JSON.parse(data); return Array.isArray(m) ? m : [m]; } catch (e) { return null; } };
    const send = WS.prototype.send;
    WS.prototype.send = function (data) {
      if (typeof data === 'string' && (data.includes('lovelace/config') || data.includes('frontend/get_translations'))) {
        for (const m of items(data) || []) {
          if (m && m.type === 'frontend/get_translations' && (m.category === 'entity_component' || m.category === 'entity')) words.set(m.id, null);
          if (m && m.type === 'lovelace/config') { if (!asked.has(this)) asked.set(this, new Set()); asked.get(this).add(m.id); }
        }
      }
      return send.apply(this, arguments);
    };
    const strategic = (c) => !!c && typeof c === 'object' && (!!c.strategy || (Array.isArray(c.views) && c.views.some((v) => v && v.strategy)));
    const KEY = 'ui.panel.lovelace.strategy.original-states.helpers';
    // Why the last check couldn't run on a page whose \`home-assistant\` has its hass (a frontend that moved what it
    // reads: hass.localize missing or throwing), else null.
    let broken = null;
    const ready = (config) => {
      const ha = document.querySelector('home-assistant');
      broken = null;
      // No element, or one with no hass yet: HA still booting (its index.html has a static home-assistant from the first
      // paint, and core.ts preloads lovelace/config before app.js upgrades it and sets hass), not a broken check.
      if (!ha || !ha.hass || typeof ha.hass !== 'object') return false;
      if (typeof ha.hass.localize !== 'function') { broken = 'home-assistant has no hass.localize'; return false; }
      try {
        if (!ha.hass.localize(KEY)) return false;
        return strategic(config) || [...words.values()].every((key) => key !== null && (!key || !!ha.hass.localize(key)));
      } catch (e) { broken = 'hass.localize threw: ' + String((e && e.message) || e).slice(0, 200); return false; }
    };
    const wrapped = new WeakMap();
    // HA's handler is one function per connection, kept across a reconnect's new socket: the socket is the one calling.
    const wrap = (fn) => function (ev) {
      const ids = asked.get(this);
      const waits = (ids && ids.size) || [...words.values()].includes(null);
      const all = waits && typeof ev.data === 'string' ? items(ev.data) : null;
      for (const m of all || []) {
        if (m && m.type === 'result' && words.get(m.id) === null) words.set(m.id, Object.keys((m.result && m.result.resources) || {})[0] || '');
      }
      const answers = all ? all.filter((m) => m && m.type === 'result' && ids && ids.has(m.id)) : [];
      // An answer ends its request, held or not: a page that asked once isn't read twice for the rest of its life.
      for (const m of answers) ids.delete(m.id);
      const held = answers.filter((m) => !ready(m.result));
      if (!held.length) return fn.call(this, ev);
      const rest = all.filter((m) => !held.includes(m));
      if (rest.length) fn.call(this, { data: JSON.stringify(rest.length === 1 ? rest[0] : rest), target: ev.target });
      // Timed by performance.now(): the screen's held clock (holdClock) stops Date.now() within 999 ms of its instant.
      const t0 = performance.now();
      const tick = () => {
        const waited = Math.round(performance.now() - t0);
        const ok = held.every((m) => ready(m.result));
        if (!ok && waited < LIMIT_MS) { setTimeout(tick, 20); return; }
        // Timed out only when the check at the deadline isn't ready either: strings in by then went with the config.
        // Out of time with a check that couldn't run, the hook is broken, and every dashboard waits 5 s for
        // nothing; the device run fails on it (tools/vitro-parity/lib/confighold.mjs, #1874).
        window.__gwConfigHold = { ms: waited, timedOut: !ok, ...(!ok && broken ? { broken } : {}) };
        for (const m of held) fn.call(this, { data: JSON.stringify(m), target: ev.target });
      };
      tick();
    };
    const add = WS.prototype.addEventListener;
    const remove = WS.prototype.removeEventListener;
    WS.prototype.addEventListener = function (type, fn, opts) {
      if (type !== 'message' || typeof fn !== 'function') return add.call(this, type, fn, opts);
      if (!wrapped.has(fn)) wrapped.set(fn, wrap(fn));
      return add.call(this, type, wrapped.get(fn), opts);
    };
    WS.prototype.removeEventListener = function (type, fn, opts) {
      return remove.call(this, type, (type === 'message' && wrapped.get(fn)) || fn, opts);
    };
  })();`;
  }

  /**
   * HA's Lights, Climate, Security and Maintenance panels make their view again when their strings arrive. `hui-view` then
   * gives the new config to its layout element, `hui-sections-view`, whose code loads on demand (frontend 20261125.5:
   * `_lazyCreate`). While that is on its way the element has no `setConfig`: the call throws after `hui-view` stored the
   * config and before it made the new sections, so the cards of the first config, with no headings, stay for good (#5191,
   * about 1 draw in 7 of `/light` on the emulator).
   *
   * So when the sections on screen were made from another config than the view's own, the view gets HA's own `ll-rebuild`,
   * which makes them again. Only configs are compared, never what is drawn: a heading that is blank in the view's config
   * leaves the page alone, and the probe's `missingStrategyText` fails it as ever. Seen on two looks in a row with the
   * layout's code in, and once per page: what one rebuild doesn't repair stays. The page keeps
   * `window.__gwPanelRebuild` (the probe's `panelRebuild`), which the run reports (tools/vitro-parity/lib/panelrebuild.mjs).
   */
  function rebuildStalePanel() {
    return `(() => {
    const panel = location.pathname.split('/')[1];
    if (!['light', 'climate', 'security', 'maintenance'].includes(panel)) return;
    const blank = (c) => !!c && ((c.type === 'heading' && !c.heading) || (Array.isArray(c.badges) && c.badges.some((b) => b && b.type === 'button' && !b.text))
      || (Array.isArray(c.cards) && c.cards.some(blank)) || blank(c.card));
    const textless = (part) => !!part && ((part.cards || []).some(blank) || (part.sections || []).some(textless));
    // The panel's view with its config and the sections on screen, or null while the page isn't that far.
    const look = () => {
      const main = document.querySelector('home-assistant')?.shadowRoot?.querySelector('home-assistant-main');
      const resolver = main?.shadowRoot?.querySelector('partial-panel-resolver');
      const el = resolver?.querySelector('ha-panel-' + panel);
      const view = el?.shadowRoot?.querySelector('hui-view');
      const config = view?.lovelace?.config?.views?.[view.index];
      const layout = view?._layoutElement;
      if (!config || !Array.isArray(config.sections) || !layout || !Array.isArray(layout.sections)) return null;
      if (view.lovelace !== el._lovelace || typeof layout.setConfig !== 'function') return null;
      const stale = layout.sections.length !== config.sections.length || layout.sections.some((s, i) => s.config !== config.sections[i]);
      return { config, layout, stale };
    };
    let seen = null;
    const timer = setInterval(() => {
      const at = look();
      const sent = window.__gwPanelRebuild;
      if (sent) {
        if (at && !at.stale) { sent.repaired = true; clearInterval(timer); }
        return;
      }
      if (!at || !at.stale || textless(at.config) || textless(at.config.sidebar)) { seen = null; return; }
      if (seen !== at.config) { seen = at.config; return; }
      window.__gwPanelRebuild = { panel, ms: Math.round(performance.now()), repaired: false };
      at.layout.dispatchEvent(new CustomEvent('ll-rebuild'));
    }, 250);
  })();`;
  }

  /** Runs [src] in the page's own world, where its elements' properties (Lit's, the island's) are readable. */
  function inject(src) {
    const s = document.createElement("script");
    s.textContent = src;
    (document.head || document.documentElement).appendChild(s);
    s.remove();
  }

  /**
   * An island page's report, in its own world: where its card is (the page's `window.__vitroIsland`: settled, or HA's
   * error card, a script still on its way, a card handed to HA's frontend), its stand-in icons still loading (an
   * `ha-icon` naming an MDI icon whose `ha-svg-icon` has no path yet: the page fetches each from Vitro's island
   * server after the card has drawn, so a card shows its shape without its icon meanwhile, and can hold still like
   * that between two screenshots), whether the page is hidden (it paints nothing then), Lit updates queued and elements
   * not defined yet. Posted to the control server
   * (POST /island/state) when it changes, and every 2 s; DeviceParityRun waits on it (waitForIslands).
   */
  function islandReport(controlUrl, id) {
    return `(() => {
    const control = ${JSON.stringify(controlUrl)};
    const id = ${JSON.stringify(id)};
    const MDI = ['mdi', 'hass', 'hassio', 'hademo'];
    let sent = '';
    let sentAt = 0;
    let busy = false;
    // Whether the page still makes frames (#1721: an island whose report held HA's layout while Vitro showed a wider
    // one): each report tick asks for one animation frame, and counts those that came. A page that doesn't paint
    // (hidden, or its surface gone) stops counting, and the time since its last frame grows.
    let frames = 0;
    let lastFrame = performance.now();
    let frameAsked = false;
    const askFrame = () => {
      if (frameAsked || typeof requestAnimationFrame !== 'function') return;
      frameAsked = true;
      requestAnimationFrame(() => { frameAsked = false; frames++; lastFrame = performance.now(); });
    };
    // How many times the card's mount changed width since the page loaded (#1721): a card that the island width loop
    // relaid (its mount between the island's width and its page view's, over and over) counts every change, where a
    // settled one counts its first answer at most. A resize observer, so a change between two reports counts too; each
    // report tick looks for a mount made since (a page builds it with its card).
    let mountChanges = 0;
    let mountWatched = null;
    let mountWidth = null;
    const watchMount = () => {
      try {
        const m = document.getElementById('mount');
        if (!m || m === mountWatched || typeof ResizeObserver !== 'function') return;
        mountWatched = m;
        new ResizeObserver((entries) => {
          for (const e of entries) {
            const w = Math.round(e.contentRect.width * 10) / 10;
            if (mountWidth !== null && w !== mountWidth) mountChanges++;
            mountWidth = w;
          }
        }).observe(m);
      } catch (err) { /* none in the contract test's sandbox */ }
    };
    // mini-media-player (1.16.12, main.ts) keeps its own measure of the card: \`break\` (narrow, under 390 px) and
    // \`cardHeight\` (its ha-card's height), which its ResizeObserver takes on an animation frame, throttled to 250 ms.
    // \`break\` starts false, not unset, so a card whose observer hasn't run yet (an island page that wasn't painting)
    // draws its wide layout at any width: CI's b135a drew a 150 px card with its name and media on one line and no
    // power button, or without its info, where HA's page drew it narrow (#1701). Pending while it disagrees with the
    // card's size; after a second, measured as its observer measures it (at most 3 times a card).
    const MEDIA_BREAK = 390;
    const mediaSeen = new WeakMap();
    const mediaNudges = new WeakMap();
    // How many times this page measured a card again (the island report's mediaNudged, kept in the screen's
    // islands.json): a run then tells a card that measured itself from one the harness measured.
    let mediaNudged = 0;
    const mediaOff = (e) => {
      if (e.localName !== 'mini-media-player' || !e.isConnected || !e.shadowRoot) return false;
      const card = e.shadowRoot.querySelector('ha-card');
      const w = e.getBoundingClientRect().width;
      if (!card || !(w > 0)) return false;
      return e.break !== (w < MEDIA_BREAK) || e.cardHeight !== card.offsetHeight;
    };
    const measureMedia = (all) => {
      for (const e of all) {
        if (!mediaOff(e)) { mediaSeen.delete(e); continue; }
        const since = mediaSeen.get(e);
        if (since === undefined) { mediaSeen.set(e, performance.now()); continue; }
        if (performance.now() - since < 1000 || (mediaNudges.get(e) || 0) >= 3) continue;
        mediaNudges.set(e, (mediaNudges.get(e) || 0) + 1);
        mediaNudged++;
        mediaSeen.delete(e);
        try {
          e.break = e.getBoundingClientRect().width < MEDIA_BREAK;
          e.measureCard();
        } catch (err) { /* the card's own to handle */ }
      }
    };
    // Whether each mini-media-player has drawn its track's artwork and the colors it takes from it (#2939): the same
    // text as tools/vitro-parity/lib/devicepage.mjs's mediaArtPending, which HA's page runs through the probe (a test
    // checks the two are the same). DeviceParityRun's islandDone waits for none pending. Each card's art is decoded
    // once a thumbnail, kept here.
    const artMemo = new WeakMap();
    function mediaArtPending(root, memo, newImage, sample) {
      const all = [];
      const walk = (r) => r.querySelectorAll('*').forEach((e) => { all.push(e); if (e.shadowRoot) walk(e.shadowRoot); });
      walk(root);
      const FADES = ['cover', 'cover-gradient', 'entity__artwork'];
      const fading = (e) => {
        const sr = e.shadowRoot;
        const anims = sr && typeof sr.getAnimations === 'function' ? sr.getAnimations() : [];
        return anims.some((a) => {
          const target = a.effect && a.effect.target;
          const classes = target && target.classList;
          if (!classes || !FADES.some((c) => classes.contains(c))) return false;
          const timing = a.effect.getComputedTiming ? a.effect.getComputedTiming() : null;
          return a.playState === 'running' && !(timing && timing.iterations === Infinity);
        });
      };
      // The card's art fetches in flight: computeArtwork takes a new picture at once and keeps the old thumbnail until
      // its fetch answers, so between the two a card shows the last track's art with this track's picture. Its class's
      // method is wrapped once to count the calls still running on each card (__gwArtFetching), which changes nothing
      // else. A fetch begun before the first probe is the card's first one, with no thumbnail yet.
      const countFetches = (e) => {
        let proto = Object.getPrototypeOf(e);
        while (proto && !Object.prototype.hasOwnProperty.call(proto, 'computeArtwork')) proto = Object.getPrototypeOf(proto);
        if (!proto || proto.__gwArtWrapped) return;
        const compute = proto.computeArtwork;
        proto.computeArtwork = function computeArtwork() {
          const run = compute.apply(this, arguments);
          if (run && typeof run.then === 'function') {
            this.__gwArtFetching = (this.__gwArtFetching || 0) + 1;
            const end = () => { this.__gwArtFetching--; };
            run.then(end, end);
          }
          return run;
        };
        proto.__gwArtWrapped = true;
      };
      const waitOf = (e) => {
        countFetches(e);
        const p = e.player;
        if (!p || !p.hasArtwork) return null;
        if (e.picture !== p.picture || !e.thumbnail || e.__gwArtFetching > 0) return 'fetch';
        const t = String(e.thumbnail);
        const src = t.startsWith('url(') && t.endsWith(')') ? t.slice(4, -1) : t;
        let seen = memo.get(e);
        if (!seen || seen.src !== src) {
          seen = { src, decoded: false };
          memo.set(e, seen);
          const done = () => { seen.decoded = true; };
          try {
            const img = newImage();
            img.src = src;
            img.decode().then(() => { if (sample) seen.sample = sample(img); }).then(done, done);
          } catch (err) {
            done();
          }
        }
        if (!seen.decoded) return 'decode';
        if (typeof e.shouldExtractColors === 'function' && e.shouldExtractColors() && e.foregroundColor === undefined) return 'colors';
        if (e.isUpdatePending === true || e.hasUpdated === false) return 'render';
        if (fading(e)) return 'fade';
        return null;
      };
      const cards = [];
      let pending = 0;
      for (const e of all) {
        if (e.localName !== 'mini-media-player' || !e.isConnected) continue;
        const wait = waitOf(e);
        if (wait) pending++;
        if (cards.length < 4) cards.push({ wait, artwork: (e.config && e.config.artwork) || null });
      }
      return { pending, cards };
    }
    // A visible page can still have its old speaker icon on the surface after the DOM replaced it (#3230).
    // Render the decoded image at device size with the card's centred cover crop or
    // contain fit. Five small patches keep the check stable when scaling blends neighbouring pixels.
    // Only opaque samples and their viewport CSS positions leave the page (#3230).
    const artworkSampler = (img) => {
      let last, samples;
      return (w, h, mode, tint) => {
        const key = [w, h, mode, tint].join('/');
        if (last === key) return samples;
        last = key;
        samples = [];
        const canvas = document.createElement('canvas');
        canvas.width = w;
        canvas.height = h;
        const ctx = canvas.getContext('2d');
        const fit = mode === 'full-cover-fit';
        const scale = (fit ? Math.min : Math.max)(w / img.naturalWidth, h / img.naturalHeight);
        const dw = img.naturalWidth * scale;
        const dh = img.naturalHeight * scale;
        ctx.imageSmoothingQuality = 'high';
        ctx.drawImage(img, (w - dw) / 2, (h - dh) / 2, dw, dh);
        // A background can sit behind a label or a control. Spread the probes across its
        // centre and let the runner judge a majority. Material fades out towards the left.
        const columns = mode === 'material' ? [0.5, 0.65, 0.8] : [0.38, 0.5, 0.62];
        const points = mode ? columns.flatMap((u) => [0.4, 0.5, 0.6].map((v) => [u, v]))
          : [[0.5, 0.5], [0.25, 0.5], [0.75, 0.5], [0.5, 0.25], [0.5, 0.75]];
        for (const [column, row] of points) {
          // In contain mode probe the image itself, inside any letterboxing.
          const u = fit ? 0.5 + (column - 0.5) * dw / w : column;
          const v = fit ? 0.5 + (row - 0.5) * dh / h : row;
          const x = Math.round(u * w) - 2;
          const y = Math.round(v * h) - 2;
          if (tint) {
            ctx.fillStyle = tint;
            ctx.globalAlpha = mode === 'material' ? 1 - u : 1;
            ctx.fillRect(x, y, 5, 5);
          }
          const { data } = ctx.getImageData(x, y, 5, 5);
          let red = 0, green = 0, blue = 0, alpha = 0;
          for (let i = 0; i < data.length; i += 4) {
            red += data[i];
            green += data[i + 1];
            blue += data[i + 2];
            alpha += data[i + 3];
          }
          if (alpha === 25 * 255) {
            const rgb = (Math.round(red / 25) << 16) | (Math.round(green / 25) << 8) | Math.round(blue / 25);
            samples.push({ u, v, rgb });
          }
        }
        return samples;
      };
    };
    const artwork = (e, mode) => {
      const seen = artMemo.get(e);
      if (!seen || !seen.sample) return [];
      const selector = mode ? '.cover:not(.--prev):not(.--bg)' : '.entity__artwork';
      const el = e.shadowRoot && e.shadowRoot.querySelector(selector);
      if (!el || (mode && (!el.style.backgroundImage || getComputedStyle(el).opacity === '0'))) return [];
      const r = el.getBoundingClientRect();
      if (!r.width || !r.height) return [];
      const dpr = window.devicePixelRatio || 1;
      try {
        const tint = mode === 'material' ? e.backgroundColor : mode === 'cover' && getComputedStyle(el, '::before').backgroundColor;
        return seen.sample(Math.round(r.width * dpr), Math.round(r.height * dpr), mode, tint)
          .map(({ u, v, rgb }) => ({ x: r.x + r.width * u, y: r.y + r.height * v, rgb }));
      } catch (err) {
        // Cross-origin artwork can display without allowing canvas readback.
        return [];
      }
    };
    const state = () => {
      const all = [];
      const walk = (r) => r.querySelectorAll('*').forEach((e) => { all.push(e); if (e.shadowRoot) walk(e.shadowRoot); });
      walk(document);
      measureMedia(all);
      const art = mediaArtPending(document, artMemo, () => new Image(), artworkSampler);
      const thumbnails = [];
      const covers = [];
      for (const e of all) {
        if (e.localName !== 'mini-media-player' || !e.isConnected || !e.player || !e.player.hasArtwork) continue;
        const mode = e.config && e.config.artwork;
        if (mode === 'material' || (typeof mode === 'string' && mode.includes('cover'))) {
          const patches = artwork(e, mode);
          if (patches.length) covers.push(patches);
        } else {
          thumbnails.push(...artwork(e, null));
        }
      }
      const iconsPending = all.filter((e) => {
        if (e.localName !== 'ha-icon') return false;
        const [prefix, name] = String(e.icon || e.getAttribute('icon') || '').split(':', 2);
        if (!prefix || !name || !MDI.includes(prefix)) return false;
        const svg = e.shadowRoot && e.shadowRoot.querySelector('ha-svg-icon');
        return !(svg && svg.path);
      }).length;
      const s = window.__vitroIsland;
      // What each icon looks like now (the first 8): whether it has a path, and what the page draws it with. An island
      // that passed every wait with its icons missing (x-sections-island-plain-light at 498 px, runs 46908809976 and
      // 46917921912: the circle and the button drawn, their icons not) says here whether they have a path, a fill that
      // is the background's, no box or no opacity. device.mjs keeps the last report of each page in the screen's islands.json.
      const icons = all.filter((e) => e.localName === 'ha-svg-icon').slice(0, 8).map((e) => {
        const cs = getComputedStyle(e);
        const r = e.getBoundingClientRect();
        const host = e.getRootNode() && e.getRootNode().host;
        const p = e.shadowRoot && e.shadowRoot.querySelector('path');
        const pcs = p ? getComputedStyle(p) : null;
        return { icon: String((host && host.getAttribute && host.getAttribute('icon')) || ''), path: !!e.path, w: Math.round(r.width), h: Math.round(r.height),
          display: cs.display, visibility: cs.visibility, opacity: cs.opacity, color: cs.color, fill: cs.fill, pathFill: pcs ? pcs.fill : null, pathOpacity: pcs ? pcs.opacity : null };
      });
      return {
        card: !!s, settled: !!(s && s.settled), error: !!(s && s.error), waiting: !!(s && s.waiting),
        // What the card's setConfig threw (or the element it waits for), as the bridge told the panel (cardErrorHook).
        cardError: (window.__vitroParityCardError && window.__vitroParityCardError.message) || null,
        // A hidden page (its browser inactive) paints nothing: GeckoView keeps its last frame, which can be its card
        // before its icons loaded while the page has them (x-sections-island-plain-light at 498 px, run 47380116517:
        // every icon here had its path). DeviceParityRun doesn't count a hidden page as done.
        hidden: document.visibilityState === 'hidden',
        icons,
        needsFrontend: !!(s && s.needsFrontend), iconsPending,
        mediaPending: all.filter(mediaOff).length, mediaNudged,
        // What each mini-media-player's artwork waits on (the first four), and how many wait (#2939).
        mediaArtPending: art.pending, mediaArt: art.cards,
        thumbnails, covers,
        // Each mini-media-player as it lays out now (#1721): its own measure, and the widths of its info and power
        // strip, which share one row (a page whose info took the row drew no power button where HA's page has one).
        // The first four only: a deliberate cap on the diagnostic's size, like the icons' slice(0, 8).
        media: all.filter((e) => e.localName === 'mini-media-player').slice(0, 4).map((e) => {
          const sr = e.shadowRoot;
          const w = (el) => (el ? Math.round(el.getBoundingClientRect().width * 10) / 10 : null);
          const strip = sr && sr.querySelector('mmp-powerstrip');
          const power = strip && strip.shadowRoot && strip.shadowRoot.querySelector('.power-button');
          const pr = power && power.getBoundingClientRect();
          // What the strip holds, each with its width: the row's share between the info and the strip follows them.
          const parts = strip && strip.shadowRoot ? [...strip.shadowRoot.children].filter((c) => c.localName !== 'style')
            .slice(0, 6).map((c) => \`\${c.localName}\${customElements.get(c.localName) || !c.localName.includes('-') ? '' : '?'}:\${w(c)}\`) : null;
          return { w: w(e), info: w(sr && sr.querySelector('.entity__info')), strip: w(strip), parts,
            power: pr ? [Math.round(pr.x), Math.round(pr.width)] : null, brk: e.break, cardHeight: e.cardHeight, initial: e.initial };
        }),
        // Whether HA's Roboto is in (a fallback font's widths would split the row otherwise), and the custom elements
        // the page still has no code for (the report counts them; these name the first few). check() is also true
        // when no Roboto face is declared at all, so robotoLoaded says whether a declared one has loaded.
        roboto: (() => { try { return document.fonts.check('16px Roboto'); } catch (err) { return null; } })(),
        robotoLoaded: (() => {
          try { let hit = false; document.fonts.forEach((f) => { if (/roboto/i.test(f.family) && f.status === 'loaded') hit = true; }); return hit; } catch (err) { return null; }
        })(),
        undefinedNames: [...new Set(all.filter((e) => e.localName.includes('-') && !customElements.get(e.localName)).map((e) => e.localName))].slice(0, 4),
        updating: all.filter((e) => e.isUpdatePending === true).length,
        // The card's mount as the page lays it out (#1721): its width, the width style the overflow answer gave it (px:
        // the island's width, or held for the answer; calc(...): following the view, less its reach), the viewport's
        // width, CSS px, and how many times its width changed (mountChanges).
        mount: (() => {
          try {
            const m = document.getElementById('mount');
            if (!m) return null;
            const r = (el) => Math.round(el.getBoundingClientRect().width * 10) / 10;
            return { w: r(m), style: (m.style && m.style.width) || '', view: r(document.documentElement), changes: mountChanges };
          } catch (err) { return null; } // none in the contract test's sandbox
        })(),
        undefinedElements: all.filter((e) => e.localName.includes('-') && !customElements.get(e.localName)).length,
      };
    };
    setInterval(async () => {
      askFrame();
      watchMount();
      if (busy) return;
      let now;
      try { now = JSON.stringify(state()); } catch (e) { return; }
      if (now === sent && performance.now() - sentAt < 2000) return;
      busy = true;
      try {
        // The page's clock and its frames go on the posted report only, not the compared state: a moving clock alone
        // doesn't post again (a page whose progress bar stood elsewhere than HA's read another time, #1721).
        await fetch(control + '/island/state', { method: 'POST', body: JSON.stringify({ id, state: { ...JSON.parse(now), clock: Date.now(), frames, sinceFrame: Math.round(performance.now() - lastFrame) } }), headers: { 'Content-Type': 'text/plain' } });
        sent = now;
        sentAt = performance.now();
      } catch (e) { /* the run's server is between batches */ }
      busy = false;
    }, 400);
  })();`;
  }
})();
