import { enterCase } from './harness.mjs';

// What HA's page shows, read in the page itself: the card slots and every text as it is shown, ellipsis and clamped
// lines included. The device parity run (device.mjs, DeviceParityRun on the emulator) runs it in GeckoView through
// the test's web extension; it uses nothing but the DOM, so headless Chromium can run it too (capture.mjs's strict
// text gate can take [pageProbe] as it is).
//
// Touches: HA's page only, and only when asked: `freeze` finishes its animations and stops HA's marquees, `align` moves each card's cell by
// under a device pixel (an inline `position: relative` offset). To read a cut it adds one hidden span to the body, which
// measures the "…" and goes before the probe returns. Nothing outside the page. Runs inside HA's page (its source is
// sent as a string): it must stay self-contained, no imports and nothing from this module's scope. [topLevelViewCards]
// (lib/slots.mjs) is passed in.

/**
 * The page's slots and texts, CSS px in the viewport. A slot is a Sections view's grid cell (with `section`, the index
 * of its `hui-grid-section` in document order) or, in any other view, a top-level card (`section` -1). A view's badges
 * come after its cards (`badge`, `section` -1, and its `corners`). Each text is
 * one text node: `text` (whitespace collapsed), `visible` (what the reader sees: only the characters inside every
 * clipping ancestor, with `…` where `text-overflow: ellipsis` or `-webkit-line-clamp` cut it, as Gecko's TextOverflow
 * cuts, in app units with no slack: the characters that end past the content edge less the ellipsis's width go; a
 * text drawn twice on one spot is read once), `lines` (line boxes shown), `box` (the shown characters' bounds) and its
 * font. `loaded`: whether HA has drawn the view at all. With `align`, every slot is first moved to a whole device
 * pixel, except a cell whose own card Vitro places from the cell's exact top (`FROM_EXACT_TOP`: a tile), and
 * `alignedCards` counts the cards that sit offset for it. A slot `align` has at a whole pixel says so (`wholeTop`):
 * Vitro then starts that card from the same one (DeviceParityRun's WholeTops).
 *
 * With `moreInfo` (a More Info screen, once its cards have drawn: [moreInfoDialog] found `dialog`, the surface of HA's
 * open dialog, or none yet), the one slot is that dialog's surface (`type` `ha-more-info-dialog`, `mode` dialog or
 * bottom-sheet), and only the texts inside it count; the cards under its scrim aren't slots. No slot until it's open.
 */
/**
 * What a probe does to HA's page: a capture's ([capturing]) freezes it and, but for a panel, the chrome, a toast or a pop-up ([overlay]), puts
 * every card at a whole device pixel. Here, not in device.mjs: it changes what HA draws, so the web cache's key has it.
 */
export function probeActions(capturing, screen, overlay) {
  return { freeze: !!capturing, align: !!capturing && !screen?.panel && !screen?.chrome && !overlay };
}

