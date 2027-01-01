// The device run's web probe on dashboard chrome screens (#2211, lib/devicepage.mjs `chromeState` & `pageProbe`):
// verifies header at rest, overflow menu open (without double-toggling), docked sidebar (expanded/collapsed),
// and narrow overlay drawer, emitting named ChromeRegions (`header`, `header-toggle`, `header-actions`,
// `overflow-menu`, `sidebar`) with colour checks on `header`, `overflow-menu`, and `sidebar`.
import test from 'node:test';
import assert from 'node:assert/strict';
import { textsMissing } from '../lib/confighold.mjs';
import { vitroStep } from '../lib/redraw.mjs';
import { chromeState, pageProbe, panelState } from '../lib/devicepage.mjs';

class Node {
  constructor(children = []) {
    this.children = children;
    this.childNodes = children;
    for (const c of children) c.parentNode = this;
  }
  all() { return this.children.flatMap((c) => [c, ...c.all()]); }
  querySelectorAll(sel) { return sel === '*' ? this.all() : this.all().filter((e) => e.matches(sel)); }
  querySelector(sel) { return this.all().find((e) => e.matches(sel)) || null; }
}

class El extends Node {
  constructor(localName, { id = '', shadow = null, children = [], props = {}, classes = [], rect = { x: 0, y: 0, width: 100, height: 40 }, style = {} } = {}) {
    super(children);
    this.localName = localName;
    this.id = id;
    this.shadowRoot = shadow ? new Node(shadow) : null;
    if (this.shadowRoot) this.shadowRoot.host = this;
    this.clicks = 0;
    this.events = [];
    this.classes = classes;
    this._rect = rect;
    this._style = { visibility: 'visible', display: 'block', opacity: '1', ...style };
    Object.assign(this, props);
  }
  click() { this.clicks++; }
  dispatchEvent(ev) { this.events.push(ev); }
  getBoundingClientRect() {
    const r = this._rect;
    return { x: r.x, y: r.y, left: r.x, top: r.y, right: r.x + r.width, bottom: r.y + r.height, width: r.width, height: r.height };
  }
  closest(sel) {
    for (let cur = this; cur; cur = cur.parentNode) if (typeof cur.matches === 'function' && cur.matches(sel)) return cur;
    return null;
  }
  matches(sel) {
    return sel.split(',').map((s) => s.trim()).some((s) => {
      if (s.startsWith('#')) return this.id === s.slice(1);
      if (s.startsWith('.')) return this.classes.includes(s.slice(1));
      if (s === ':active') return this.active;
      return s === this.localName;
    });
  }
}

function setupChrome({
  width = 1080,
  height = 720,
  dockedSidebar = 'always_hidden',
  narrow = width <= 870,
  toggleVisible = dockedSidebar === 'always_hidden' || narrow,
  sidebarRect = dockedSidebar === 'docked' ? { x: 0, y: 0, width: 256, height }
    : dockedSidebar === 'auto' ? { x: 0, y: 0, width: 56, height }
      : { x: -256, y: 0, width: 256, height },
  sidebarOpen = false,
  dropdownOpen = false,
  menuRect = { x: 520, y: 56, width: 190, height: 170 },
  hasCard = true,
} = {}) {
  const headerX = !narrow && dockedSidebar !== 'always_hidden' ? sidebarRect.width : 0;
  const toggleBtn = new El('ha-icon-button', {
    rect: toggleVisible ? { x: headerX + (narrow ? 4 : 12), y: 4, width: 48, height: 48 } : { x: 0, y: 0, width: 0, height: 0 },
    style: toggleVisible ? {} : { display: 'none' },
  });
  const menuButton = new El('ha-menu-button', { shadow: [toggleBtn], rect: toggleBtn._rect, style: toggleBtn._style });
  const base = new El('button', { classes: ['button'], style: { backgroundColor: 'rgba(0, 0, 0, 0)' } });
  const button = new El('ha-button', { shadow: [base] });
  button.after = { opacity: '0.1' };
  const dashTrigger = new El('ha-icon-button', { id: 'dashboardmenu', shadow: [button], rect: { x: width - 52, y: 4, width: 48, height: 48 } });
  const menuEl = new El('div', { id: 'menu', rect: dropdownOpen ? menuRect : { x: 0, y: 0, width: 0, height: 0 }, style: dropdownOpen ? {} : { display: 'none' } });
  const dropdown = new El('ha-dropdown', {
    children: [dashTrigger],
    shadow: [menuEl],
    props: {
      open: dropdownOpen,
      showMenu() { this.open = true; menuEl._rect = menuRect; menuEl._style = { visibility: 'visible', display: 'block', opacity: '1' }; },
    },
  });
  const actionItems = new El('div', {
    classes: ['action-items'],
    children: [dropdown],
    rect: { x: width - 100, y: 4, width: 96, height: 48 },
  });
  const header = new El('div', {
    classes: ['header'],
    children: [menuButton, actionItems],
    rect: { x: headerX, y: 0, width: width - headerX, height: 56 },
  });
  const defaultCard = hasCard ? [new El('hui-card', { rect: { x: headerX + 16, y: 72, width: 320, height: 80 } })] : [];
  const huiView = new El('hui-sections-view', { children: defaultCard, rect: { x: headerX, y: 56, width: width - headerX, height: height - 56 } });
  const huiRoot = new El('hui-root', { shadow: [header, huiView], rect: { x: headerX, y: 0, width: width - headerX, height } });
  const lovelace = new El('ha-panel-lovelace', { shadow: [huiRoot] });
  const sidebar = new El('ha-sidebar', {
    rect: sidebarOpen ? { x: 0, y: 0, width: 256, height } : sidebarRect,
    props: { narrow, alwaysExpand: dockedSidebar === 'docked' || sidebarOpen },
  });
  const drawer = new El('ha-drawer', { children: [sidebar, lovelace], props: { open: sidebarOpen } });
  const main = new El('home-assistant-main', {
    shadow: [drawer],
    props: { narrow, _sidebarNarrow: narrow || dockedSidebar === 'always_hidden', hass: { dockedSidebar } },
  });
  const ha = new El('home-assistant', {
    shadow: [main],
    props: {
      __resources: { en: { 'ui.sidebar.sidebar_toggle': 'Toggle sidebar', 'panel.config': 'Settings' } },
      __inflightFragmentTranslations: new Map(),
      hass: {
        language: 'en',
        dockedSidebar,
        themes: { darkMode: true },
        config: { components: ['conversation'] },
        panels: { history: {}, logbook: {} },
      },
    },
  });
  globalThis.document = new Node([ha]);
  globalThis.document.body = new Node([]);
  globalThis.document.documentElement = { scrollWidth: width, scrollHeight: height };
  globalThis.document.fonts = { ready: Promise.resolve() };
  globalThis.customElements = { get: () => true };
  globalThis.window = { innerWidth: width, innerHeight: height, scrollX: 0, scrollY: 0, devicePixelRatio: 1.5 };
  globalThis.innerWidth = width;
  globalThis.innerHeight = height;
  globalThis.scrollX = 0;
  globalThis.scrollY = 0;
  globalThis.CustomEvent = class CustomEvent { constructor(type, init) { this.type = type; this.detail = init?.detail; } };
  globalThis.getComputedStyle = (el, pseudo) => (pseudo === '::after' && el.after) || el._style || { visibility: 'visible', display: 'block', opacity: '1' };
  return { ha, main, drawer, sidebar, huiRoot, dropdown, dashTrigger, menuEl, button, base };
}

test('Home reports its welcome and the button on the second row separately (#5447)', async () => {
  const { drawer, huiRoot } = setupChrome({ width: 320, height: 640 });
  const button = new El('ha-button', { rect: { x: 205, y: 104, width: 99, height: 32 } });
  const banner = new El('div', { classes: ['banner'], children: [button], rect: { x: 0, y: 56, width: 320, height: 88 } });
  const home = new El('ha-panel-home', { shadow: [banner, huiRoot] });
  drawer.children[1] = home;
  home.parentNode = drawer;
  const opts = { panel: '/home/areas-office', chrome: { sidebar: 'always_hidden', welcome: true } };
  const panelInfo = panelState(opts);
  const res = await pageProbe({ ...opts, panelInfo, chromeInfo: chromeState(opts, panelInfo) });
  const regions = Object.fromEntries(res.regions.map((r) => [r.name, r]));
  assert.deepEqual(regions.welcome.box, { x: 0, y: 56, w: 320, h: 88 });
  assert.equal(regions.welcome.color, true);
  assert.deepEqual(regions['welcome-button'].box, { x: 205, y: 104, w: 99, h: 32 });
});