export async function pageProbe(opts, topLevelViewCards) {
  let lockPulse;
  const upComposed = (n) => (n && (n instanceof ShadowRoot || n.nodeType === 11) ? n.host : n && n.parentNode);
  const inHost = (e, host) => { for (let n = e; n; n = upComposed(n)) if (n === host) return true; return false; };
  let dialogOwner = opts?.dialog?.el;
  for (let n = dialogOwner; n; n = upComposed(n)) {
    if (n.localName === (opts.dialog.host || 'ha-more-info-dialog')) { dialogOwner = n; break; }
  }
  const dialogMode = !!(opts && (opts.moreInfo || opts.dialogKind));
  const cameraDialog = opts?.moreInfo?.startsWith('camera.') && !opts.moreInfoTab;
  // loadeddata can leave the poster on screen. Observe a frame submitted to the compositor for
  // this exact source. A late callback only marks its own record. Keep URLs out of the dump.
  const presented = (video) => {
    if (typeof video.requestVideoFrameCallback !== 'function') return false;
    const frames = window.__gwPresented || (window.__gwPresented = new WeakMap());
    if (!frames.has(video)) {
      frames.set(video, null);
      video.addEventListener?.('emptied', () => {
        const pending = frames.get(video);
        if (pending?.id != null) video.cancelVideoFrameCallback?.(pending.id);
        frames.set(video, null);
      });
    }
    let record = frames.get(video);
    if (!record || record.src !== video.currentSrc || record.stream !== video.srcObject) {
      if (record?.id != null) video.cancelVideoFrameCallback?.(record.id);
      record = { src: video.currentSrc, stream: video.srcObject, shown: false };
      frames.set(video, record);
      record.id = video.requestVideoFrameCallback(() => { record.id = null; record.shown = true; });
    }
    return record.shown;
  };

  // The videos a capture's frozen probes paused (below) play again on any probe that isn't one, so a hold never outlives
  // its capture into a later readiness wait or case on the same page (#2863).
  // HA's camera players a capture held with their overlay hidden (below) get their own `_showControls` back on any probe
  // that isn't a capture's, so the next stream status change shows the overlay again, as on any page (#2940 review).
  // The class-wide overlay hold below ends with it, and each held player renders again: Lit's `@focusin` then binds
  // HA's own function, not the held one a render during the capture bound.
  if (!(opts && opts.freeze) && typeof window !== 'undefined' && window.__gwHeldPlayers) {
    window.__gwOverlayHeld = false;
    for (const p of window.__gwHeldPlayers.splice(0)) {
      try {
        p._showControls = p.__gwShowControls;
        delete p.__gwShowControls;
        p.requestUpdate?.();
      } catch (e) { /* not HA's player */ }
    }
  }
  if (!(opts && opts.freeze) && typeof window !== 'undefined' && window.__gwHeldVideos) {
    const held = window.__gwHeldVideos;
    for (const v of held.slice()) {
      // Let go, by a play or off the page, a video's last refusal goes with the hold (#2891 review).
      const release = () => { const i = held.indexOf(v); if (i >= 0) held.splice(i, 1); v.__gwPlayRefused = false; };
      // One taken off the page is let go, not played: no stream restarted for nothing.
      if (v.isConnected === false) { release(); continue; }
      try {
        // Each hold has its number. A play that answers after a later capture held the video again is that hold's
        // business no longer: its success lets nothing go, and its failure (the capture's own pause() rejects a play
        // still on its way) is no refusal (#2891 review).
        const hold = v.__gwHold;
        const p = v.play();
        // Held until it plays: a refused play is tried again on the next probe, and the dump says it was refused.
        if (p && typeof p.then === 'function') {
          p.then(() => { if (v.__gwHold === hold) release(); }, () => { if (v.__gwHold === hold) v.__gwPlayRefused = true; });
        } else release();
      } catch (e) { /* tried again on the next probe */ }
    }
  }
  if (opts && opts.freeze) {
    const roots = [document];
    for (let i = 0; i < roots.length; i++) for (const el of roots[i].querySelectorAll('*')) if (el.shadowRoot) roots.push(el.shadowRoot);
    // #1309: DeviceParityRun brackets each screenshot with frozen probes. Read the unlocking glyph
    // before cancelling anything, including on the probe immediately after the screenshot.
    const traceLock = opts.referenceBatch && opts.moreInfo?.startsWith('lock.');
    const toggle = traceLock && roots.find((root) => {
      if (root.host?.localName !== 'ha-state-control-lock-toggle') return false;
      for (let node = root.host; node; node = node.parentNode || node.host) {
        if (node.localName === 'ha-more-info-dialog') return true;
      }
      return false;
    });
    const readPulse = () => {
      const icon = toggle?.querySelector('ha-state-icon[slot="icon-off"]');
      if (!icon) return null;
      return {
        at: performance.now(),
        opacity: Number(getComputedStyle(icon).opacity),
        animations: icon.getAnimations().map((animation) => ({
          name: animation.animationName === 'pulse' ? 'pulse' : 'other',
          playState: animation.playState,
          currentTime: animation.currentTime,
        })),
      };
    };
    if (traceLock) lockPulse = { before: readPulse() };
    // HA's camera player overlay (`ha-camera-player`, frontend 20261125.5: the stream badge, the mute, picture-in-picture
    // and fullscreen buttons) shows for 3 s after the player starts and after every stream status change
    // (`_statusChanged` calls `_showControls`), then hides; the fake's MJPEG still changes status every 13 s (#2864). Two
    // sides captured at different points of that cycle drew it on one side only (#2934). The capture settles it where
    // HA's timer would, hidden (`_hideControls`), and waits for it to be drawn so before the screenshot. It stays hidden
    // until the capture is over: a status change between the capture's probes and its screenshot would show it again
    // (#2940 review), so HA's own `_showControls` (an instance arrow function, set in its constructor) is held aside,
    // and given back by the next probe that isn't a capture's (above).
    //
    // Holding `_showControls` on the players there are now doesn't stop everything (#3195, the HLS Talk case): Lit's
    // `@focusin=${this._showControls}` keeps the function it bound at the player's last render, which is HA's own when
    // the player was already hidden and didn't render again; and a player made after the probe starts with its overlay
    // up. So for the capture the class's `_controlsVisible` (Lit's accessor on its prototype) reads false on every
    // `ha-camera-player`, whatever sets it.
    const players = [];
    for (const root of roots) for (const p of root.querySelectorAll('ha-camera-player')) players.push(p);
    const heldPlayers = window.__gwHeldPlayers || (window.__gwHeldPlayers = []);
    const playerClass = typeof customElements !== 'undefined' && customElements.get ? customElements.get('ha-camera-player') : null;
    for (let proto = playerClass && playerClass.prototype; proto && !proto.__gwOverlayHold; proto = Object.getPrototypeOf(proto)) {
      const d = Object.getOwnPropertyDescriptor(proto, '_controlsVisible');
      if (!d) continue;
      if (typeof d.get === 'function' && d.configurable) {
        Object.defineProperty(proto, '_controlsVisible', {
          ...d,
          get() { return window.__gwOverlayHeld ? Boolean(window.__gwOverlayShown) : d.get.call(this); },
        });
        Object.defineProperty(proto, '__gwOverlayHold', { value: true });
      }
      break;
    }
    for (const p of players) {
      try {
        if (!heldPlayers.includes(p) && typeof p._showControls === 'function') {
          p.__gwShowControls = p._showControls;
          p._showControls = () => {};
          heldPlayers.push(p);
        }
        if (window.__gwOverlayShown) p._controlsVisible = true; else if (p._controlsVisible) p._hideControls();
      } catch (e) { /* not HA's player */ }
    }
    if (heldPlayers.length) window.__gwOverlayHeld = true;
    for (const p of players) {
      // HA's timer may already have cleared the flag while Lit still has the old class on screen.
      // A subsequent probe reads false through the held accessor even if Lit last rendered Live and fullscreen.
      const captured = !dialogMode || (cameraDialog && inHost(p, dialogOwner));
      if (captured && Boolean(p.shadowRoot?.querySelector('.overlay.visible')) !== Boolean(window.__gwOverlayShown)) p.requestUpdate?.();
      try { await p.updateComplete; } catch (e) { /* not HA's player */ }
    }
    // Removing .visible starts the badge and fullscreen button's opacity transitions. Finish animations
    // after Lit renders that change, or the first frozen probe can still return two opaque controls (#3195).
    const seen = new Set();
    const marqueeMs = opts.marqueeMs > 0 ? opts.marqueeMs : 0;
    for (const root of roots) {
      for (const a of root.getAnimations ? root.getAnimations() : []) {
        if (seen.has(a)) continue;
        seen.add(a);
        try {
          const t = a.effect && a.effect.getComputedTiming();
          if (t && t.iterations === Infinity) {
            if (marqueeMs > 0 && a.animationName === 'bubble-scroll') {
              // Hold Bubble's marquee at the raw marqueeMs offset: Vitro matches Bubble Card v3.4.3's two-pass
              // duration (`textWidth / 16` on first layout, `half / 16` after a resize or text change, #4025).
              a.pause();
              a.currentTime = marqueeMs;
            } else {
              a.cancel();
            }
          } else a.finish();
        } catch (e) { /* not ours to stop */ }
      }
    }
    if (lockPulse) lockPulse.after = readPulse();
    // HA's own marquee, `ha-marquee-text` (the clock card's date, frontend 20261125.1), isn't a CSS animation: `_animate`
    // moves its text a step each `requestAnimationFrame`, with a `setTimeout` pause at either end, so the cancel above
    // can't reach it and a date too wide for its card scrolled on between the run's screenshots (`clock-date` and
    // `locale-fr-clock` unsettled at w150). It stops where HA's `_setupAnimation` starts it, at 0, with its frame and its
    // pause cancelled and nothing left to schedule the next one; Vitro's `DateLine` holds the same place (HoldsStill).
    // On the device the parity extension holds every marquee there from the start (content.js holdMarquee): stopped
    // here only, one that had moved under a device pixel was captured where it had been (#1453). This stays for a page
    // without the extension.
    for (const root of roots) {
      for (const m of root.querySelectorAll('ha-marquee-text')) {
        try {
          if (m._animationFrame) cancelAnimationFrame(m._animationFrame);
          if (m._pauseTimeout) clearTimeout(m._pauseTimeout);
          m._animationFrame = undefined;
          m._pauseTimeout = undefined;
          m._position = 0;
          m._direction = 'left';
          const span = m.shadowRoot && m.shadowRoot.querySelector('.marquee-text');
          if (span) span.style.transform = 'translateX(0px)';
        } catch (e) { /* not HA's marquee */ }
      }
    }
    // A playing `<video>` (HA's `ha-hls-player`, a camera's HLS stream) presents frames many times a second, and GeckoView
    // repaints the fake's identical still frames a few pixels differently at a non-integer scale: picture-glance-camera-live
    // had 2 to 9 frames presented between every pair of the run's screenshots and never settled (#2863). The fake's camera
    // media are stills, so the frame up is the picture Vitro draws: each playing video with one up (HAVE_CURRENT_DATA) is
    // paused for the capture. One with no frame up is left as it is, so a black or missing video still shows.
    //
    // HA's player mustn't see the hold's pause: `ha-camera-player` (frontend 20261125.1) follows its video's `pause`
    // (`_updatePaused`) and draws its 64 px play button over the frame while paused, which a playing camera never shows
    // and Vitro's own sheet doesn't draw (#2884). So that one `pause` event stops in the capture phase at the video's
    // root, before it reaches the video's own listeners; any other pause (the page's, the user's) goes through.
    const held = window.__gwHeldVideos || (window.__gwHeldVideos = []);
    // A pause and a play the page queued in an earlier task (it paused and played in one) are delivered before any mark
    // is set: a task later, every media event already queued has run, so the mark can only meet the hold's own pause
    // (#2937 review). Only when there's a video to hold.
    if (roots.some((root) => [...root.querySelectorAll('video')].some((v) => !v.paused && v.readyState >= 2))) {
      await new Promise((resolve) => setTimeout(resolve, 0));
    }
    for (const root of roots) {
      for (const v of root.querySelectorAll('video')) {
        // One already held that HA's player started again is paused again, and held once.
        if (v.paused || !(v.readyState >= 2)) continue;
        // A source can also change between the last ordinary poll and a frozen probe.
        if (cameraDialog && inHost(v, dialogOwner) && !presented(v)) continue;
        try {
          if (!root.__gwHoldPauseUnseen) {
            root.addEventListener('pause', (e) => {
              if (e.target && e.target.__gwHoldPause) { e.target.__gwHoldPause = false; e.stopImmediatePropagation(); }
            }, true);
            root.__gwHoldPauseUnseen = true;
          }
          v.__gwHoldPause = true;
          try { v.pause(); } finally {
            // A pause that didn't take brings no event to consume the mark: left, it would hide the page's next pause.
            if (!v.paused) v.__gwHoldPause = false;
          }
          if (!held.includes(v)) held.push(v);
          v.__gwHold = (v.__gwHold || 0) + 1;
        } catch (e) { /* not a media element */ }
      }
    }
  }
  try { await document.fonts.ready; } catch (e) { /* no fonts API */ }

  const all = [];
  const walkAll = (r) => r.querySelectorAll('*').forEach((e) => { all.push(e); if (e.shadowRoot) walkAll(e.shadowRoot); });
  walkAll(document);
  // dialog-enter-code requests autofocus on #code except on narrow screens. HA can
  // miss a slotted input (#2554). Retry before capture, then wait for a fresh probe
  // to see the native input active in its own shadow root. Never change focus mid-shot.
  let codeFocusPending = false;
  if (opts?.dialogKind === 'code-text' || opts?.dialogKind === 'code-number') {
    const field = dialogOwner && all.find((e) => e.localName === 'ha-input' && e.getAttribute('id') === 'code' && inHost(e, dialogOwner));
    const input = field && all.find((e) => e.localName === 'input' && inHost(e, field));
    codeFocusPending = !input || (field.hasAttribute('autofocus') && input.getRootNode().activeElement !== input);
    if (input && codeFocusPending && !opts.freeze) input.focus({ preventScroll: true });
  }
  // Whether HA has drawn the view: its layout element (masonry, sections, panel, sidebar, or a custom view's, a
  // `hui-view`'s child) has rendered. No slots on a drawn view is a view with no card shown; on a page that hasn't
  // drawn one yet it's a page still loading, which the run keeps waiting for (ScreenReadiness).
  const LAYOUTS = ['hui-masonry-view', 'hui-sections-view', 'hui-panel-view', 'hui-sidebar-view'];
  const panelMode = !!(opts && opts.panel);
  const chromeMode = !!(opts && opts.chrome);
  const toastMode = !!(opts && opts.toast);
  const popUpMode = !!(opts && opts.popup);
  const loaded = panelMode && chromeMode
    ? !!(opts.panelInfo && opts.panelInfo.el && opts.chromeInfo && opts.chromeInfo.loaded)
    : panelMode
      ? !!(opts.panelInfo && opts.panelInfo.el)
      : chromeMode
        ? !!(opts.chromeInfo && opts.chromeInfo.loaded)
        : all.some((e) => (LAYOUTS.includes(e.localName) || (e.parentElement && e.parentElement.localName === 'hui-view' && /-(view|layout)$/.test(e.localName)))
          && !!e.shadowRoot && e.hasUpdated !== false);
  const panelPending = panelMode ? (opts.panelInfo ? opts.panelInfo.pending : 1) : 0;
  // The run never takes such a page, however long it waited (DeviceParityRun).
  const panelZoomPending = panelMode && opts.panelAction === 'zoom' && opts.panelInfo?.zoomPending !== false;
  const chromePending = chromeMode ? (opts.chromeInfo ? opts.chromeInfo.pending : 1) : 0;
  // Whether the page has settled: HA's icons load from lazy chunks after their card renders (an `ha-icon` with an
  // `icon` and no path drawn yet), and a Lit element can still have an update queued. A page waiting on a chunk can
  // hold still between two screenshots, so the run waits for both to reach 0 (DeviceParityRun).
  // An `ha-state-icon` with a state and no icon of its own draws nothing at all until HA's icon data for that state
  // has loaded (its `_iconTask`, frontend 20261125.1: `nothing` while the task runs), so there's no `ha-icon` to count
  // yet: one with a state object and neither an `ha-icon` nor its fallback `ha-svg-icon` drawn is waiting too.
  const iconsPending = all.filter((e) => (e.localName === 'ha-icon' && e.icon && !(e.shadowRoot && e.shadowRoot.querySelector('ha-svg-icon')?.path))
    || (e.localName === 'ha-state-icon' && e.stateObj && e.hasUpdated && !(e.shadowRoot && e.shadowRoot.querySelector('ha-icon, ha-svg-icon')))).length;
  // An `ha-button` whose default-slot label hasn't rendered yet (GeckoView b674, #3219: every `t-row-button-*` pill
  // captured empty and collapsed while light DOM held "Run", `hasUpdated`/`isUpdatePending` stayed settled). Counted in
  // `updating` too so DeviceParityRun's existing `webFlagsPending` gate waits for it without Kotlin changes.
  const defaultSlot = (root) => (root ? [...root.querySelectorAll('slot')].find((s) => !s.getAttribute?.('name')) || null : null);
  const px = (v) => parseFloat(v) || 0;
  // Intersect the visible area with this ancestor's padding box on each axis it clips.
  const clipOverflow = (clip, e, es) => {
    if ((es.overflowX === 'visible' && es.overflowY === 'visible') || es.display === 'inline' || es.display === 'contents') return null;
    const er = e.getBoundingClientRect();
    const c = { l: er.left + px(es.borderLeftWidth), t: er.top + px(es.borderTopWidth), r: er.right - px(es.borderRightWidth), b: er.bottom - px(es.borderBottomWidth) };
    if (es.overflowX !== 'visible') { clip.l = Math.max(clip.l, c.l); clip.r = Math.min(clip.r, c.r); }
    if (es.overflowY !== 'visible') { clip.t = Math.max(clip.t, c.t); clip.b = Math.min(clip.b, c.b); }
    return c;
  };
  const isHiddenInTree = (el) => {
    for (let n = el; n; n = ((typeof ShadowRoot !== 'undefined' && n instanceof ShadowRoot) || n.nodeType === 11) ? n.host : n.parentNode) {
      if (n.nodeType !== 1) continue;
      if (n.hidden === true || (typeof n.hasAttribute === 'function' && n.hasAttribute('hidden'))) return true;
      const ns = getComputedStyle(n);
      if (ns.display === 'none' || ns.visibility === 'hidden' || ns.opacity === '0') return true;
    }
    return false;
  };
  const buttonPending = (e) => {
    if (e.localName !== 'ha-button' || e.isConnected === false) return false;
    if (e.loading === true || (typeof e.hasAttribute === 'function' && e.hasAttribute('loading'))) return false;
    if (isHiddenInTree(e)) return false;
    const defaultLight = [...(e.childNodes || [])].filter((n) => {
      if (n.nodeType === 3) return (n.textContent || '').trim() !== '';
      if (n.nodeType !== 1 || n.getAttribute?.('slot') || (n.textContent || '').trim() === '') return false;
      const ns = getComputedStyle(n);
      return ns.display !== 'none' && ns.visibility !== 'hidden';
    });
    if (!defaultLight.length) {
      // HA maps perform-action to hui-call-service-row, a HuiButtonRow. Without action_name it renders
      // ui.card.service.run. If that translation arrives late, setting the row's plain hass property
      // doesn't schedule a Lit render. The light DOM stays empty even after localization settles (#3268).
      const row = e.getRootNode?.().host;
      if ((row?.localName !== 'hui-call-service-row' && row?.localName !== 'hui-button-row')
        || !row._config || row._config.action_name || [...e.childNodes].some((n) => n.nodeType === 1)) return false;
      if (!opts?.freeze && !row.isUpdatePending && !e.__gwRunLabelRefresh && row.hass?.localize?.('ui.card.service.run')) {
        e.__gwRunLabelRefresh = true;
        row.requestUpdate();
      }
      return true;
    }
    if (e.__gwRunLabelRefresh) delete e.__gwRunLabelRefresh;
    if (e.hasUpdated === false) return true;
    const rect = typeof e.getBoundingClientRect === 'function' ? e.getBoundingClientRect() : null;
    if (rect && (rect.width <= 0 || rect.height <= 0)) return true;
    const sr = e.shadowRoot;
    if (!sr) return true;
    // HA 20261125.5 `ha-button` extends Web Awesome's button: its shadow tree is `button.button` with `<slot name="start">`,
    // the unnamed `<slot class="label" part="label">` (inline-block), and `<slot name="end">`.
    const slot = defaultSlot(sr);
    if (!slot) return true;
    let maxLabelWidth = 0;
    if (typeof slot.assignedNodes === 'function') {
      const nodes = slot.assignedNodes({ flatten: true }).filter((n) => (
        n.nodeType === 3 ? (n.textContent || '').trim() !== ''
          : n.nodeType === 1 && (n.textContent || '').trim() !== ''
      ));
      let drawn = false;
      for (const n of nodes) {
        if (n.nodeType === 1) {
          const ns = getComputedStyle(n);
          if (ns.display === 'none' || ns.visibility === 'hidden') continue;
          const nr = typeof n.getBoundingClientRect === 'function' ? n.getBoundingClientRect() : null;
          if (!nr) { drawn = true; continue; }
          if (nr.width >= 1 && nr.height >= 1) {
            if (nr.width > maxLabelWidth) maxLabelWidth = nr.width;
            drawn = true;
          }
          continue;
        }
        if (typeof document.createRange !== 'function') { drawn = true; continue; }
        try {
          const r = document.createRange();
          r.selectNodeContents(n);
          const nr = r.getBoundingClientRect();
          if (nr.width >= 1 && nr.height >= 1) {
            if (nr.width > maxLabelWidth) maxLabelWidth = nr.width;
            drawn = true;
          }
        } catch (err) {
          drawn = true;
        }
      }
      if (!drawn) return true;
    }
    if (typeof slot.getBoundingClientRect === 'function') {
      const lr = slot.getBoundingClientRect();
      if (lr.width < 1 || lr.height < 1) return true;
      if (lr.width > maxLabelWidth) maxLabelWidth = lr.width;
    }
    if (rect && maxLabelWidth > 0 && rect.width < maxLabelWidth - 1) return true;
    return false;
  };
  const buttonsPending = all.filter(buttonPending).length;
  const updating = all.filter((e) => e.isUpdatePending === true).length + buttonsPending;
  // A card or element whose code is still a lazy chunk on its way (a custom element not defined yet), and a chart whose
  // ECharts hasn't drawn (no canvas or svg in it yet): the page isn't finished either (CI caught graphs and shortcut
  // cards still blank on a screen that held still).
  const undefinedElements = all.filter((e) => e.localName.includes('-') && !customElements.get(e.localName)).length;
  const chartsPending = all.filter((e) => e.localName === 'ha-chart-base' && !(e.shadowRoot && e.shadowRoot.querySelector('canvas, svg'))).length;
  // A media control card whose last measure isn't the card it draws (hui-media-control-card's _measureCard: narrow under
  // 350 px, very narrow under 300, the art as wide as the card is tall). The card measures itself after its first
  // draw and then on a ResizeObserver it attaches only to an `ha-card` it has drawn; one measured while its section
  // was still being laid out keeps that measure, and draws every width without its controls and progress bar (CI: a
  // 498 px card drawn "very narrow"). The parity extension attaches such a card again, as capture.mjs's
  // MEDIA_MEASURE_JS does in Chromium, and the run waits for the measure.
  const mediaPending = all.filter((e) => {
    if (e.localName !== 'hui-media-control-card' || !e.shadowRoot || !e.isConnected) return false;
    const card = e.shadowRoot.querySelector('ha-card');
    if (!card || !card.offsetWidth) return false;
    return e._narrow !== (card.offsetWidth < 350) || e._veryNarrow !== (card.offsetWidth < 300) || e._cardHeight !== card.offsetHeight;
  }).length;
  // A card whose card-mod styles haven't landed yet: card-mod attaches its `card-mod` element to the card after the card
  // has drawn (a timer), then works out and renders the styles, so a card can stand in its plain look, in the flow,
  // between two screenshots that agree (CI once caught a `position: fixed` tile still in the flow). Pending: a card
  // whose config has `card_mod` and no `card-mod` element attached yet, one not in the page yet, or a `card-mod`
  // element given styles that has rendered none of them yet (neither its own nor its children's).
  const hasInput = (v) => (typeof v === 'string' ? v.trim() !== '' : !!v && typeof v === 'object' && Object.keys(v).length > 0);
  let cardModPending = 0;
  for (const e of all) {
    if (e.localName === 'hui-card' && e._element) {
      const cfg = e._element.config || e._element._config || e.config;
      const mods = e._element._cardMod;
      if (cfg && hasInput(cfg.card_mod) && (!mods || !mods.length || mods.some((m) => !m.isConnected))) cardModPending++;
    } else if (e.localName === 'card-mod') {
      if (hasInput(e.card_mod_input) && !e._rendered_styles && !e._styles && !Object.keys(e.card_mod_children || {}).length) cardModPending++;
    }
  }
  // Every card at a whole device pixel (`align`, the device run's captures). Gecko snaps what a card draws to device
  // pixels where it lands on the page, so a card whose cell sits at y + 0.6 device px draws its icon or label a pixel
  // off from the same card at a whole pixel, where Vitro's views always sit (a Mushroom chip's icon at the card's top
  // + 14 instead of + 15). Where a card lands on a dashboard is arbitrary, and the crop that compares it is rounded to
  // a whole pixel, so each cell is moved to its nearest whole device pixel with `position: relative` offsets: they
  // move the card's paint and nothing else's layout (HA's grid `.card` is relative already). Each call takes the cell
  // from where it is now, so a layout that changed is aligned again (the run probes before and after every
  // screenshot, and keeps one only when they agree).
  const findViewHeaderHeading = () => {
    const vh = all.find((e) => e.localName === 'hui-view-header');
    const heading = vh && vh.shadowRoot && vh.shadowRoot.querySelector('.heading');
    if (!heading) return null;
    const card = heading.querySelector('hui-card') || heading.firstElementChild;
    if (!card || card.hidden) return null;
    const inner = card.localName === 'hui-card' ? [...card.children].find((c) => c.localName !== 'style') : card;
    return { heading, inner };
  };
  const findViewFooterCard = () => {
    const vf = all.find((e) => e.localName === 'hui-view-footer');
    if (!vf || vf.hidden || !vf.shadowRoot) return null;
    const cell = vf.shadowRoot.querySelector('.container > .card');
    if (!cell) return null;
    const card = cell.querySelector('hui-card') || cell.firstElementChild;
    if (!card || card.hidden) return null;
    const inner = card.localName === 'hui-card' ? [...card.children].find((c) => c.localName !== 'style') : card;
    return { cell, inner };
  };
  // The view's badges (`hui-view-badges`, #2225): each is compared as a card is, after them all. An entity-filter badge
  // draws nothing itself: the badges in it are the slots (#4438).
  const viewBadges = () => {
    const row = all.find((e) => e.localName === 'hui-view-badges' && !e.hidden);
    return row && row.shadowRoot ? [...row.shadowRoot.querySelectorAll('.badges hui-badge')].filter((b) => ![...b.children].some((c) => c.localName === 'hui-entity-filter-badge')) : [];
  };
  // The corners a badge is drawn with (`ha-badge`'s `.badge`), CSS px across, from the top left clockwise: where two
  // don't fit beside each other all of them are made smaller, as CSS does (a pill's 999 px on 36 px are 18).
  const cornerOf = (badge, r) => {
    const find = (root) => {
      for (const e of root.querySelectorAll('*')) {
        const own = e.localName === 'ha-badge' && e.shadowRoot ? e.shadowRoot.querySelector('.badge') : e.shadowRoot && find(e.shadowRoot);
        if (own) return own;
      }
      return null;
    };
    const pill = find(badge);
    return pill ? { corners: radii(pill, r) } : {};
  };
  const radii = (surface, r) => {
    const s = getComputedStyle(surface);
    // "6px", "50%", or both ways of an ellipse: "6px 8px".
    const both = ['TopLeft', 'TopRight', 'BottomRight', 'BottomLeft'].map((c) => {
      const [x, y] = String(s[`border${c}Radius`]).split(' ');
      const px = (v, side) => (v.endsWith('%') ? (parseFloat(v) / 100) * side : parseFloat(v)) || 0;
      return [px(x, r.width), px(y || x, r.height)];
    });
    const [tl, tr, br, bl] = both;
    const fit = (room, sum) => (sum > room ? room / sum : 1);
    const f = Math.min(fit(r.width, tl[0] + tr[0]), fit(r.width, bl[0] + br[0]), fit(r.height, tl[1] + bl[1]), fit(r.height, tr[1] + br[1]));
    return both.map(([x]) => Math.round(x * f * 100) / 100);
  };
  // The stack is one slot. Its children's faint outlines can disappear without tripping a color gate (#4541).
  // Only after HA restores their shape, read the actual ha-card surfaces in the row's order, as VitroDump does.
  const panelCorners = (card, inner) => {
    if (card.layout !== 'panel' || inner?.localName !== 'hui-horizontal-stack-card' || !inner.hasAttribute('ispanel')) return {};
    const corners = [];
    for (const child of inner.shadowRoot.querySelectorAll('hui-card')) {
      const surface = child.firstElementChild?.shadowRoot?.querySelector('ha-card');
      if (!surface) continue;
      const r = surface.getBoundingClientRect();
      if (r.width && r.height) corners.push(...radii(surface, r));
    }
    return corners.length ? { corners } : {};
  };
  let alignedCards = 0;
  // The cells `align` has at a whole pixel, moved there or there already.
  const wholeTops = new Set();
  // Card types whose content Vitro places from its cell's exact top, as GeckoView does on a panel: their cells stay
  // where HA's grid puts them, so the run compares them with GeckoView unaligned, which is stricter. Aligning the
  // other cells is the stopgap for cards that don't do that yet (#2913). With every cell left unaligned, #3267's run
  // had 10 reds: the nine tile icons #3277 fixes and the Desk plug's entities row, which adds `entities` here once it
  // places its rows from that top.
  const FROM_EXACT_TOP = new Set(['hui-tile-card']);
  // Whether [el]'s own card is a FROM_EXACT_TOP card: the cell itself (a masonry view's card), else the card in its
  // hui-card, as its slot's `type` reads it. Only that card: a tile inside a stack or a stack-in-card is aligned with
  // the cell, as the container's own title and rows don't follow the exact top yet (#2913), and they'd differ from
  // GeckoView by a px wherever the screen's packing puts the cell at a fraction (#3298's w150
  // vertical-stack-in-card-nested: Vitro's pane as on main, GeckoView's a px lower at 0.4). Widen this back to tiles at
  // any depth once container text follows the exact top.
  const fromExactTop = (el) => {
    if (FROM_EXACT_TOP.has(el.localName)) return true;
    const card = el.localName === 'hui-card' ? el : el.querySelector('hui-card');
    const own = card ? [...card.children].find((c) => c.localName !== 'style') : el.firstElementChild;
    return !!own && FROM_EXACT_TOP.has(own.localName);
  };
  if (opts && opts.align) {
    const dpr = window.devicePixelRatio || 1;
    const moved = window.__gwAligned || (window.__gwAligned = new WeakMap());
    const cells = [];
    const vh = findViewHeaderHeading();
    if (vh) cells.push(vh.heading);
    for (const sec of all) if (sec.localName === 'hui-grid-section' && sec.shadowRoot) cells.push(...sec.shadowRoot.querySelectorAll('.container > .card'));
    const vf = findViewFooterCard();
    if (vf) cells.push(vf.cell);
    if (!cells.length && topLevelViewCards) cells.push(...topLevelViewCards(document));
    cells.push(...viewBadges());
    for (const el of cells) {
      const s = getComputedStyle(el);
      if (s.display === 'none' || s.display === 'contents' || s.display === 'inline') continue;
      const was = moved.get(el);
      if (fromExactTop(el)) {
        // A cell an earlier probe aligned whose card is now a tile goes back to its exact top: only what that probe wrote.
        if (was) {
          el.style.left = '';
          el.style.top = '';
          if (was.pos) el.style.position = '';
          moved.delete(el);
        }
        continue;
      }
      // A card pinned elsewhere (card-mod's `position: fixed`) or offset by its own styles isn't ours to move.
      if ((s.position !== 'static' && s.position !== 'relative') || (!was && (el.style.top || el.style.left))) continue;
      wholeTops.add(el);
      const r = el.getBoundingClientRect();
      // CSS px to the nearest whole device pixel. Under 0.02 device px is whole already: Gecko's smallest step is
      // 1/60 CSS px (0.025 device px at 1.5), and Blink's 1/64 px can't hit every device pixel at 1.5 (the e2e test).
      const by = (v) => (Math.abs(Math.round(v * dpr) - v * dpr) < 0.02 ? 0 : (Math.round(v * dpr) - v * dpr) / dpr);
      const dx = by(r.x); const dy = by(r.y);
      const at = { x: ((was && was.x) || 0) + dx, y: ((was && was.y) || 0) + dy };
      if (dx || dy) {
        // `pos`: this probe made the cell `position: relative`, so it can give that back.
        moved.set(el, { ...at, pos: (was && was.pos) || s.position === 'static' });
        if (s.position === 'static') el.style.position = 'relative';
        el.style.left = at.x ? `${at.x}px` : '';
        el.style.top = at.y ? `${at.y}px` : '';
      }
      if (at.x || at.y) alignedCards++;
    }
  }
  const slots = [];
  // Each slot's cell (a section's grid cell, or a view's top-level card), for the texts it holds ([ownerSlot]).
  const owners = new Map();
  const sections = all.filter((e) => e.localName === 'hui-grid-section');
  // A More Info or action dialog still loading what it shows: HA draws a spinner over or in place of it meanwhile (an update's
  // release notes, fetched after the dialog opens), and a dialog can hold still between two screenshots while it waits
  // (CI caught `more-info-update-notes` captured with its notes missing). The run waits for none
  // (DeviceParityRun: `dialogPending`). Only the dialog's own spinners count: ones in its composed subtree (the
  // dialog host holding it, its shadow trees and the content slotted into them), shown, and drawn inside its
  // box. A card's spinner on the page under the dialog can't hold the dialog's readiness. Nor can the one in a camera's
  // Talk button (`more-info-camera`'s ha-button): it is what connecting looks like, and a case that shows it never
  // stops. Counted, it held both sides for half their time, and the frame mark got what was left (#3967).
  let dialogPending = 0;
  const hass = document.querySelector('home-assistant')?.hass;
  // HA 20261125.1 also falls back to MJPEG when STREAM players fail. Like computeMJPEGStreamUrl,
  // derive this poll's URL from the current attributes. Keep it in the page, out of the dump.
  const cameraState = cameraDialog ? hass?.states?.[opts.moreInfo] : null;
  const camera = cameraState?.attributes;
  const supportsStream = camera?.supported_features & 2;
  const expectedVideo = cameraState?.state !== 'unavailable' && supportsStream;
  const expectedMjpeg = camera?.access_token && (!supportsStream || expectedVideo)
    ? hass.hassUrl(`/api/camera_proxy_stream/${opts.moreInfo}?token=${camera.access_token}`) : null;
  // A missing dialog must not settle via the zero-slot fallback. fakehome serves unavailable cameras too.
  let cameraWait = expectedMjpeg || expectedVideo ? 'waiting for the camera dialog' : null;
  // The stream image's box (CSS px), while there is one to show: decoded is not painted. GeckoView once held a decoded
  // frame and drew its box one black fill for as long as the run looked (CI's narrow/more-info-camera-still, #2846), so
  // the run checks this box's pixels on its screenshot too (ScreenReadiness.streamPending).
  let cameraBox = null;
  let dialogSwitchExhausted = false;
  let dialogSwitchProblem = null;
  const nowMono = (typeof performance !== 'undefined' && typeof performance.now === 'function') ? performance.now() : Date.now();
  const askedDialog = dialogMode && typeof window !== 'undefined' && window.__gwMoreInfo && window.__gwMoreInfo.id === opts.moreInfo ? window.__gwMoreInfo : null;
  const dialogOpenElapsedMs = askedDialog && typeof askedDialog.firstAt === 'number' ? Math.max(0, Math.round(nowMono - askedDialog.firstAt)) : 0;
  const dialogHost = dialogMode ? all.find((e) => e.localName === 'ha-more-info-dialog') || null : null;
  const dialogPresent = !!(dialogMode && (opts.dialog || dialogHost));
  if (dialogMode && opts.dialog) {
    const r = opts.dialog.el.getBoundingClientRect();
    const hostTag = opts.dialog.host || 'ha-more-info-dialog';
    owners.set(opts.dialog.el, 0);
    slots.push({
      x: r.x, y: r.y, w: r.width, h: r.height, type: hostTag, mode: opts.dialog.mode,
      ...(opts.dialog.tab ? { tab: opts.dialog.tab } : {}),
      ...(opts.dialog.historyEmpty ? { historyEmpty: true } : {}),
      section: -1,
    });
    const owner = dialogOwner;
    const player = cameraDialog && all.find((e) => e.localName === 'ha-camera-player' && inHost(e, owner));
    const status = player?._status;
    let media;
    if (expectedVideo && status?.type !== 'mjpeg') {
      // During handoff HA can have both players mounted. Follow its selected stream
      // even while the old player is still dropping out of the layout.
      const tags = { hls: 'ha-hls-player', web_rtc: 'ha-web-rtc-player' };
      const stream = all.find((e) => (status?.type ? e.localName === tags[status.type]
        : e.localName === tags.hls || e.localName === tags.web_rtc)
        && e.entityid === opts.moreInfo && !e.classList.contains('hidden') && inHost(e, player));
      media = stream?.shadowRoot?.querySelector('video');
      if (!media) cameraWait = 'waiting for the dialog video';
      else if (media.error) cameraWait = 'video playback failed';
      else if (!(media.readyState >= 2 && media.videoWidth > 0 && media.videoHeight > 0)) cameraWait = 'waiting for a decoded frame';
      else if (status?.unavailable || status?.disconnected) cameraWait = 'stream unavailable or disconnected';
      else if (status?.connecting !== false) cameraWait = 'stream still connecting';
      else if (typeof media.requestVideoFrameCallback !== 'function') cameraWait = 'video frame callbacks unavailable';
      else if (!presented(media)) cameraWait = 'waiting for a presented frame';
      // A callback can arrive while awaiting fonts, after this probe tried to pause playback.
      else if (opts.freeze && !media.paused) cameraWait = 'waiting for the video to pause';
      else cameraWait = null;
    } else if (expectedMjpeg || expectedVideo) {
      const mjpeg = all.find((e) => e.localName === 'ha-mjpeg-player' && inHost(e, player || owner));
      const img = mjpeg?.shadowRoot?.querySelector('img#stream');
      // Multipart streams never complete. Like ha-mjpeg-player._checkLoaded, require a decoded
      // frame. The player's request, the image and its decoded response can change at different times.
      const decoded = expectedMjpeg && img?.naturalWidth > 0 && img.naturalHeight > 0 && !img.classList.contains('loading')
        && img.currentSrc === img.src && img.src === mjpeg.src && img.src === expectedMjpeg;
      cameraWait = decoded && !status?.connecting ? null : 'waiting for the current MJPEG frame';
      media = img;
    }
    // Fullscreen fades even without a stream (#3451). HA 20261125.5 pins buttons with .pinned,
    // but keeps the badge .visible for these statuses even when the overlay is hidden.
    if (!cameraWait && opts.freeze && player?.shadowRoot) {
      const persistentBadge = status?.connecting || status?.unavailable || status?.disconnected;
      const controls = player.shadowRoot.querySelectorAll('ha-camera-stream-badge, .overlay .control');
      // Held up for a case that compares them (#2424), they're awaited, not their going.
      const up = Boolean(window.__gwOverlayShown);
      if (up ? !controls.length || [...controls].some((el) => Number(getComputedStyle(el).opacity) < 1) : [...controls].some((el) => {
        if (el.localName === 'ha-camera-stream-badge' && persistentBadge) return false;
        return !el.classList.contains('pinned') && Number(getComputedStyle(el).opacity) > 0;
      })) cameraWait = up ? 'controls not up yet' : 'controls still visible';
    }
    // A fresh More Info tab can present the stream before the dashboard snapshots under its scrim
    // arrive (#3255). HA 20261125.5's hui-image renders the progress container even before intersection,
    // when there's no spinner yet. Both a loaded snapshot and a final camera placeholder remove it.
    if (cameraDialog && !cameraWait && all.some((e) => {
      if (e.localName !== 'hui-image' || !e.cameraImage || e.cameraView === 'live'
        || inHost(e, owner) || !e.shadowRoot?.querySelector('.progress-container') || isHiddenInTree(e)) return false;
      const b = e.getBoundingClientRect();
      const clip = { l: Math.max(0, b.left), r: Math.min(innerWidth, b.right), t: Math.max(0, b.top), b: Math.min(innerHeight, b.bottom) };
      // A lazy image outside its scrollport can keep the progress container indefinitely.
      for (let n = e.assignedSlot || upComposed(e); n; n = n.assignedSlot || upComposed(n)) {
        if (n.nodeType === 1) clipOverflow(clip, n, getComputedStyle(n));
      }
      return clip.l < clip.r && clip.t < clip.b && (clip.l < r.left || clip.t < r.top || clip.r > r.right || clip.b > r.bottom);
    })) cameraWait = 'waiting for a dashboard camera snapshot';
    if (media) {
      // Any box, one with no area too: a decoded image laid out at no size (HA's player shows it only once it counts
      // it loaded) draws nothing of the frame, which the run must see (METIS, 10893a3 at narrow and compact).
      const box = media.getBoundingClientRect?.();
      if (box) cameraBox = { x: box.x, y: box.y, w: box.width, h: box.height };
    }
    dialogPending = all.filter((e) => {
      if (e.localName !== 'ha-spinner' && e.localName !== 'ha-circular-progress') return false;
      if (e.parentElement?.localName === 'ha-button' && e.getRootNode().host?.localName === 'more-info-camera') return false;
      if (!inHost(e, owner)) return false;
      const b = e.getBoundingClientRect();
      if (!(b.width > 0 && b.height > 0)) return false;
      const st = getComputedStyle(e);
      if (st.visibility === 'hidden' || st.display === 'none' || st.opacity === '0') return false;
      return b.x < r.x + r.width && b.x + b.width > r.x && b.y < r.y + r.height && b.y + b.height > r.y;
    }).length;
    if (opts.moreInfoTab && opts.dialog.tab !== opts.moreInfoTab) dialogPending = Math.max(dialogPending, 1);
  } else if (dialogMode && opts.moreInfoTab?.startsWith('details') && dialogHost) {
    // The dialog is there and its details aren't, or not all of them: what's missing, once it has had its time.
    const details = typeof window !== 'undefined' && window.__gwDetails && window.__gwDetails.id === opts.moreInfo ? window.__gwDetails : null;
    if (!details || nowMono - details.at < 10000) dialogPending = 1;
    else { dialogSwitchExhausted = true; dialogSwitchProblem = details.waits || null; }
  } else if (dialogMode && opts.moreInfoTab === 'history' && dialogHost) {
    if (all.some((e) => e.localName === 'ha-more-info-history-and-logbook' && inHost(e, dialogHost))) {
      // Dialog is on the History tab and still loading (spinner, "Loading state history…", or no canvas/empty state).
      dialogPending = 1;
    } else {
      // Dialog is open on Controls (or unsized) while switching to History: hold pending while retries (or the 10 s
      // host/no-button grace window, or 5 s post-click window if the button disappeared) are still in progress; once
      // exhausted, drop dialogPending to 0 and set dialogSwitchExhausted so DeviceParityRun aborts with the specific
      // switch error instead of waiting out the 60 s screen budget (#2226).
      const MAX_SWITCH_ATTEMPTS = 3;
      const RETRY_MS = 5000;
      const NO_BUTTON_GRACE_MS = 10000;
      const askedTab = typeof window !== 'undefined' && window.__gwMoreInfoTab && window.__gwMoreInfoTab.id === opts.moreInfo && window.__gwMoreInfoTab.tab === 'history'
        ? window.__gwMoreInfoTab : null;
      if (!askedTab) {
        if (typeof window !== 'undefined') {
          if (!window.__gwMoreInfoHostSeen || window.__gwMoreInfoHostSeen.id !== opts.moreInfo) {
            window.__gwMoreInfoHostSeen = { id: opts.moreInfo, at: nowMono };
          }
          if (nowMono - window.__gwMoreInfoHostSeen.at < NO_BUTTON_GRACE_MS) dialogPending = 1;
          else dialogSwitchExhausted = true;
        } else {
          dialogPending = 1;
        }
      } else if (askedTab.attempts > 0) {
        if (askedTab.buttonSeen === false) {
          if (nowMono - askedTab.at <= RETRY_MS) dialogPending = 1;
          else dialogSwitchExhausted = true;
        } else if (askedTab.attempts < MAX_SWITCH_ATTEMPTS || nowMono - askedTab.at <= RETRY_MS) {
          dialogPending = 1;
        } else {
          dialogSwitchExhausted = true;
        }
      } else if (nowMono - askedTab.firstAt < NO_BUTTON_GRACE_MS) {
        dialogPending = 1;
      } else {
        dialogSwitchExhausted = true;
      }
    }
  }
  if (panelMode && !chromeMode && opts.panelInfo && opts.panelInfo.el) {
    const pe = opts.panelInfo.el;
    // Energy's sections scroll with the document. Compare the viewport including the sticky header and footer.
    if (pe.localName === 'ha-panel-energy' || (opts.panelAction && opts.panelInfo.pickerOpen)) {
      owners.set(document.body, 0);
      slots.push({ x: 0, y: 0, w: innerWidth, h: innerHeight, type: pe.localName, section: -1 });
    } else {
      const r = pe.getBoundingClientRect();
      if (r.width >= 1 && r.height >= 1) {
        owners.set(pe, 0);
        slots.push({ x: r.x, y: r.y, w: r.width, h: r.height, type: pe.localName, section: -1 });
      }
    }
  }
  if (chromeMode && opts.chromeInfo && opts.chromeInfo.loaded) {
    owners.set(document.body || document.documentElement, 0);
    slots.push({ x: 0, y: 0, w: innerWidth, h: innerHeight, type: 'chrome', section: -1 });
  }
  if (toastMode && opts.toastInfo && opts.toastInfo.el) {
    const r = opts.toastInfo.el.getBoundingClientRect();
    if (r.width >= 1 && r.height >= 1) {
      owners.set(opts.toastInfo.el, 0);
      slots.push({ x: r.x, y: r.y, w: r.width, h: r.height, type: opts.toastInfo.host || 'ha-toast', section: -1 });
    }
  }
  if (popUpMode && opts.popUpInfo && opts.popUpInfo.el) {
    const r = opts.popUpInfo.el.getBoundingClientRect();
    if (r.width >= 1 && r.height >= 1) {
      owners.set(opts.popUpInfo.el, 0);
      slots.push({ x: r.x, y: r.y, w: r.width, h: r.height, type: 'bubble-pop-up', section: -1 });
    }
  }
  let viewHeaderRect = null;
  if (!dialogMode && !panelMode && !chromeMode && !toastMode && !popUpMode) {
    const vh = findViewHeaderHeading();
    if (vh) {
      let r = vh.heading.getBoundingClientRect();
      if ((r.width < 1 || r.height < 1) && vh.inner) {
        const ir = vh.inner.getBoundingClientRect();
        const ha = vh.inner.shadowRoot && vh.inner.shadowRoot.querySelector('ha-card');
        r = ir.width >= 1 && ir.height >= 1 ? ir : (ha ? ha.getBoundingClientRect() : ir);
      }
      if (r.width >= 1 && r.height >= 1) {
        viewHeaderRect = r;
        owners.set(vh.heading, slots.length);
        slots.push({ x: r.x, y: r.y, w: r.width, h: r.height, type: vh.inner ? vh.inner.localName : null, section: -1, ...(wholeTops.has(vh.heading) ? { wholeTop: true } : {}) });
      }
    }
  }
  if (!dialogMode && !panelMode && !chromeMode && !toastMode && !popUpMode) sections.forEach((sec, si) => {
    if (!sec.shadowRoot) return;
    for (const cell of sec.shadowRoot.querySelectorAll('.container > .card')) {
      if (cell.classList.contains('hidden')) continue;
      const card = cell.querySelector('hui-card');
      const inner = card && [...card.children].find((c) => c.localName !== 'style');
      let r = cell.getBoundingClientRect();
      // A cell with no height or width while its card draws (a card asking for 0 rows, whose frame still shows; one
      // card-mod pins with `position: fixed`): the card's own box is the slot, as the host capture reads it
      // (capture.mjs, slotsInPage), and as Vitro's dump reads its card.
      if ((r.width < 1 || r.height < 1) && inner) {
        const ir = inner.getBoundingClientRect();
        const ha = inner.shadowRoot && inner.shadowRoot.querySelector('ha-card');
        r = ir.width >= 1 && ir.height >= 1 ? ir : (ha ? ha.getBoundingClientRect() : ir);
      }
      if (r.width < 1 || r.height < 1) continue;
      owners.set(cell, slots.length);
      slots.push({ x: r.x, y: r.y, w: r.width, h: r.height, type: inner ? inner.localName : null, section: si, ...(wholeTops.has(cell) ? { wholeTop: true } : {}) });
    }
  });
  let viewFooterRect = null;
  if (!dialogMode && !panelMode && !chromeMode && !toastMode && !popUpMode) {
    const vf = findViewFooterCard();
    if (vf) {
      let r = vf.cell.getBoundingClientRect();
      if ((r.width < 1 || r.height < 1) && vf.inner) {
        const ir = vf.inner.getBoundingClientRect();
        const ha = vf.inner.shadowRoot && vf.inner.shadowRoot.querySelector('ha-card');
        r = ir.width >= 1 && ir.height >= 1 ? ir : (ha ? ha.getBoundingClientRect() : ir);
      }
      if (r.width >= 1 && r.height >= 1) {
        viewFooterRect = r;
        owners.set(vf.cell, slots.length);
        slots.push({ x: r.x, y: r.y, w: r.width, h: r.height, type: vf.inner ? vf.inner.localName : null, section: -1, ...(wholeTops.has(vf.cell) ? { wholeTop: true } : {}) });
      }
    }
  }
  if (!dialogMode && !panelMode && !chromeMode && !toastMode && !popUpMode && !sections.length && topLevelViewCards) {
    for (const card of topLevelViewCards(document)) {
      const inner = [...card.children].find((c) => c.localName !== 'style');
      const r = card.getBoundingClientRect();
      if (r.width < 1 || r.height < 1) continue;
      owners.set(card, slots.length);
      slots.push({ x: r.x, y: r.y, w: r.width, h: r.height, type: inner ? inner.localName : null, section: -1, ...panelCorners(card, inner), ...(wholeTops.has(card) ? { wholeTop: true } : {}) });
    }
  }
  if (!dialogMode && !panelMode && !chromeMode && !toastMode && !popUpMode) {
    for (const badge of viewBadges()) {
      const inner = [...badge.children].find((c) => c.localName !== 'style');
      const r = badge.getBoundingClientRect();
      if (r.width < 1 || r.height < 1) continue;
      owners.set(badge, slots.length);
      slots.push({ x: r.x, y: r.y, w: r.width, h: r.height, type: inner ? inner.localName : null, section: -1, badge: true, ...cornerOf(badge, r), ...(wholeTops.has(badge) ? { wholeTop: true } : {}) });
    }
  }

  const up = (e) => e.assignedSlot || e.parentElement || (e.getRootNode && e.getRootNode().host);
  // A CSS color as {r, g, b, a}, or null for one that isn't rgb()/rgba() (Gecko and Blink give computed colors so).
  const rgba = (c) => {
    const m = /^rgba?\(([^)]*)\)$/.exec(String(c).trim());
    if (!m) return null;
    const p = m[1].split(/[\s,/]+/).filter(Boolean);
    if (p.length < 3) return null;
    const a = p.length > 3 ? (p[3].endsWith('%') ? parseFloat(p[3]) / 100 : parseFloat(p[3])) : 1;
    return { r: parseFloat(p[0]), g: parseFloat(p[1]), b: parseFloat(p[2]), a };
  };
  // The color text in [el] is painted in, at [r] (its box, viewport px), and how the probe knows it (`paint`). HA's
  // number buttons lay a 20% `--control-number-buttons-background-color` over their value (`.value:before`, absolute,
  // over the whole positioned `.value`): CSS color #e1e1e1, painted #c2c2c2, which is what Vitro paints and reports,
  // and the weight gate weighs each side's ink against its color. The probe models that one shape only: a single
  // translucent `::before` or `::after`, absolutely positioned, filling its own positioned and untransformed element's
  // whole padding box in one color (no filter, blend mode, clip or mask) and the text's whole box, clear of its rounded
  // corners, on the text's own element or an ancestor short of the first stacking context, over opaque text no element
  // fades. Then `paint` is "blended" and the color the blend. Anything else that may lie over the text, it doesn't
  // guess: `paint` is "unknown: <why>" and the color stays the CSS one, which the probe reported for every text before.
  // A fill that surely misses the text's box is no overlay of it, and a hidden one paints nothing. `paint` is left out
  // for a text with no overlay ("css").
  // A stacking context: past one, an ancestor's fill paints under the text or over it by CSS paint order, which the
  // probe doesn't follow. HA's control buttons lay the same 20% fill over their label, but give the label `opacity:
  // .95` (`.button ::slotted(*)`), a stacking context painted after the fill: the More Info cover dialog's "Open",
  // "Stop" and "Close" paint #d8d8d8, which the probe once read as #c2c2c2 (weight -9.5% on 9 cards).
  const stacks = (e, es) => es.position !== 'static' || parseFloat(es.opacity) < 1 || es.transform !== 'none' || es.filter !== 'none'
    || (es.backdropFilter && es.backdropFilter !== 'none') || es.perspective !== 'none' || es.clipPath !== 'none'
    || (es.maskImage && es.maskImage !== 'none') || es.mixBlendMode !== 'normal' || es.isolation === 'isolate'
    || (es.zIndex !== 'auto' && up(e) && /(flex|grid)$/.test(getComputedStyle(up(e)).display)) || /\b(paint|layout|strict|content)\b/.test(es.contain || '')
    || /\b(opacity|transform|filter|perspective|clip-path|mask|isolation|mix-blend-mode|z-index|position)\b/.test(es.willChange || '')
    || (es.containerType && es.containerType !== 'normal');
  // Whether a fade lies over part of [r] (viewport px) in [el]: a `mask-image` on it or an ancestor that isn't opaque
  // there, such as the one HA lays over a scrolling row's end (scroll-fade-controller.ts: `linear-gradient(90deg,
  // transparent 0%, black 0px, black calc(100% - 24px), transparent 100%)`). The report doesn't weigh such a text
  // (ParityGates.rowEnd). Reads one horizontal or vertical linear gradient over the whole border box; any other mask
  // counts as over all of its element.
  const faded = (el, r) => {
    for (let e = el; e && e.nodeType === 1; e = up(e)) {
      const es = getComputedStyle(e);
      const image = es.maskImage || es.webkitMaskImage;
      if (!image || image === 'none') continue;
      const b = e.getBoundingClientRect();
      if (r.right <= b.left || r.left >= b.right || r.bottom <= b.top || r.top >= b.bottom) continue;
      const m = /^linear-gradient\((.*)\)$/.exec(image);
      const parts = m ? m[1].split(/,(?![^(]*\))/).map((x) => x.trim()) : [];
      const first = parts[0] || '';
      const down = /^(to bottom|180deg)$/.test(first) || !/^(to |-?[\d.]+deg)/.test(first);
      const turned = /^(to left|270deg|-90deg|to top|0deg)$/.test(first);
      const flat = down || turned || /^(to right|90deg)$/.test(first);
      const vertical = down || /^(to top|0deg)$/.test(first);
      const size = vertical ? b.height : b.width;
      const stops = (/^(to |-?[\d.]+deg)/.test(first) ? parts.slice(1) : parts).map((s, i, all) => {
        const c = /^(rgba?\([^)]*\)|transparent|black)\s*(.*)$/.exec(s);
        if (!c) return null;
        const alpha = c[1] === 'transparent' ? 0 : (/^rgba\(.*[,/]\s*([\d.]+)\)$/.exec(c[1]) ? parseFloat(/[,/]\s*([\d.]+)\)$/.exec(c[1])[1]) : 1);
        const at = /^(-?[\d.]+)(px|%)$/.exec(c[2]);
        const calc = /^calc\((-?[\d.]+)% ([+-]) ([\d.]+)px\)$/.exec(c[2]);
        // The first and last stops stand at the ends unless they say.
        if (!c[2] && (i === 0 || i === all.length - 1)) return { alpha, at: i ? size : 0 };
        if (at) return { alpha, at: at[2] === 'px' ? +at[1] : (+at[1] / 100) * size };
        return calc ? { alpha, at: (+calc[1] / 100) * size + (calc[2] === '-' ? -1 : 1) * +calc[3] } : null;
      });
      if (!flat || stops.length < 2 || stops.some((s) => !s)) return true;
      // Along the gradient, each stop at or after the one before it.
      stops.forEach((s, i) => { if (i) s.at = Math.max(s.at, stops[i - 1].at); });
      const span = vertical ? [r.top - b.top, r.bottom - b.top] : [r.left - b.left, r.right - b.left];
      const [from, to] = turned ? [size - span[1], size - span[0]] : span;
      if (stops[0].alpha < 1 && from < stops[0].at) return true;
      if (stops[stops.length - 1].alpha < 1 && to > stops[stops.length - 1].at) return true;
      for (let i = 1; i < stops.length; i++) {
        const [p, q] = [stops[i - 1], stops[i]];
        if ((p.alpha < 1 || q.alpha < 1) && q.at > p.at && from < q.at && to > p.at) return true;
      }
    }
    return false;
  };
  // An element's padding box in the viewport, or null when a transform (its own or an ancestor's) makes its client
  // rect something other than the box layout gave it.
  const paddingBox = (e, es) => {
    const b = e.getBoundingClientRect();
    if (Math.abs(b.width - e.offsetWidth) > 1 || Math.abs(b.height - e.offsetHeight) > 1) return null;
    return { l: b.left + px(es.borderLeftWidth), t: b.top + px(es.borderTopWidth), r: b.right - px(es.borderRightWidth), b: b.bottom - px(es.borderBottomWidth) };
  };
  // Where an absolutely positioned pseudo-element of a positioned [e] lies: its border box from its resolved insets and
  // size, or null when they don't add up to its containing block, e's padding box.
  const pseudoBox = (pb, ps) => {
    const extra = ps.boxSizing === 'border-box' ? 0 : 1;
    const w = parseFloat(ps.width) + extra * (px(ps.paddingLeft) + px(ps.paddingRight) + px(ps.borderLeftWidth) + px(ps.borderRightWidth));
    const h = parseFloat(ps.height) + extra * (px(ps.paddingTop) + px(ps.paddingBottom) + px(ps.borderTopWidth) + px(ps.borderBottomWidth));
    const l = pb.l + px(ps.left) + px(ps.marginLeft); const t = pb.t + px(ps.top) + px(ps.marginTop);
    if (!(w >= 0 && h >= 0)) return null;
    if (Math.abs(pb.r - px(ps.right) - px(ps.marginRight) - (l + w)) > 1 || Math.abs(pb.b - px(ps.bottom) - px(ps.marginBottom) - (t + h)) > 1) return null;
    return { l, t, r: l + w, b: t + h };
  };
  // Whether the text's box [r] lies clear of the rounded corners of a fill with border box [box]: inside the box inset by
  // its largest corner radius across or down.
  const clearOfCorners = (ps, box, r) => {
    const w = box.r - box.l; const h = box.b - box.t;
    let rad = 0;
    for (const k of ['borderTopLeftRadius', 'borderTopRightRadius', 'borderBottomRightRadius', 'borderBottomLeftRadius']) {
      String(ps[k] || '0').split(/\s+/).forEach((v, i) => { rad = Math.max(rad, v.endsWith('%') ? parseFloat(v) / 100 * (i ? h : w) : parseFloat(v) || 0); });
    }
    if (!(rad > 0)) return true;
    return (r.left >= box.l + rad && r.right <= box.r - rad) || (r.top >= box.t + rad && r.bottom <= box.b - rad);
  };
  const paintedColor = (el, color, r) => {
    const c = rgba(color);
    if (!c || !r) return { color, paint: 'css' };
    let overlay = null;
    let why = null;
    let past = null;
    for (let e = el; e && e.nodeType === 1; e = up(e)) {
      const es = getComputedStyle(e);
      if (parseFloat(es.opacity) < 1) why = why || 'opacity';
      for (const pseudo of ['::before', '::after']) {
        const ps = getComputedStyle(e, pseudo);
        if (!ps.content || ps.content === 'none' || ps.content === 'normal' || ps.display === 'none') continue;
        // A hidden pseudo-element keeps its box and paints nothing.
        if (ps.visibility !== 'visible') continue;
        const bg = rgba(ps.backgroundColor);
        const alpha = bg ? bg.a * (parseFloat(ps.opacity) || 0) : 0;
        const image = !!ps.backgroundImage && ps.backgroundImage !== 'none';
        if (!(alpha > 0) && !image) continue;
        // In flow, a box beside the text; under the content (z-index below 0), under the text.
        if (ps.position === 'static') continue;
        if (ps.zIndex !== 'auto' && parseInt(ps.zIndex, 10) < 0) continue;
        const pb = ps.position === 'absolute' && es.position !== 'static' ? paddingBox(e, es) : null;
        const box = pb && ps.transform === 'none' ? pseudoBox(pb, ps) : null;
        if (box && (box.r <= r.left || box.l >= r.right || box.b <= r.top || box.t >= r.bottom)) continue;
        let reason = null;
        if (past) reason = `past ${past}`;
        else if (ps.position !== 'absolute') reason = `a ${ps.position} pseudo-element`;
        else if (es.position === 'static') reason = 'a static owner';
        else if (!pb || ps.transform !== 'none') reason = 'a transform';
        else if (!box || Math.abs(box.l - pb.l) > 0.5 || Math.abs(box.t - pb.t) > 0.5 || Math.abs(box.r - pb.r) > 0.5 || Math.abs(box.b - pb.b) > 0.5) reason = 'a partial fill';
        // A nowrap label can run past its element, and the fill with it: only text the fill covers whole (to within a
        // CSS px, a glyph box's overhang) takes its color.
        else if (box.l > r.left + 1 || box.r < r.right - 1 || box.t > r.top + 1 || box.b < r.bottom - 1) reason = 'text past its fill';
        else if (ps.filter !== 'none' || (ps.backdropFilter && ps.backdropFilter !== 'none') || ps.mixBlendMode !== 'normal') reason = 'a filter';
        // A clip or a mask hides part of the fill, or all of it, and its box doesn't show which.
        else if ((ps.clip && ps.clip !== 'auto') || (ps.clipPath && ps.clipPath !== 'none') || (ps.maskImage && ps.maskImage !== 'none')
          || (ps.webkitMaskImage && ps.webkitMaskImage !== 'none') || (ps.maskBorderSource && ps.maskBorderSource !== 'none')) reason = 'a clip or mask';
        // Rounded corners leave the fill's corners out: the text must lie clear of them.
        else if (!clearOfCorners(ps, box, r)) reason = 'a rounded corner';
        else if (image) reason = 'an image fill';
        else if (overlay) reason = 'several overlays';
        if (reason) { why = why || reason; continue; }
        overlay = { bg, alpha };
      }
      if (!past && stacks(e, es)) past = es.containerType && es.containerType !== 'normal' && es.position === 'static' ? 'a container' : 'a stacking context';
      if (e.localName === 'ha-card') break;
    }
    if (overlay && c.a < 1) why = why || 'a translucent text color';
    if (why) return { color, paint: `unknown: ${why}` };
    if (!overlay) return { color, paint: 'css' };
    const { bg, alpha } = overlay;
    const v = [c.r + (bg.r - c.r) * alpha, c.g + (bg.g - c.g) * alpha, c.b + (bg.b - c.b) * alpha].map((x) => Math.round(Math.min(255, Math.max(0, x))));
    return { color: `rgb(${v.join(', ')})`, paint: 'blended' };
  };
  const visible = (el) => {
    for (let e = el; e && e.nodeType === 1; e = up(e)) {
      const s = getComputedStyle(e);
      if (s.display === 'none' || s.visibility === 'hidden' || +s.opacity === 0) return false;
      if (e.classList.contains('visually-hidden') || e.classList.contains('sr-only')) return false;
      if (/^rect\(0(px)?,? 0(px)?,? 0(px)?,? 0(px)?\)$/.test(s.clip) || /^inset\((50|100)%\)$/.test(s.clipPath)) return false;
      const r = e.getBoundingClientRect();
      if (r.width <= 1 && r.height <= 1 && s.overflow !== 'visible') return false;
    }
    return true;
  };
  // Gecko lays text out in app units, 1/60 CSS px, and a client rect is a whole number of them: every width and edge
  // the cut is decided on is compared in app units, as TextOverflow.cpp compares them (#1379, its research
  // note vitro-gecko-text-advances.md). Blink's 1/64 px rounds to the nearest.
  const au = (v) => Math.round(v * 60);
  // The "…" Gecko reserves: its marker, shaped in the block's own font with no letter spacing (TextOverflow's
  // GetEllipsisTextRun), measured the same way in a hidden span the probe adds to the page and removes before it
  // returns. A canvas measures in other units (Gecko's canvas rounds to device units, at the font's unscaled size).
  let meter = null;
  const markers = new Map();
  const ellipsisWidth = (s) => {
    const font = ['fontStyle', 'fontWeight', 'fontSize', 'fontFamily', 'fontStretch', 'fontVariant', 'fontFeatureSettings', 'fontVariationSettings', 'fontKerning'];
    const key = font.map((k) => s[k]).join('|');
    if (markers.has(key)) return markers.get(key);
    if (!meter) {
      meter = document.createElement('span');
      meter.style.cssText = 'position:absolute;left:0;top:0;visibility:hidden;white-space:pre;letter-spacing:normal;word-spacing:normal;text-transform:none';
      meter.textContent = '…';
      document.body.appendChild(meter);
    }
    for (const k of font) meter.style[k] = s[k];
    const r = document.createRange();
    r.selectNodeContents(meter.firstChild);
    const b = r.getBoundingClientRect();
    const w = (au(b.right) - au(b.left)) / 60;
    markers.set(key, w);
    return w;
  };
  // The slot whose cell holds [el] (flat tree), -1 for none: a text belongs to its own card, as Vitro's dump reads the
  // texts of its card's views. HA's ha-card doesn't clip, so a card's text can start outside its cell: a large clock
  // in a 150 px column centers its digits past both its edges, its first one in the gap between sections or in the
  // next section's cell.
  const ownerSlot = (el) => {
    for (let e = el; e && e.nodeType === 1; e = up(e)) {
      const i = owners.get(e);
      if (i !== undefined) return i;
    }
    return -1;
  };
  const slotOf = (r) => {
    const cx = r.left + r.width / 2; const cy = r.top + r.height / 2;
    return slots.findIndex((s) => cx >= s.x - 1 && cx <= s.x + s.w + 1 && cy >= s.y - 1 && cy <= s.y + s.h + 1);
  };
  const transform = (t, how) => how === 'uppercase' ? t.toUpperCase() : how === 'lowercase' ? t.toLowerCase()
    : how === 'capitalize' ? t.replace(/(^|\s)(\S)/g, (m, a, b) => a + b.toUpperCase()) : t;
  // Like ShownChars.Graphemes, read one box per grapheme. The browser can give each UTF-16 unit a separate
  // range, repeat the whole glyph or leave a zero-width caret at its edge (#3135).
  const graphemes = new Intl.Segmenter(undefined, { granularity: 'grapheme' });
  // Unicode 15.1's conjunct rule (GB9c), as ShownChars.Conjuncts applies it on the device, whose ICU 63 (API 29) breaks
  // a conjunct after its virama: no break between a consonant, a virama (with InCB=Extend marks around it) and the next
  // consonant, in the six scripts whose virama links them, nor before an Extend mark. A browser on an older ICU breaks
  // it too; joined here, both read one glyph (#3157). The tables are ShownChars.Conjuncts', code point for code point.
  const EXTEND = [[0x0300, 0x034e], [0x0350, 0x036f], [0x093c, 0x093c], [0x0951, 0x0954], [0x09bc, 0x09bc], [0x09fe, 0x09fe],
    [0x0abc, 0x0abc], [0x0b3c, 0x0b3c], [0x0c3c, 0x0c3c], [0x0c55, 0x0c56], [0x0d3b, 0x0d3c], [0x1cd0, 0x1cd2], [0x1cd4, 0x1ce0],
    [0x1ce2, 0x1ce8], [0x1ced, 0x1ced], [0x1cf4, 0x1cf4], [0x1cf8, 0x1cf9], [0x200d, 0x200d], [0xa8e0, 0xa8f1]];
  const LINKERS = new Set([0x094d, 0x09cd, 0x0acd, 0x0b4d, 0x0c4d, 0x0d4d]);
  const CONSONANTS = [[0x0915, 0x0939], [0x0958, 0x095f], [0x0978, 0x097f], [0x0995, 0x09b9], [0x09dc, 0x09df], [0x09f0, 0x09f1],
    [0x0a95, 0x0ab9], [0x0af9, 0x0af9], [0x0b15, 0x0b39], [0x0b5c, 0x0b5f], [0x0b71, 0x0b71], [0x0c15, 0x0c39], [0x0c58, 0x0c5a],
    [0x0d15, 0x0d3a]];
  const holds = (table, c) => table.some(([lo, hi]) => c >= lo && c <= hi);
  const joinsConjunct = (t, at) => {
    if (at < 1 || at >= t.length) return false;
    const next = t.codePointAt(at);
    if (holds(EXTEND, next)) return true;
    if (!holds(CONSONANTS, next)) return false;
    let linked = false;
    for (let i = at; i > 0;) {
      // The code point before i: a surrogate pair is one.
      i -= i > 1 && /[\udc00-\udfff]/.test(t[i - 1]) && /[\ud800-\udbff]/.test(t[i - 2]) ? 2 : 1;
      const c = t.codePointAt(i);
      if (LINKERS.has(c)) linked = true;
      else if (!holds(EXTEND, c)) return linked && holds(CONSONANTS, c);
    }
    return false;
  };
  const segments = (t) => {
    const out = [];
    for (const { segment, index } of graphemes.segment(t)) {
      const last = out[out.length - 1];
      if (last && joinsConjunct(t, index)) last.segment += segment;
      else out.push({ segment, index });
    }
    return out;
  };
  const clusterBox = (rects, start, end) => {
    let box = rects[start];
    for (let i = start + 1; i < end; i++) {
      const r = rects[i];
      if (!r) continue;
      if (!box) { box = r; continue; }
      const left = Math.min(box.left, r.left);
      const right = Math.max(box.right, r.right);
      const top = Math.min(box.top, r.top);
      const bottom = Math.max(box.bottom, r.bottom);
      box = { left, right, top, bottom, width: right - left, height: bottom - top };
    }
    return box;
  };
  // A `::first-letter` text-transform (HA's logbook: `.primary-text:first-letter { text-transform: capitalize }` draws
  // a raw state "off" as "Off"): the letter as drawn. It belongs to the text's block container (its first ancestor
  // that isn't inline; a flex item such as that span is blockified) and reaches only the text its first letter is in.
  const BLOCK_CONTAINERS = new Set(['block', 'inline-block', 'list-item', 'flow-root', 'table-cell', 'table-caption']);
  const firstLetter = (n, box) => {
    let e = box;
    while (e && e.nodeType === 1 && ['inline', 'contents'].includes(getComputedStyle(e).display)) e = e.parentElement;
    if (!e || e.nodeType !== 1 || !BLOCK_CONTAINERS.has(getComputedStyle(e).display)) return null;
    const how = getComputedStyle(e, '::first-letter').textTransform;
    if (how !== 'uppercase' && how !== 'lowercase' && how !== 'capitalize') return null;
    const walker = document.createTreeWalker(e, NodeFilter.SHOW_TEXT);
    for (let t = walker.nextNode(); t; t = walker.nextNode()) {
      if (/\S/.test(t.textContent)) return t === n ? how : null;
    }
    return null;
  };
  const transformFirstLetter = (t, how) => how ? t.replace(/[\p{L}\p{N}]/u, (c) => how === 'lowercase' ? c.toLowerCase() : c.toUpperCase()) : t;

  const texts = [];
  // The parts of characters the clip cuts that no run reads (`read`'s `peek`): boxes only, CSS px in the viewport.
  const textMasks = [];
  const onText = (n) => {
    const raw = n.textContent;
    const text = raw.replace(/\s+/g, ' ').trim();
    // A text node straight in a shadow root (a Lit template that is only text, as hui-timestamp-display draws "In 3
    // hours") has no parent element: its box is the shadow root's host.
    const box = n.assignedSlot || n.parentElement || (n.parentNode && n.parentNode.host);
    if (!text || !box) return;
    const whole = document.createRange();
    whole.selectNodeContents(n);
    const wr = whole.getBoundingClientRect();
    if (wr.width <= 0 || wr.height <= 0) return;
    // The card a text sits in: the cell that holds it, else where it starts. A long text cut by an ellipsis runs far
    // past its card, so the middle of its whole range can lie outside it.
    const first = [...whole.getClientRects()].find((r) => r.width > 0 && r.height > 0) || wr;
    const owned = ownerSlot(box);
    // A dialog's, toast's or pop-up's texts are the ones inside it: a card's text under its scrim or toast bar isn't theirs wherever it lies.
    // View chrome outside any card slot (such as `.sidebar-tabs` behind a sticky `hui-view-footer`) belongs to no slot either.
    let inSidebarTabs = false;
    for (let cur = box; cur && cur.nodeType === 1; cur = up(cur)) {
      if (cur.classList && cur.classList.contains('sidebar-tabs')) { inSidebarTabs = true; break; }
    }
    const slot = owned >= 0 || dialogMode || toastMode || popUpMode || inSidebarTabs ? owned : slotOf({ left: first.left, top: first.top, width: Math.min(first.width, 2), height: first.height });
    if (slot < 0 || !visible(box)) return;
    const st = getComputedStyle(box);
    // Every clipping ancestor up to the card (flat tree): the shown area is their padding boxes' intersection. The
    // text's own block cuts at its content box when it has text-overflow: ellipsis; one with -webkit-line-clamp keeps
    // that many lines. text-overflow works on a block's own line boxes only: on the block the text's line sits in
    // (its first ancestor that isn't inline or `display: contents`), and only when that is a block container. A flex
    // or grid container has no lines of its own (its text is an anonymous flex item), so HA's `.footer` that is a
    // flex box with text-overflow shows no "…" in Gecko or Blink, and a text in a block inside the cutting box isn't
    // on that box's lines either: it is only clipped.
    // On the dashboard a text is read up to its card and no further, as Vitro's dump reads it (SlotClip: the
    // window's edge isn't a clip there). A layout-card in the canvas's last column keeps a tile's name past the 1080 CSS
    // px the page is wide, where both screenshots cut it at the screen but both dumps read it whole (`w150/
    // t-layout-removed-to-added`, `layout-card`, `x-layout-card-tile-plain-glass`). The probe once stopped at the
    // viewport on the belief that Vitro's dump did, and the two lanes met in batch 6 (docs/research/vitro-device-parity.md).
    // More Info owns the whole sheet. A group member's nested ha-card is inside its scroller,
    // so follow the slots up to the dialog and intersect those clips with the visible screen (#2231). A pop-up scrolls
    // its cards the same way: what is past its bottom edge isn't read, as in Vitro's dump (#3362).
    // The Media page's albums are cards in its list, under which its player's bar lies: they too are read as the
    // page's clips leave them, up to the page.
    const mediaPage = panelMode && opts.panelInfo?.el?.localName === 'ha-panel-media-browser' && opts.panelInfo.el;
    const sheet = popUpMode ? opts.popUpInfo?.el : (opts?.moreInfo && opts.dialog?.el) || mediaPage;
    const energyPanel = panelMode && opts.panelInfo?.el?.localName === 'ha-panel-energy';
    const clip = sheet || energyPanel ? { l: 0, t: 0, r: innerWidth, b: innerHeight } : { l: -1e9, t: -1e9, r: 1e9, b: 1e9 };
    let ell = null;
    let clamp = 0;
    let clampEll = null;
    let block = null;
    let clampBlocked = false;
    const topLayer = (el) => { try { return el.matches(':popover-open') || el.matches(':modal'); } catch { return false; } };
    // Walk out to the outermost ha-card when not in a sheet/pop-up so a nested ha-card (such as hui-error-card inside
    // hui-picture-elements-card's overflow:hidden ha-card) is still clipped by the enclosing card without escaping into
    // the view scroll container.
    let outerCard = null;
    if (!sheet) {
      for (let p = box; p && p.nodeType === 1; p = up(p)) {
        const ps = getComputedStyle(p);
        if (p.localName === 'ha-card') outerCard = p;
        if (topLayer(p) || ps.position === 'fixed') break;
      }
    }
    for (let e = box; e && e.nodeType === 1; e = up(e)) {
      const es = getComputedStyle(e);
      const lc = parseInt(es.webkitLineClamp || es.getPropertyValue('-webkit-line-clamp'), 10);
      const own = !block && es.display !== 'inline' && es.display !== 'contents';
      if (own) block = e;
      if (lc > 0 && !clamp && !clampBlocked) {
        clamp = lc;
        // A clamped block draws its ellipsis whatever its text-overflow says: at its own content edge.
        const cr = e.getBoundingClientRect();
        clampEll = {
          right: cr.right - px(es.borderRightWidth) - px(es.paddingRight), left: cr.left + px(es.borderLeftWidth) + px(es.paddingLeft),
          width: ellipsisWidth(es), slack: 0, rtl: es.direction === 'rtl',
        };
      }
      // CSS -webkit-line-clamp only clamps lines in the same block formatting context; it does not descend across
      // flex, grid, table, or inline-block containers (such as <ha-alert>'s shadow .issue-type/.content inside .description).
      if (/(flex|grid|table|inline-block)/.test(es.display)) clampBlocked = true;
      // `overflow` doesn't apply to a non-replaced inline box, nor to one with no box (`display: contents`): HA's
      // `#states > div > * { overflow: clip visible }` clips a block row host (the number rows') at its padding box,
      // and clips nothing on an inline one (`hui-sensor-entity-row`, the script, scene, lock and select rows, which
      // have no `:host { display }`), whose state and button run on past the card's padding: GeckoView draws "Unavailable"
      // and "Activate" whole there, where a clip at that edge would read "Unavaila" and "Activa".
      const c = clipOverflow(clip, e, es);
      if (c) {
        const lines = !/(flex|grid)$/.test(es.display) && (!/-webkit-(inline-)?box$/.test(es.display) || lc > 0);
        if (own && lines && es.textOverflow === 'ellipsis' && es.overflowX !== 'visible') {
          // A box that can scroll sideways cuts only past one device pixel (TextOverflow.cpp's scroll snapping
          // allowance); `hidden` and `clip` can't scroll, so any overflow cuts there.
          const scrolls = es.overflowX === 'auto' || es.overflowX === 'scroll';
          // The "…" goes at the line's end: its right edge, or its left in a right-to-left block (`direction: rtl`, as
          // HA sets on a right-to-left language's page), where GeckoView cuts the leftmost characters (#3056).
          ell = {
            right: c.r - px(es.paddingRight), left: c.l + px(es.paddingLeft), width: ellipsisWidth(es),
            slack: scrolls ? Math.round(60 / (window.devicePixelRatio || 1)) : 0, rtl: es.direction === 'rtl',
          };
        }
      }
      if ((sheet ? e === sheet : e === outerCard) || topLayer(e) || es.position === 'fixed') break;
    }
    // A 0 px wide or tall clip hides every glyph and any ellipsis: nothing of the text shows in the picture (#4206).
    if (clip.r <= clip.l || clip.b <= clip.t) return;
    // How near the clip's edge, in device px, a character's middle is on the edge, inside or out (#3079): the engines
    // place a glyph a few hundredths of a px apart (Bubble's "Kitchen Pendant": its "d" at 111.024 device px on HA's
    // page, 110.963 in Vitro, against a scroll port's edge at 111.0), so such a character reads either way. The same
    // half px as Vitro's dump (ShownChars.EDGE); the report compares them (ParityGates.sameButEdge).
    const EDGE = 0.5;
    // A run's `inner` and `outer`, its characters read EDGE device px inside and outside the clip's edges, when one sits
    // that near an edge; nothing when none does, or when the probe's own read of the clip isn't the run's text.
    const edgeRun = (e, out) => {
      const one = (t) => t.replace(/\s+/g, ' ').trim();
      if (!e || one(e.at) !== one(out) || (e.inner === e.at && e.outer === e.at)) return {};
      return { inner: e.inner, outer: e.outer };
    };
    // The `::first-letter` text-transform of this text's block, when its first letter is in this node (`firstLetter`).
    const letter = firstLetter(n, box);
    // What the reader sees of [nodes], the text nodes of one line, as one run: every character's place and what Gecko's
    // TextOverflow keeps of it. Gecko cuts a line as a whole, over every text node on it, so a cut that falls in a
    // later node takes that node's characters and puts its "…" after the last one kept, wherever it is.
    const read = (nodes) => {
      const whole = nodes.map((nd) => nd.textContent).join('');
      const rects = [];
      const range = document.createRange();
      for (const nd of nodes) {
        const rawNd = nd.textContent;
        for (let i = 0; i < rawNd.length; i++) {
          range.setStart(nd, i);
          range.setEnd(nd, i + 1);
          const rs = range.getClientRects();
          const r = rs.length ? rs[0] : null;
          rects.push(r && r.width + r.height > 0 ? r : null);
        }
      }
      // Each character as drawn: its `text-transform` and its `::first-letter` one (`letter`), by where it sits in the
      // whole text, not in what shows of it. A "kitchen" that capitalize draws "Kitchen", scrolled past its "K", shows
      // "itchen", where capitalizing what shows read "Itchen" (#3089). By code point: a letter past U+FFFF takes two
      // UTF-16 units, the first drawing it and the second nothing. Upper and lower case come from the whole text, each code
      // point taking as many of its characters as it takes alone (casing with no locale changes no code point's length
      // by its context), so a Greek word's last sigma stays "ς" next to an "İ" that lowercases to two ("ß" to "SS").
      const tt = st.textTransform;
      const cps = [];
      for (let i = 0; i < whole.length;) {
        const cp = String.fromCodePoint(whole.codePointAt(i));
        cps.push([i, cp]);
        i += cp.length;
      }
      const drawn = rects.map(() => '');
      const cases = tt === 'uppercase' ? (t) => t.toUpperCase() : tt === 'lowercase' ? (t) => t.toLowerCase() : null;
      if (cases) {
        const cased = cases(whole);
        let j = 0;
        for (const [i, cp] of cps) {
          const n = cases(cp).length;
          drawn[i] = cased.slice(j, j + n);
          j += n;
        }
      } else {
        for (const [i, cp] of cps) drawn[i] = tt === 'capitalize' && /\S/.test(cp) && (i === 0 || /\s/.test(whole[i - 1])) ? cp.toUpperCase() : cp;
      }
      const first = letter ? cps.find(([, cp]) => /[\p{L}\p{N}]/u.test(cp)) : null;
      if (first) drawn[first[0]] = letter === 'lowercase' ? first[1].toLowerCase() : first[1].toUpperCase();
      const lineTops = [];
      const lineOf = (r) => {
        let k = lineTops.findIndex((t) => Math.abs(t - r.top) < r.height / 2);
        if (k < 0) { lineTops.push(r.top); k = lineTops.length - 1; }
        return k;
      };
      const chars = [];
      for (const { segment, index } of segments(whole)) {
        const end = index + segment.length;
        const r = clusterBox(rects, index, end);
        chars.push({ ch: segment, drawn: segment.length === 1 ? drawn[index] : drawn.slice(index, end).join(''), r, line: r ? lineOf(r) : -1 });
      }
      const order = lineTops.map((t, k) => [t, k]).sort((a, b) => a[0] - b[0]).map((x) => x[1]);
      const rank = new Map(order.map((k, i) => [k, i]));
      for (const c of chars) c.line = c.line < 0 ? -1 : rank.get(c.line);
      // A character is shown when its middle is inside the clip: a glyph's box can overhang its advance (the "T" of
      // "Thursday" pokes left of the edge it starts on) without being cut.
      const shown = (r) => (r.left + r.right) / 2 >= clip.l && (r.left + r.right) / 2 <= clip.r && (r.top + r.bottom) / 2 >= clip.t && (r.top + r.bottom) / 2 <= clip.b;
      let ellipsized = false;
      const keep = chars.map((c) => !!(c.r && shown(c.r)));
      // Whitespace between kept characters reads as a space.
      for (let i = 0; i < chars.length; i++) if (!chars[i].r && /\s/.test(chars[i].ch)) keep[i] = null;
      const linesShown = [...new Set(chars.filter((c, i) => keep[i] && c.line >= 0).map((c) => c.line))].sort((a, b) => a - b);
      let cutLine = -1;
      // The lines an ellipsis cuts (`ell` below).
      const cutLines = new Set();
      // Clamped: the lines past the clamp are cut whether or not the box's height already hides them.
      const linesAll = [...new Set(chars.filter((c) => c.line >= 0).map((c) => c.line))].sort((a, b) => a - b);
      if (clamp && linesAll.length > clamp) {
        cutLine = linesAll[clamp - 1];
        chars.forEach((c, i) => { if (c.line > cutLine) keep[i] = false; });
      }
      // The characters the clip drops (their middle is past it), for `peek` below.
      const clipped = chars.map((c) => !!(c.r && !shown(c.r)));
      // The characters an ellipsis leaves undrawn on a line the clip shows only a sliver of (below).
      const unseen = chars.map(() => false);
      // A clamped block with no text-overflow of its own still cuts its last line for the ellipsis.
      if (!ell && cutLine >= 0 && clampEll) ell = clampEll;
      if (ell) {
        // Gecko's TextOverflow, in app units with no slack: a line whose text ends past the content edge by a single
        // app unit is cut ("Bins go out tonight" at 176.025 px in a 176 px box), and it keeps each character whose
        // right edge is at or before (edge - "…"), the clusters MeasureCharClippedText fits; the rest go, and the line
        // shows an ellipsis even when every character it keeps already fit. A right-to-left line ends at its left edge,
        // and the same holds mirrored: each character whose left edge is at or after (edge + "…") stays. Read at the
        // right edge, a right-to-left line was never cut: "Turbo 2 מהירות גבוהה" read "Turbo 2 מהירו", with no "…",
        // the characters under GeckoView's "…" and none of it (#3056).
        const edge = au(ell.rtl ? ell.left : ell.right);
        const limit = ell.rtl ? edge + au(ell.width) : edge - au(ell.width);
        const past = (r) => (ell.rtl ? au(r.left) < edge - ell.slack : au(r.right) > edge + ell.slack);
        const fits = (r) => (ell.rtl ? au(r.left) >= limit : au(r.right) <= limit);
        for (const line of linesShown) {
          const on = chars.map((c, i) => [c, i]).filter(([c]) => c.line === line);
          const over = on.some(([c]) => c.r && past(c.r)) || line === cutLine;
          if (!over) continue;
          // Not even one character fits before the ellipsis: GeckoView then draws no lone "…" but the text itself,
          // clipped at the padding box (a narrow entities row's "Ru" of "Rumpus Room"), which is what `shown` kept.
          // Blink draws the "…"; the device run's web side is GeckoView. A clamped line keeps its cut either way.
          if (line !== cutLine && !on.some(([c, i]) => keep[i] && c.r && !/\s/.test(c.ch) && fits(c.r))) continue;
          for (const [c, i] of on) if (keep[i] && c.r && !fits(c.r)) keep[i] = false;
          ellipsized = true;
          cutLines.add(line);
          chars[on[on.length - 1][1]].ellipsisAfter = true;
        }
        // A line the clip shows only a sliver of (no character's middle inside it) is cut all the same: its characters
        // past the "…" aren't drawn, so nothing of them shows; unless none fits before the "…", when GeckoView draws
        // the text clipped (as above).
        for (const line of linesAll) {
          if (linesShown.includes(line)) continue;
          const on = chars.map((c, i) => [c, i]).filter(([c]) => c.line === line);
          const over = on.some(([c]) => c.r && past(c.r)) || line === cutLine;
          if (!over || !on.some(([c]) => c.r && !/\s/.test(c.ch) && fits(c.r))) continue;
          for (const [c, i] of on) if (c.r && !fits(c.r)) unseen[i] = true;
        }
      } else if (cutLine >= 0) {
        ellipsized = true;
      }
      // What the clip lets show of the characters it drops (their middle is past it): a glyph's sliver, such as the top
      // device row of a logbook's last entry, which the card cuts at its bottom edge. The run doesn't read them, yet
      // their ink shows in the capture, and GeckoView draws such a sliver or drops it depending on where its 1024 x 512
      // px picture tiles cut the card on the screen. The report leaves these parts out of the ink and shape gates as it
      // does every text box (`textMasks`), so a card's score doesn't hang on where its screen put it. Not on a line an
      // ellipsis or a line clamp cuts: GeckoView draws none of its characters past the "…", so nothing of them shows,
      // and a mask there would hide what one side draws where the other cut.
      // One box a line: a text cut at both its top and its bottom shows two slivers, and one box around both would
      // cover whatever lies between them.
      const peeks = new Map();
      chars.forEach((c, i) => {
        if (!clipped[i] || unseen[i] || /\s/.test(c.ch) || cutLines.has(c.line) || (cutLine >= 0 && c.line >= cutLine)) return;
        const l = Math.max(c.r.left, clip.l); const t = Math.max(c.r.top, clip.t);
        const r = Math.min(c.r.right, clip.r); const b = Math.min(c.r.bottom, clip.b);
        if (r <= l || b <= t) return;
        const p = peeks.get(c.line);
        peeks.set(c.line, p ? { l: Math.min(p.l, l), t: Math.min(p.t, t), r: Math.max(p.r, r), b: Math.max(p.b, b) } : { l, t, r, b });
      });
      const peek = [...peeks.values()];
      // Under a negative letter-spacing each character's box is its advance less the spacing, so the last one ends short
      // of the glyph it holds: Gecko's range for the "4" of "21.4" at -0.02em stops 1.1 px before the digit's own edge, and
      // the run's ink, measured inside this box, lost its last column or two (markdown-cardmod's text width +3.9%, the
      // ink of a run the box cut). The box takes the spacing back, so it holds what the run draws.
      const overhang = Math.max(0, -(parseFloat(st.letterSpacing) || 0));
      let out = '';
      let bx = null;
      let lastLine = -1;
      // Like VitroDump.Lines, count lines with visible text. A space before a
      // wrapped word can have its own rect on the preceding line (#3420).
      const drawnLines = new Set(cutLines);
      const lastKeptOnLine = new Map();
      chars.forEach((c, i) => { if (keep[i] === true && c.line >= 0) lastKeptOnLine.set(c.line, i); });
      chars.forEach((c, i) => {
        if (keep[i] === true) {
          if (c.line !== lastLine && lastLine >= 0) out += ' ';
          lastLine = c.line;
          out += c.drawn;
          if (!/\s/.test(c.ch)) {
            drawnLines.add(c.line);
            const r = c.r;
            bx = bx ? { l: Math.min(bx.l, r.left), t: Math.min(bx.t, r.top), r: Math.max(bx.r, r.right + overhang), b: Math.max(bx.b, r.bottom) } : { l: r.left, t: r.top, r: r.right + overhang, b: r.bottom };
          }
          if (lastKeptOnLine.get(c.line) === i && chars.some((x) => x.line === c.line && x.ellipsisAfter)) {
            // The ellipsis comes right after the last character kept, a space included: GeckoView keeps every character
            // that ends before the ellipsis's place, so "Front Door Lock" cut after its space reads "Front Door …" (and
            // Android's ellipsis does the same where the space fits, VitroDump). A collapsed space has no box to keep.
            out = out.replace(/\s+$/, /\s/.test(c.ch) && c.r.width > 0.5 ? ' ' : '') + '…';
            // The ellipsis is drawn right after the last character kept, and it's part of the run as read: its box
            // takes it in, as Vitro's dump does (VitroDump.run), so both sides' ink is measured over the same glyphs.
            // In a left-to-right line it follows the rightmost glyph kept, which isn't the last character kept when
            // the line holds right-to-left text: a Hebrew name in an English dashboard keeps its visual left (#3035).
            const r = c.r;
            const w = ell ? ell.width : ellipsisWidth(st);
            if (ell && ell.rtl) {
              // A right-to-left line's "…" is drawn left of the leftmost character it keeps, which needn't be its last:
              // "עוצמה Turbo 2 גבוהה" keeps "עוצמה" and "rbo 2", and its "…" is drawn where "Tu" was. A space it keeps
              // counts ("מצב " cut after its space): a collapsed one has no width, so it doesn't.
              const kept = chars.filter((x, j) => keep[j] === true && x.line === c.line && x.r && x.r.width > 0).map((x) => x.r.left);
              const left = (kept.length ? Math.min(...kept) : r.left) - w;
              bx = bx ? { l: Math.min(bx.l, left), t: Math.min(bx.t, r.top), r: bx.r, b: Math.max(bx.b, r.bottom) } : { l: left, t: r.top, r: r.right, b: r.bottom };
            } else {
              const ltrEnd = st.direction === 'rtl' ? r.right
                : Math.max(r.right, ...chars.filter((x, k) => keep[k] === true && x.line === c.line && x.r).map((x) => x.r.right));
              const right = ltrEnd + w;
              bx = bx ? { l: Math.min(bx.l, r.left), t: Math.min(bx.t, r.top), r: Math.max(bx.r, right), b: Math.max(bx.b, r.bottom) } : { l: r.left, t: r.top, r: right, b: r.bottom };
            }
          }
        } else if (keep[i] === null && lastLine >= 0) {
          out += ' ';
        }
      });
      if (ellipsized && !out.includes('…')) {
        // A clamped line with 0 px content width draws no visible "…" on either side of the page (#4206).
        if (!ell || ell.right > ell.left) {
          out = out.replace(/\s+$/, '') + '…';
          if (cutLine >= 0) drawnLines.add(cutLine);
          if (!bx && cutLine >= 0) {
            const firstOn = chars.find((c) => c.line === cutLine && c.r);
            if (firstOn) {
              const w = ell ? ell.width : ellipsisWidth(st);
              const l = ell && ell.rtl ? Math.max(clip.l, ell.left) : Math.min(clip.r - w, ell ? ell.right - w : firstOn.r.left);
              bx = { l, t: firstOn.r.top, r: l + w, b: firstOn.r.bottom };
            }
          }
        }
      }
      // The characters read with the clip's edges moved out by `d` CSS px (in, when negative), as
      // `shown` reads them: what shows for sure and what may, half a device px either side (#3079, ShownChars.EDGE in
      // Vitro's dump). Only on a line no ellipsis or clamp cuts, where the clip alone decides. Each line apart, a "\n"
      // between them, as Vitro's dump has it: a line whose only character is on the edge is a line that may show, and
      // the report counts it so (ParityGates.sameButEdge, #3089).
      const spell = (d) => {
        let s2 = '';
        let last = -1;
        for (const c of chars) {
          if (!c.r) { if (/\s/.test(c.ch) && last >= 0) s2 += ' '; continue; }
          const x = (c.r.left + c.r.right) / 2;
          const y = (c.r.top + c.r.bottom) / 2;
          // Moved in, the edges themselves are left out, as in ShownChars.Edges: the band is as wide inside as out.
          const inX = d < 0 ? x > clip.l - d && x < clip.r + d : x >= clip.l - d && x <= clip.r + d;
          const inY = d < 0 ? y > clip.t - d && y < clip.b + d : y >= clip.t - d && y <= clip.b + d;
          if (!(inX && inY)) continue;
          if (c.line !== last && last >= 0) s2 += '\n';
          last = c.line;
          // A collapsed "\n" (or tab) in `white-space: normal` text is drawn as a space, on the line it sits on: only a
          // new line of boxes starts a line here (#3113).
          s2 += /\s/.test(c.ch) ? ' ' : c.drawn;
        }
        return s2.split('\n').map((l) => l.replace(/\s+/g, ' ').trim()).filter(Boolean).join('\n');
      };
      const edge = EDGE / (window.devicePixelRatio || 1);
      const edgeChars = ellipsized || cutLine >= 0 ? null : { at: spell(0), inner: spell(-edge), outer: spell(edge) };
      // Whether something above or below cuts into the one line's glyphs, as a calendar's header does to the days its
      // grid is scrolled behind (#4628), and by how much (CSS px, #4675). A fifth of the font's size at the box's top
      // and bottom holds next to no ink.
      const blank = parseFloat(st.fontSize) / 5;
      const cutTop = bx && drawnLines.size === 1 ? Math.max(0, clip.t - bx.t) : 0;
      const cutBottom = bx && drawnLines.size === 1 ? Math.max(0, bx.b - clip.b) : 0;
      const cut = cutTop > blank || cutBottom > blank;
      return { out, ellipsized, lines: drawnLines.size, bx, peek, edgeChars, cut, cutTop, cutBottom };
    };
    // The text nodes on this node's line in its cutting block: HA's `state-display` joins a tile's state parts with " · "
    // text nodes ("Partly cloudy", " · ", "12.2 °C"), which one `text-overflow: ellipsis` block cuts as one line. Read
    // one by one, the node holding the cut would show its "·" and no "…" where GeckoView draws the "…" and no "·"
    // (the same pixels as Vitro's one text, #1309). A line that isn't cut reads node by node, as before.
    let group = [n];
    if (ell && block && !clamp) {
      const ownBlock = (m) => {
        for (let e = m.assignedSlot || m.parentElement || (m.parentNode && m.parentNode.host); e && e.nodeType === 1; e = up(e)) {
          const d = getComputedStyle(e).display;
          if (d !== 'inline' && d !== 'contents') return e;
        }
        return null;
      };
      const firstRect = (m) => {
        const r = document.createRange();
        r.selectNodeContents(m);
        return [...r.getClientRects()].find((x) => x.width > 0 && x.height > 0) || null;
      };
      const mine = firstRect(n);
      const found = [];
      const collect = (root) => {
        for (const c of root.childNodes) {
          if (c.nodeType === 3) { if (c.textContent.trim()) found.push(c); }
          else if (c.nodeType === 1) {
            if (c.localName === 'style' || c.localName === 'script' || c === meter) continue;
            if (c.shadowRoot) collect(c.shadowRoot);
            collect(c);
          }
        }
      };
      collect(block);
      const mates = found.filter((m) => {
        if (m === n) return true;
        const r = firstRect(m);
        return !!(r && mine && Math.abs(r.top - mine.top) < mine.height / 2 && ownBlock(m) === block);
      });
      if (mates.length > 1) group = mates;
    }
    let res = read(group);
    if (group.length > 1 && !res.ellipsized) { group = [n]; res = read(group); }
    // The line's first node speaks for all of them once the line is cut.
    if (group[0] !== n) return;
    const { out, ellipsized, lines, bx, peek, edgeChars, cut, cutTop, cutBottom } = res;
    for (const p of peek) textMasks.push({ slot, box: { x: p.l, y: p.t, w: p.r - p.l, h: p.b - p.t } });
    const runText = group.length > 1 ? group.map((m) => m.textContent).join('').replace(/\s+/g, ' ').trim() : text;
    const vis = out.replace(/\s+/g, ' ').trim();
    if (!vis) return;
    // A character's rect is the font's content area (Gecko: ceil(ascent) + ceil(descent) device px), which is taller
    // than the line box when `line-height` is well under the font's size (a line box shorter than the font's em:
    // a large clock's digits at `line-height: 0.8`). Vitro's dump reads that text's line box (CssLineBoxSpan), so the
    // box here is cut to it, about the same center: the area above and below belongs to the lines next to it, and reading it
    // takes their glyphs into the run's ink ("08" read 105 device px wide with the date's "Novemb…" tops in its
    // box, and 101 in the line box Vitro reads, the digits themselves).
    // Measured against the font SIZE, not the content area: Gecko's content area on the emulator is ceil(ascent) +
    // ceil(descent), 1.2 em for Roboto, so "more than a tenth taller than the line" held for every `line-height: 1`
    // text (Calendar's "+1", a picture's "Accent", Mushroom's "Away"), which Vitro's dump doesn't cut: the web's box
    // went 1 to 3 px shorter than the one in the green run, over the same pixels, and the weight gate read +9% to +40%
    // (run 46908809976). A normal, 1.2 or 1 line keeps the content area, as before the cut existed.
    let outBox = bx;
    if (bx && lines === 1) {
      const lh = parseFloat(st.lineHeight);
      const fontSize = parseFloat(st.fontSize);
      if (lh > 0 && fontSize > 0 && lh <= 0.9 * fontSize && lh <= 0.9 * (bx.b - bx.t)) {
        const mid = (bx.t + bx.b) / 2;
        outBox = { ...bx, t: mid - lh / 2, b: mid + lh / 2 };
      }
    }
    const painted = paintedColor(box, st.color, bx && { left: bx.l, top: bx.t, right: bx.r, bottom: bx.b });
    texts.push({
      slot, text: transformFirstLetter(transform(runText, st.textTransform), letter), visible: vis, lines, ellipsized,
      box: outBox ? { x: outBox.l, y: outBox.t, w: outBox.r - outBox.l, h: outBox.b - outBox.t } : null,
      size: parseFloat(st.fontSize), weight: +st.fontWeight || 400, color: painted.color, ...(painted.paint !== 'css' ? { paint: painted.paint } : {}), family: st.fontFamily,
      ...edgeRun(edgeChars, out), ...(bx && faded(box, { left: bx.l, top: bx.t, right: bx.r, bottom: bx.b }) ? { faded: true } : {}),
      ...(cut ? { cut: true } : {}), ...(cutTop > 0 ? { cutTop } : {}), ...(cutBottom > 0 ? { cutBottom } : {}),
    });
    holders.push(box);
  };
  const holders = [];
  const walk = (root) => {
    for (const n of root.childNodes) {
      if (n.nodeType === 3) onText(n);
      else if (n.nodeType === 1) {
        if (n.localName === 'style' || n.localName === 'script' || n === meter) continue;
        if (n.shadowRoot) walk(n.shadowRoot);
        walk(n);
      }
    }
  };
  if (slots.length) walk(document.body);
  if (meter) meter.remove();
  // The same text drawn twice on one spot reads once, as the reader sees it: HA's logbook keeps the first day's header
  // in its list and draws a floating copy over it on the card's background (`.floating-date`). A text goes when the
  // element on top at its middle holds the other one (hit-tested down through the shadow roots).
  const hit = (x, y) => {
    let root = document; let e = null;
    for (let k = 0; k < 64; k++) {
      const n = root.elementFromPoint(x, y);
      if (!n || n === e) break;
      e = n;
      if (!n.shadowRoot) break;
      root = n.shadowRoot;
    }
    return e;
  };
  const covered = new Set();
  texts.forEach((a, i) => texts.forEach((b, j) => {
    if (i === j || covered.has(j) || a.slot !== b.slot || a.visible !== b.visible || !a.box || !b.box) return;
    if (a.box.x >= b.box.x + b.box.w || b.box.x >= a.box.x + a.box.w || a.box.y >= b.box.y + b.box.h || b.box.y >= a.box.y + a.box.h) return;
    for (let h = hit(a.box.x + a.box.w / 2, a.box.y + a.box.h / 2); h; h = up(h)) {
      if (h === holders[j]) { covered.add(i); return; }
      if (h === holders[i]) return;
    }
  }));
  for (let i = texts.length - 1; i >= 0; i--) if (covered.has(i)) { texts.splice(i, 1); holders.splice(i, 1); }
  // Text that's there but can't be seen (HiddenText.kt has the same rule for Vitro): its whole box is inside one opaque
  // rounded shape drawn above it, as the last week's numbers are under the Calendar page's floating button. In part, or
  // under anything see-through, it's judged like any other.
  const solidOver = (e, stop, b) => {
    const st = getComputedStyle(e);
    if (rgba(st.backgroundColor)?.a !== 1) return false;
    // One plain box, filled to its edges: a line of text broken in two, a table's part, a fill that stops at the
    // padding, a cut-out or another corner shape can leave the text in sight.
    if (st.backgroundClip !== 'border-box' || (st.clip || 'auto') !== 'auto' || st.display.startsWith('table')) return false;
    if ((st.cornerShape || 'round') !== 'round' || e.getClientRects().length !== 1) return false;
    const r = e.getBoundingClientRect();
    if (b.x < r.left || b.y < r.top || b.x + b.w > r.right || b.y + b.h > r.bottom) return false;
    const radii = [st.borderTopLeftRadius, st.borderTopRightRadius, st.borderBottomLeftRadius, st.borderBottomRightRadius];
    if (radii.some((v) => !/^[\d.]+px$/.test(v))) return false;
    const k = Math.min(Math.max(...radii.map(parseFloat)), r.width / 2, r.height / 2);
    for (const x of [b.x, b.x + b.w]) for (const y of [b.y, b.y + b.h]) {
      const dx = Math.max(r.left + k - x, x - (r.right - k), 0);
      const dy = Math.max(r.top + k - y, y - (r.bottom - k), 0);
      if (Math.hypot(dx, dy) > k) return false;
    }
    for (let p = e; p && !stop.has(p); p = up(p)) {
      if (p.nodeType !== 1) continue;
      const s = getComputedStyle(p);
      if (s.opacity !== '1' || s.transform !== 'none' || s.filter !== 'none' || s.mixBlendMode !== 'normal') return false;
      if ([s.rotate, s.scale, s.translate, s.offsetPath].some((v) => (v || 'none') !== 'none')) return false;
      if ((s.maskImage || 'none') !== 'none' || (s.clipPath || 'none') !== 'none') return false;
    }
    return true;
  };
  texts.forEach((t, i) => {
    const b = t.box;
    if (!b) return;
    const own = new Set();
    for (let e = holders[i]; e; e = up(e)) own.add(e);
    // What lies on top at the middle and at each corner, up to where it and the text part ways.
    let over = null;
    for (const [x, y] of [[0.5, 0.5], [0.02, 0.02], [0.98, 0.02], [0.02, 0.98], [0.98, 0.98]]) {
      const here = [];
      for (let e = hit(b.x + b.w * x, b.y + b.h * y); e && !own.has(e); e = up(e)) if (e.nodeType === 1) here.push(e);
      over = over ? over.filter((e) => here.includes(e)) : here;
      if (!over.length) return;
    }
    if (over.some((e) => solidOver(e, own, b))) t.covered = true;
  });
  // Whether HA's number formatters agree with its own locale. HA builds them asynchronously each time its locale
  // changes (its profile's language and number format arrive after the page starts), from the locale at that moment,
  // and a page can keep formatters built for the locale before (CI: "3.4 °C" in a German profile whose other texts
  // were German). A made-up sensor's 1234.5 W formatted by HA, against the same number formatted as that locale says
  // (HA's numberFormatToLocale): 1 while they differ.
  let formatsPending = 0;
  const formatLocale = hass?.locale ? { language: hass.locale.language, number_format: hass.locale.number_format } : null;
  try {
    const loc = hass?.locale;
    if (loc && typeof hass.formatEntityState === 'function' && loc.number_format !== 'none') {
      const byFormat = { comma_decimal: ['en-US', 'en'], decimal_comma: ['de', 'es', 'it'], space_comma: ['fr', 'sv', 'cs'], quote_decimal: ['de-CH'], system: undefined };
      const want = new Intl.NumberFormat(loc.number_format in byFormat ? byFormat[loc.number_format] : loc.language, { minimumFractionDigits: 1, maximumFractionDigits: 1 }).format(1234.5);
      const got = String(hass.formatEntityState({ entity_id: 'sensor.gw_format_probe', state: '1234.5', attributes: { unit_of_measurement: 'W' }, last_changed: '', last_updated: '', context: { id: '' } }));
      if (!got.includes(want)) formatsPending = 1;
      if (formatLocale) formatLocale.sample = got;
      // Whether HA formats through formatjs's Intl.NumberFormat polyfill (it does on Gecko), which formats a language
      // whose data hasn't loaded in its default English (content.js's gw_lang).
      if (formatLocale) formatLocale.polyfilled = !!Intl.NumberFormat.polyfilled;
    }
  } catch (e) { /* no formatters yet: HA isn't up */ }
  // `waiting`: HA holds back a chart's changes while it's off the screen (ha-chart-base's `_deferUpdate`), so it stands as
  // nobody will see it: once scrolled to, it's drawn anew ([chartsInView]).
  // A chart's own texts (axis numbers, "No data"), which no DOM node holds (#3528): zrender's display list has every text
  // ECharts draws, one element a line, and leaves out the labels it hides. Boxes in CSS px in the viewport.
  const chartTexts = (chart, at) => {
    if (typeof chart?.getZr !== 'function' || chart.isDisposed?.()) return null;
    const out = [];
    const pen = document.createElement('canvas').getContext('2d');
    for (const el of chart.getZr().storage.getDisplayList(false)) {
      const s = el.style;
      // A halo is the same text again, only its border.
      if (el.type !== 'tspan' || el.ignore || el.invisible || !s?.text || !s.fill || s.fill === 'none' || s.opacity === 0) continue;
      // Its own anchor and words: the element's box is its whole block's for a wrapped line, and holds the outline.
      pen.font = s.font;
      const w = pen.measureText(s.text).width;
      const align = s.textAlign === 'center' || s.textAlign === 'middle' ? 'center' : s.textAlign === 'right' || s.textAlign === 'end' ? 'right' : 'left';
      const left = align === 'center' ? s.x - w / 2 : align === 'right' ? s.x - w : s.x;
      const b = el.getBoundingRect();
      const m = el.transform || [1, 0, 0, 1, 0, 0];
      const turned = Math.abs(m[1]) > 1e-3 || Math.abs(m[2]) > 1e-3;
      out.push({
        text: String(s.text), x: at.x + m[0] * left + m[4], w: m[0] * w, cy: at.y + m[3] * (s.textBaseline === 'middle' ? s.y : b.y + b.height / 2) + m[5],
        align, font: s.font, baseline: s.textBaseline, color: String(s.fill), ...(turned ? { turned } : {}),
      });
    }
    return out;
  };
  // Each ECharts canvas: its box (CSS px in the viewport), the bitmap zrender gave it (`canvas.width`/`height`, device
  // px) and the section it is in, so a chart's own placement and scale can be read next to Vitro's (#1306).
  const charts = [];
  const chartElements = [];
  for (const e of all) {
    if (e.localName !== 'ha-chart-base' || !e.shadowRoot) continue;
    let si = -1;
    for (let p = e; p; p = up(p)) {
      if (p.localName === 'hui-grid-section') { si = sections.indexOf(p); break; }
    }
    for (const c of e.shadowRoot.querySelectorAll('canvas')) {
      const r = c.getBoundingClientRect();
      if (r.width < 1 || r.height < 1) continue;
      const waiting = !!(e._pendingUpdate || e._pendingSetup);
      charts.push({ section: si, x: r.x, y: r.y, w: r.width, h: r.height, bw: c.width, bh: c.height, texts: chartTexts(e.chart, r), ...(waiting ? { waiting } : {}) });
      chartElements.push(e);
    }
  }
  if (typeof window !== 'undefined') window.__gwCharts = { elements: chartElements, texts: chartTexts };
  // Each calendar card's month grid (HA's FullCalendar, whose own class names are hashed: HA names its parts with
  // `dayRowClass`, `dayCellTopClass` and `moreLinkClass`), so where its weeks and "+N" links land can be read next to
  // Vitro's: each week row's box and the bottom of its tallest day top (CSS px in the viewport), each day's events box,
  // each event's and each "+N" link's box, with their week, and every scrolling box in the calendar with its scroll
  // (`scrollTop`, `scrollHeight`, `clientHeight`).
  // FullCalendar sizes the weeks of a fixed-height grid itself, unevenly by fractions of a px, and starts a grid that
  // scrolls at a week of its choosing: neither follows from the card's config alone.
  const calendars = [];
  for (const e of all) {
    if (e.localName !== 'ha-full-calendar' || !e.shadowRoot) continue;
    let si = -1;
    for (let p = e; p; p = up(p)) {
      if (p.localName === 'hui-grid-section') { si = sections.indexOf(p); break; }
    }
    const inside = [];
    const walk = (r) => r.querySelectorAll('*').forEach((x) => { inside.push(x); if (x.shadowRoot) walk(x.shadowRoot); });
    walk(e.shadowRoot);
    const box = (x) => { const r = x.getBoundingClientRect(); return { x: r.x, y: r.y, w: r.width, h: r.height }; };
    const rowEls = inside.filter((x) => x.classList && x.classList.contains('ha-fc-day-row'));
    const rows = rowEls.map((row) => {
      let dayTop = null;
      for (const t of row.querySelectorAll('.ha-fc-day-top')) {
        const b = t.getBoundingClientRect();
        if (b.height > 0) dayTop = Math.max(dayTop ?? -Infinity, b.bottom);
      }
      return { ...box(row), dayTop };
    });
    const links = inside.filter((x) => x.classList && x.classList.contains('ha-fc-more-link')).map((l) => ({
      ...box(l), row: rowEls.findIndex((row) => row.contains(l)), text: (l.textContent || '').replace(/\s+/g, ' ').trim(),
    }));
    // Each day's events box (`dayCellInnerClass`), and each event in it (`eventClass`): FullCalendar places the "+N" link
    // under the events it measures, so a link's place is read against theirs.
    const days = inside.filter((x) => x.classList && x.classList.contains('ha-fc-day-events')).map((x) => ({
      ...box(x), row: rowEls.findIndex((row) => row.contains(x)),
    }));
    const events = inside.filter((x) => x.classList && x.classList.contains('ha-fc-event')).map((x) => ({
      ...box(x), row: rowEls.findIndex((row) => row.contains(x)), dot: x.classList.contains('ha-fc-dot-event'),
    })).filter((x) => x.w > 0 && x.h > 0);
    const scrollers = inside.filter((x) => x.scrollHeight > x.clientHeight + 1 && /(auto|scroll)/.test(getComputedStyle(x).overflowY))
      .map((x) => ({ ...box(x), top: x.scrollTop, height: x.scrollHeight, client: x.clientHeight }));
    calendars.push({ section: si, ...box(e), rows, days, events, links, scrollers });
  }
  // HA's marquees (`ha-marquee-text`): what each measured as its overflow when it was set up (`measured`, HA's
  // `_maxOffset`), what its text overflows now, and where it stands (CSS px). The parity extension holds each at 0
  // (content.js holdMarquee); a `measured` past `overflow` is a marquee set up while its card was narrower, which would
  // scroll a text that fits ("The French clock's date line" in docs/research/vitro-device-parity.md).
  const marquees = all.filter((e) => e.localName === 'ha-marquee-text').map((e) => {
    const span = e.shadowRoot && e.shadowRoot.querySelector('.marquee-text');
    const box = e.shadowRoot && e.shadowRoot.querySelector('.marquee-container');
    const r = e.getBoundingClientRect();
    return {
      x: r.x, y: r.y, w: r.width, text: (e.textContent || '').replace(/\s+/g, ' ').trim(),
      measured: typeof e._maxOffset === 'number' ? e._maxOffset : null,
      overflow: span && box ? Math.max(0, span.offsetWidth - box.offsetWidth) : null,
      position: typeof e._position === 'number' ? e._position : null,
      // Whether the parity extension's hold took (content.js holdMarquee): false on a frontend whose marquee lost `_animate`.
      held: e.__gwHeld === true,
    };
  });
  // Named chrome regions for panel, picker and bottom-sheet surfaces (#2122): live DOM boxes in CSS px so the device
  // comparator can judge chrome position/size and direct interior colour without hardcoded coordinates.
  const regions = [];
  const addReg = (name, r, color = false) => {
    if (!r || !(r.width > 0 && r.height > 0)) return;
    regions.push({ name, box: { x: r.x ?? r.left, y: r.y ?? r.top, w: r.width, h: r.height }, color: !!color });
  };
  const findIn = (root, name) => {
    if (!root) return null;
    for (const e of root.querySelectorAll('*')) {
      if (e.localName === name) return e;
      if (e.shadowRoot) { const f = findIn(e.shadowRoot, name); if (f) return f; }
    }
    return null;
  };
  const findAllIn = (root, name, out = []) => {
    if (!root) return out;
    for (const e of root.querySelectorAll('*')) {
      if (e.localName === name) out.push(e);
      if (e.shadowRoot) findAllIn(e.shadowRoot, name, out);
    }
    return out;
  };
  const findVisibleSelIn = (root, sel) => {
    if (!root) return null;
    for (const d of root.querySelectorAll(sel)) {
      const r = d.getBoundingClientRect();
      if (r.width > 0 && r.height > 0 && visible(d)) return d;
    }
    for (const e of root.querySelectorAll('*')) {
      if (e.shadowRoot) { const f = findVisibleSelIn(e.shadowRoot, sel); if (f) return f; }
    }
    return null;
  };
  const handleRectOf = (bs) => {
    const h = bs && bs.shadowRoot && bs.shadowRoot.querySelector('.handle');
    if (!h) return null;
    const hr = h.getBoundingClientRect();
    if (!(hr.width > 0 && hr.height > 0)) return null;
    const ps = getComputedStyle(h, '::after');
    const w = parseFloat(ps.width) || 0;
    const ht = parseFloat(ps.height) || 0;
    if (!(w > 0 && ht > 0)) return null;
    return { x: hr.left + (hr.width - w) / 2, y: hr.top + (hr.height - ht) / 2, width: w, height: ht };
  };
  if (panelMode && !chromeMode && opts.panelInfo && opts.panelInfo.el) {
    const pe = opts.panelInfo.el;
    if (opts.panelInfo.pickerOpen && opts.panelInfo.pickerEl) {
      const gp = opts.panelInfo.pickerEl;
      const bs = findIn(gp.shadowRoot, 'ha-bottom-sheet');
      const pop = !bs && findIn(gp.shadowRoot, 'wa-popover');
      const combo = findIn(gp.shadowRoot, 'ha-picker-combo-box');
      let overlayRect = null;
      if (bs && bs.shadowRoot) {
        const drawer = bs.shadowRoot.querySelector('wa-drawer');
        const body = drawer && drawer.shadowRoot && drawer.shadowRoot.querySelector('[part="body"]');
        if (body) { overlayRect = body.getBoundingClientRect(); addReg('sheet', overlayRect, false); }
        addReg('handle', handleRectOf(bs), true);
      } else if (pop && pop.shadowRoot) {
        const body = pop.shadowRoot.querySelector('[part="body"]');
        if (body) { overlayRect = body.getBoundingClientRect(); addReg('popover', overlayRect, false); }
      }
      if (overlayRect) {
        const insidePicker = (el) => {
          for (let cur = el; cur; cur = up(cur)) if (cur === gp) return true;
          return false;
        };
        for (let i = texts.length - 1; i >= 0; i--) {
          const b = texts[i].box;
          if (!b || insidePicker(holders[i])) continue;
          const cx = b.x + b.w / 2; const cy = b.y + b.h / 2;
          if (cx >= overlayRect.left && cx <= overlayRect.right && cy >= overlayRect.top && cy <= overlayRect.bottom) {
            texts.splice(i, 1); holders.splice(i, 1);
          }
        }
      }
      if (combo && combo.shadowRoot) {
        const search = combo.shadowRoot.querySelector('ha-input-search');
        if (search) {
          const sr = search.getBoundingClientRect();
          const scs = getComputedStyle(search);
          const pl = parseFloat(scs.paddingLeft) || 0;
          const pr = parseFloat(scs.paddingRight) || 0;
          const pt = parseFloat(scs.paddingTop) || 0;
          const pb = parseFloat(scs.paddingBottom) || 0;
          addReg('search', { x: sr.x + pl, y: sr.y + pt, width: Math.max(0, sr.width - pl - pr), height: Math.max(0, sr.height - pt - pb) }, false);
        }
        const chips = combo.shadowRoot.querySelector('.sections');
        if (chips) {
          const cr = chips.getBoundingClientRect();
          const pb = parseFloat(getComputedStyle(chips).paddingBottom) || 0;
          addReg('chips', { x: cr.x, y: cr.y, width: cr.width, height: Math.max(0, cr.height - pb) }, false);
        }
        const rows = findAllIn(combo.shadowRoot, 'ha-combo-box-item')
          .filter((el) => { const r = el.getBoundingClientRect(); return r.width > 0 && r.height > 0 && visible(el); })
          .sort((a, b) => a.getBoundingClientRect().top - b.getBoundingClientRect().top);
        const emitRow = (prefix, item) => {
          if (!item) return;
          addReg(prefix, item.getBoundingClientRect(), false);
          const icon = item.querySelector('[slot="start"]:not(ha-tree-indicator)');
          if (icon) addReg(`${prefix}-icon`, icon.getBoundingClientRect(), false);
          const label = item.querySelector('[slot="headline"]');
          if (label) addReg(`${prefix}-label`, label.getBoundingClientRect(), false);
        };
        if (rows.length) emitRow('first-row', rows[0]);
        for (const spec of (opts.regions || [])) {
          if (!spec || !spec.name || !spec.row) continue;
          const hit = rows.find((el) => {
            const hl = el.querySelector('[slot="headline"]');
            return hl && hl.textContent.replace(/\s+/g, ' ').trim() === spec.row;
          });
          if (hit) emitRow(spec.name, hit);
        }
      }
    } else if (pe.localName === 'ha-panel-energy') {
      // Energy's sticky date bar (`hui-view-footer`) sits over scrolled cards below it (#4767): drop texts whose
      // center lies behind it and mark 1-line texts straddling its top edge as cut from below.
      const vf = findViewFooterCard();
      let fr = vf ? vf.cell.getBoundingClientRect() : null;
      if (vf && (!fr || fr.width < 1 || fr.height < 1) && vf.inner) fr = vf.inner.getBoundingClientRect();
      if (vf && fr && fr.width >= 1 && fr.height >= 1) {
        addReg('view-footer', fr, false);
        const insideFooter = (el) => {
          for (let cur = el; cur; cur = up(cur)) if (cur === vf.cell) return true;
          return false;
        };
        for (let i = texts.length - 1; i >= 0; i--) {
          const b = texts[i].box;
          if (!b || insideFooter(holders[i])) continue;
          const cx = b.x + b.w / 2; const cy = b.y + b.h / 2;
          if (cx >= fr.left && cx <= fr.right && cy >= fr.top && cy <= fr.bottom) {
            texts.splice(i, 1); holders.splice(i, 1);
          } else if (texts[i].lines === 1 && b.x < fr.right && b.x + b.w > fr.left && b.y < fr.top && b.y + b.h > fr.top) {
            const cb = Math.max(texts[i].cutBottom || 0, b.y + b.h - fr.top);
            texts[i].cutBottom = cb;
            if (cb > (texts[i].size || 0) / 5) texts[i].cut = true;
          }
        }
      }
    } else if (pe.shadowRoot) {
      const tb = pe.shadowRoot.querySelector('.toolbar');
      if (tb) addReg('toolbar', tb.getBoundingClientRect(), false);
      const pane = findIn(pe.shadowRoot, 'ha-filter-pane');
      if (pane && visible(pane)) addReg('sources-pane', pane.getBoundingClientRect(), false);
    }
  } else if (chromeMode && opts.chromeInfo && opts.chromeInfo.loaded) {
    const info = opts.chromeInfo;
    const isShownRect = (el) => {
      if (!el || !visible(el)) return null;
      const r = el.getBoundingClientRect();
      return r.width > 0 && r.height > 0 ? r : null;
    };
    addReg('header', isShownRect(info.headerEl), true);
    addReg('header-toggle', isShownRect(info.toggleEl), false);
    addReg('header-actions', isShownRect(info.actionsEl), false);
    if (opts.panelInfo?.el?.localName === 'ha-panel-home') {
      const banner = opts.panelInfo.el.shadowRoot.querySelector('.banner');
      addReg('welcome', isShownRect(banner), true);
      addReg('welcome-button', isShownRect(banner?.querySelector('ha-button')));
    }
    const menuRect = info.menuOpen ? isShownRect(info.menuEl) : null;
    addReg('overflow-menu', menuRect, true);
    const sbRect = info.sidebarVisible ? isShownRect(info.sidebarEl) : null;
    if (sbRect && sbRect.right > 0 && sbRect.left < innerWidth) addReg('sidebar', sbRect, true);
    // Strip background dashboard texts hidden beneath an open overflow menu or narrow overlay sidebar drawer.
    const stripUnder = (overlayRect, overlayHost) => {
      if (!overlayRect || !overlayHost) return;
      const insideOverlay = (el) => {
        for (let cur = el; cur; cur = up(cur)) if (cur === overlayHost) return true;
        return false;
      };
      for (let i = texts.length - 1; i >= 0; i--) {
        const b = texts[i].box;
        if (!b || insideOverlay(holders[i])) continue;
        const cx = b.x + b.w / 2; const cy = b.y + b.h / 2;
        if (cx >= overlayRect.left && cx <= overlayRect.right && cy >= overlayRect.top && cy <= overlayRect.bottom) {
          texts.splice(i, 1); holders.splice(i, 1);
        }
      }
    };
    if (menuRect) stripUnder(menuRect, info.dropdownEl || info.menuEl);
    if (opts.chrome.action === 'drawer' && sbRect) stripUnder(sbRect, info.sidebarEl);
    // Closed offscreen ha-sidebar still exists in DOM at negative x; drop any text belonging to a hidden sidebar.
    if (info.sidebarEl && !info.sidebarVisible) {
      const inSidebar = (el) => {
        for (let cur = el; cur; cur = up(cur)) if (cur === info.sidebarEl) return true;
        return false;
      };
      for (let i = texts.length - 1; i >= 0; i--) {
        if (inSidebar(holders[i])) { texts.splice(i, 1); holders.splice(i, 1); }
      }
    }
  } else if (toastMode && opts.toastInfo && opts.toastInfo.el) {
    addReg('toast', opts.toastInfo.el.getBoundingClientRect(), true);
  } else if (popUpMode && opts.popUpInfo && opts.popUpInfo.el) {
    addReg('popup', opts.popUpInfo.el.getBoundingClientRect(), false);
  } else if (dialogMode && opts.dialog) {
    const hostTag = opts.dialog.host || 'ha-more-info-dialog';
    const mi = findIn(document, hostTag);
    if (mi && mi.shadowRoot) {
      if (opts.dialog.mode === 'bottom-sheet') {
        const bs = findIn(mi.shadowRoot, 'ha-bottom-sheet');
        if (bs) addReg('handle', handleRectOf(bs), true);
      }
      const hdr = findVisibleSelIn(mi.shadowRoot, 'ha-dialog-header');
      if (hdr) addReg('header', hdr.getBoundingClientRect(), false);
      const footer = findVisibleSelIn(mi.shadowRoot, '[slot="footer"]') || findVisibleSelIn(mi.shadowRoot, 'ha-dialog-footer') || findVisibleSelIn(mi.shadowRoot, '.footer');
      if (footer) {
        const fr = footer.getBoundingClientRect();
        addReg('footer', fr, false);
        // A sticky opaque footer covers scrollable body text underneath it; Vitro clips the ScrollView above its footerSlot.
        const insideFooter = (el) => {
          for (let cur = el; cur; cur = up(cur)) if (cur === footer) return true;
          return false;
        };
        for (let i = texts.length - 1; i >= 0; i--) {
          const b = texts[i].box;
          if (!b || insideFooter(holders[i])) continue;
          const cx = b.x + b.w / 2; const cy = b.y + b.h / 2;
          if (cx >= fr.left && cx <= fr.right && cy >= fr.top && cy <= fr.bottom) {
            texts.splice(i, 1); holders.splice(i, 1);
          }
        }
      }
    }
  } else if (viewHeaderRect || viewFooterRect) {
    if (viewHeaderRect) addReg('view-header', viewHeaderRect, true);
    if (viewFooterRect) addReg('view-footer', viewFooterRect, true);
  }
  // Each slot's icons as the page draws them (#3277): every shown `ha-svg-icon`'s `svg` box in device px (its CSS box
  // times the canvas's density, unrounded), the slot that holds it, and the icon element around it. A tile's icon
  // can land a device px off Vitro's where the card's top is fractional, and only the page knows where its icon is.
  const iconDpr = window.devicePixelRatio || 1;
  const devBox = (r) => ({ x: r.x * iconDpr, y: r.y * iconDpr, w: r.width * iconDpr, h: r.height * iconDpr });
  const icons = slots.length ? all.filter((e) => e.localName === 'ha-svg-icon' && e.isConnected && visible(e)).map((e) => {
    // Only the drawn svg's box counts: an icon without one (no path yet) is left out, not stood in for by its host.
    const svg = e.shadowRoot && e.shadowRoot.querySelector('svg');
    if (!svg) return null;
    const r = svg.getBoundingClientRect();
    if (r.width < 1 || r.height < 1) return null;
    const owner = ownerSlot(e);
    let holder = null;
    for (let h = up(e); h && h.nodeType === 1 && !holder; h = up(h)) {
      if (['ha-state-icon', 'ha-icon', 'ha-tile-icon', 'ha-icon-button'].includes(h.localName)) holder = h.localName;
    }
    return { slot: owner >= 0 ? owner : slotOf(r), holder, ...devBox(r) };
  }).filter((i) => i && i.slot >= 0) : [];
  // Each slot's switches the same way (#3277): an `ha-switch`'s track (`.switch`) and thumb (`.thumb`) in device px.
  // The Desk plug's toggle sits a device px off Vitro's where its row's top is fractional, as a tile's icon does.
  const switches = slots.length ? all.filter((e) => e.localName === 'ha-switch' && e.isConnected && visible(e)).map((e) => {
    // The same for a switch: one without its `.switch` track is left out.
    const track = e.shadowRoot && e.shadowRoot.querySelector('.switch');
    if (!track) return null;
    const thumb = track.querySelector('.thumb');
    const r = track.getBoundingClientRect();
    if (r.width < 1 || r.height < 1) return null;
    const owner = ownerSlot(e);
    return { slot: owner >= 0 ? owner : slotOf(r), track: devBox(r), ...(thumb ? { thumb: devBox(thumb.getBoundingClientRect()) } : {}) };
  }).filter((i) => i && i.slot >= 0) : [];
  return {
    ...(lockPulse ? { lockPulse } : {}),
    ...(opts?.panelInfo?.missingStrategyText ? { missingStrategyText: true } : {}),
    loaded, codeFocusPending, slots, icons, switches, texts, textMasks, regions, charts, calendars, marquees, alignedCards, dark: typeof hass?.themes?.darkMode === 'boolean' ? hass.themes.darkMode : null, iconsPending, updating, buttonsPending, undefinedElements, chartsPending, cardModPending, formatsPending, mediaPending, dialogPending, cameraPending: !!cameraWait, cameraWait, cameraBox, dialogPresent, dialogOpenElapsedMs, dialogSwitchExhausted, ...(dialogSwitchProblem ? { dialogSwitchProblem } : {}), panelPending, panelZoomPending, chromePending, ...(opts?.chromeInfo?.overflowReason ? { overflowReason: opts.chromeInfo.overflowReason } : {}), overflowTap: opts?.chromeInfo?.overflowTap, formatLocale, dpr: window.devicePixelRatio, innerWidth, innerHeight,
    scrollX, scrollY, docW: document.documentElement.scrollWidth, docH: document.documentElement.scrollHeight,
    // What the parity extension noted at each More Info dialog connect (content.js recordDialogMounts, #2884), a copy.
    dialogMounts: Array.isArray(window.__gwDialogMounts) ? window.__gwDialogMounts.map((m) => ({ ...m })) : [],
    // Each video's state as the probe left it: paused, its frame (readyState), its controls, whether a capture's hold
    // paused it, and whether the hold's last play was refused. GeckoView draws a play button on a paused video with
    // controls, whoever paused it (#2884); DeviceParityReportTest prints these when a dialog's sides differ. With More
    // Info open, only its own videos: a dashboard's behind it are no part of the dialog (#2891 review).
    videos: all.filter((e) => e.localName === 'video' && (!dialogHost || inHost(e, dialogHost))).slice(0, 10).map((v) => {
      let n = v.parentNode;
      while (n && !n.host) n = n.parentNode;
      const held = (window.__gwHeldVideos || []).includes(v);
      return { player: n?.host?.localName ?? null, paused: !!v.paused, readyState: v.readyState ?? null, controls: !!v.controls, held, refused: v.__gwPlayRefused === true };
    }),
  };
}