test('chromeState and pageProbe emit header, toggle, and actions regions at rest (#2211)', async () => {
  setupChrome({ width: 1080, height: 720, dockedSidebar: 'always_hidden' });
  const st = chromeState({ chrome: { sidebar: 'always_hidden' } });
  assert.equal(st.pending, 0);
  const res = await pageProbe({ chrome: { sidebar: 'always_hidden' }, chromeInfo: st });
  assert.equal(res.slots.length, 1);
  assert.deepEqual({ x: res.slots[0].x, y: res.slots[0].y, w: res.slots[0].w, h: res.slots[0].h }, { x: 0, y: 0, w: 1080, h: 720 });
  const byName = Object.fromEntries(res.regions.map((r) => [r.name, r]));
  assert.ok(byName.header, 'header region emitted');
  assert.equal(byName.header.color, true, 'header checks interior colour');
  assert.deepEqual(byName.header.box, { x: 0, y: 0, w: 1080, h: 56 });
  assert.ok(byName['header-toggle'], 'header-toggle region emitted');
  assert.ok(byName['header-actions'], 'header-actions region emitted');
  assert.equal(byName.sidebar, undefined, 'no sidebar region when always_hidden');
});

test('overflow requests a tap on the visible trigger and waits for the menu (#3286)', async () => {
  const realNow = performance.now;
  let clock = 1000;
  performance.now = () => clock;
  try {
    const opts = { chrome: { sidebar: 'always_hidden', action: 'overflow' } };
    setupChrome({ hasCard: false });
    assert.equal(chromeState(opts).overflowTap, undefined);
    const { dropdown, dashTrigger } = setupChrome({ width: 720, height: 1280 });
    dashTrigger._style.display = 'none';
    assert.equal(chromeState(opts).overflowTap, undefined);
    dashTrigger._style.display = 'block';
    assert.equal(chromeState(opts).overflowTap, undefined, 'waits for trigger to settle before tapping');
    clock += 1000;
    const pending = await pageProbe({ ...opts, chromeInfo: chromeState(opts) });
    assert.ok(pending.chromePending > 0);
    assert.deepEqual(pending.overflowTap, { x: 692, y: 28 }, 'trigger center in CSS pixels');
    assert.equal(dropdown.open, false, 'script focus would give a tap the keyboard outline');
    assert.equal(dashTrigger.clicks, 0);

    // Android delivers the tap. While the dropdown is opening, another probe must not toggle it shut.
    dropdown.open = true;
    const opening = chromeState(opts);
    assert.ok(opening.pending > 0);
    assert.equal(opening.overflowTap, undefined);
    // ha-dropdown awaits the menu opening before ha-icon-button reflects its selected state.
    let selected = false;
    dashTrigger.hasAttribute = (name) => name === 'selected' && selected;
    dropdown.showMenu();
    const visible = chromeState(opts);
    assert.ok(visible.pending > 0, 'the menu is visible but the trigger is still unselected');
    assert.equal(visible.overflowTap, undefined);
    selected = true;
    const res = await pageProbe({ ...opts, chromeInfo: chromeState(opts) });
    assert.equal(res.chromePending, 0);
    assert.equal(res.overflowTap, undefined);
    const byName = Object.fromEntries(res.regions.map((r) => [r.name, r]));
    assert.ok(byName['overflow-menu'], 'overflow-menu region emitted');
    assert.equal(byName['overflow-menu'].color, true, 'overflow-menu checks interior colour');
  } finally {
    performance.now = realNow;
  }
});

test('the selected overflow trigger waits for its pressed background to clear and reports each reason', async () => {
  const realNow = performance.now;
  let clock = 1000;
  performance.now = () => clock;
  try {
    const opts = { chrome: { action: 'overflow' } };
    const { dropdown, dashTrigger, menuEl, button, base } = setupChrome({ width: 480, height: 2400, dropdownOpen: false });
    const expectReason = async (expected, why) => {
      const state = chromeState(opts);
      assert.ok(state.pending > 0, why);
      assert.equal(state.overflowReason, expected, why);
      const dump = await pageProbe({ ...opts, chromeInfo: state });
      assert.equal(dump.overflowReason, expected, `dump carries overflowReason (${why})`);
      return state;
    };

    assert.equal((await expectReason('menu closed', 'dropdown has not opened yet')).overflowTap, undefined);
    clock += 1000;
    const closed = await expectReason('menu closed', 'dropdown has not opened yet');
    assert.ok(closed.overflowTap, 'closed menu still requests tap once settled');

    dropdown.open = true;
    const hidden = await expectReason('menu hidden', 'dropdown open but menu not shown');
    assert.equal(hidden.overflowTap, undefined);

    dropdown.showMenu();
    let hasSelected = false;
    dashTrigger.hasAttribute = (name) => name === 'selected' && hasSelected;
    const unselected = await expectReason('not selected', 'trigger lacks selected attribute');
    assert.equal(unselected.overflowTap, undefined);

    hasSelected = true;
    const root = button.shadowRoot;
    button.shadowRoot = null;
    assert.equal((await expectReason('no button', 'the inner button has not rendered')).overflowTap, undefined);
    button.shadowRoot = root;

    base.active = true;
    assert.equal((await expectReason('still :active', 'the press has begun but the background is still transparent')).overflowTap, undefined);
    base._style.backgroundColor = 'rgb(32, 32, 32)';
    assert.equal((await expectReason('still :active', 'the dark theme pressed fill covers the selection while :active')).overflowTap, undefined);

    base.active = false;
    base._style.backgroundColor = 'rgba(32, 32, 32, 0.3)';
    assert.equal((await expectReason('fill not clear (rgba(32, 32, 32, 0.3))', 'the release transition is still visible')).overflowTap, undefined);

    base._style.backgroundColor = 'rgba(0, 0, 0, 0)';
    button.after.opacity = '0';
    assert.equal((await expectReason('not selected (circle opacity 0)', 'the selected circle is missing')).overflowTap, undefined);

    button.after.opacity = '0.1';
    const result = await pageProbe({ ...opts, chromeInfo: chromeState(opts) });
    assert.equal(result.chromePending, 0);
    assert.equal(result.overflowTap, undefined);
    assert.equal(result.overflowReason, undefined);
    assert.equal(dashTrigger.clicks, 0);

    // Missing dropdown wrapper reports no dropdown.
    dashTrigger.parentNode = null;
    assert.equal((await expectReason('no dropdown', 'trigger has no enclosing ha-dropdown')).overflowTap, undefined);
    assert.ok(menuEl);
  } finally {
    performance.now = realNow;
  }
});

test('overflow waits for path, header, and trigger to stay the same before requesting a tap (#5681)', () => {
  const realNow = performance.now;
  let clock = 1000;
  performance.now = () => clock;
  try {
    const opts = { chrome: { sidebar: 'always_hidden', action: 'overflow' } };
    const { huiRoot, dropdown, dashTrigger } = setupChrome({ width: 480, height: 2400, dropdownOpen: false });
    globalThis.window.location = { pathname: '/energy/missing' };

    // First observation starts the stability window; no tap yet.
    const first = chromeState(opts);
    assert.equal(first.overflowReason, 'menu closed');
    assert.equal(first.overflowTap, undefined);

    // Still short of the settle window.
    clock = 1500;
    assert.equal(chromeState(opts).overflowTap, undefined);

    // Path changes (/energy/missing -> /energy/overview): resets stability window even past 1000 ms from start.
    globalThis.window.location.pathname = '/energy/overview';
    clock = 2100;
    assert.equal(chromeState(opts).overflowTap, undefined);

    clock = 3099;
    assert.equal(chromeState(opts).overflowTap, undefined);

    clock = 3100;
    assert.deepEqual(chromeState(opts).overflowTap, { x: 452, y: 28 });

    // Header element replaced in place: resets stability window.
    const header = huiRoot.shadowRoot.children[0];
    const newHeader = new El('div', {
      classes: ['header'],
      children: header.children,
      rect: header._rect,
    });
    huiRoot.shadowRoot.children[0] = newHeader;
    newHeader.parentNode = huiRoot.shadowRoot;
    clock = 3200;
    assert.equal(chromeState(opts).overflowTap, undefined);
    clock = 4199;
    assert.equal(chromeState(opts).overflowTap, undefined);
    clock = 4200;
    assert.deepEqual(chromeState(opts).overflowTap, { x: 452, y: 28 });

    // Trigger element replaced in place: resets stability window.
    const newTrigger = new El('ha-icon-button', {
      id: 'dashboardmenu',
      shadow: dashTrigger.shadowRoot.children,
      rect: dashTrigger._rect,
    });
    dropdown.children[0] = newTrigger;
    newTrigger.parentNode = dropdown;
    clock = 4300;
    assert.equal(chromeState(opts).overflowTap, undefined);
    clock = 5299;
    assert.equal(chromeState(opts).overflowTap, undefined);
    clock = 5300;
    assert.deepEqual(chromeState(opts).overflowTap, { x: 452, y: 28 });

    // Open menu never requests a tap even once settled.
    dropdown.open = true;
    clock = 9000;
    assert.equal(chromeState(opts).overflowTap, undefined);
  } finally {
    performance.now = realNow;
  }
});