/**
 * What Home Assistant's YAML editor shows that Vitro leaves out on purpose, each by its word in docs/vitro-differences.md
 * ("An entity's details as YAML"): hidden on Home Assistant's side of a `details-yaml` screen, so that what's left is
 * compared to the pixel, the copy button among it. `host`: whose shadow root `select` is in, the editor's own without one.
 * One that isn't there fails the screen ([moreInfoDialog]): a changed page must not hide more or less without anybody noticing.
 */
export const EDITOR_ONLY = [
  { word: 'search', host: 'ha-icon-button-toolbar', select: '#find-replace', css: 'display: none' },
  { word: 'undo', host: 'ha-icon-button-toolbar', select: '#undo, #redo', css: 'display: none', count: 2 },
  { word: 'fill the screen', host: 'ha-icon-button-toolbar', select: '#fullscreen', css: 'display: none' },
  { word: 'fold', select: '.cm-foldGutter .cm-gutterElement', css: 'visibility: hidden' },
  { word: 'mark a line', select: '.cm-activeLine', css: 'background-color: transparent' },
];

/**
 * HA's More Info dialog for `opts.moreInfo` (an entity id) on the page: `{el, mode}`, the dialog's surface (the `<dialog>`
 * inside its `wa-dialog`, a centred dialog, or its `wa-drawer`, a bottom sheet, whichever `ha-adaptive-dialog` chose
 * for the window, as capture.mjs's DIALOG_JS reads it) once its content (`ha-more-info-info`) is in, else null. While
 * none is open, it opens one as a card's tap does (`hass-more-info` on `home-assistant`), once, and again after 5 s
 * if it still isn't there. Runs inside HA's page: self-contained, as [pageProbe].
 */