test('overflow stability tracks path and header before overflow action turns on (#5681)', () => {
  const realNow = performance.now;
  let clock = 1000;
  performance.now = () => clock;
  try {
    setupChrome({ width: 480, height: 2400, dropdownOpen: false });
    globalThis.window.location = { pathname: '/energy/overview' };

    // Pre-transition polls have chrome without action: stability already accrues.
    assert.equal(chromeState({ chrome: { sidebar: 'always_hidden' } }).pending, 0);
    clock = 2000;
    const st = chromeState({ chrome: { sidebar: 'always_hidden', action: 'overflow' } });
    assert.deepEqual(st.overflowTap, { x: 452, y: 28 });
  } finally {
    performance.now = realNow;
  }
});

test('chromeState emits docked sidebar (expanded and collapsed) with colour check and omits hidden toggle (#2211)', async () => {
  for (const [mode, wantW] of [['docked', 256], ['auto', 56]]) {
    setupChrome({ width: 1080, height: 720, dockedSidebar: mode });
    const opts = { chrome: { sidebar: mode } };
    const st = chromeState(opts);
    assert.equal(st.pending, 0, `${mode} docked sidebar ready`);
    const res = await pageProbe({ ...opts, chromeInfo: st });
    const byName = Object.fromEntries(res.regions.map((r) => [r.name, r]));
    assert.ok(byName.sidebar, `${mode} sidebar region emitted`);
    assert.equal(byName.sidebar.color, true, `${mode} sidebar checks interior colour`);
    assert.equal(byName.sidebar.box.w, wantW);
    assert.equal(byName.header.box.x, wantW, `header starts right of ${mode} sidebar`);
    assert.equal(byName['header-toggle'], undefined, 'header-toggle omitted while docked');
  }
});

test('chromeState opens narrow overlay sidebar drawer once and emits sidebar region (#2211)', async () => {
  const { main, drawer, sidebar } = setupChrome({ width: 720, height: 1280, dockedSidebar: 'always_hidden', sidebarOpen: false });
  const opts = { chrome: { sidebar: 'always_hidden', action: 'drawer' } };
  const s1 = chromeState(opts);
  assert.ok(s1.pending > 0, 'waits while drawer opens');
  assert.equal(main.events.filter((e) => e.type === 'hass-toggle-menu').length, 1, 'dispatches hass-toggle-menu once');

  // Simulate HA opening the drawer on screen.
  drawer.open = true;
  sidebar._rect = { x: 0, y: 0, width: 256, height: 1280 };
  const s2 = chromeState(opts);
  assert.equal(s2.pending, 0, 'ready once overlay drawer is onscreen');
  assert.equal(main.events.filter((e) => e.type === 'hass-toggle-menu').length, 1, 'never toggles drawer closed');

  const res = await pageProbe({ ...opts, chromeInfo: s2 });
  const byName = Object.fromEntries(res.regions.map((r) => [r.name, r]));
  assert.ok(byName.sidebar, 'overlay sidebar region emitted');
  assert.equal(byName.sidebar.color, true);
  assert.equal(byName.sidebar.box.w, 256);
});

test('chromeState emits observed sidebar geometry even when width differs by >8 px or in always_hidden mode (#2211)', async () => {
  // Expanded docked sidebar drawn at 272 px (>8 px off 256 px): must NOT discard geometry.
  setupChrome({ width: 1080, height: 720, dockedSidebar: 'docked', sidebarRect: { x: 0, y: 0, width: 272, height: 720 } });
  const optsDocked = { chrome: { sidebar: 'docked' } };
  const sDocked = chromeState(optsDocked);
  assert.equal(sDocked.pending, 0, '272 px expanded docked sidebar is ready');
  assert.equal(sDocked.sidebarVisible, true, 'observed sidebar geometry is preserved');
  const rDocked = await pageProbe({ ...optsDocked, chromeInfo: sDocked });
  const sbDocked = rDocked.regions.find((r) => r.name === 'sidebar');
  assert.ok(sbDocked, 'sidebar region emitted at 272 px');
  assert.equal(sbDocked.box.w, 272);

  // Unexpectedly visible onscreen sidebar in always_hidden mode: must STILL emit geometry so ChromeRegion catches it.
  setupChrome({ width: 1080, height: 720, dockedSidebar: 'always_hidden', sidebarRect: { x: 0, y: 0, width: 256, height: 720 } });
  const optsHidden = { chrome: { sidebar: 'always_hidden' } };
  const sHidden = chromeState(optsHidden);
  assert.equal(sHidden.sidebarVisible, true, 'unexpected onscreen sidebar in always_hidden mode is reported');
  const rHidden = await pageProbe({ ...optsHidden, chromeInfo: sHidden });
  const sbHidden = rHidden.regions.find((r) => r.name === 'sidebar');
  assert.ok(sbHidden, 'unexpected onscreen sidebar region emitted');
  assert.equal(sbHidden.box.w, 256);
});

test('chromeState waits for underlying dashboard cards to lay out before reporting ready (#2211)', () => {
  const { huiRoot } = setupChrome({ width: 1080, height: 720, dockedSidebar: 'always_hidden', hasCard: false });
  const opts = { chrome: { sidebar: 'always_hidden' } };
  // Empty view (no hui-card rendered yet): still pending until dashboard cards draw.
  const sEmpty = chromeState(opts);
  assert.ok(sEmpty.pending > 0, 'waits while underlying dashboard cards have not laid out yet');

  // Attach a laid-out card inside the view.
  const card = new El('hui-card', { rect: { x: 16, y: 72, width: 320, height: 80 } });
  const huiView = huiRoot.shadowRoot.children[1];
  huiView.children.push(card);
  card.parentNode = huiView;
  const sReady = chromeState(opts);
  assert.equal(sReady.pending, 0, 'ready once underlying dashboard card is laid out');
});

function strategyPage() {
  const width = 720;
  const height = 1280;
  const backIcon = new El('ha-icon-button', { rect: { x: 12, y: 4, width: 48, height: 48 } });
  const backBtn = new El('ha-icon-button-arrow-prev', { shadow: [backIcon], rect: backIcon._rect });
  const barEl = new El('header', { classes: ['top-app-bar'], children: [backBtn], rect: { x: 0, y: 0, width, height: 56 } });
  const card = new El('hui-card', { rect: { x: 16, y: 72, width: 320, height: 80 } });
  const huiView = new El('hui-view', { children: [card], rect: { x: 0, y: 56, width, height: height - 56 } });
  const topBar = new El('ha-top-app-bar-fixed', { shadow: [barEl], children: [huiView] });
  const lightPanel = new El('ha-panel-light', { shadow: [topBar] });
  const sidebar = new El('ha-sidebar', { rect: { x: -256, y: 0, width: 256, height }, props: { narrow: true, alwaysExpand: false } });
  const drawer = new El('ha-drawer', { children: [sidebar, lightPanel], props: { open: false } });
  const main = new El('home-assistant-main', { shadow: [drawer], props: { narrow: true, hass: { dockedSidebar: 'always_hidden' } } });
  const ha = new El('home-assistant', {
    shadow: [main],
    props: {
      __resources: { en: { 'ui.sidebar.sidebar_toggle': 'Toggle sidebar' } },
      __inflightFragmentTranslations: new Map(),
      hass: { language: 'en', dockedSidebar: 'always_hidden', themes: { darkMode: true } },
    },
  });
  globalThis.document = new Node([ha]);
  globalThis.document.body = new Node([]);
  globalThis.document.documentElement = { scrollWidth: width, scrollHeight: height };
  globalThis.document.fonts = { ready: Promise.resolve() };
  globalThis.window = { innerWidth: width, innerHeight: height, scrollX: 0, scrollY: 0, devicePixelRatio: 1.5 };
  globalThis.innerWidth = width;
  globalThis.innerHeight = height;
  const opts = { panel: '/light?historyBack=1', chrome: { sidebar: 'always_hidden' } };
  return { ha, lightPanel, huiView, opts, width };
}