export function moreInfoDialog(opts) {
  const find = (root, name) => {
    for (const e of root.querySelectorAll('*')) {
      if (e.localName === name) return e;
      if (e.shadowRoot) { const f = find(e.shadowRoot, name); if (f) return f; }
    }
    return null;
  };
  // The vacuum's clean-areas view (#1907) and the switched History/Activity tab (#2226) replace `ha-more-info-info`.
  const areasView = (mi) => find(mi.shadowRoot, 'ha-more-info-view-vacuum-clean-areas');
  const historyView = (mi) => find(mi.shadowRoot, 'ha-more-info-history-and-logbook');
  // The entity's details, as lists or as YAML (#2473): opened as such, as a link with `more-info-view=details` does.
  const detailsTab = opts?.moreInfoTab === 'details' || opts?.moreInfoTab === 'details-yaml';
  const detailsView = (mi) => find(mi.shadowRoot, 'ha-more-info-details');
  const surface = () => {
    const mi = find(document, 'ha-more-info-dialog');
    // ha-more-info-dialog.ts sets _entityId on show and clears it on close. The URL can be bare during import.
    if (opts?.passive && mi?._entityId !== opts.moreInfo) return null;
    if (!mi || !mi.shadowRoot || !(find(mi.shadowRoot, 'ha-more-info-info') || areasView(mi) || historyView(mi) || (detailsTab && detailsView(mi)))) return null;
    for (const host of ['wa-dialog', 'wa-drawer']) {
      const w = find(mi.shadowRoot, host);
      const d = w && w.shadowRoot && w.shadowRoot.querySelector('dialog');
      if (!d) continue;
      const r = d.getBoundingClientRect();
      if (r.width >= 1 && r.height >= 1) return { el: d, mode: host === 'wa-drawer' ? 'bottom-sheet' : 'dialog' };
    }
    return null;
  };
  // Timed by performance.now() because holdClock freezes Date.now() during parity runs.
  const nowMs = () => (typeof performance !== 'undefined' && typeof performance.now === 'function' ? performance.now() : Date.now());
  const open = surface();
  // A fresh Gecko tab must show the requested dialog on its own. Even a child-view tap could conceal a broken route.
  if (opts?.passive) return open;
  if (open && detailsTab) {
    const mi = find(document, 'ha-more-info-dialog');
    const view = detailsView(mi);
    const at = window.__gwDetails && window.__gwDetails.id === opts.moreInfo ? window.__gwDetails : (window.__gwDetails = { id: opts.moreInfo, at: nowMs() });
    // What keeps it from being drawn, said once it has had 10 s ([pageProbe]).
    const wait = (problem) => { at.waits = problem; return null; };
    if (!view || !view.shadowRoot) return wait('no details in the dialog');
    if (opts.moreInfoTab === 'details') return view.shadowRoot.querySelectorAll('ha-grouped-list').length === 2 ? { ...open, tab: 'details' } : wait('no two lists in the details');
    const editor = find(view.shadowRoot, 'ha-code-editor');
    if (!editor) {
      const label = (mi.hass && typeof mi.hass.localize === 'function' && mi.hass.localize('ui.dialogs.more_info_control.toggle_yaml_mode')) || 'Toggle YAML mode';
      const button = [...mi.shadowRoot.querySelectorAll('ha-icon-button[slot="headerActionItems"]')].find((b) => b.label === label);
      // Once: a second press would lead back to the lists.
      if (button && !at.pressed) { at.pressed = true; button.click(); }
      return wait(button ? 'the YAML button opened no editor' : 'no YAML button in the header');
    }
    if (!editor.shadowRoot || !editor.shadowRoot.querySelector('.cm-line')) return wait('no lines in the editor');
    // The editor colors plain values as it's made, from what it has parsed by then, and again only when its text or its
    // window changes (codemirror.ts, `yamlScalarHighlighter`). A letter set to itself is a change. CodeMirror gives its
    // parser 20 ms a change by Date.now(), and the held clock moves 1 ms each time it's read (holdClock): 20 steps, on any
    // device, and the next change starts it over. Only once the page had read the clock 999 times did it get to the end
    // (#4977). So the clock stands still during the change, and the parser gets through the whole text in it.
    const cm = editor.codemirror;
    const plain = editor.shadowRoot.querySelectorAll('.yaml-string').length > 0;
    if (cm && (at.editor !== editor || (!plain && nowMs() - at.colored >= 1000))) {
      at.editor = editor;
      at.colored = nowMs();
      const read = Date.now;
      const now = Date.now();
      Date.now = () => now;
      try { cm.dispatch({ changes: { from: 0, to: 1, insert: cm.state.doc.sliceString(0, 1) } }); } finally { Date.now = read; }
      return wait('the editor was just colored');
    }
    if (!plain) return wait('the editor never colored its plain values');
    for (const part of opts.editorOnly || []) {
      const root = part.host ? editor.shadowRoot.querySelector(part.host)?.shadowRoot : editor.shadowRoot;
      const found = root ? root.querySelectorAll(part.select).length : 0;
      if (found < (part.count || 1)) return wait(`the editor has no "${part.word}" (${part.select})`);
      // A rule of its own in that root: CodeMirror draws its lines anew over anything set on them.
      const id = `gw-hidden-${part.word.replace(/ /g, '-')}`;
      if (root.querySelector(`#${id}`)) continue;
      const style = document.createElement('style');
      style.id = id;
      style.textContent = `${part.select} { ${part.css} !important; }`;
      root.appendChild(style);
      wait('the editor was just changed');
      at.changed = nowMs();
    }
    return nowMs() - (at.changed || 0) < 300 ? null : { ...open, tab: 'details-yaml' };
  }
  if (open && opts?.moreInfoTab === 'history') {
    const mi = find(document, 'ha-more-info-dialog');
    const hv = mi && mi.shadowRoot ? historyView(mi) : null;
    if (!hv) {
      const MAX_SWITCH_ATTEMPTS = 3;
      const RETRY_MS = 5000;
      const now = nowMs();
      const asked = window.__gwMoreInfoTab && window.__gwMoreInfoTab.id === opts.moreInfo && window.__gwMoreInfoTab.tab === 'history'
        ? window.__gwMoreInfoTab : null;
      const label = (mi && mi.hass && typeof mi.hass.localize === 'function' && mi.hass.localize('ui.dialogs.more_info_control.history')) || 'History';
      const btns = mi && mi.shadowRoot ? [...mi.shadowRoot.querySelectorAll('ha-icon-button[slot="headerActionItems"]')] : [];
      const btn = btns.find((b) => b.label === label || (typeof b.getAttribute === 'function' && b.getAttribute('aria-label') === label));
      if (!asked) {
        if (btn) {
          btn.click();
          window.__gwMoreInfoTab = { id: opts.moreInfo, tab: 'history', firstAt: now, at: now, attempts: 1, buttonSeen: true };
        } else {
          window.__gwMoreInfoTab = { id: opts.moreInfo, tab: 'history', firstAt: now, at: now, attempts: 0, buttonSeen: false };
        }
      } else if (btn && asked.attempts < MAX_SWITCH_ATTEMPTS && (asked.attempts === 0 || now - asked.at > RETRY_MS)) {
        btn.click();
        window.__gwMoreInfoTab = {
          id: opts.moreInfo,
          tab: 'history',
          firstAt: asked.attempts === 0 ? now : asked.firstAt,
          at: now,
          attempts: asked.attempts + 1,
          buttonSeen: true,
        };
      } else {
        // Track whether the History button is still present between retries so a disappeared button times out cleanly.
        window.__gwMoreInfoTab = { ...asked, buttonSeen: !!btn };
      }
      return null;
    }
    // Wait for a drawn chart/timeline canvas or a settled empty-history state inside ha-more-info-history-and-logbook
    // with no visible spinner or loading indicator (#2226).
    const isShown = (e) => {
      const r = e.getBoundingClientRect();
      if (!(r.width >= 1 && r.height >= 1)) return false;
      const st = typeof getComputedStyle === 'function' ? getComputedStyle(e) : null;
      return !st || (st.display !== 'none' && st.visibility !== 'hidden' && st.opacity !== '0');
    };
    const norm = (s) => String(s || '').replace(/[\s\u00A0]+/g, ' ').trim().toLowerCase().replace(/[.…]+$/, '');
    const loc = (k, fallback) => norm((mi && mi.hass && typeof mi.hass.localize === 'function' && mi.hass.localize(k)) || fallback);
    const loadingText = loc('ui.components.history_charts.loading_history', 'Loading state history…');
    const emptyTexts = new Set([
      loc('ui.components.history_charts.no_history_found', 'No state history found.'),
      loc('ui.components.statistics_charts.no_statistics_found', 'No statistics found.'),
    ]);
    let hasCanvas = false;
    let hasEmpty = false;
    let hasLoading = false;
    let hasSpinner = false;
    const scan = (root) => {
      if (!root) return;
      for (const e of root.querySelectorAll('*')) {
        if ((e.localName === 'ha-spinner' || e.localName === 'ha-circular-progress') && isShown(e)) {
          hasSpinner = true;
        } else if (e.localName === 'state-history-charts' && e.isLoadingData === true) {
          hasLoading = true;
        } else if (e.localName === 'canvas' && e.width > 0 && e.height > 0 && isShown(e)) {
          hasCanvas = true;
        } else if (isShown(e) && !(e.children && e.children.length) && !e.shadowRoot) {
          const t = norm(e.textContent);
          if (t && t === loadingText) hasLoading = true;
          else if (t && emptyTexts.has(t)) hasEmpty = true;
        }
        if (e.shadowRoot) scan(e.shadowRoot);
      }
    };
    scan(hv.shadowRoot || hv);
    if (hasSpinner || hasLoading || (!hasCanvas && !hasEmpty)) return null;
    return { ...open, tab: 'history', ...(hasEmpty && !hasCanvas ? { historyEmpty: true } : {}) };
  }
  if (open && opts?.moreInfoLightColor) {
    const mi = find(document, 'ha-more-info-dialog');
    const light = find(mi.shadowRoot, 'more-info-light');
    const color = [...(light?.shadowRoot?.querySelectorAll('ha-icon-button-toggle') ?? [])]
      .find((button) => button.control === 'color');
    if (!color) return null;
    if (!color.selected) {
      if (window.__gwColorButton !== color) {
        window.__gwColorButton = color;
        color.click();
      }
      return null;
    }
    // A single light (no `entity_id` list) has no members: its view is the wheel, once it has drawn (#3087).
    if (!Array.isArray(light.stateObj?.attributes?.entity_id)) {
      return light.shadowRoot.querySelector('light-color-rgb-picker') ? open : null;
    }
    // The mode event reaches more-info-content after the toggle. Wait for a member to rebuild.
    const scrubber = find(mi.shadowRoot, 'ha-control-scrubber');
    if (!scrubber) return null;
    if (window.__gwColorMember !== scrubber) {
      scrubber.scrollIntoView({ block: 'center', behavior: 'instant' });
      window.__gwColorMember = scrubber;
      return null;
    }
    return open;
  }
  if (open && opts?.moreInfoCameraTalk) {
    // `more_info_camera_talk` (#2880): once HA's camera dialog draws its Talk row (its player said two_way_audio), the
    // events a WebRTC player sends it: a WebRTC stream and the microphone's state, and for `on` the meter's level
    // (CameraTalkProbe.LEVEL, as Vitro's sheet is told). Again whenever the row doesn't show that state (the player's
    // own events came after). No microphone opens. The dialog's surface once the meter's 150 ms fade is past.
    const talk = opts.moreInfoCameraTalk;
    const mi = find(document, 'ha-more-info-dialog');
    const sr = find(mi.shadowRoot, 'more-info-camera')?.shadowRoot;
    const button = sr?.querySelector('.buttons ha-button');
    if (!button) return null;
    const talking = talk === 'on' || talk === 'connecting';
    const icon = button.querySelector('[slot=start]');
    const shows = !button.disabled && (button.appearance === 'accent') === talking
      && (icon?.localName === 'ha-spinner') === (talk === 'connecting')
      && Boolean(sr.querySelector('.microphone-waves')) === (talk === 'on');
    if (!shows) {
      const player = sr.querySelector('ha-camera-player');
      if (player) {
        player.dispatchEvent(new CustomEvent('stream-type-changed', { detail: { type: 'web_rtc' } }));
        player.dispatchEvent(new CustomEvent('microphone-changed', { detail: { state: talk } }));
        window.__gwCameraTalkAt = nowMs();
      }
      return null;
    }
    const meter = sr.querySelector('.microphone-meter');
    if (talk === 'on' && meter && meter.style.getPropertyValue('--microphone-level') !== '0.5') {
      meter.style.setProperty('--microphone-level', '0.5');
      window.__gwCameraTalkAt = nowMs();
      return null;
    }
    // performance.now(): holdClock stands Date.now() still in the capture and the device run.
    if (nowMs() - (window.__gwCameraTalkAt || 0) < 300) return null;
    // `more_info_camera_zoom` (#2424): two taps in the middle of the picture, HA's own way, and the player's controls stay
    // up through the capture instead of hidden (below).
    window.__gwOverlayShown = Boolean(opts.moreInfoCameraZoom);
    if (opts.moreInfoCameraZoom) {
      const player = sr.querySelector('ha-camera-player');
      const box = player?.shadowRoot?.querySelector('.viewport')?.getBoundingClientRect();
      if (!box?.width) return null;
      // The fake's stream is silent, and the mute button comes with a sound (#2347).
      if (!player._status?.hasAudio) {
        player._status = { ...player._status, hasAudio: true };
        window.__gwCameraTalkAt = nowMs();
        return null;
      }
      if (player._zoom?.scale !== 2) {
        player._doubleClick({ clientX: box.left + box.width / 2, clientY: box.top + box.height / 2 });
        window.__gwCameraTalkAt = nowMs();
        return null;
      }
    }
    return open;
  }
  const picks = opts && Array.isArray(opts.moreInfoCleanAreas) ? opts.moreInfoCleanAreas : null;
  if (open && picks) {
    // `more_info_clean_areas`: "Cleaning · By area", once (again after 5 s if it didn't open), then, once its areas are
    // in (no spinner), each picked in order, once. Not the dialog's surface until then.
    const mi = find(document, 'ha-more-info-dialog');
    const view = areasView(mi);
    if (!view) {
      const asked = window.__gwCleanAreas;
      if (!asked || nowMs() - asked > 5000) {
        const vacuum = find(mi.shadowRoot, 'more-info-vacuum');
        const button = vacuum && vacuum.shadowRoot && vacuum.shadowRoot.querySelector('.clean-areas-button');
        if (button) { button.click(); window.__gwCleanAreas = nowMs(); }
      }
      return null;
    }
    const sr = view.shadowRoot;
    if (!sr || sr.querySelector('ha-spinner') || !sr.querySelector('.area-card, .empty, ha-alert')) return null;
    const key = JSON.stringify(picks);
    if (window.__gwCleanAreasPicked !== key) {
      // Every requested area's card first: one missing (not drawn, not mapped, the empty state) keeps the dialog
      // waiting, so the screen times out saying so, and nothing is marked picked. A card already picked (a probe that
      // ran before) isn't tapped again: that would drop it.
      const cards = picks.map((id) => sr.querySelector('.area-card[data-area-id="' + CSS.escape(id) + '"]'));
      if (cards.some((card) => !card)) return null;
      for (const card of cards) if (!card.classList.contains('selected')) card.click();
      window.__gwCleanAreasPicked = key;
      return null;
    }
    return open;
  }
  if (open || !opts || !opts.moreInfo) return open;
  const now = nowMs();
  const asked = window.__gwMoreInfo;
  if (!asked || asked.id !== opts.moreInfo || now - asked.at > 5000) {
    const ha = document.querySelector('home-assistant');
    if (ha) {
      if (!asked || asked.id !== opts.moreInfo) {
        delete window.__gwMoreInfoTab;
        delete window.__gwMoreInfoHostSeen;
        delete window.__gwDetails;
      }
      ha.dispatchEvent(new CustomEvent('hass-more-info', { detail: { entityId: opts.moreInfo, ...(detailsTab ? { view: 'details' } : {}) }, bubbles: true, composed: true }));
      window.__gwMoreInfo = {
        id: opts.moreInfo,
        firstAt: asked && asked.id === opts.moreInfo && typeof asked.firstAt === 'number' ? asked.firstAt : now,
        at: now,
      };
    }
  }
  return null;
}