test('an empty strategy view is ready after the panel has built it (#4870)', () => {
  const { ha, lightPanel, huiView, opts } = strategyPage();
  ha.__resources.en['ui.panel.lovelace.strategy.home.areas'] = 'Areas';
  huiView.children.length = 0;
  const pending = () => {
    const panel = panelState(opts);
    return [panel.pending, chromeState(opts, panel).pending];
  };
  assert.ok(pending().every((n) => n > 0), 'no strategy result yet');
  const view = { type: 'sections', sections: [] };
  lightPanel._lovelace = { config: { views: [view] } };
  assert.ok(pending().every((n) => n > 0), 'layout not mounted yet');
  huiView.children.push(new El('hui-sections-view', { props: { hasUpdated: true } }));
  assert.deepEqual(pending(), [0, 0], 'a finished view with no cards');
  view.sidebar = { sections: [{ cards: [{ type: 'logbook' }] }] };
  assert.ok(pending().every((n) => n > 0), 'still waiting for the sidebar card');
});

test('Security checks its sidebar and nested headings for missing text (#4870)', () => {
  const { ha, lightPanel, opts } = strategyPage();
  ha.__resources.en['ui.panel.lovelace.strategy.home.areas'] = 'Areas';
  lightPanel.localName = 'ha-panel-security';
  opts.panel = '/security';
  const activity = { type: 'heading', heading: '' };
  const alerts = { type: 'heading', heading: 'Active alerts' };
  const sidebar = { sections: [{ cards: [activity, { type: 'vertical-stack', cards: [{ type: 'conditional', card: alerts }] }] }] };
  lightPanel._lovelace = { config: { views: [{ sections: [], sidebar }] } };
  assert.equal(panelState(opts).missingStrategyText, true);
  activity.heading = 'Activity';
  assert.equal(panelState(opts).missingStrategyText, false);
  alerts.heading = '';
  assert.equal(panelState(opts).missingStrategyText, true);
});

test('chromeState supports ha-top-app-bar-fixed strategy panels with menu or back button (#4870)', async () => {
  const { ha, lightPanel, opts, width } = strategyPage();
  const st = chromeState(opts);
  assert.equal(st.loaded, true);
  assert.equal(st.pending, 0);
  const res = await pageProbe({ ...opts, panelInfo: { el: lightPanel, pending: 0 }, chromeInfo: st });
  const byName = Object.fromEntries(res.regions.map((r) => [r.name, r]));
  assert.deepEqual(byName.header.box, { x: 0, y: 0, w: 720, h: 56 });
  assert.deepEqual(byName['header-toggle'].box, { x: 12, y: 4, w: 48, h: 48 });

  // panelState waits while ha-panel-light still has blank lovelace-fragment headings or badges (#4870).
  lightPanel._lovelace = { config: { views: [{ sections: [{ cards: [{ type: 'heading', heading: '' }] }] }] } };
  assert.ok(panelState({ panel: '/light' }).pending > 0, 'waits while lovelace fragment is missing and heading is blank');
  ha.__resources.en['ui.panel.lovelace.strategy.home.areas'] = 'Areas';
  assert.ok(panelState({ panel: '/light' }).pending > 0, 'waits while generated strategy config still has blank heading');
  const step = async (redrawn) => {
    const dump = await pageProbe({ ...opts, panelInfo: panelState(opts), chromeInfo: st });
    const webDraw = { slots: dump.slots.length, missingStrategyText: dump.missingStrategyText };
    return vitroStep({ cases: ['light-panel-bare-rtl'], webDraw, textsLate: textsMissing(dump), redrawn }, { ready: true, dump });
  };
  assert.equal(await step(), 'texts', 'redraw a blank generated heading once');
  assert.equal(await step('texts'), 'missing-strategy-text', 'a second miss fails the case');
  lightPanel._lovelace = {
    config: { views: [{ sections: [{ cards: [{ type: 'heading', heading: 'Areas', badges: [{ type: 'button', text: 'On' }] }] }] }] },
  };
  assert.equal(panelState({ panel: '/light' }).pending, 0, 'ready once lovelace fragment and strategy text settle');
  assert.equal(await step('texts'), 'keep', 'the translated redraw can be judged');
  const section = lightPanel._lovelace.config.views[0].sections[0];
  section.cards[0].badges[0].text = '';
  assert.equal(await step(), 'texts', 'a blank button also needs a redraw');
  section.cards = [{ type: 'tile' }];
  assert.equal(await step(), 'keep', 'a panel with no headings needs no redraw');
});