/**
 * HA's confirmation (`dialog-box`), code-entry (`dialog-enter-code`), logbook detail (`dialog-logbook-detail`, #3989), event
 * detail (`dialog-calendar-event-detail`) or
 * media players (`dialog-join-media-players`, #4416) dialog for `opts.dialogKind` (#2212):
 * returns `{el, mode, host}` once the dialog surface is drawn, else clicks the card's real trigger (tile tap for
 * `confirm`, or an entities row's button, a logbook card's newest entry for `logbook-detail`, a calendar list's first event for `calendar-event`, a media card's join button for `speakers`, unselected `alarm-modes` option for `code-number`, enabled `lock-commands` button for `code-text`), once
 * every 5 s until open. When `opts.freeze` is set and the dialog has a focused text input, hides its blinking caret
 * (`caretColor = 'transparent'`) without blurring focus so the focused label/border state stays intact across captures.
 * Runs inside HA's page: self-contained, as [pageProbe].
 */
export function actionDialog(opts) {
  const kind = opts && opts.dialogKind;
  if (!kind) return null;
  const find = (root, name) => {
    if (!root) return null;
    for (const e of root.querySelectorAll('*')) {
      if (e.localName === name) return e;
      if (e.shadowRoot) { const f = find(e.shadowRoot, name); if (f) return f; }
    }
    return null;
  };
  const findAll = (root, name, out = []) => {
    if (!root) return out;
    for (const e of root.querySelectorAll('*')) {
      if (e.localName === name) out.push(e);
      if (e.shadowRoot) findAll(e.shadowRoot, name, out);
    }
    return out;
  };
  const hostTag = { confirm: 'dialog-box', 'logbook-detail': 'dialog-logbook-detail', 'calendar-event': 'dialog-calendar-event-detail', speakers: 'dialog-join-media-players' }[kind] || 'dialog-enter-code';
  const hostEl = find(document, hostTag);
  if (hostEl && hostEl.shadowRoot) {
    for (const wrapper of ['wa-dialog', 'wa-drawer']) {
      const w = find(hostEl.shadowRoot, wrapper);
      const d = w && w.shadowRoot && w.shadowRoot.querySelector('dialog');
      if (!d) continue;
      const r = d.getBoundingClientRect();
      if (r.width >= 1 && r.height >= 1) {
        if (opts && opts.freeze) {
          for (const inp of findAll(hostEl.shadowRoot, 'input')) {
            if (inp.style) inp.style.caretColor = 'transparent';
          }
        }
        return { el: d, mode: wrapper === 'wa-drawer' ? 'bottom-sheet' : 'dialog', host: hostTag };
      }
    }
  }
  const asked = window.__gwActionDialog;
  // Timed by performance.now() because holdClock freezes Date.now() during parity runs.
  const now = (typeof performance !== 'undefined' && typeof performance.now === 'function') ? performance.now() : Date.now();
  if (!asked || asked.kind !== kind || now - asked.at > 5000) {
    let target = null;
    if (kind === 'confirm') {
      const tile = find(document, 'hui-tile-card');
      const tc = tile && tile.shadowRoot && find(tile.shadowRoot, 'ha-tile-container');
      target = (tc && tc.shadowRoot && (tc.shadowRoot.querySelector('[role="button"]') || tc.shadowRoot.querySelector('.background')))
        || (tile && tile.shadowRoot && (tile.shadowRoot.querySelector('.background') || tile.shadowRoot.querySelector('ha-card')))
        || find(document, 'hui-button-card');
      if (!target) {
        // An entities row's own button (#3886): its `ha-button`, which the row's own tap doesn't get.
        const row = ['script', 'scene', 'button', 'input-button', 'lock'].map((r) => find(document, `hui-${r}-entity-row`)).find(Boolean);
        target = (row && row.shadowRoot && row.shadowRoot.querySelector('ha-button')) || null;
      }
    } else if (kind === 'code-number') {
      const feat = find(document, 'hui-alarm-modes-card-feature');
      const sel = feat && feat.shadowRoot && find(feat.shadowRoot, 'ha-control-select');
      const optsEls = sel && sel.shadowRoot ? [...sel.shadowRoot.querySelectorAll('.option, button')] : [];
      target = optsEls.find((o) => !o.selected && !(o.classList && o.classList.contains('selected')) && o.getAttribute('aria-checked') !== 'true') || optsEls[0] || null;
    } else if (kind === 'speakers') {
      const card = find(document, 'hui-media-control-card');
      target = (card && card.shadowRoot && card.shadowRoot.querySelector('.join-media')) || null;
    } else if (kind === 'logbook-detail') {
      const entry = find(document, 'ha-logbook-entry');
      target = (entry && entry.shadowRoot && entry.shadowRoot.querySelector('[role="button"]')) || null;
    } else if (kind === 'calendar-event') {
      // FullCalendar listens on the calendar itself: `ha-fc-event` is Home Assistant's class for an event, `fc-event` FullCalendar 6's.
      const cal = find(document, 'ha-full-calendar');
      target = (cal && cal.shadowRoot && cal.shadowRoot.querySelector('.ha-fc-event, .fc-event')) || null;
    } else if (kind === 'code-text') {
      const feat = find(document, 'hui-lock-commands-card-feature');
      const btns = feat && feat.shadowRoot ? findAll(feat.shadowRoot, 'ha-control-button') : [];
      target = btns.find((b) => !b.disabled && !b.hasAttribute('disabled')) || null;
      if (target && target.shadowRoot) target = target.shadowRoot.querySelector('button') || target;
    }
    if (target && typeof target.click === 'function') {
      target.click();
      window.__gwActionDialog = { kind, at: now };
    }
  }
  return null;
}

/**
 * Bubble Card's pop-up with the hash `popup` (#3362): follows its link as HA's `navigate` does (`pushState`, then
 * `location-changed` on the window), and asks again every 5 s, since Bubble only listens once its card is set up. Returns
 * `{el}`, the pop-up's own element, once it is open and no longer sliding (Bubble 3.4.3's `is-popup-opened` without
 * `is-opening` or `is-closing`, cards/pop-up/helpers.js). The event carries no detail: with `replace: false` a second one
 * would close the pop-up, as a second tap on its link does.
 *
 * A view with a pop-up in Bubble's older format gets a dialog about it 2 s after its cards (`maybeShowMigrationNotice`,
 * cards/pop-up/migration.js), over any pop-up. Its "Got it, don't show again" button is pressed first, and nothing is
 * read until it's gone.
 *
 * Anything else over the pop-up that isn't the view's own (another dialog, a toast) makes the result `{cover}`, its
 * element's name, with no `el`: a dump can't show it, only the picture does, so such a screen is never captured. A card
 * of the view can lie over it as on a panel (Bubble's own footer does). Runs inside HA's page: self-contained, as
 * [pageProbe].
 */
export function popUpState(opts) {
  const hash = opts && opts.popup;
  if (typeof hash !== 'string' || !hash.startsWith('#')) return null;
  const notice = document.getElementById('bubble-card-migration-notice-host');
  if (notice) {
    notice.querySelector('[data-dialog="close"][slot="secondaryAction"]')?.click();
    return null;
  }
  const open = (root) => {
    if (!root) return null;
    for (const e of root.querySelectorAll('*')) {
      if (e.classList && e.classList.contains('bubble-pop-up') && e.classList.contains('is-popup-opened')) return e;
      if (e.shadowRoot) { const f = open(e.shadowRoot); if (f) return f; }
    }
    return null;
  };
  // Timed by performance.now() because holdClock freezes Date.now() during parity runs.
  const now = performance.now();
  const asked = window.__gwPopUpAsked;
  const el = location.hash === hash ? open(document) : null;
  if (el) {
    if (el.classList.contains('is-opening') || el.classList.contains('is-closing')) return null;
    const r = el.getBoundingClientRect();
    if (r.width < 1 || r.height < 1) return null;
    const over = (x, y) => {
      let hit = document.elementFromPoint(x, y);
      while (hit?.shadowRoot) {
        const inner = hit.shadowRoot.elementFromPoint(x, y);
        if (!inner || inner === hit) break;
        hit = inner;
      }
      let name = null;
      for (let e = hit; e; e = e.assignedSlot || e.parentElement || e.getRootNode().host) {
        // The pop-up, a card of the view, or the scrim that shows past the pop-up's round corners.
        if (e === el || e.localName === 'hui-root' || e.classList?.contains('bubble-backdrop')) return null;
        if (!name && e.localName.includes('-')) name = e.localName;
      }
      return hit && (name || hit.localName);
    };
    // Every 24 px: closer than the thinnest thing HA lays over a page, a 48 px toast.
    for (let y = r.top + 12; y < Math.min(r.bottom, innerHeight); y += 24) {
      for (let x = r.left + 12; x < Math.min(r.right, innerWidth); x += 24) {
        const cover = over(x, y);
        if (cover) return { cover };
      }
    }
    return { el };
  }
  if (!asked || asked.hash !== hash || now - asked.at > 5000) {
    window.__gwPopUpAsked = { hash, at: now };
    if (location.hash !== hash) history.pushState(history.state, '', location.href.split('#')[0] + hash);
    window.dispatchEvent(new Event('location-changed'));
  }
  return null;
}

/**
 * HA's toast notification (`notification-manager` -> `ha-toast`, #2213): dispatches `hass-notification` with
 * `duration: -1` (held until closed) once every 5 s until `.toast.active.visible` is drawn at full opacity, then
 * returns `{el, host: 'ha-toast'}`. Runs inside HA's page: self-contained, as [pageProbe].
 */
export function toastState(opts) {
  const cfg = opts && opts.toast;
  if (!cfg || !cfg.message) return null;
  const find = (root, name) => {
    if (!root) return null;
    for (const e of root.querySelectorAll('*')) {
      if (e.localName === name) return e;
      if (e.shadowRoot) { const f = find(e.shadowRoot, name); if (f) return f; }
    }
    return null;
  };
  const findAll = (root, name, out = []) => {
    if (!root) return out;
    for (const e of root.querySelectorAll('*')) {
      if (e.localName === name) out.push(e);
      if (e.shadowRoot) findAll(e.shadowRoot, name, out);
    }
    return out;
  };
  const norm = (s) => String(s || '').replace(/\s+/g, ' ').trim();
  const textOf = (el) => {
    if (!el) return '';
    if (typeof el.textContent === 'string' && el.textContent) return el.textContent;
    return (el.childNodes || []).map((c) => (c.nodeType === 3 ? (c.data || c.nodeValue || '') : textOf(c))).join('');
  };
  const key = JSON.stringify(cfg);
  const asked = window.__gwToastSent;
  // Timed by performance.now() because holdClock freezes Date.now() during parity runs.
  const now = (typeof performance !== 'undefined' && typeof performance.now === 'function') ? performance.now() : Date.now();
  const wantMsg = norm(cfg.message);
  if (asked && asked.key === key) {
    const mgr = find(document, 'notification-manager');
    const toastEls = mgr && mgr.shadowRoot ? findAll(mgr.shadowRoot, 'ha-toast') : [];
    for (let i = toastEls.length - 1; i >= 0; i--) {
      const toastEl = toastEls[i];
      const surface = toastEl && toastEl.shadowRoot && toastEl.shadowRoot.querySelector('.toast.active.visible');
      if (!surface) continue;
      const msgEl = surface.querySelector && surface.querySelector('.message');
      const shownMsg = norm((typeof toastEl.labelText === 'string' && toastEl.labelText) || textOf(msgEl));
      if (shownMsg !== wantMsg) continue;
      const r = surface.getBoundingClientRect();
      const op = parseFloat(getComputedStyle(surface).opacity);
      if (r.width >= 1 && r.height >= 1 && (Number.isNaN(op) || op >= 0.99)) {
        return { el: surface, host: 'ha-toast' };
      }
      return null;
    }
  }
  if (!asked || asked.key !== key || now - asked.at > 5000) {
    const ha = document.querySelector('home-assistant');
    if (ha) {
      const detail = {
        message: cfg.message,
        duration: -1,
        dismissable: Boolean(cfg.dismissable),
        ...(cfg.action ? { action: { text: cfg.action, action: () => {} } } : {}),
      };
      ha.dispatchEvent(new CustomEvent('hass-notification', { detail, bubbles: true, composed: true }));
      window.__gwToastSent = { key, at: now };
    }
  }
  return null;
}

/** How long the capture waits for a native panel to have nothing pending ([panelWaitDone]) before it fails the case. */
export const PANEL_READY_MS = 30_000;

/**
 * Whether the capture's wait for a native panel is over (#3017): nothing of it is pending ([pending], [panelState]'s
 * count: HA's fragment and entity_component translations loaded, the Activity rows formatted with them, no spinner),
 * as the device run's web side waits before it compares. A page with raw states (`on` where HA shows "On") holds
 * still like any other, so the capture's two equal screenshots alone took two logbook refs that way. One still pending
 * after [PANEL_READY_MS] throws: the case fails, never captured before HA's strings.
 */
export function panelWaitDone(pending, elapsedMs) {
  if (pending === 0) return true;
  if (elapsedMs >= PANEL_READY_MS) {
    throw new Error(`${pending} item(s) of the panel still pending after ${PANEL_READY_MS / 1000} s: HA's translations, ` +
      'its Activity rows or a spinner (lib/devicepage.mjs panelState)');
  }
  return false;
}

/**
 * Waits until nothing of a native panel's page is pending ([panelWaitDone], #3017), polling [panelState] in the page
 * every 250 ms: the device run's own wait, which also re-renders Activity rows drawn before HA's strings arrived. Its
 * count only: the elements it finds stay in the page. [panel]: the case's `panel` path, or null for a card or a view
 * (nothing to wait for). [page]: Playwright's; [now]: the clock.
 */
export async function awaitPanelReady(page, panel, now = Date.now) {
  if (!panel) return;
  const t0 = now();
  const pending = `(() => { const s = (${panelState})(${JSON.stringify({ panel })}); return s ? s.pending : 0; })()`;
  while (!panelWaitDone(await page.evaluate(pending), now() - t0)) await page.waitForTimeout(250);
}

/**
 * HA's native panel (`opts.panel`, e.g. `/history?...` or `/logbook?...`) on the page (#2122): finds `ha-panel-<name>`,
 * counts visible loading spinners inside it, and when `opts.panelAction === 'add_target'`, opens the sources pane's
 * Add target picker (`ha-generic-picker` -> `ha-picker-combo-box`) and optionally types `opts.panelSearch`.
 * Runs inside HA's page: self-contained, as [pageProbe].
 */
export function panelState(opts) {
  if (!opts || !opts.panel) return null;
  const find = (root, name) => {
    if (!root) return null;
    for (const e of root.querySelectorAll('*')) {
      if (e.localName === name) return e;
      if (e.shadowRoot) { const f = find(e.shadowRoot, name); if (f) return f; }
    }
    return null;
  };
  const tag = `ha-panel-${String(opts.panel).replace(/^\//, '').split(/[/?#]/)[0]}`;
  const el = find(document, tag);
  if (!el || !el.shadowRoot || el.hasUpdated === false) return { el: null, pending: 1, pickerOpen: false, pickerEl: null };
  const inside = [];
  const walk = (r) => r.querySelectorAll('*').forEach((e) => { inside.push(e); if (e.shadowRoot) walk(e.shadowRoot); });
  walk(el.shadowRoot);
  let pending = inside.filter((e) => {
    if (e.localName !== 'ha-spinner' && e.localName !== 'ha-circular-progress' && e.localName !== 'mwc-linear-progress') return false;
    const b = e.getBoundingClientRect();
    if (!(b.width > 0 && b.height > 0)) return false;
    const st = getComputedStyle(e);
    return st.visibility !== 'hidden' && st.display !== 'none' && st.opacity !== '0';
  }).length;
  // Wait for HA's async panel translations (config fragment, backend title and state formatters) before declaring the
  // panel ready or opening the Add target picker (ha-generic-picker caches its rows on open and does not rebuild them
  // when _configEntryLookup or translations arrive later). HA stores loaded strings on ha.__resources[lang] and
  // exposes them via hass.localize(key) (never hass.resources).
  const ha = document.querySelector('home-assistant');
  const hass = ha && ha.hass;
  const lang = hass && hass.language;
  const res = (ha && ha.__resources && lang && ha.__resources[lang])
    || (hass && hass.resources && lang && hass.resources[lang]);
  const hasKey = (key) => {
    if (res && res[key]) return true;
    if (hass && typeof hass.localize === 'function') {
      try { const v = hass.localize(key); return Boolean(v && v !== key); } catch (e) { return false; }
    }
    return false;
  };
  if (ha && ha.__coreProgress) pending++;
  if (ha && ha.__inflightFragmentTranslations && ha.__inflightFragmentTranslations.size > 0) pending++;
  if (tag === 'ha-panel-energy' && !inside.some((e) => e.localName === 'hui-energy-date-selection-card')) pending++;
  let missingStrategyText = false;
  let emptyStrategy = false;
  if (tag === 'ha-panel-light' || tag === 'ha-panel-climate' || tag === 'ha-panel-maintenance' || tag === 'ha-panel-security') {
    const view = el._lovelace?.config?.views?.[0];
    const cards = [];
    const visit = (card) => {
      if (!card) return;
      cards.push(card);
      card.cards?.forEach(visit);
      if (card.card) visit(card.card);
    };
    for (const part of [view, view?.sidebar]) {
      part?.cards?.forEach(visit);
      part?.sections?.forEach((section) => section.cards?.forEach(visit));
    }
    // A generated view with no cards still mounts its sections layout. Wait for its first update.
    emptyStrategy = Array.isArray(view?.sections) && !cards.length && !el.isUpdatePending
      && inside.some((e) => e.localName === 'hui-sections-view' && e.hasUpdated && !e.isUpdatePending);
    const blankStrategyText = cards.some((c) => (c.type === 'heading' && !c.heading)
      || (Array.isArray(c.badges) && c.badges.some((b) => b.type === 'button' && !b.text)));
    const blankHeadingDom = cards.some((c) => c.type === 'heading')
      && inside.some((e) => e.localName === 'hui-heading-card' && !String(e.shadowRoot?.textContent || '').trim());
    // The panel wait is bounded. A strategy generated before translations arrived can keep a blank heading.
    missingStrategyText = blankStrategyText || blankHeadingDom;
    if (!hasKey('ui.panel.lovelace.strategy.home.areas') || (!emptyStrategy && !inside.some((e) => e.localName === 'hui-card'))
        || missingStrategyText || el.isUpdatePending) pending++;
  }
  if (tag === 'ha-panel-history' || tag === 'ha-panel-logbook') {
    if (!hasKey('ui.panel.config.devices.unnamed_device')) pending++;
  }
  const needTitle = tag === 'ha-panel-logbook' || inside.some((e) => e.localName === 'ha-filter-integrations');
  if (needTitle && !hasKey('component.light.title')) pending++;
  if (tag === 'ha-panel-logbook') {
    const hasStateRes = hasKey('component.light.entity_component._.state.on');
    let fmtReady = hasStateRes;
    if (fmtReady && hass && typeof hass.formatEntityState === 'function') {
      try {
        const s = String(hass.formatEntityState({ entity_id: 'light.gw_state_probe', state: 'on', attributes: {}, last_changed: '', last_updated: '', context: { id: '' } }));
        if (s === 'on') fmtReady = false;
        const door = Object.values(hass.states || {}).find((st) => st && typeof st.entity_id === 'string' && st.entity_id.startsWith('binary_sensor.') && st.attributes && st.attributes.device_class === 'door');
        if (fmtReady && door && String(hass.formatEntityState({ ...door, state: 'off' })) === 'off') fmtReady = false;
      } catch (e) { fmtReady = false; }
    }
    if (!fmtReady) pending++;
    else {
      // ha-logbook-renderer memoizes _getRenderRow on (userIdToName, systemUserIds), not formatEntityState; if
      // entries arrived before entity_component translations finished, lit-virtualizer keeps raw states until its
      // items reference changes. Refresh once after formatEntityState is ready.
      const renderer = find(el.shadowRoot, 'ha-logbook-renderer');
      const virt = renderer && renderer.shadowRoot && find(renderer.shadowRoot, 'lit-virtualizer');
      const entries = inside.filter((e) => e.localName === 'ha-logbook-entry');
      if (virt?.items?.length) {
        const { x, y, width, height } = virt.getBoundingClientRect();
        const visible = width > 0 && height > 0 && x + width > 0 && y + height > 0
          && x < window.innerWidth && y < window.innerHeight;
        if (visible && !entries.length) pending++;
        if ((visible || entries.length) && !virt.__gwFormatted) {
          virt.__gwFormatted = true;
          virt.items = [...virt.items];
          pending++;
        }
      }
      // Recycled entries can still have an earlier hass snapshot (#2381). Let ha-logbook-entry
      // compute its own labels, including events and triggers without a state. Each assignment
      // gets its own tracker so an older Lit update cannot settle a newer one.
      for (const row of entries) {
        if (row.hass !== hass) {
          if (typeof row.requestUpdate !== 'function') { pending++; continue; }
          row.hass = hass;
          row.requestUpdate();
          const render = { pending: true };
          row.__gwLogbookRender = render;
          row.updateComplete.then(
            () => { render.pending = false; },
            () => { /* A failed render stays pending until the panel wait budget expires. */ },
          );
        }
        if (row.__gwLogbookRender?.pending || row.isUpdatePending) pending++;
      }
    }
  }
  if (tag === 'ha-panel-history' && hass && typeof hass.formatEntityState === 'function') {
    const states = Object.values(hass.states || {});
    const door = states.find((st) => st && typeof st.entity_id === 'string' && st.entity_id.startsWith('binary_sensor.') && st.attributes && st.attributes.device_class === 'door');
    let fmtReady = true;
    if (door) {
      try {
        const s = String(hass.formatEntityState({ ...door, state: 'off' }));
        if (s === 'off') fmtReady = false;
      } catch (e) { fmtReady = false; }
    }
    if (!fmtReady) pending++;
    else {
      // ha-panel-history computes timeline state_localize inside _getHistory() when history/stream answers and never
      // re-computes it when entity_component translations arrive later (run 49124257783: narrow/history-panel-stored-dark
      // kept raw "off" while Vitro drew "Closed"). Track the expected formatted signature across all timeline points so
      // staggered entity translations trigger another refresh. Because _getHistory() starts a subscription and resolves
      // before its callback applies _stateHistory, wait for the localized data to land before starting the redraw wait,
      // and restore the prior populated history (relocalized) if the replacement subscription fails (#2251).
      const inspectTimeline = () => {
        const hasTimeline = Boolean(el._stateHistory && Array.isArray(el._stateHistory.timeline) && el._stateHistory.timeline.length > 0);
        if (!hasTimeline) return { hasTimeline: false, stale: false, fmtSig: '' };
        const sigParts = [];
        let stale = false;
        for (const tl of el._stateHistory.timeline) {
          const st = tl && hass.states && hass.states[tl.entity_id];
          if (!st || !Array.isArray(tl.data)) continue;
          for (const pt of tl.data) {
            if (!pt || pt.state == null) continue;
            let expected = pt.state_localize;
            try { expected = String(hass.formatEntityState({ ...st, state: pt.state })); } catch (e) { /* keep current */ }
            sigParts.push(`${tl.entity_id}:${pt.state}=${expected}`);
            if (pt.state_localize !== expected) stale = true;
          }
        }
        return { hasTimeline: true, stale, fmtSig: sigParts.join('|') };
      };
      const snapshotHistory = (history) => ({
        ...history,
        timeline: history.timeline.map((tl) => (tl && Array.isArray(tl.data)
          ? { ...tl, data: tl.data.map((pt) => (pt ? { ...pt } : pt)) }
          : tl)),
      });
      const relocalizeHistory = (history) => ({
        ...history,
        timeline: history.timeline.map((tl) => {
          const st = tl && hass.states && hass.states[tl.entity_id];
          if (!st || !Array.isArray(tl.data)) return tl;
          return {
            ...tl,
            data: tl.data.map((pt) => {
              if (!pt || pt.state == null) return pt;
              try { return { ...pt, state_localize: String(hass.formatEntityState({ ...st, state: pt.state })) }; } catch (e) { return pt; }
            }),
          };
        }),
      });
      const startRedrawWait = (tracker) => {
        tracker.phase = 'redrawing';
        const hasAsync = Boolean(
          (el.updateComplete && typeof el.updateComplete.then === 'function')
          || typeof requestAnimationFrame === 'function',
        );
        if (!hasAsync) {
          tracker.phase = 'done';
          return;
        }
        Promise.resolve(el.updateComplete)
          .then(() => {
            const charts = el.shadowRoot && find(el.shadowRoot, 'state-history-charts');
            return charts && charts.updateComplete;
          })
          .then(() => (typeof requestAnimationFrame === 'function'
            ? new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)))
            : undefined))
          .catch(() => {})
          .finally(() => {
            if (el.__gwHistoryRefresh === tracker) tracker.phase = 'done';
          });
      };
      const restoreBackup = (tracker) => {
        if (tracker.backup) {
          el._stateHistory = relocalizeHistory(tracker.backup);
          if ('_error' in el) el._error = undefined;
          if ('_isLoading' in el) el._isLoading = false;
          if (typeof el.requestUpdate === 'function') el.requestUpdate();
        }
        startRedrawWait(tracker);
      };
      const advanceAwaiting = (tracker) => {
        if (el.__gwHistoryRefresh !== tracker || tracker.phase !== 'awaiting-data') return;
        const cur = inspectTimeline();
        if (tracker.fetchFailed || Boolean(el._error) || (!cur.hasTimeline && !el._isLoading && tracker.fetchSettled)) {
          restoreBackup(tracker);
        } else if (cur.hasTimeline && !cur.stale && !el._isLoading && tracker.fetchSettled) {
          startRedrawWait(tracker);
        }
      };

      const cur = inspectTimeline();
      const state = el.__gwHistoryRefresh;
      if (state && state.phase === 'redrawing') {
        pending++;
      } else if (state && state.phase === 'awaiting-data') {
        advanceAwaiting(state);
        pending++;
      } else if (cur.hasTimeline && cur.stale) {
        if (!state || state.sig !== cur.fmtSig) {
          const tracker = {
            sig: cur.fmtSig,
            phase: 'awaiting-data',
            backup: snapshotHistory(el._stateHistory),
            fetchSettled: false,
            fetchFailed: false,
          };
          el.__gwHistoryRefresh = tracker;
          if (typeof el._getHistory === 'function') {
            let ret;
            try {
              ret = el._getHistory();
            } catch (e) {
              tracker.fetchFailed = true;
              tracker.fetchSettled = true;
            }
            if (ret && typeof ret.then === 'function') {
              ret.then(
                () => {
                  if (el.__gwHistoryRefresh !== tracker) return;
                  tracker.fetchSettled = true;
                  advanceAwaiting(tracker);
                },
                () => {
                  if (el.__gwHistoryRefresh !== tracker) return;
                  tracker.fetchFailed = true;
                  tracker.fetchSettled = true;
                  advanceAwaiting(tracker);
                },
              );
            } else {
              tracker.fetchSettled = true;
              advanceAwaiting(tracker);
            }
          } else {
            restoreBackup(tracker);
          }
        }
        pending++;
      }
    }
  }
  let pickerOpen = false;
  let pickerEl = null;
  let zoomPending = false;
  const action = opts.panelAction;
  const filterTag = {
    filter_integrations: 'ha-filter-integrations',
    filter_types: 'ha-filter-entity-types',
    filter_types_scrolled: 'ha-filter-entity-types',
    filter_causes: 'ha-filter-logbook-causes',
  }[action];
  if (filterTag) {
    const filter = find(el.shadowRoot, filterTag);
    const root = filter?.shadowRoot;
    if (!filter?.expanded) {
      const summary = find(root, 'ha-expansion-panel')?.shadowRoot?.querySelector('#summary');
      if (!pending && summary && !summary.disabled && window.__gwOpeningFilter !== filter) {
        window.__gwOpeningFilter = filter;
        summary.click();
      }
      pending++;
    } else if (!find(root, 'ha-list-selectable')) {
      // HA renders the list once its data arrives, even when no options match.
      pending++;
    } else if (opts.panelSearch && filter._filter !== opts.panelSearch.toLowerCase()) {
      const input = find(root, 'input');
      if (input && input.value !== opts.panelSearch) {
        input.focus?.();
        input.value = opts.panelSearch;
        input.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
        // Finish editing before comparing results. The device carets blink independently.
        input.blur();
      }
      pending++;
    } else if (action === 'filter_types_scrolled') {
      const scroller = find(el.shadowRoot, 'ha-filter-pane')?.shadowRoot?.querySelector('.content.ha-scrollbar');
      if (!scroller) pending++;
      else if (scroller.scrollTop + scroller.clientHeight < scroller.scrollHeight - 1) {
        scroller.scrollTop = scroller.scrollHeight;
        pending++;
      }
    }
  }
  if (action === 'zoom') {
    // The part of the charts their zoom bar shows (#3783), once they're there; then their animation to it. Charts made
    // since don't have it, so what counts is the window each one says it shows.
    const bases = inside.filter((e) => e.localName === 'ha-chart-base');
    const applied = bases.length > 0 && bases.every((b) => b._zoomRange?.[0] === 40 && b._zoomRange?.[1] === 60);
    const since = window.__gwZoomed ? performance.now() - window.__gwZoomed : Infinity;
    if (!pending && bases.length && !applied && since > 3000) {
      el._zoomSliderChanged({ detail: { start: 40, end: 60 } });
      window.__gwZoomed = performance.now();
    }
    zoomPending = !applied || since < 1500;
    if (zoomPending) pending++;
  }
  if (opts.panelAction === 'add_target') {
    const findAll = (root, name, out = []) => {
      if (!root) return out;
      for (const e of root.querySelectorAll('*')) {
        if (e.localName === name) out.push(e);
        if (e.shadowRoot) findAll(e.shadowRoot, name, out);
      }
      return out;
    };
    const tp = find(el.shadowRoot, 'ha-target-picker');
    const gp = tp && tp.shadowRoot && tp.shadowRoot.querySelector('ha-generic-picker');
    pickerEl = gp || null;
    const combo = gp && gp.shadowRoot && find(gp.shadowRoot, 'ha-picker-combo-box');
    const overlayEl = gp && gp.shadowRoot && (
      find(gp.shadowRoot, 'wa-drawer') ||
      find(gp.shadowRoot, 'wa-popover') ||
      find(gp.shadowRoot, 'ha-bottom-sheet') ||
      combo
    );
    const isVisible = (node) => {
      if (!node) return false;
      if ('open' in node && node.open === false) return false;
      const r = typeof node.getBoundingClientRect === 'function' ? node.getBoundingClientRect() : null;
      if (!r || r.width <= 0 || r.height <= 0) return false;
      const cs = typeof getComputedStyle === 'function' ? getComputedStyle(node) : null;
      return !cs || (cs.display !== 'none' && cs.visibility !== 'hidden' && cs.opacity !== '0');
    };
    const comboVisible = isVisible(combo);
    const overlayVisible = comboVisible || isVisible(overlayEl);
    if (overlayVisible) window.__gwPanelPickerOpened = true;
    const rowCount = combo && combo.shadowRoot ? findAll(combo.shadowRoot, 'ha-combo-box-item').length : 0;
    const hasEmpty = Boolean(
      combo && combo.shadowRoot && (
        combo.shadowRoot.querySelector('.empty-search') ||
        (!combo._loading && Array.isArray(combo._items) && combo._items.length === 0)
      )
    );
    const overlayReady = comboVisible && (rowCount > 0 || hasEmpty);
    if (overlayReady) {
      const sf = combo.shadowRoot.querySelector('ha-input-search');
      const input = sf && sf.shadowRoot && find(sf.shadowRoot, 'input');
      // The caret blinks even with an empty query. Keep the focused field and its styling (#2220).
      if (opts.freeze && input?.style) input.style.caretColor = 'transparent';
      if (opts.panelSearch && window.__gwPanelSearched !== opts.panelSearch) {
        if (sf) {
          if (typeof sf.focus === 'function') sf.focus();
          sf.value = opts.panelSearch;
          if (input) {
            if (typeof input.focus === 'function') input.focus();
            input.value = opts.panelSearch;
            input.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
          } else {
            // Dispatch only `input` (never `value-changed`, which bubbles to ha-generic-picker and closes it).
            sf.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
          }
          window.__gwPanelSearched = opts.panelSearch;
          window.__gwPanelSearchedAt = performance.now();
        }
        pending++;
      } else if (opts.panelSearch && window.__gwPanelSearchedAt && performance.now() - window.__gwPanelSearchedAt < 600) {
        pending++;
      } else {
        // Wait for brand images inside the picker list (including inside virtualized shadow roots) to finish loading.
        const imgsLoading = findAll(combo.shadowRoot, 'img').filter((img) => !img.complete).length;
        pending += imgsLoading;
        pickerOpen = true;
      }
    } else {
      const needEntries = Object.values((hass && hass.devices) || {})
        .map((d) => d && d.primary_config_entry)
        .filter(Boolean);
      const firstAt = window.__gwPanelFirstAt || (window.__gwPanelFirstAt = performance.now());
      const entriesReady = !needEntries.length || performance.now() - firstAt > 4000 || Boolean(
        tp && tp._configEntryLookup &&
        needEntries.every((id) => Boolean(tp._configEntryLookup[id])) &&
        tp._brandsAccessToken
      );
      const readyToOpen = pending === 0 && entriesReady;
      pending++;
      const asked = window.__gwPanelAction;
      // Re-click Add target only when the overlay has never opened and is not currently visible; a slow open (> 5 s)
      // or zero-result search must never toggle an open picker closed.
      if (!overlayVisible && !window.__gwPanelPickerOpened && readyToOpen && gp && (!asked || performance.now() - asked > 5000)) {
        const btn = gp.shadowRoot && gp.shadowRoot.querySelector('ha-button');
        if (btn && !btn.disabled) {
          btn.click();
          window.__gwPanelAction = performance.now();
        }
      }
    }
  }
  return { el, pending, pickerOpen, pickerEl, zoomPending, missingStrategyText, emptyStrategy };
}

/**
 * Dashboard header, overflow menu, and docked/overlay sidebar state on HA's page (#2211): waits for `hui-root` +
 * `.header` + translations, applies the requested `dockedSidebar` mode (`always_hidden`, `docked`, `auto`), and once
 * ready triggers `opts.chrome.action` (`overflow` or `drawer`) at most once without double-toggling.
 * Runs inside HA's page: self-contained, as [pageProbe].
 */
export function chromeState(opts, panelInfo) {
  if (!opts || !opts.chrome) return null;
  const find = (root, name) => {
    if (!root) return null;
    for (const e of root.querySelectorAll('*')) {
      if (e.localName === name) return e;
      if (e.shadowRoot) { const f = find(e.shadowRoot, name); if (f) return f; }
    }
    return null;
  };
  const shown = (el) => {
    if (!el) return false;
    const r = typeof el.getBoundingClientRect === 'function' ? el.getBoundingClientRect() : null;
    if (!r || !(r.width > 0 && r.height > 0)) return false;
    const cs = typeof getComputedStyle === 'function' ? getComputedStyle(el) : null;
    return !cs || (cs.display !== 'none' && cs.visibility !== 'hidden' && cs.opacity !== '0');
  };
  const ha = document.querySelector('home-assistant');
  const hass = ha && ha.hass;
  const main = find(document, 'home-assistant-main');
  const hui = find(document, 'hui-root');
  const topBar = hui ? null : find(document, 'ha-top-app-bar-fixed');
  const headerRoot = hui ? hui.shadowRoot : topBar && topBar.shadowRoot;
  const headerEl = headerRoot && headerRoot.querySelector(hui ? '.header' : '.top-app-bar');
  if (!main || !headerRoot || !shown(headerEl)) {
    if (typeof window !== 'undefined') window.__gwOverflowStable = null;
    return { loaded: false, pending: 1, headerEl: null, toggleEl: null, actionsEl: null, dropdownEl: null, menuEl: null, menuOpen: false, sidebarEl: null, sidebarVisible: false };
  }
  let pending = 0;
  const lang = hass && hass.language;
  const res = (ha && ha.__resources && lang && ha.__resources[lang]) || (hass && hass.resources && lang && hass.resources[lang]);
  const hasKey = (key) => {
    if (res && res[key]) return true;
    if (hass && typeof hass.localize === 'function') {
      try { const v = hass.localize(key); return Boolean(v && v !== key); } catch (e) { return false; }
    }
    return false;
  };
  if (ha && ha.__coreProgress) pending++;
  if (ha && ha.__inflightFragmentTranslations && ha.__inflightFragmentTranslations.size > 0) pending++;
  if (!hasKey('ui.sidebar.sidebar_toggle')) pending++;
  // Wait for the underlying dashboard cards to lay out so chrome captures never race the view underneath (#2211).
  // Skip hidden cards (such as Energy's uncompared energy-compare card) by checking for any shown hui-card.
  const hasShownCard = (root) => {
    if (!root) return false;
    for (const e of root.querySelectorAll('*')) {
      if (e.localName === 'hui-card' && shown(e)) return true;
      if (e.shadowRoot && hasShownCard(e.shadowRoot)) return true;
    }
    return false;
  };
  const viewRoot = hui ? hui.shadowRoot : find(document, 'hui-view');
  if (!panelInfo?.emptyStrategy && !hasShownCard(viewRoot)) pending++;

  const wantDock = opts.chrome.sidebar || 'always_hidden';
  if (hass && hass.dockedSidebar && hass.dockedSidebar !== wantDock) {
    if (window.__gwChromeDock !== wantDock) {
      main.dispatchEvent(new CustomEvent('hass-dock-sidebar', { detail: { dock: wantDock }, bubbles: true, composed: true }));
      window.__gwChromeDock = wantDock;
    }
    pending++;
  }

  const menuBtn = headerRoot.querySelector('ha-menu-button');
  const backBtn = headerRoot.querySelector('ha-icon-button-arrow-prev');
  const navHost = shown(menuBtn) ? menuBtn : shown(backBtn) ? backBtn : null;
  const toggleBtn = (navHost && navHost.shadowRoot && navHost.shadowRoot.querySelector('ha-icon-button')) || navHost;
  const toggleEl = navHost && shown(toggleBtn) ? toggleBtn : null;
  const actionsEl = hui ? hui.shadowRoot.querySelector('.action-items') : null;

  const drawerEl = main.shadowRoot && main.shadowRoot.querySelector('ha-drawer');
  const sidebarEl = find(main.shadowRoot || document, 'ha-sidebar');
  const sbRect = sidebarEl && typeof sidebarEl.getBoundingClientRect === 'function' ? sidebarEl.getBoundingClientRect() : null;
  const sbOnscreen = Boolean(sbRect && sbRect.width > 0 && sbRect.height > 0 && sbRect.right > 0 && sbRect.left < innerWidth && shown(sidebarEl));
  const isNarrow = innerWidth <= 870;

  // Report observed onscreen sidebar geometry unconditionally so ChromeRegion judges width/position mismatches
  // instead of discarding them; keep readiness (pending) separate for the requested dock/drawer state (#2211).
  const sidebarVisible = sbOnscreen;
  if (opts.chrome.action === 'drawer') {
    if (!(sbOnscreen && (!drawerEl || drawerEl.open !== false) && sbRect.left >= -1)) {
      pending++;
      if (!window.__gwChromeDrawerOpened && pending === 1) {
        main.dispatchEvent(new CustomEvent('hass-toggle-menu', { detail: { open: true }, bubbles: true, composed: true }));
        window.__gwChromeDrawerOpened = true;
      }
    }
  } else if (!isNarrow && (wantDock === 'docked' || wantDock === 'auto')) {
    const dockedReady = wantDock === 'docked' ? sbRect && sbRect.width >= 160 : sbRect && sbRect.width >= 20 && sbRect.width <= 120;
    if (!sbOnscreen || !dockedReady) {
      pending++;
    }
  }

  const OVERFLOW_STABLE_MS = 1000;
  const loc = (typeof window !== 'undefined' && window.location) || (typeof location !== 'undefined' ? location : null);
  const path = loc && typeof loc.pathname === 'string' ? loc.pathname : '';
  const trigger = hui && hui.shadowRoot && hui.shadowRoot.querySelector('#dashboardmenu');
  const triggerDropdown = trigger && typeof trigger.closest === 'function' ? trigger.closest('ha-dropdown') : null;
  // Timed by performance.now() because holdClock freezes Date.now() during parity runs.
  const now = typeof performance !== 'undefined' && typeof performance.now === 'function' ? performance.now() : Date.now();
  let overflowStable = false;
  if (typeof window !== 'undefined') {
    if (triggerDropdown && shown(trigger)) {
      const r = trigger.getBoundingClientRect();
      const prev = window.__gwOverflowStable;
      const same = prev
        && prev.path === path
        && prev.header === headerEl
        && prev.trigger === trigger
        && prev.dropdown === triggerDropdown
        && Math.abs(prev.x - r.left) <= 1
        && Math.abs(prev.y - r.top) <= 1
        && Math.abs(prev.w - r.width) <= 1
        && Math.abs(prev.h - r.height) <= 1;
      if (same) {
        overflowStable = now - prev.since >= OVERFLOW_STABLE_MS;
      } else {
        window.__gwOverflowStable = {
          path, header: headerEl, trigger, dropdown: triggerDropdown,
          x: r.left, y: r.top, w: r.width, h: r.height, since: now,
        };
      }
    } else {
      window.__gwOverflowStable = null;
    }
  }

  let dropdownEl = null;
  let menuEl = null;
  let menuOpen = false;
  let overflowTap;
  let overflowReason;
  if (opts.chrome.action === 'overflow') {
    dropdownEl = triggerDropdown;
    menuEl = dropdownEl && dropdownEl.shadowRoot && (dropdownEl.shadowRoot.querySelector('#menu') || dropdownEl.shadowRoot.querySelector('[part="menu"]'));
    // ha-dropdown.showMenu selects the trigger, but ha-icon-button paints its circle *behind*
    // ha-button's .button. Its :active fill covers the circle until release and then fades (#5270).
    const selectedProblem = () => {
      if (!trigger.hasAttribute('selected')) return 'not selected';
      const button = trigger.shadowRoot?.querySelector('ha-button');
      const base = button?.shadowRoot?.querySelector('.button');
      if (!base) return 'no button';
      if (base.matches(':active')) return 'still :active';
      const fill = getComputedStyle(base).backgroundColor;
      if (fill !== 'rgba(0, 0, 0, 0)' && fill !== 'transparent') return `fill not clear (${fill})`;
      const circleOpacity = getComputedStyle(button, '::after').opacity;
      if (circleOpacity !== '0.1') return `not selected (circle opacity ${circleOpacity})`;
      return null;
    };
    const problem = !dropdownEl
      ? 'no dropdown'
      : !dropdownEl.open
        ? 'menu closed'
        : !shown(menuEl)
          ? 'menu hidden'
          : selectedProblem();
    if (!problem) {
      menuOpen = true;
    } else {
      pending++;
      overflowReason = problem;
      // Android taps the trigger once the path and header/trigger stay the same (#5681).
      // Scripted showMenu() or click() leaves the first item :focus-visible.
      if (pending === 1 && dropdownEl && !dropdownEl.open && shown(trigger) && overflowStable) {
        const r = trigger.getBoundingClientRect();
        overflowTap = { x: r.left + r.width / 2, y: r.top + r.height / 2 };
      }
    }
  }

  return { loaded: true, pending, headerEl, toggleEl, actionsEl, dropdownEl, menuEl, menuOpen, overflowTap, overflowReason, sidebarEl, sidebarVisible };
}

/**
 * HA's masonry columns, laid out with every card's settled size. `hui-masonry-view` puts each card in the first column
 * under 5 rows, else the shortest (the first of a tie), by its `getCardSize()`, asked each time it builds its columns.
 * The answer can depend on when it's asked: HA takes 1 for one that takes over 500 ms (`compute-card-size.ts`:
 * `promiseTimeout(500, …).catch(() => 1)`), and a card inside a container answers without a state object until the
 * container is on the page (a container passes `hass` on only once connected), so a Mushroom light card in a
 * stack-in-card weighs 1 on HA's first pass and 2 on any pass after. Whether HA builds its columns again after its
 * first pass (a card that fires `card-updated`, as a custom card defined late does) is a race: the emulator showed
 * both, on the same wall panel (`r-wall-panel`: its fan card in the first column after one pass, the third after two).
 *
 * So for each masonry view: every card's size asked again, without HA's 500 ms limit (up to [SIZE_WAIT_MS]), placed by
 * HA's own rule, and compared with the columns HA built. When they differ and HA has placed every card, HA is asked to
 * lay the view out again the way it does when a card changes: the card fires `card-updated`, which `hui-view` answers
 * with a new `cards` list, and `hui-masonry-view` builds its columns again (its `_createColumns`, which keeps the
 * columns and moves only the cards whose place changed). Nothing but HA's own code moves a card. At most
 * [MAX_RELAYOUTS] times a page, and never on a capture's probe (`freeze`), which only reads.
 *
 * Returns `pending` (cards not where their settled sizes put them, or 1 while HA is still placing cards or a card's size
 * isn't known yet: the run waits on it as on its other flags), `relayouts` (this page's, in all), each view's
 * `columns` (card indices per column), `sizes`, `differs` (cards off their place now) and `before` (the columns HA had
 * built before its first re-layout, null when it needed none), and `columnOf`, each card's column (index in HA's `#columns`), which the probe adds to its
 * slots. Runs inside HA's page: self-contained, as [pageProbe].
 */
export async function masonrySettle(opts) {
  const MAX_RELAYOUTS = 3;
  const SIZE_WAIT_MS = 5000;
  const WAIT_PLACED_MS = 4000;
  const views = [];
  const walk = (r) => r.querySelectorAll('*').forEach((e) => { if (e.localName === 'hui-masonry-view') views.push(e); if (e.shadowRoot) walk(e.shadowRoot); });
  walk(document);
  const columnOf = new Map();
  const firstBuilt = window.__gwMasonryBefore || (window.__gwMasonryBefore = new WeakMap());
  const out = { pending: 0, relayouts: window.__gwMasonryRelayouts || 0, views: [], columnOf };
  if (!views.length) return out;
  // hui-masonry-view's getColumnIndex, as it is.
  const columnIndex = (sizes, size) => {
    let min = 0;
    for (let i = 0; i < sizes.length; i++) {
      if (sizes[i] < 5) { min = i; break; }
      if (sizes[i] < sizes[min]) min = i;
    }
    sizes[min] += size;
    return min;
  };
  const late = {};
  const within = (p, ms) => Promise.race([Promise.resolve(p), new Promise((ok) => setTimeout(() => ok(late), ms))]);
  // A card's size as hui-card answers it (`computeCardSize` of its element), without the 500 ms limit: undefined
  // while it isn't known (no answer within SIZE_WAIT_MS, or a card whose code isn't defined yet). An element that
  // never answered isn't waited on again on this page, so the capture's probes don't each wait for it.
  const never = window.__gwMasonryNever || (window.__gwMasonryNever = new WeakSet());
  const realSize = async (card) => {
    const el = card._element;
    if (!el) return 1;
    if (never.has(el)) return undefined;
    if (typeof el.getCardSize === 'function') {
      try {
        const s = await within(el.getCardSize(), SIZE_WAIT_MS);
        if (s === late) never.add(el);
        return s === late ? undefined : s;
      } catch (e) { return 1; }
    }
    return customElements.get(el.localName) ? 1 : undefined;
  };
  // Where the settled sizes put each card: HA's columns (min(columns, cards)), the empty ones removed as HA removes them.
  const expected = (sizes, columns) => {
    const n = Math.min(columns, sizes.length);
    const acc = new Array(n).fill(0);
    const lists = Array.from({ length: n }, () => []);
    sizes.forEach((s, i) => lists[columnIndex(acc, s)].push(i));
    return lists.filter((l) => l.length);
  };
  const placed = (view) => {
    const root = view.shadowRoot && view.shadowRoot.getElementById('columns');
    if (!root) return null;
    const cards = view.cards || [];
    const cols = [...root.children].map((c) => [...c.children].map((k) => cards.indexOf(k)).filter((i) => i >= 0));
    return cols.flat().length === cards.length ? cols : null;
  };
  const differing = (actual, want) => {
    const at = new Map();
    want.forEach((l, c) => l.forEach((i, k) => at.set(i, `${c}/${k}`)));
    let n = 0;
    actual.forEach((l, c) => l.forEach((i, k) => { if (at.get(i) !== `${c}/${k}`) n++; }));
    return n;
  };
  for (const view of views) {
    const cards = view.cards || [];
    // passes: how many times HA has built the columns (its own `_createColumnsIteration`), ours included.
    const info = { columns: null, sizes: null, differs: 0, relayouts: 0, before: null, passes: view._createColumnsIteration ?? null };
    out.views.push(info);
    if (!cards.length) continue;
    // HA hasn't counted its columns yet, or is still placing cards (its own pass awaits each card's size in turn).
    if (!view._columns || view.lovelace?.editMode) { out.pending += 1; continue; }
    let actual = placed(view);
    if (!actual) { out.pending += 1; continue; }
    const sizes = await Promise.all(cards.map(realSize));
    info.sizes = sizes;
    if (sizes.some((s) => s === undefined)) { out.pending += 1; continue; }
    const want = expected(sizes, view._columns);
    info.differs = differing(actual, want);
    if (info.differs && !(opts && opts.freeze) && (window.__gwMasonryRelayouts || 0) < MAX_RELAYOUTS) {
      window.__gwMasonryRelayouts = (window.__gwMasonryRelayouts || 0) + 1;
      info.relayouts++;
      // What HA had built before its first re-layout, for the run's record (kept for the page's later probes).
      if (!firstBuilt.has(view)) firstBuilt.set(view, actual.map((l) => l.slice()));
      // hui-card's own event (HA's fireEvent: bubbling, composed), from the view's first card.
      const ev = new Event('card-updated', { bubbles: true, composed: true });
      ev.detail = {};
      cards[0].dispatchEvent(ev);
      // HA places the cards again one size at a time: until they sit where the settled sizes put them, or WAIT_PLACED_MS.
      // By performance.now(): the page's Date stands still (holdClock), so a limit counted by it never comes.
      const t0 = performance.now();
      while (performance.now() - t0 < WAIT_PLACED_MS) {
        await new Promise((ok) => setTimeout(ok, 100));
        const now = placed(view);
        if (now && !differing(now, want)) break;
      }
      actual = placed(view) || actual;
      info.differs = actual ? differing(actual, want) : cards.length;
    }
    info.columns = actual;
    info.before = firstBuilt.get(view) || null;
    info.passes = view._createColumnsIteration ?? null;
    actual.forEach((l, c) => l.forEach((i) => columnOf.set(cards[i], c)));
    out.pending += info.differs;
  }
  out.relayouts = window.__gwMasonryRelayouts || 0;
  return out;
}

/**
 * HA's graph footers (`hui-graph-base`, the line under a sensor card or an entity card's graph footer), measured as HA
 * measures them on a page that is done loading, not as the page's timing left them.
 *
 * `hui-graph-base` has no ResizeObserver. It reads its own size in `_setCoordinates` (`_size`: `clientWidth`, and
 * `clientHeight || clientWidth / 5`), each time its coordinates change (the history arriving, and every minute), and
 * draws its svg in a viewBox of that size. The svg is as wide as the footer and as tall as that viewBox's ratio makes
 * it, and the footer is pinned to the card's bottom (a sections grid's `.with-fixed-footer`), so the line's rows follow
 * the ratio of the *last* measure. A mounted footer measures first on an empty base (`clientHeight` 0: a viewBox of
 * `w x w/5`, so an svg a fifth as tall as it is wide) and again once it has drawn (`clientHeight`: that svg's height,
 * rounded to a whole CSS px), and ends at `round(w) x round(w / 5)`. A measure taken at any other moment (a card that was
 * wider, or a base that was already drawn) keeps its own whole px of height, and every later measure keeps that too
 * (`round(w * h / w)` is `h` again), so a page the emulator drew slowly could keep a footer a device px or two taller
 * than the settled one and never correct it (the device run's `sensor-graph-quiet` at 498 and 672 px: the web's line
 * 1 and 2 px above the same line on a page that measured once, desktop Gecko at the same size and density).
 *
 * A footer whose points were laid out for another width than it has (the last point's x isn't its width) lays them out
 * again first, by HA's own `_computeCoordinates`: measuring the base alone would leave them in a part of the card.
 *
 * A footer whose viewBox isn't that settled one is measured again from the start, by HA's own `_setCoordinates` and
 * the page's own render: the svg hidden (the empty base's `clientHeight` 0), measured, shown and drawn, measured
 * again. Coordinates are never recomputed by us (the line's points are HA's). A capture's probe (`freeze`) measures only
 * a footer whose points were laid out for another width (HA's sections view can widen after the settle loop's last
 * probe); one whose only fault is its height it leaves. A footer that is loading, hidden or not drawn yet is left alone
 * and counted in `pending`.
 *
 * Returns `pending` (footers not drawn yet), `reset` (footers measured again now) and each footer's `width`, the
 * viewBox `was` and `now`, the width its `points` were laid out for and whether they were `recomputed`. Runs inside
 * HA's page: self-contained, as [pageProbe].
 */
export async function graphSettle(opts) {
  const bases = [];
  const walk = (r) => r.querySelectorAll('*').forEach((e) => { if (e.localName === 'hui-graph-base') bases.push(e); if (e.shadowRoot) walk(e.shadowRoot); });
  walk(document);
  const out = { pending: 0, reset: 0, graphs: [] };
  const frame = () => new Promise((ok) => requestAnimationFrame(() => ok()));
  const size = (b) => (b._size ? [b._size.width, b._size.height] : null);
  for (const b of bases) {
    const info = { width: b.clientWidth, was: size(b), now: null, reset: false };
    out.graphs.push(info);
    const svg = b.shadowRoot && b.shadowRoot.querySelector('svg');
    // Not drawn yet: HA has no size for it, or the history hasn't come (the shimmering line), or it isn't on the page.
    if (!b.isConnected || b.loading || !svg || !b._size || !b.coordinates || !b.clientWidth || typeof b._setCoordinates !== 'function') {
      if (b.isConnected && b.clientWidth) out.pending++;
      continue;
    }
    info.now = info.was;
    const w = b.clientWidth;
    // Points computed for another width than the footer has now: `hui-graph-header-footer` lays its points out in its own
    // `clientWidth` (the last point's x is that width), when its history arrives and every minute. A footer that took its
    // points while its card was narrower (a section not at its width yet) keeps them, and its base, measuring in the same
    // moment, drew them in a viewBox of that narrow width, which the svg stretches over the card as it is: a line that
    // fills it. Measuring the base again at the card's width alone would leave those points in a fraction of the card
    // (the device run's `s-sensor-graph-line` at 324 and 498 px: HA's line and fill ended 149 px in, the width of the
    // 150 px card). So the footer lays its points out again first, by HA's own `_computeCoordinates`, as its next
    // minute's redraw does; they are never recomputed by us.
    const host = b.getRootNode().host;
    // Tile trends and temperature forecasts also use hui-graph-base. Their height comes from the feature,
    // so measuring them as footers resets every graph on every probe, two frames apiece.
    if (host?.localName !== 'hui-graph-header-footer') continue;
    const xs = b.coordinates.map((c) => c && c[0]).filter((x) => Number.isFinite(x));
    const laidOutFor = xs.length ? Math.max(...xs) : w;
    info.points = Math.round(laidOutFor);
    const wrongWidth = Math.abs(laidOutFor - w) > 1 && typeof host._computeCoordinates === 'function';
    if (!wrongWidth && b._size.width === w && b._size.height === Math.round(w / 5)) continue;
    // A capture's probe (`freeze`) leaves a footer whose only fault is its height: that's a px or two, and the settle loop
    // measures it. Points from another width it lays out again too, as HA's next minute's redraw would: HA's sections view
    // lays every section out in one 150 px column until its ResizeObserver first reports, a footer whose history arrives
    // in that moment lays its points out in 149 px, and when the view widens only after the settle loop's last probe, the
    // capture kept 149-wide points stretched over the card (CI runs 47587930131, 47620370192 and 47621362163:
    // sensor-graph-quiet, sensor-graph-no-state-class and s-sensor-limits-min-1000-max-1030 at 498 and 672 px). The capture
    // takes its screenshot only once later ones agree, so a footer drawn again here is captured as it now stands.
    if (opts && opts.freeze && !wrongWidth) continue;
    if (wrongWidth) {
      host._computeCoordinates();
      await host.updateComplete;
      await b.updateComplete;
      await frame();
      info.recomputed = true;
    }
    // The first measure, on an empty base: hidden, the svg leaves the host no height. HA's own method, then its own
    // render at that size.
    if (b._cancelAnimation) b._cancelAnimation();
    b._size = undefined;
    svg.style.display = 'none';
    b._setCoordinates(b.coordinates);
    if (b._cancelAnimation) b._cancelAnimation();
    b.requestUpdate();
    await b.updateComplete;
    (b.shadowRoot.querySelector('svg') || svg).style.removeProperty('display');
    svg.style.removeProperty('display');
    await frame();
    // The second, of the svg that drew: its height, in whole px.
    b._setCoordinates(b.coordinates);
    if (b._cancelAnimation) b._cancelAnimation();
    // HA glides the line from where it was to its new points; the points are the same, so it stays.
    b._displayCoordinates = b.coordinates;
    b.requestUpdate();
    await b.updateComplete;
    await frame();
    info.now = size(b);
    info.reset = true;
    out.reset++;
  }
  return out;
}

/**
 * Every shadow root with a `:host … :has(…)` rule matched again, so GeckoView draws the state its elements are in now,
 * as a fresh render and every other engine do.
 *
 * Gecko doesn't invalidate a `:has()` whose subject follows `:host` in a shadow tree when the relative selector's
 * state changes (docs/research/vitro-device-parity.md, "The checkboxes: GeckoView's bug"; `debug/has-disabled.html`).
 * Web Awesome's checkbox, which `ha-checkbox` extends, draws its disabled look that way
 * (`:host [part~=base]:has(input:disabled){opacity:.5}`), and HA's to-do and shopping list cards flip each item's
 * checkbox's `disabled` in place when their entity goes unavailable or comes back. Whether GeckoView then matches the
 * rule again varied from run to run (#1796): CI's `t-todo-list-available-to-unavailable` drew its checkboxes at the
 * opacity they had before the change on one run and at the end state's on the next, at every width, with the page's
 * flags and timings alike.
 *
 * A change to a shadow root's style sheets makes Gecko match every element in it again: each such root adopts one
 * more, empty, sheet and then its own again, in the same task (no layout, no DOM change, nothing HA sees). Desktop
 * Firefox 161 then reads 0.5 for a checkbox disabled after its first style and 1 for one enabled again, where it
 * otherwise keeps the first. Other engines already match the rule again, so it changes nothing there. A root's sheets
 * are its adopted ones, its `<style>`s and its `<link rel=stylesheet>`s (one from another origin, whose rules can't be
 * read, is left out). Each sheet is read once a probe, not once a page: one changed since (`insertRule`,
 * `replaceSync`) is read again, and Lit shares one sheet among a component's every instance.
 *
 * Returns `restyled`: the shadow roots matched again now. Runs inside HA's page: self-contained, as [pageProbe].
 */
export function hasSettle() {
  const memo = new Map();
  const rulesHave = (rules) => {
    for (const rule of rules) {
      const sel = rule.selectorText;
      if (typeof sel === 'string' && sel.includes(':host') && sel.includes(':has(')) return true;
      if (rule.cssRules && rulesHave(rule.cssRules)) return true;
    }
    return false;
  };
  const sheetHas = (sheet) => {
    if (!sheet) return false;
    if (memo.has(sheet)) return memo.get(sheet);
    let v = false;
    try { v = rulesHave(sheet.cssRules); } catch (e) { /* a sheet whose rules can't be read */ }
    memo.set(sheet, v);
    return v;
  };
  const roots = [];
  const walk = (r) => r.querySelectorAll('*').forEach((e) => { if (e.shadowRoot) { roots.push(e.shadowRoot); walk(e.shadowRoot); } });
  walk(document);
  let empty = null;
  let restyled = 0;
  for (const r of roots) {
    // A copy: adoptedStyleSheets is a live array, which the write below would grow.
    const own = [...(r.adoptedStyleSheets || [])];
    if (!own.some(sheetHas) && ![...r.querySelectorAll('style, link[rel~=stylesheet i]')].some((s) => sheetHas(s.sheet))) continue;
    if (!empty) empty = new CSSStyleSheet();
    r.adoptedStyleSheets = [...own, empty];
    r.adoptedStyleSheets = own;
    restyled++;
  }
  return { restyled };
}

/**
 * apexcharts-card's charts (apexcharts 5, bundled in apexcharts-card 2.2.3), drawn at the width their element has, as
 * apexcharts draws them once its own resize handling has caught up.
 *
 * apexcharts sizes a chart of width '100%' by its element (`el`: its clientWidth less its horizontal padding) when it
 * draws, and draws again when its parent resizes, but only once its opening animation has ended
 * (`_parentResizeCallback` checks `animationEnded`): a resize that comes during the animation is dropped for good. HA's
 * sections view lays every section out in one 150 px column until its ResizeObserver first reports, so a chart that
 * drew then and whose section widened during its animation kept the narrow chart in a wide card (the device run's
 * `x-census-apexcharts-card-donut-title` at 498 px: HA's card 288 px tall, the 150 px card's height, against 451; CI
 * runs 47600060702, 47620370192 and 47624490255).
 *
 * A chart whose drawn width (`w.globals.svgWidth`) differs from its element's by more than 1 px is drawn again by
 * apexcharts' own resize path (`_windowResize`, what a window resize calls: a redraw 150 ms later, at the element's
 * width then), once per width, and counts in `pending` until it has; the settle loop waits for it as for a chart not
 * drawn yet (`chartsPending`). A capture's probe (`freeze`) does the same: the view can widen after the settle loop's
 * last probe, and the capture keeps a screenshot only once later ones agree. A chart with a width of its own in its
 * config, or with no chart yet, is left alone. Never HA's charts (ECharts, `ha-chart-base`), which resize themselves.
 * Leaving HA's sections view to lay out as it does matters: a card that measures itself once on its first update (the
 * tile's media playback feature) is narrow on every panel's first load, and Vitro draws it so.
 *
 * Returns `pending` and each chart's element `width`, the width it was `drawn` at and whether it was `resized` now.
 * Runs inside HA's page: self-contained, as [pageProbe].
 */
export function apexSettle(opts) {
  const cards = [];
  const walk = (r) => r.querySelectorAll('*').forEach((e) => { if (e.localName === 'apexcharts-card') cards.push(e); if (e.shadowRoot) walk(e.shadowRoot); });
  walk(document);
  const out = { pending: 0, charts: [] };
  for (const card of cards) {
    const chart = card._apexChart;
    const el = chart && chart.el;
    const g = chart && chart.w && chart.w.globals;
    if (!el || !g || !el.isConnected || !el.clientWidth || typeof chart._windowResize !== 'function') continue;
    if (String(chart.w.config && chart.w.config.chart && chart.w.config.chart.width) !== '100%') {
      out.charts.push({ width: null, drawn: g.svgWidth, resized: false });
      continue;
    }
    const cs = getComputedStyle(el);
    const width = Math.round(el.clientWidth - (parseFloat(cs.paddingLeft) || 0) - (parseFloat(cs.paddingRight) || 0));
    const info = { width, drawn: g.svgWidth, resized: false };
    out.charts.push(info);
    if (!(Math.abs(g.svgWidth - width) > 1)) { delete card.__gwApexResizedFor; continue; }
    out.pending++;
    // Once per width: a probe while the redraw is on its way would push apexcharts' 150 ms debounce back again.
    if (card.__gwApexResizedFor === width) continue;
    card.__gwApexResizedFor = width;
    chart._windowResize();
    info.resized = true;
  }
  return out;
}

/**
 * slider-entity-row 17.5.0's rows, with their state shown or hidden by the width they have.
 *
 * The card hides its state in a row 335 px wide or narrower (180 px with `full_row`). It measures its parent once, as it's
 * attached and first drawn (`resized`), with no ResizeObserver. HA's sections view lays every section out in one 150 px
 * column until its own ResizeObserver first reports ([apexSettle]), so on a page GeckoView draws, every row's state was
 * gone, at 672 px too, where Chromium measures after the columns are laid out and shows it. Which of the two a panel gets is
 * timing, and coming back to the view measures again.
 *
 * A row whose `hide_state` isn't what its width says measures again, by the card's own `resized`. It counts in `pending`
 * until then. A row that isn't laid out is left alone. Runs inside HA's page: self-contained, as [pageProbe].
 */
export function sliderRowSettle() {
  const rows = [];
  const walk = (r) => r.querySelectorAll('*').forEach((e) => { if (e.localName === 'slider-entity-row') rows.push(e); if (e.shadowRoot) walk(e.shadowRoot); });
  walk(document);
  let pending = 0;
  for (const row of rows) {
    const width = row.parentElement ? row.parentElement.clientWidth : 0;
    if (!width || !row._config || typeof row.resized !== 'function') continue;
    if (row.hide_state === width <= (row._config.full_row ? 180 : 335)) continue;
    pending++;
    row.resized();
  }
  return { pending };
}

/**
 * Whether each mini-media-player under [root] has drawn its track's artwork yet (#2939). The card (1.16.12) fetches the
 * art after it first renders (`computeArtwork`: `fetch`, then the bytes as a data URL in `thumbnail`) and, for
 * `artwork: material` or `adaptive_color`, takes its colors from the picture (`setColors`, node-vibrant), each on its
 * own promise. Until both land, it draws its default speaker on a plain card, a look that holds still: CI's b558
 * captured four islands so on a slow screen, all with `settled` true. A card waits, in order, for:
 *
 * - `fetch`: a card with art to show (the player's `hasArtwork`: a picture, artwork not `none`, playing) and no
 *   `thumbnail` for its picture yet, or a fetch still running (a new track keeps the last one's thumbnail until its
 *   own fetch answers: the class's `computeArtwork`, wrapped to count each card's calls in flight);
 * - `decode`: the thumbnail's image, decoded (an `Image` from [newImage], once per card and thumbnail, kept in
 *   [memo]); one that fails to decode is done, as the page then has nothing more to draw. An island's optional
 *   [sample] prepares a sampler once after decode. The island supplies its displayed size at report time;
 * - `colors`: colors it takes from the art (`shouldExtractColors`) not set yet (`foregroundColor` still undefined;
 *   a failed extraction sets `''`, which is done);
 * - `render`: a Lit update queued, or none drawn yet;
 * - `fade`: the art's own fade-in still running (finite animations on its `.cover`, `.cover-gradient` or
 *   `.entity__artwork`: 4 s for `material`). An island page finishes its animations every 100 ms; HA's page runs them
 *   until a capture's probe finishes them.
 *
 * The same text runs in both pages: HA's, here, through [probeSource], and Vitro's island pages, copied into the parity
 * extension's island report (engines/engine-vitro/src/androidTest/assets/parity-extension/content.js; a test checks
 * the two are the same). Self-contained, as [pageProbe]: no regex literals, backticks or template slots either, so the
 * copy in content.js's template string is the same characters.
 *
 * Returns `pending` and, for the first four cards, what each waits on (`wait`: null when done) and its `artwork`.
 */
export function mediaArtPending(root, memo, newImage, sample) {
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

/**
 * Puts a mark over the middle of [slot] (a dialog, the screen's one slot) while a probe asks for it (`frameMark: true`),
 * and takes it away on any other: DeviceParityRun's FrameMark waits for both on its screenshots. On a loaded emulator the
 * screen can be seconds behind the page (#3504: HA's camera controls read opacity 0 and stood on every screenshot of a
 * capture), and nothing the page can ask tells it so. Once the mark has come and gone on the screen, so has everything
 * the page changed before it. A `popover`, so that it's drawn over a modal dialog.
 */
export function frameMark(opts, slot) {
  if (!opts?.frameMark || !slot) {
    window.__gwFrameMark?.remove();
    window.__gwFrameMark = null;
    return false;
  }
  if (window.__gwFrameMark?.isConnected) return true;
  const mark = document.createElement('div');
  mark.setAttribute('popover', 'manual');
  mark.style.cssText = `all: initial; position: fixed; inset: auto; margin: 0; background: #f0f; width: 40px; height: 40px; left: ${slot.x + slot.w / 2 - 20}px; top: ${slot.y + slot.h / 2 - 20}px`;
  document.body.append(mark);
  mark.showPopover();
  window.__gwFrameMark = mark;
  return true;
}

/**
 * Asks the page's energy collections for a comparison (`energy_compare`, #4229), as the energy date picker's menu does, and
 * answers how many don't have it yet: `{mode, collections}` of lib/casekeys.mjs's screenCompare. A collection is asked once it
 * has its first data, and once only. Runs inside HA's page: self-contained, as [pageProbe].
 */
export function energyComparePending({ mode, collections }) {
  const conn = document.querySelector('home-assistant')?.hass?.connection;
  let pending = 0;
  for (const key of collections) {
    const c = conn?.[`_${key}`];
    if (c?.state && c.compare !== mode) {
      c.setCompare(mode);
      Promise.resolve(c.refresh()).catch(() => {}); // refused: it stays pending, and the run says so
    }
    if (!c?.state || c.state.compareMode !== mode || !c.state.startCompare) pending++;
  }
  return pending;
}

/**
 * The probe as the device run sends it: an expression of `opts`, with lib/slots.mjs's walk inlined. With `moreInfo`, HA's
 * More Info dialog for that entity is opened if it isn't yet ([moreInfoDialog]), and read as the one slot. HA's masonry
 * columns are checked first ([masonrySettle]), then the page probed, and each top-level card's slot gets its masonry
 * `column`; the result carries `masonryPending` (a flag the run waits on), `masonryRelayouts` and `masonry`. The graph
 * footers are measured as a settled page has them ([graphSettle]) before the probe reads the page: `graphsPending`, `graphsReset` and `graphs`;
 * apexcharts' charts drawn for another width are drawn again ([apexSettle]): counted in `chartsPending`, and `apexcharts`.
 * slider-entity-row's rows that hid their state for another width measure again ([sliderRowSettle]): in `chartsPending` too.
 * ha-chart-base charts with `sampling: 'minmax'` lines re-sample at their final width ([haChartSettle]): in `chartsPending` too.
 * A panel view's card is told its layout again and drawn once more ([panelLayoutSettle]): in `chartsPending` until it is.
 * Shadow roots with a `:host … :has(…)` rule are matched again before the page is read ([hasSettle]): `hasRestyled`.
 */
export function probeSource(topLevelViewCards) {
  return `async (opts) => {
    // DeviceParityRun opens a new GeckoPage per web batch. Never stamp an old module map as a new reference.
    if (opts?.referenceBatch) {
      if (navigator.serviceWorker?.controller) throw new Error('A service worker controls the HA reference document');
      if (document.__gwReferenceBatch && document.__gwReferenceBatch !== opts.referenceBatch) {
        throw new Error('Reused HA document across reference batches');
      }
      document.__gwReferenceBatch = opts.referenceBatch;
    }
    if (opts?.navigation && !(${enterCase})(opts.navigation)) return { loaded: false, slots: [], texts: [] };
    const m = await (${masonrySettle})(opts);
    const g = await (${graphSettle})(opts);
    const a = (${apexSettle})(opts);
    const rows = (${sliderRowSettle})();
    const hc = (${haChartSettle})();
    const panelLayout = (${panelLayoutSettle})();
    const h = (${hasSettle})();
    const compared = opts?.energyCompare ? (${energyComparePending})(opts.energyCompare) : 0;
    const panelInfo = opts?.panel ? (${panelState})(opts) : null;
    const extra = {
      ...(opts && opts.moreInfo ? { dialog: (${moreInfoDialog})(opts) } : {}),
      ...(opts && opts.dialogKind ? { dialog: (${actionDialog})(opts) } : {}),
      ...(panelInfo ? { panelInfo } : {}),
      ...(opts && opts.chrome ? { chromeInfo: (${chromeState})(opts, panelInfo) } : {}),
      ...(opts && opts.toast ? { toastInfo: (${toastState})(opts) } : {}),
      ...(opts && opts.popup ? { popUpInfo: (${popUpState})(opts) } : {}),
    };
    const r = await (${pageProbe})({ ...(opts || {}), ...extra }, ${topLevelViewCards});
    // Read after the page probe, so a capture's probe (\`freeze\`) has finished the art's fade first.
    const art = (${mediaArtPending})(document, window.__gwMediaArt || (window.__gwMediaArt = new WeakMap()), () => new Image());
    r.mediaArtPending = art.pending;
    r.mediaArt = art.cards;
    if (m.columnOf.size && !opts?.popup && r.slots.every((s) => s.section === -1)) {
      const own = r.slots.filter((s) => !s.badge);
      // The probe's slots outside a Sections view are lib/slots.mjs's cards with a box, in order: the same rects, read
      // in the same frame.
      const cards = (${topLevelViewCards})(document).filter((c) => { const b = c.getBoundingClientRect(); return b.width >= 1 && b.height >= 1; });
      if (cards.length === own.length) cards.forEach((c, i) => { if (m.columnOf.has(c)) own[i].column = m.columnOf.get(c); });
    }
    // The picker uses GeckoView's media preference independently of HA's theme (#3289).
    if (opts?.referenceBatch) {
      r.prefersColorScheme = {
        dark: window.matchMedia('(prefers-color-scheme: dark)').matches,
        light: window.matchMedia('(prefers-color-scheme: light)').matches,
      };
    }
    if (opts?.cardTap) r.cardTap = (${cardTapState})(opts.cardTap);
    // A count of its own: the run waits 3 s for the others while they hold, and takes no picture while this one does.
    if (opts?.cardZoom) r.cardZoomPending = (${cardZoomSettle})(!!opts.moreInfo);
    if (opts?.chartsInView) return (${chartsInView})(r);
    r.configHold = window.__gwConfigHold || null;
    if (window.__gwPanelRebuild) r.panelRebuild = window.__gwPanelRebuild;
    r.frameMark = (${frameMark})(opts, r.slots[0]);
    if (opts?.popup) r.popUpCover = extra.popUpInfo?.cover ?? null;
    r.masonryPending = m.pending;
    r.masonryRelayouts = m.relayouts;
    r.masonry = m.views;
    r.graphsPending = g.pending + g.reset;
    r.graphsReset = g.reset;
    r.graphs = g.graphs;
    r.chartsPending = (r.chartsPending || 0) + a.pending + rows.pending + hc.pending + panelLayout;
    r.apexcharts = a.charts;
    r.hasRestyled = h.restyled;
    r.energyPending = compared;
    return r;
  }`;
}

/**
 * [r], a probe's answer, with `chartsInView`: the texts of each of its charts HA's page was holding changes back for (#3528),
 * by its place in `charts`, from the chart's own corner. Each is scrolled into view, as a person would, until HA has drawn it
 * anew; one that takes longer than [LIMIT] is left out and stays `waiting`. It moves the page, so it's asked for only after the
 * picture. Runs inside HA's page: self-contained, as [pageProbe], whose list of the charts' elements it reads.
 */
export async function chartsInView(r) {
  const LIMIT = 1500;
  const pause = (ms) => new Promise((done) => { setTimeout(done, ms); });
  const { elements, texts } = window.__gwCharts;
  r.chartsInView = [];
  for (const [at, e] of elements.entries()) {
    if (!r.charts[at].waiting) continue;
    e.scrollIntoView({ block: 'center', behavior: 'instant' });
    // By performance.now(): the page's Date stands still (holdClock), so a limit counted by it never comes.
    const until = performance.now() + LIMIT;
    while ((e._pendingUpdate || e._pendingSetup) && performance.now() < until) await pause(50);
    if (e._pendingUpdate || e._pendingSetup) continue;
    // ECharts draws what it was given on its next frame.
    await pause(50);
    e.chart?.getZr?.().flush?.();
    r.chartsInView.push({ at, texts: texts(e.chart, { x: 0, y: 0 }) });
  }
  return r;
}

/**
 * `ha-chart-base` charts whose line series are down-sampled for their width (`sampling === 'minmax'`, #4487):
 * `ha-chart-base._getSeries()` runs `downSampleLineData` once when `data` arrives, using `_contentWidth ?? clientWidth`,
 * and never re-runs it when a Sections view widens from its initial 150 px column to its final width (affecting
 * `state-history-chart-line` in history-graph / More Info and `statistics-chart` in statistics-graph / More Info;
 * energy cards do not set `sampling: 'minmax'`). Asking each drawn chart for `requestUpdate('data')` once at its
 * current width (remembered in `__gwSampledAt`, shared with [cardZoomSettle]) re-thins its lines for the width it
 * actually has, and counts in `pending` until Lit finishes the update. Runs inside HA's page: self-contained, as [pageProbe].
 */
export function haChartSettle() {
  const charts = [];
  const walk = (root) => {
    for (const e of root.querySelectorAll('*')) {
      if (e.localName === 'ha-chart-base') charts.push(e);
      if (e.shadowRoot) walk(e.shadowRoot);
    }
  };
  walk(document);
  let pending = 0;
  let asked = 0;
  for (const c of charts) {
    if (!c.chart || c._pendingSetup || !c.isConnected) continue;
    const width = c._contentWidth ?? c.clientWidth;
    if (!(width > 0)) continue;
    const series = Array.isArray(c.data) ? c.data : (c.data ? [c.data] : []);
    if (!series.some((s) => s && s.type === 'line' && s.sampling === 'minmax')) continue;
    if (c.__gwSampledAt !== width) {
      c.__gwSampledAt = width;
      if (typeof c.requestUpdate === 'function') {
        c.requestUpdate('data');
        asked++;
        pending++;
      }
    } else if (c.isUpdatePending || (c._intersecting !== false && c._pendingUpdate)) {
      pending++;
    }
  }
  return { pending, asked };
}

/**
 * The card of each panel view on the page (`hui-panel-view`) drawn once more with the view's layout, and how many still have to
 * draw. Runs inside HA's page: self-contained, as [pageProbe].
 *
 * `hui-card` hands its `layout` on to the card it holds, and a card that knows it fills the panel by it: the energy sankey
 * sets `is-panel` (`height: 100%`) when it draws. In one run it had drawn without it and stood 400 px tall, its height
 * outside a panel, in a panel of 5,400 px, with nothing pending (`panel-energy-sankey`, run 51901304862). So each card that
 * declares a `layout` gets it again, and draws, once for each layout.
 */
export function panelLayoutSettle() {
  let pending = 0;
  const walk = (root) => {
    for (const e of root.querySelectorAll('*')) {
      if (e.localName === 'hui-panel-view') {
        for (const card of (e.shadowRoot || e).querySelectorAll('hui-card')) {
          const el = card.firstElementChild;
          if (!card.layout || !el?.requestUpdate || !el.constructor.elementProperties?.has('layout')) continue;
          // HuiStackCard.update restores the children's shape only for changedProperties.has('layout').
          // Assigning the same value and requesting an unnamed update doesn't take that branch (#4541).
          const stack = ['hui-horizontal-stack-card', 'hui-vertical-stack-card', 'hui-grid-card'].includes(el.localName);
          if (el.__gwLaidOut !== card.layout || (stack && !el.hasAttribute('ispanel'))) {
            el.__gwLaidOut = card.layout;
            el.layout = card.layout;
            if (stack) el.requestUpdate('layout');
            else el.requestUpdate();
            pending++;
          } else if (el.isUpdatePending) pending++;
        }
      } else if (e.shadowRoot) walk(e.shadowRoot);
    }
  };
  walk(document);
  return pending;
}

/**
 * A history, statistics, energy or power graph card's charts, or with [moreInfo] the dialog's, showing 40 to 60 % of their time (`card_zoom`,
 * lib/cardtap.mjs, #3784): asked for once every one is drawn, and again of one made since. 1 until they all say so and have
 * stopped moving, else 0. Runs inside HA's page: self-contained, as [pageProbe].
 *
 * `ha-chart-base` thins out a line as its data comes, for its width then, and not again for another. A section is one 150 px
 * column until its ResizeObserver first reports ([cardTapState]): statistics that came before it left a 672 px chart with a
 * point or two for each half hour, which shows once it's zoomed (CI, #4275). So each takes its data again at the width it has.
 */
export function cardZoomSettle(moreInfo) {
  const charts = [];
  const walk = (root, inside) => {
    for (const e of root.querySelectorAll('*')) {
      const here = inside || (moreInfo ? e.localName === 'ha-more-info-history' : /^hui-(history|statistics|energy-[a-z-]+|power-sources)-graph-card$/.test(e.localName));
      if (here && e.localName === 'ha-chart-base') charts.push(e);
      if (e.shadowRoot) walk(e.shadowRoot, here);
    }
  };
  walk(document, false);
  const drawn = charts.filter((c) => c.chart && !c._pendingSetup);
  const shows = (c) => c._zoomRange?.[0] === 40 && c._zoomRange?.[1] === 60;
  if (!charts.length || drawn.length < charts.length) return 1;
  let asked = false;
  for (const c of charts) {
    const width = c._contentWidth ?? c.clientWidth;
    if (c.__gwSampledAt !== width) { c.__gwSampledAt = width; c.requestUpdate('data'); asked = true; }
    if (!shows(c)) { c.zoom(40, 60); asked = true; }
  }
  // Its own animation to the new axes, and the slider's coming.
  if (asked) window.__gwCardZoomed = performance.now();
  return asked || performance.now() - window.__gwCardZoomed < 1500 ? 1 : 0;
}

/**
 * A tapped card on Home Assistant's page (`card_tap`, lib/cardtap.mjs), as it is now (#3950). [tap] is measured from the card's
 * bottom, and mini-graph-card is shorter while its spinner stands where the graph will: a point worked out then is on a
 * legend's name or the state once the graph is there. So the page says where the tap goes, and when.
 *
 * HA's sections view also lays its section out in one 150 px column until its ResizeObserver first reports ([apexSettle]).
 * A tap before that is lost: the chart is laid out again under it. So nothing is aimed at until the section is [tap]'s
 * `width`, the one the screen draws (device.mjs; capture.mjs gives none).
 *
 * `at`: the point, CSS px. `aimed`: a bar or a point of the graph is there (or within `REACH`, less than a finger's).
 * `on`: what is there. `touched`: the card shows a bar's or a point's times, not its state and not a legend name's "Current".
 * `dialog`: a More Info dialog is open, which no tap of a case may do.
 * `bars`: for a history graph's timeline that shows its box, which bar the box is for and which are under the tap as the chart
 * stands now (`same`: it's one of them), and the plot's left edge and width when it was tapped and now, CSS px (#5675).
 * Runs inside HA's page: self-contained, as [pageProbe].
 */
export function cardTapState(tap) {
  const REACH = 8;
  const find = (root, name) => {
    for (const e of root.querySelectorAll('*')) {
      if (e.localName === name) return e;
      const inner = e.shadowRoot && find(e.shadowRoot, name);
      if (inner) return inner;
    }
    return null;
  };
  const dialog = !!find(document, 'ha-more-info-dialog');
  const section = tap.width && find(document, 'hui-grid-section');
  const drawn = section ? section.getBoundingClientRect().width : tap.width;
  if (tap.width && Math.abs(drawn - tap.width) > 1) {
    return { at: null, aimed: false, on: `a section ${Math.round(drawn)} px wide, not ${tap.width}`, touched: false, dialog };
  }
  // Home Assistant's own charts: ECharts' canvas under the tap, and its tooltip once it's taken (#3790), told by a
  // dot in it: the element round its words has no box (`display: contents`). A second tap zooms the chart, so there's only
  // `once`, but for a box that's for another bar (`bars`).
  const own = find(document, 'hui-history-graph-card') || find(document, 'hui-statistics-graph-card');
  if (own) {
    const box = own.getBoundingClientRect();
    const at = { x: box.x + box.width * tap.x, y: tap.up == null ? box.y + box.height * tap.y : box.y + box.height - box.width * tap.up };
    let aimed = false;
    let touched = false;
    let bars = null;
    const barsAt = (base, x, y) => {
      const chart = base.chart;
      const model = chart?.getModel?.();
      if (!model) return null;
      const plot = () => { const r = model.getComponent('grid')?.coordinateSystem?.getRect(); return r ? [Math.round(r.x), Math.round(r.width)] : null; };
      if (base.__gwTipOf !== chart) {
        base.__gwTipOf = chart;
        base.__gwTip = null;
        chart.on('showTip', (t) => { if (t.dataIndex != null) base.__gwTip = { series: t.seriesIndex, data: t.dataIndexInside ?? t.dataIndex, plot: plot() }; });
      }
      const tip = base.__gwTip;
      if (!tip) return null;
      const under = [];
      let box = null;
      let same = false;
      for (let s = 0; s < model.getSeriesCount(); s++) {
        const series = model.getSeriesByIndex(s);
        if (series?.subType !== 'custom') continue;
        for (let i = 0, data = series.getData(); i < data.count(); i++) {
          const v = data.getRawDataItem(i).value; // [entity, start, end, words, …] (state-history-chart-timeline-data.ts)
          const [from, to] = [v[1], v[2]].map((t) => chart.convertToPixel({ seriesIndex: s }, [t, v[0]]));
          const name = `${v[3]} ${[v[1], v[2]].map((t) => new Date(t).toISOString().slice(0, 16)).join(' to ')}`;
          // A bar is 20 px high. One px of play: the tap can be on the line between two.
          const here = Math.abs(from[1] - y) <= 11 && x >= from[0] - 1 && x <= to[0] + 1;
          if (here) under.push(name);
          if (s === tip.series && i === tip.data) { box = name; same = here; }
        }
      }
      if (!box) return null;
      // The page's Date stands still (holdClock), so to Home Assistant any second tap is a double tap, which zooms.
      if (!same) base._lastTapTime = undefined;
      return { same, box, under, plotAtTap: tip.plot, plot: plot() };
    };
    const walk = (root) => {
      for (const e of root.querySelectorAll('*')) {
        if (e.localName === 'ha-chart-base') {
          const c = e.shadowRoot?.querySelector('canvas')?.getBoundingClientRect();
          if (c && c.width > 0 && at.x >= c.x && at.x <= c.right && at.y >= c.y && at.y <= c.bottom) {
            aimed = true;
            bars = barsAt(e, at.x - c.x, at.y - c.y);
          }
          for (const m of e.shadowRoot?.querySelectorAll('ha-chart-tooltip-marker') || []) {
            let shown = m.getBoundingClientRect().width > 0 && getComputedStyle(m).visibility !== 'hidden';
            for (let p = m; p && shown; p = p.parentElement) shown = getComputedStyle(p).opacity === '1';
            if (shown) touched = true;
          }
        }
        if (e.shadowRoot) walk(e.shadowRoot);
      }
    };
    walk(own.shadowRoot || own);
    return { at, aimed, dialog, on: aimed ? 'canvas' : null, touched, once: true, bars: touched ? bars : null };
  }
  const card = find(document, 'mini-graph-card');
  const root = card?.shadowRoot;
  if (!root) return { at: null, aimed: false, on: null, touched: false, dialog };
  const box = card.getBoundingClientRect();
  const at = { x: box.x + box.width * tap.x, y: tap.up == null ? box.y + box.height * tap.y : box.y + box.height - box.width * tap.up };
  const off = (e) => {
    const b = e.getBoundingClientRect();
    return Math.max(b.x - at.x, at.x - b.right, b.y - at.y, at.y - b.bottom, 0);
  };
  const aimed = [...root.querySelectorAll('.graph svg .bar, .graph svg .line--point')].some((e) => off(e) <= REACH);
  const under = root.elementFromPoint(at.x, at.y);
  const time = root.querySelector('.state__time');
  return {
    at, aimed, dialog,
    on: under ? `${under.localName}.${under.getAttribute('class') || ''}` : null,
    touched: !!time && !time.querySelector('.tooltip--label'),
  };
}

/**
 * Whether a `/probe/next` poll belongs to the current reference or its explicitly requested hand-off tab.
 * Panel URLs share `/history` or `/logbook` across many variants, so panel batches match by batch id (`batch` query
 * param from `content.js`, or `gw_batch` on the page URL) rather than path alone (#2122).
 */
export function probeMatchesBatch({ current, stage, pageUrl, probeBatch, origin }) {
  if (stage === 'vitro') {
    if (!current?.more_info_handoff || !current.more_info || probeBatch !== `handoff-${current.id}`) return false;
    try {
      const page = new URL(pageUrl, origin);
      return page.origin === origin && page.pathname === `/vitro-harness/${current.id}`;
    } catch {
      return false;
    }
  }
  if (!current || stage !== 'web') return false;
  if (probeBatch) return probeBatch === current.id;
  const parsed = new URL(pageUrl || '', 'http://x');
  const qBatch = parsed.searchParams.get('gw_batch');
  if (qBatch) return qBatch === current.id;
  if (current.panel) return false;
  return parsed.pathname === `/vitro-harness/${current.id}`;
}
