/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// The page's script files that couldn't be loaded, by address, with their type: the bridge reports them and adds them
// again when the panel says they're there (#5450). Only a file that can't be fetched, or that imports one that can't,
// has an `error`. One that ran has a `load`, also when it threw halfway or doesn't parse, so none here ran at all.
// `ended` holds the script elements that had either. Another script on the page may load a missing file later: then it isn't
// missing any more, and `loaded` keeps its address, so that nobody adds it a second time.
window.vitroMissingScripts = { files: new Map(), loaded: new Set(), ended: new WeakSet(), changed: null };
for (const type of ['error', 'load']) document.addEventListener(type, (e) => {
  const s = e.target;
  const src = s && s.localName === 'script' && s.getAttribute('src');
  if (!src) return;
  const all = window.vitroMissingScripts;
  all.ended.add(s);
  if (type === 'load') {
    all.loaded.add(s.src);
    if (!all.files.delete(s.src)) return;
  } else if (all.loaded.has(s.src)) return;
  else all.files.set(s.src, { src, type: s.type });
  if (all.changed) all.changed();
}, true);

// Minimal HA custom-element shims for GeckoView Micro-Islands (zero HA SPA).
// ha-card as HA's is (frontend 20261125.1, ha-card.ts): its look in its own shadow root (:host), so it holds wherever
// the card puts it, in the card's shadow root too, where a rule in this page never reaches (it used to have no
// background, corners or border there). HA's core tokens aren't in this page: their values are the fallbacks.
if (!customElements.get('ha-card')) {
  const HA_CARD_CSS = ':host{background:var(--ha-card-background,var(--card-background-color,white));' +
    'backdrop-filter:var(--ha-card-backdrop-filter,none);box-shadow:var(--ha-card-box-shadow,none);box-sizing:border-box;' +
    'border-radius:var(--ha-card-border-radius,var(--ha-border-radius-lg,12px));border-width:var(--ha-card-border-width,1px);' +
    'border-style:solid;border-color:var(--ha-card-border-color,var(--divider-color,#e0e0e0));color:var(--primary-text-color);' +
    'transition:all .3s ease-out;display:block;position:relative}' +
    ':host([raised]){box-shadow:var(--ha-card-box-shadow,0px 2px 1px -1px #0003, 0px 1px 1px 0px #00000024, 0px 1px 3px 0px #0000001f);border:none}' +
    '.card-header,:host ::slotted(.card-header){color:var(--ha-card-header-color,var(--primary-text-color));' +
    'font-family:var(--ha-card-header-font-family,inherit);font-size:var(--ha-card-header-font-size,var(--ha-font-size-2xl,24px));' +
    'letter-spacing:-.012em;line-height:var(--ha-line-height-condensed,1.2);' +
    'padding:var(--ha-space-5,20px) var(--ha-space-4,16px) var(--ha-space-6,24px);font-weight:var(--ha-font-weight-normal,400);' +
    'margin-block:0;display:block}' +
    ':host ::slotted(.card-content:not(:nth-child(1 of .card-content,.card-header))),slot:not(:first-child)::slotted(.card-content)' +
    '{margin-top:calc(var(--ha-space-2,8px) * -1);padding-top:0}' +
    ':host ::slotted(.card-content){padding:var(--ha-space-4,16px)}' +
    ':host ::slotted(.card-actions){border-top:1px solid var(--divider-color,#e8e8e8);padding:var(--ha-space-2,8px)}';
  const vitroPendingHaCards = new Set();
  let vitroHaCardModArmed = false;
  const vitroRunHaCardFirstUpdated = (el) => {
    if (el._vitroFirstUpdated || typeof el.firstUpdated !== 'function') return false;
    el._vitroFirstUpdated = true;
    // card-mod's own test: the ha-card's parent is the card's shadow root (`this.parentNode.host`).
    const host = el.parentNode && el.parentNode.host;
    if (host && host.__vitroIslandCard) return true;
    try {
      Promise.resolve(el.firstUpdated(new Map())).then(() => {
        if (typeof window.__vitroAfterCardMod === 'function') window.__vitroAfterCardMod();
      }, () => {});
    } catch (e) {}
    return true;
  };
  const vitroFlushHaCards = (attempt) => {
    let remaining = 0;
    for (const el of Array.from(vitroPendingHaCards)) {
      if (!el.isConnected) { vitroPendingHaCards.delete(el); continue; }
      if (vitroRunHaCardFirstUpdated(el)) vitroPendingHaCards.delete(el);
      else remaining++;
    }
    if (remaining > 0 && attempt < 4) setTimeout(() => vitroFlushHaCards(attempt + 1), attempt === 0 ? 50 : 200);
  };
  const vitroArmHaCardMod = () => {
    if (vitroHaCardModArmed) return;
    vitroHaCardModArmed = true;
    customElements.whenDefined('card-mod').then(() => setTimeout(() => vitroFlushHaCards(0), 0));
  };
  customElements.define('ha-card', class extends HTMLElement {
    static get observedAttributes() { return ['header', 'raised']; }
    constructor() {
      super();
      // As HA's render: the h1 only with a header, then the slot. The style goes last: HA's rules read whether the
      // slot is the first child (`slot:not(:first-child)`), and Lit's styles are no child at all.
      const root = this.attachShadow({ mode: 'open' });
      root.innerHTML = '<slot></slot><style>' + HA_CARD_CSS + '</style>';
      this._h = null;
    }
    connectedCallback() {
      vitroUpgradeCard(this);
      // HA's ha-card is a LitElement, and card-mod applies a card's card_mod from its firstUpdated, which card-mod
      // patches onto ha-card's class (patch/ha-card.ts): Lit calls it once, in a microtask after the first connect,
      // once the card that holds it has its config. This element calls it the same way, so card-mod (a Lovelace
      // resource like any other) styles a card a custom card makes inside the island (a stack's) as it does in HA.
      // Because resource modules load async, card-mod may arrive after an inner ha-card connects; keep unstyled
      // ha-cards queued until card-mod defines and patches firstUpdated. Not the island's own card's ha-card:
      // card-mod's patch returns at once for a card whose host sits in a hui-card, as every dashboard card does on
      // HA's page, and its hui-card patch styles that card instead, from the card's own shadow root
      // (vitroCardModHook). Styled from here, card-mod put its <card-mod> in ha-card itself, after the card's own
      // children: mini-graph-card's last block (`ha-card > div:last-child { padding-bottom: 0 }`) kept 16 px of
      // padding, and the island was 16 px taller than HA's card (device parity run,
      // x-census-mini-graph-card-thresholds-extrema-style).
      if (this._vitroFirstUpdated) return;
      Promise.resolve().then(() => {
        if (!this.isConnected || this._vitroFirstUpdated) return;
        if (!vitroRunHaCardFirstUpdated(this)) {
          vitroPendingHaCards.add(this);
          vitroArmHaCardMod();
        }
      });
    }
    disconnectedCallback() {
      vitroPendingHaCards.delete(this);
    }
    attributeChangedCallback(name, _old, v) { if (name === 'header') this.header = v; }
    // HA: the header, when set, as an h1 above the card's content; none without one.
    set header(v) {
      this._header = v || '';
      if (!this._header) { if (this._h) { this._h.remove(); this._h = null; } return; }
      if (!this._h) {
        this._h = document.createElement('h1');
        this._h.className = 'card-header';
        this.shadowRoot.insertBefore(this._h, this.shadowRoot.firstChild);
      }
      this._h.textContent = this._header;
    }
    get header() { return this._header || ''; }
    set raised(v) { if (v) this.setAttribute('raised', ''); else this.removeAttribute('raised'); }
    get raised() { return this.hasAttribute('raised'); }
  });
  // A property set before the element upgraded sits on the instance and hides the class accessor: move it over.
  function vitroUpgradeCard(el) {
    for (const p of ['header', 'raised']) {
      if (Object.prototype.hasOwnProperty.call(el, p)) { const v = el[p]; delete el[p]; el[p] = v; }
    }
  }
}
// Where card-mod (and the helpers thomasloven's cards share, auto-entities') find hass: HA's `home-assistant`, or
// `hc-main`, the element of HA's Cast receiver, which holds the same hass. card-mod styles nothing until one has a
// hass with its themes: without it, an island's card_mod never applied. The island stands in as `hc-main`, a hidden
// element whose hass is the card's: `home-assistant` stays undefined, as cards that look inside HA's own page (Bubble
// Card's view lookups) expect of an island. card-mod v4's templated styles (`bind_template` -> `getPanelState`,
// `src/helpers/panel.ts`) also wait for `hc-main $ hc-lovelace` whose `route.path` matches `location.pathname`:
// without that shadow child, every Jinja card_mod in an island hung forever before calling `render_template`.
if (!customElements.get('home-assistant') && !customElements.get('hc-main')) {
  customElements.define('hc-main', class extends HTMLElement {
    constructor() {
      super();
      const lovelace = document.createElement('hc-lovelace');
      lovelace.route = { prefix: '', path: (location.pathname || '').replace(/^\/+/, '') };
      this.attachShadow({ mode: 'open' }).appendChild(lovelace);
    }
    get hass() { return window.__vitroHass; }
    connectedCallback() { this.style.display = 'none'; }
  });
  const addMain = () => { if (!document.querySelector('hc-main')) document.body.appendChild(document.createElement('hc-main')); };
  if (document.body) addMain(); else document.addEventListener('DOMContentLoaded', addMain);
}
// HA's ha-svg-icon (frontend 20261125.1, src/components/ha-svg-icon.ts): its look on :host in its own shadow root, so
// a card's own rule for it wins as over HA's, and its `<svg><g><path class="primary-path">` there. A path set later
// goes into the same g, also once a card has moved that g into an svg of its own: modern-circular-gauge takes it out
// of ha-state-icon > ha-icon > ha-svg-icon's shadow roots and draws it in its gauge, and Lit keeps HA's path in it.
if (!customElements.get('ha-svg-icon')) {
  const SVG_ICON_CSS = ':host{display:var(--ha-icon-display,inline-flex);align-items:center;justify-content:center;' +
    'position:relative;vertical-align:middle;fill:var(--icon-primary-color,currentcolor);' +
    'width:var(--mdc-icon-size,24px);height:var(--mdc-icon-size,24px)}' +
    'svg{width:100%;height:100%;pointer-events:none;display:block}' +
    'path.primary-path{opacity:var(--icon-primary-opactity,1)}' +
    'path.secondary-path{fill:var(--icon-secondary-color,currentcolor);opacity:var(--icon-secondary-opactity,0.5)}';
  const SVG_NS = 'http://www.w3.org/2000/svg';
  customElements.define('ha-svg-icon', class extends HTMLElement {
    static get observedAttributes() { return ['path']; }
    constructor() {
      super();
      const root = this.attachShadow({ mode: 'open' });
      const svg = document.createElementNS(SVG_NS, 'svg');
      svg.setAttribute('viewBox', '0 0 24 24');
      svg.setAttribute('preserveAspectRatio', 'xMidYMid meet');
      svg.setAttribute('focusable', 'false');
      svg.setAttribute('role', 'img');
      svg.setAttribute('aria-hidden', 'true');
      this._g = document.createElementNS(SVG_NS, 'g');
      svg.appendChild(this._g);
      this._svg = svg;
      // The style goes last: Lit's styles are no child at all.
      const style = document.createElement('style');
      style.textContent = SVG_ICON_CSS;
      root.append(svg, style);
    }
    connectedCallback() { vitroUpgrade(this, ['path', 'secondaryPath', 'viewBox']); this._render(); }
    attributeChangedCallback() { this._render(); }
    // `path` is a property and an attribute, `secondaryPath` and `viewBox` properties only, as HA declares them.
    set path(v) { this._path = v; this._render(); }
    get path() { return this._path !== undefined ? this._path : (this.getAttribute('path') || undefined); }
    set secondaryPath(v) { this._secondary = v; this._render(); }
    get secondaryPath() { return this._secondary; }
    set viewBox(v) { this._viewBox = v; this._render(); }
    get viewBox() { return this._viewBox; }
    _render() {
      if (!this._svg) return;
      this._svg.setAttribute('viewBox', this.viewBox || '0 0 24 24');
      this._primary = this._part(this._primary, 'primary-path', this.path, null);
      this._secondaryEl = this._part(this._secondaryEl, 'secondary-path', this.secondaryPath, this._primary);
    }
    // One of the g's paths: there only while it has data, the secondary after the primary, as HA's template renders them.
    _part(el, cls, d, before) {
      if (!d) { if (el) el.remove(); return null; }
      if (!el) {
        el = document.createElementNS(SVG_NS, 'path');
        el.setAttribute('class', cls);
        if (before && before.parentNode === this._g) before.after(el);
        else if (cls === 'primary-path') this._g.insertBefore(el, this._g.firstChild);
        else this._g.appendChild(el);
      }
      el.setAttribute('d', d);
      return el;
    }
  });
}
if (!customElements.get('ha-icon')) {
  const iconPaths = new Map();
  // The MDI icon an `icon` names, as HA's ha-icon reads it (frontend 20261125.1, src/components/ha-icon.ts _loadIcon,
  // src/data/iconsets.ts MDI_PREFIXES): `prefix:name`, where mdi, hass, hassio and hademo all name an MDI icon
  // (mini-graph-card asks for `hass:thermometer`).
  const MDI_PREFIXES = ['mdi', 'hass', 'hassio', 'hademo'];
  // HA's ha-icon (src/components/ha-icon.ts): `:host { fill: currentcolor }`, and in its shadow root an ha-svg-icon
  // that gets the icon's path once it has loaded. No icon draws nothing (Bubble Card's button for an entity that
  // doesn't exist leaves its icon empty: never a stand-in house). A name with no prefix or nothing after it gets the
  // ha-svg-icon with no path, as in HA. A prefix that isn't MDI's is an icon set's (`phu:`), which one of the dashboard's
  // resources registers on window: customIcons, or customIconsets of old (src/data/custom_icons.ts, custom_iconsets.ts).
  // One nobody registers goes to HA's iron-icon, which draws nothing: nothing here either, until the page has loaded, as
  // the set's script may come after the card's. `_legacy` and `_loadIcon` are HA's private names: a set that registers
  // late (custom-brand-icons) finds the icons drawn before it by them, and has them load again.
  const iconSet = (prefix) => {
    const set = (window.customIcons || {})[prefix];
    if (set) return typeof set.getIcon === 'function' ? (name) => set.getIcon(name) : () => ({});
    return (window.customIconsets || {})[prefix];
  };
  customElements.define('ha-icon', class extends HTMLElement {
    static get observedAttributes() { return ['icon']; }
    constructor() {
      super();
      this.attachShadow({ mode: 'open' }).innerHTML = '<style>:host{fill:currentcolor}</style>';
    }
    connectedCallback() { vitroUpgrade(this, ['icon']); this._render(); }
    attributeChangedCallback() { this._render(); }
    set icon(v) { this.setAttribute('icon', v || ''); }
    get icon() { return this.getAttribute('icon') || ''; }
    // Lit's: a card waits on it before it looks into the shadow root (modern-circular-gauge). It's drawn by then.
    get updateComplete() { return Promise.resolve(true); }
    _render() {
      const icon = this.getAttribute('icon') || '';
      if (icon === this._shown) return;
      this._shown = icon;
      const [prefix, name] = icon.split(':', 2);
      const mdi = !prefix || !name || MDI_PREFIXES.includes(prefix);
      const custom = mdi ? null : iconSet(prefix);
      this._legacy = !mdi && !custom;
      if (!icon || this._legacy) {
        if (this._svgIcon) { this._svgIcon.remove(); this._svgIcon = null; }
        if (this._legacy && document.readyState !== 'complete') {
          window.addEventListener('load', () => { if (this._legacy) this._loadIcon(); }, { once: true });
        }
        return;
      }
      if (!this._svgIcon) {
        this._svgIcon = document.createElement('ha-svg-icon');
        this.shadowRoot.insertBefore(this._svgIcon, this.shadowRoot.firstChild);
      }
      const target = this._svgIcon;
      // A new icon drops the old path at once, as HA's willUpdate does.
      target.secondaryPath = undefined;
      target.viewBox = undefined;
      if (custom) {
        target.path = undefined;
        // The set's own code: whatever it throws or answers, the icon is empty at worst.
        new Promise((done) => done(custom(name))).then((i) => {
          if (!i || this._shown !== icon || this._svgIcon !== target) return;
          target.path = i.path;
          target.secondaryPath = i.secondaryPath;
          target.viewBox = i.viewBox;
        }).catch(() => {});
        return;
      }
      target.path = (prefix && name && iconPaths.get(name)) || undefined;
      if (!prefix || !name || iconPaths.has(name)) return;
      fetch('/__vitro/icon/' + encodeURIComponent(name))
        .then((r) => r.ok ? r.text() : '')
        .then((svg) => {
          const m = /\sd="([^"]*)"/.exec(svg);
          if (!m || !m[1]) return;
          iconPaths.set(name, m[1]);
          // Only while this element still asks for that icon: a later one may already be drawn.
          if (this._shown === icon && this._svgIcon === target) target.path = m[1];
        })
        .catch(() => {});
    }
    _loadIcon() { this._shown = undefined; this._render(); return Promise.resolve(); }
  });
}
// More HA elements upstream HACS cards render or extend (button-card, mini-media-player, …). Each is defined only
// when nothing else did, so a card bundle that ships its own wins.
const vitroDefine = (name, cls) => { if (!customElements.get(name)) customElements.define(name, cls); };
function vitroReflect(cls, props) {
  // A property per attribute, both ways, as Lit and Polymer elements behave.
  for (const p of props) {
    Object.defineProperty(cls.prototype, p, {
      configurable: true,
      get() { return this.getAttribute(p); },
      set(v) { if (v === null || v === undefined || v === false) this.removeAttribute(p); else this.setAttribute(p, v === true ? '' : String(v)); },
    });
  }
}
// A property set before the element upgraded sits on the instance and hides the class accessor: move it over.
function vitroUpgrade(el, props) {
  for (const p of props) {
    if (Object.prototype.hasOwnProperty.call(el, p)) { const v = el[p]; delete el[p]; el[p] = v; }
  }
}
const VITRO_DOMAIN_ICONS = {
  light: 'mdi:lightbulb', switch: 'mdi:flash', input_boolean: 'mdi:flash', fan: 'mdi:fan', cover: 'mdi:blinds',
  climate: 'mdi:thermostat', humidifier: 'mdi:air-humidifier', media_player: 'mdi:cast', lock: 'mdi:lock',
  person: 'mdi:account', device_tracker: 'mdi:account', sensor: 'mdi:eye', binary_sensor: 'mdi:checkbox-blank-circle',
  camera: 'mdi:video', weather: 'mdi:weather-partly-cloudy',
};
// The icon HA's frontend resolves for each entity's state (its registry, integration and device class icons), as the
// panel resolves it for its own cards: sent beside each state (snapshot and patch `icons`), as {icon, state}. On
// globalThis: the bridge module fills it, and runs on its own in the contract tests.
const vitroStateIcons = globalThis.__vitroStateIcons || (globalThis.__vitroStateIcons = {});
vitroDefine('iron-icon', class extends (customElements.get('ha-icon')) {});
vitroDefine('ha-state-icon', class extends HTMLElement {
  static get observedAttributes() { return ['icon']; }
  connectedCallback() { vitroUpgrade(this, ['icon', 'stateObj', 'hass']); this._render(); }
  attributeChangedCallback() { this._render(); }
  set icon(v) { this._icon = v || ''; this._render(); }
  get icon() { return this._icon || this.getAttribute('icon') || ''; }
  set stateObj(v) { this._stateObj = v; this._render(); }
  get stateObj() { return this._stateObj; }
  set hass(v) { this._hass = v; }
  get hass() { return this._hass; }
  // HA's ha-state-icon: the icon set on it, else the entity's own, else the one HA's icon data gives its state (the
  // panel's, sent beside the state: a number's mdi:ray-vertex, an on switch's mdi:toggle-switch-variant), else its
  // domain's; with neither an icon nor a state object, nothing (it used to draw a house). A domain HA has no icon
  // for: DEFAULT_DOMAIN_ICON, mdi:bookmark.
  _resolve() {
    if (this.icon) return this.icon;
    const st = this._stateObj;
    if (!st) return '';
    if (st.attributes && st.attributes.icon) return st.attributes.icon;
    const resolved = st.entity_id && vitroStateIcons[st.entity_id];
    // Resolved for the state the panel sent: a card that hands over a state object of its own keeps its domain's.
    if (resolved && resolved.state === st.state) return resolved.icon;
    const domain = st.entity_id ? String(st.entity_id).split('.')[0] : '';
    return VITRO_DOMAIN_ICONS[domain] || 'mdi:bookmark';
  }
  // As HA's (src/components/ha-state-icon.ts): no style of its own, and its ha-icon in its own shadow root, where a
  // card that draws the icon itself looks for it (modern-circular-gauge: ha-state-icon > ha-icon > ha-svg-icon > svg).
  _render() {
    if (!this.isConnected) return;
    const root = this.shadowRoot || this.attachShadow({ mode: 'open' });
    const icon = this._resolve();
    let inner = root.firstElementChild;
    if (!icon) { if (inner) inner.remove(); return; }
    if (!inner) {
      inner = document.createElement('ha-icon');
      root.appendChild(inner);
    }
    if (inner.getAttribute('icon') !== icon) inner.setAttribute('icon', icon);
  }
});
class VitroIconButton extends HTMLElement {
  static get observedAttributes() { return ['icon', 'path', 'disabled', 'label']; }
  connectedCallback() { vitroUpgrade(this, ['icon', 'path', 'label', 'disabled']); this._render(); }
  attributeChangedCallback() { this._render(); }
  set path(v) { this._path = v || ''; this._render(); }
  get path() { return this._path || this.getAttribute('path') || ''; }
  _render() {
    if (!this.isConnected) return;
    this.style.display = 'inline-flex';
    if (!this._button) {
      const kept = Array.from(this.childNodes);
      const b = document.createElement('button');
      b.type = 'button';
      b.style.cssText = 'border:0;background:transparent;color:inherit;cursor:pointer;padding:6px;display:inline-flex;align-items:center;justify-content:center;border-radius:50%;font:inherit';
      kept.forEach((n) => b.appendChild(n));
      this._slotted = kept;
      this._button = b;
      this.appendChild(b);
    }
    const b = this._button;
    b.disabled = this.hasAttribute('disabled');
    const label = this.getAttribute('label');
    if (label) b.setAttribute('aria-label', label); else b.removeAttribute('aria-label');
    const icon = this.icon;
    const path = this.path;
    if (icon) {
      b.textContent = '';
      const i = document.createElement('ha-icon');
      i.setAttribute('icon', icon);
      b.appendChild(i);
    } else if (path) {
      b.textContent = '';
      const ns = 'http://www.w3.org/2000/svg';
      const svg = document.createElementNS(ns, 'svg');
      svg.setAttribute('viewBox', '0 0 24 24');
      svg.style.cssText = 'width:var(--mdc-icon-size,24px);height:var(--mdc-icon-size,24px);fill:var(--icon-primary-color,currentColor)';
      const p = document.createElementNS(ns, 'path');
      p.setAttribute('d', path);
      svg.appendChild(p);
      b.appendChild(svg);
    } else if (this._slotted && !b.childNodes.length) {
      this._slotted.forEach((n) => b.appendChild(n));
    }
  }
}
vitroReflect(VitroIconButton, ['icon', 'label']);
Object.defineProperty(VitroIconButton.prototype, 'disabled', {
  configurable: true,
  get() { return this.hasAttribute('disabled'); },
  set(v) { if (v) this.setAttribute('disabled', ''); else this.removeAttribute('disabled'); },
});
// Polymer's paper-icon-button, which HA no longer defines: older cards still name it, with its `icon`.
vitroDefine('paper-icon-button', class extends VitroIconButton {});
// HA's ha-icon-button (frontend 20261125.1, src/components/ha-icon-button.ts) is an ha-button (src/components/ha-button.ts:
// Web Awesome's button, @home-assistant/webawesome 3.14.0-ha.2, MIT, dist/components/button/button.styles.js) in its own
// shadow root, appearance plain: a round box var(--ha-icon-button-size, 48px) square (the ha-button's height, and its
// width by `::part(base) { width: var(--wa-form-control-height); aspect-ratio: 1 }`), with a 1 px transparent border, its
// content centered in a flex label, in the host's color. `path` draws an ha-svg-icon there, and anything else the card
// puts inside shows through its slot. HA's has no `icon`: a card that wants one slots an ha-icon (mini-media-player,
// layout-card). Its look is on :host and in its shadow root, so a card's own rule wins as in HA. The stand-in used to be a
// 36 px light-DOM button with an inline display: mini-media-player's two rows of buttons drew 12 px short each.
const HA_ICON_BUTTON_CSS = ':host{display:inline-block;outline:none;--ha-button-height:var(--ha-icon-button-size,48px);' +
  'background:var(--ha-icon-button-background);border:var(--ha-icon-button-border);' +
  'border-radius:var(--ha-icon-button-border-radius);box-sizing:border-box}' +
  ':host *,:host *::before,:host *::after{box-sizing:inherit}' +
  // ha-button's :host and ha-icon-button's rule on it: its height, padding and radius come down as tokens. The padding
  // token's fallback (`--ha-space-2`, no var()) is no length, so `padding: 0 var(...)` falls back to no padding, as in HA.
  '.button{--wa-form-control-height:var(--ha-button-height,var(--button-height,40px));' +
  '--wa-form-control-padding-inline:var(--ha-icon-button-padding-inline,--ha-space-2);' +
  '--wa-form-control-border-radius:var(--ha-icon-button-border-radius,50%);--wa-color-on-normal:currentColor;' +
  'position:relative;isolation:isolate;display:inline-flex;align-items:center;justify-content:center;' +
  'text-decoration:none;user-select:none;-webkit-user-select:none;white-space:nowrap;vertical-align:middle;' +
  'cursor:pointer;margin:0;padding:0 var(--wa-form-control-padding-inline);font-family:inherit;' +
  'font-size:var(--ha-font-size-m,14px);line-height:1;font-weight:var(--ha-font-weight-medium,500);' +
  'height:var(--wa-form-control-height);width:var(--wa-form-control-height);aspect-ratio:1;' +
  'border-radius:var(--wa-form-control-border-radius);border-style:var(--wa-form-control-border-style,solid);' +
  'border-width:var(--wa-form-control-border-width,1px);border-color:transparent;' +
  'color:var(--wa-color-on-normal);background-color:transparent;-webkit-tap-highlight-color:transparent;' +
  'transition:background-color var(--ha-animation-duration-fast,.15s) ease-out;outline-offset:-4px}' +
  '.button::after{content:"";position:absolute;inset:0;z-index:-1;border-radius:var(--ha-icon-button-border-radius,50%);' +
  'background-color:currentColor;opacity:0;pointer-events:none}' +
  ':host([selected]) .button::after{opacity:.1}' +
  '@media (hover:hover){:host(:hover:not([disabled])) .button::after{opacity:.1}}' +
  // Disabled: ha-button's plain look (`.button.disabled { color: var(--ha-color-on-disabled-quiet) }`), and Web
  // Awesome's `:host([disabled]) { opacity: .5; cursor: not-allowed }` on the ha-button, which is the button here.
  '.button:disabled{cursor:not-allowed;color:var(--ha-color-on-disabled-quiet);opacity:.5}' +
  '.label{display:flex;overflow:var(--ha-button-label-overflow,visible);text-overflow:ellipsis;padding:var(--ha-space-1,4px) 0}';
class VitroHaIconButton extends HTMLElement {
  static get observedAttributes() { return ['disabled', 'selected', 'path', 'label', 'hide-title']; }
  constructor() {
    super();
    // As HA renders it: the button (ha-button's part base), its label, then an ha-svg-icon for a path or a span around
    // the slot. The style goes last: Lit's styles are no child at all.
    const root = this.attachShadow({ mode: 'open', delegatesFocus: true });
    root.innerHTML = '<button part="base" class="button" type="button"><span part="label" class="label"></span></button>' +
      '<style>' + HA_ICON_BUTTON_CSS + '</style>';
    this._button = root.querySelector('button');
    this._label = root.querySelector('.label');
  }
  connectedCallback() { vitroUpgrade(this, ['path', 'label', 'disabled', 'selected', 'hideTitle']); this._render(); }
  attributeChangedCallback() { this._render(); }
  // Lit properties with an attribute each, as HA declares them: the property once set, else the attribute.
  set path(v) { this._path = v || undefined; this._render(); }
  get path() { return this._path !== undefined ? this._path : (this.getAttribute('path') || undefined); }
  set label(v) { this._labelText = v; this._render(); }
  get label() { return this._labelText !== undefined ? this._labelText : (this.hasAttribute('label') ? this.getAttribute('label') : undefined); }
  set hideTitle(v) { this._hideTitle = !!v; this._render(); }
  get hideTitle() { return !!this._hideTitle || this.hasAttribute('hide-title'); }
  _render() {
    const b = this._button;
    b.disabled = this.disabled;
    const label = this.label === undefined || this.label === null ? '' : String(this.label);
    if (label) b.setAttribute('aria-label', label); else b.removeAttribute('aria-label');
    b.title = this.hideTitle ? '' : label;
    const path = this.path;
    let inner = this._label.firstElementChild;
    if (path) {
      if (!inner || inner.localName !== 'ha-svg-icon') {
        inner = document.createElement('ha-svg-icon');
        inner.setAttribute('aria-hidden', 'true');
        this._label.textContent = '';
        this._label.appendChild(inner);
      }
      inner.path = path;
    } else if (!inner || inner.localName !== 'span') {
      const span = document.createElement('span');
      span.appendChild(document.createElement('slot'));
      this._label.textContent = '';
      this._label.appendChild(span);
    }
  }
}
// `disabled` and `selected` reflect, as HA declares them.
for (const p of ['disabled', 'selected']) {
  Object.defineProperty(VitroHaIconButton.prototype, p, {
    configurable: true,
    get() { return this.hasAttribute(p); },
    set(v) { if (v) this.setAttribute(p, ''); else this.removeAttribute(p); },
  });
}
vitroDefine('ha-icon-button', VitroHaIconButton);
class VitroSlider extends HTMLElement {
  static get observedAttributes() { return ['min', 'max', 'step', 'value', 'disabled']; }
  connectedCallback() { vitroUpgrade(this, ['min', 'max', 'step', 'value', 'disabled']); this._ensure(); this._sync(); }
  attributeChangedCallback() { this._sync(); }
  _ensure() {
    if (this._input) return this._input;
    this.style.display = 'block';
    const i = document.createElement('input');
    i.type = 'range';
    i.style.cssText = 'width:100%;margin:0;accent-color:var(--slider-color, var(--primary-color))';
    const relay = (type) => (ev) => {
      ev.stopPropagation();
      this._value = Number(i.value);
      this.dispatchEvent(new Event(type, { bubbles: true, composed: true }));
    };
    i.addEventListener('input', relay('input'));
    i.addEventListener('change', relay('change'));
    this._input = i;
    this.appendChild(i);
    return i;
  }
  _sync() {
    const i = this._ensure();
    i.min = String(this.min);
    i.max = String(this.max);
    i.step = String(this.step);
    i.value = String(this.value);
    i.disabled = this.disabled;
  }
  _num(name, fallback) { const a = this.getAttribute(name); return a === null || a === '' || isNaN(Number(a)) ? fallback : Number(a); }
  get min() { return this._min !== undefined ? this._min : this._num('min', 0); }
  set min(v) { this._min = Number(v); this._sync(); }
  get max() { return this._max !== undefined ? this._max : this._num('max', 100); }
  set max(v) { this._max = Number(v); this._sync(); }
  get step() { return this._step !== undefined ? this._step : this._num('step', 1); }
  set step(v) { this._step = Number(v); this._sync(); }
  get value() { return this._value !== undefined ? this._value : this._num('value', 0); }
  set value(v) { this._value = Number(v); this._sync(); }
  get disabled() { return this._disabled !== undefined ? this._disabled : this.hasAttribute('disabled'); }
  set disabled(v) { this._disabled = !!v; this._sync(); }
}
// Polymer's paper-slider, which HA no longer defines: mini-media-player extends it at import when ha-slider isn't there.
vitroDefine('paper-slider', VitroSlider);
// HA's ha-slider (frontend 20261125.1, src/components/ha-slider.ts) is Web Awesome's slider (@home-assistant/webawesome
// 3.14.0-ha.2, MIT: dist/components/slider/slider.js render(), slider.styles.js, and the host, size and form-control
// styles under dist/styles/component/) with HA's look on top (ha-slider.ts lines 17-122): a 4 px round track in
// --ha-slider-track-color (else --disabled-color), the part up to the value in --ha-slider-indicator-color and a 16 px
// round thumb with no border in --ha-slider-thumb-color (both else --primary-color; 20 px at size m), on a host 200 px
// wide (100 px at least) that is as tall as its track: the slider's 14 px of touch padding above and below sits in
// a negative margin. Nothing moves on its own: no transition, so it draws settled. The stand-in used to be an
// <input type=range>, the browser's 20 px slider in the accent color (blue), not HA's.
// Not drawn: the tooltip with the value that HA's shows while a finger drags it (with-tooltip), markers, references and
// the vertical and range sliders, which no card in the corpus asks for.
const HA_SLIDER_CSS = ':host{box-sizing:border-box}:host *,:host *::before,:host *::after{box-sizing:inherit}' +
  '[hidden],:host([hidden]){display:none!important}' +
  // size.styles.js: the host's font size (only em sizes read it, and HA's are px).
  ':host([size="s"]),:host([size="small"]){font-size:var(--wa-font-size-s)}' +
  ':host([size="m"]),:host([size="medium"]){font-size:var(--wa-font-size-m)}' +
  // form-control.styles.js
  ':host{display:flex;flex-direction:column}' +
  '[part~=hint]{display:block;margin-block-start:.5em;font-size:var(--wa-font-size-smaller)}' +
  '[part~=hint]:not(.has-slotted){display:none}' +
  // slider.styles.js, horizontal and single-valued
  ':host{--track-size:.5em;--thumb-width:1.4em;--thumb-height:1.4em;--marker-width:.1875em;--marker-height:.1875em}' +
  '#slider{touch-action:none}#slider:focus{outline:none}' +
  '#track{position:relative;border-radius:9999px;background:var(--wa-color-neutral-fill-normal);isolation:isolate}' +
  '.horizontal #track{height:var(--track-size)}' +
  '.disabled #track{cursor:not-allowed;opacity:.5}' +
  '#indicator{position:absolute;border-radius:inherit;background-color:var(--wa-form-control-activated-color)}' +
  '#indicator:dir(ltr){right:calc(100% - max(var(--start),var(--end)));left:min(var(--start),var(--end))}' +
  '#indicator:dir(rtl){right:min(var(--start),var(--end));left:calc(100% - max(var(--start),var(--end)))}' +
  '.horizontal #indicator{top:0;height:100%}' +
  '#thumb{z-index:3;position:absolute;width:var(--thumb-width);height:var(--thumb-height);' +
  'border:solid .125em var(--wa-color-surface-default);border-radius:50%;' +
  'background-color:var(--wa-form-control-activated-color);cursor:pointer}' +
  '.disabled #thumb{cursor:inherit}' +
  '.horizontal #thumb{top:calc(50% - var(--thumb-height) / 2)}' +
  '.horizontal #thumb:dir(ltr){right:auto;left:calc(var(--position) - var(--thumb-width) / 2)}' +
  '.horizontal #thumb:dir(rtl){right:calc(var(--position) - var(--thumb-width) / 2);left:auto}' +
  // ha-slider.ts
  ':host{--track-size:var(--ha-slider-track-size,4px);--marker-height:calc(var(--ha-slider-track-size,4px) / 2);' +
  '--marker-width:calc(var(--ha-slider-track-size,4px) / 2);--wa-color-surface-default:var(--card-background-color);' +
  '--wa-color-neutral-fill-normal:var(--ha-slider-track-color,var(--disabled-color));' +
  'min-width:100px;min-inline-size:100px;width:200px}' +
  '#slider{padding-block:14px;margin-block:-14px}' +
  '#thumb{border:none;background-color:var(--ha-slider-thumb-color,var(--primary-color));overflow:hidden}' +
  '#thumb:after{content:"";border-radius:50%;position:absolute;width:calc(var(--thumb-width) * 2 + 8px);' +
  'height:calc(var(--thumb-height) * 2 + 8px);left:calc(-50% - 4px);top:calc(-50% - 4px);cursor:pointer}' +
  '#slider:focus-visible:not(.disabled) #thumb{outline:var(--wa-focus-ring)}' +
  '#track:after{content:"";position:absolute;top:calc(-50% - 4px);left:0;width:100%;' +
  'height:calc(var(--track-size) * 2 + 8px);cursor:pointer}' +
  '#indicator{background-color:var(--ha-slider-indicator-color,var(--primary-color))}' +
  ':host([size="m"]){--thumb-width:20px;--thumb-height:20px}' +
  ':host([size="s"]){--thumb-width:16px;--thumb-height:16px}';
class VitroHaSlider extends HTMLElement {
  static get observedAttributes() { return ['min', 'max', 'step', 'value', 'disabled', 'readonly', 'size', 'indicator-offset']; }
  constructor() {
    super();
    // As Web Awesome renders a single-valued slider: the label (empty, no height), the slider with its track, the
    // indicator and the thumb in it, and the hint (hidden while empty). The style goes last, as Lit's are no child.
    const root = this.attachShadow({ mode: 'open' });
    root.innerHTML = '<label id="label" part="label" class="vh"><slot name="label"></slot></label>' +
      '<div id="slider" part="slider" class="s small horizontal" role="slider" aria-orientation="horizontal" ' +
      'aria-labelledby="label" aria-describedby="hint" tabindex="0">' +
      '<div id="track" part="track"><div id="indicator" part="indicator"></div>' +
      '<span id="thumb" part="thumb"></span></div>' +
      '<div id="hint" part="hint"><slot name="hint"></slot></div></div>' +
      '<style>' + HA_SLIDER_CSS + '</style>';
    this._slider = root.getElementById('slider');
    this._track = root.getElementById('track');
    this._indicator = root.getElementById('indicator');
    this._thumb = root.getElementById('thumb');
    this._dragging = false;
    // Web Awesome's DraggableElement on the slider (internal/drag.js) and its start, move and stop (slider.js
    // firstUpdated): a press sets the value where it lands, a move follows it, each new value fires `input`, and the
    // release fires `change` when the value moved.
    const move = (ev) => this._setFromX(ev.clientX);
    const stop = () => {
      document.removeEventListener('pointermove', move);
      document.removeEventListener('pointerup', stop);
      document.removeEventListener('pointercancel', stop);
      this._dragging = false;
      if (this.value !== this._startValue) this.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
      this._startValue = undefined;
    };
    this._slider.addEventListener('pointerdown', (ev) => {
      if (this.disabled || this.readonly || this._dragging || ev.buttons > 1) return;
      this._dragging = true;
      this._rect = this._track.getBoundingClientRect();
      this._startValue = this.value;
      document.addEventListener('pointermove', move, { passive: true });
      document.addEventListener('pointerup', stop);
      document.addEventListener('pointercancel', stop);
      this._setFromX(ev.clientX);
    });
    this._slider.addEventListener('keydown', (ev) => this._key(ev));
  }
  connectedCallback() {
    vitroUpgrade(this, ['min', 'max', 'step', 'value', 'disabled', 'readonly', 'size', 'indicatorOffset']);
    // ha-slider's `size` defaults to "s" and reflects; its connectedCallback takes the main window's direction.
    if (!this.hasAttribute('size')) this.setAttribute('size', this._size || 's');
    this.dir = document.dir;
    this._render();
  }
  attributeChangedCallback() { this._render(); }
  _num(name, fallback) { const a = this.getAttribute(name); return a === null || a === '' || isNaN(Number(a)) ? fallback : Number(a); }
  get min() { return this._min !== undefined ? this._min : this._num('min', 0); }
  set min(v) { this._min = Number(v); this._render(); }
  get max() { return this._max !== undefined ? this._max : this._num('max', 100); }
  set max(v) { this._max = Number(v); this._render(); }
  get step() { return this._step !== undefined ? this._step : this._num('step', 1); }
  set step(v) { this._step = Number(v); this._render(); }
  // Web Awesome's: the `value` attribute is the default, the property the value, clamped to min and max either way.
  get value() {
    const v = this._value !== undefined ? this._value : this._num('value', this.min);
    return Math.min(Math.max(v, this.min), this.max);
  }
  set value(v) { this._value = Number(v); this._render(); }
  get indicatorOffset() { return this._offset !== undefined ? this._offset : this._num('indicator-offset', undefined); }
  set indicatorOffset(v) { this._offset = v === undefined || v === null ? undefined : Number(v); this._render(); }
  get disabled() { return this._disabled !== undefined ? this._disabled : this.hasAttribute('disabled'); }
  set disabled(v) { this._disabled = !!v; this._render(); }
  get readonly() { return this._readonly !== undefined ? this._readonly : this.hasAttribute('readonly'); }
  set readonly(v) { this._readonly = !!v; this._render(); }
  get size() { return this.getAttribute('size') || this._size || 's'; }
  set size(v) { this._size = v; if (this.isConnected) this.setAttribute('size', v); }
  _pct(v) { return this.max === this.min ? 0 : Math.min(Math.max((v - this.min) / (this.max - this.min) * 100, 0), 100); }
  _render() {
    if (!this._slider) return;
    const value = this.value;
    const size = this.size;
    const cls = ['horizontal'];
    if (size === 's' || size === 'small') cls.push('s', 'small');
    else if (size === 'm' || size === 'medium') cls.push('m', 'medium');
    else if (size === 'l' || size === 'large') cls.push('l', 'large');
    else if (size === 'xs' || size === 'xl') cls.push(size);
    if (this.disabled) cls.push('disabled');
    this._slider.className = cls.join(' ');
    const offset = typeof this.indicatorOffset === 'number' && !isNaN(this.indicatorOffset) ? this.indicatorOffset : this.min;
    this._indicator.style.setProperty('--start', this._pct(offset) + '%');
    this._indicator.style.setProperty('--end', this._pct(value) + '%');
    this._thumb.style.setProperty('--position', this._pct(value) + '%');
    const s = this._slider;
    s.setAttribute('aria-disabled', this.disabled ? 'true' : 'false');
    s.setAttribute('aria-readonly', this.disabled || this.readonly ? 'true' : 'false');
    s.setAttribute('aria-valuemin', String(this.min));
    s.setAttribute('aria-valuenow', String(value));
    s.setAttribute('aria-valuemax', String(this.max));
    s.tabIndex = this.disabled ? -1 : 0;
  }
  // Web Awesome's clampAndRoundToStep and getValueFromCoordinates (horizontal).
  _round(v) {
    const precision = (String(this.step).split('.')[1] || '').replace(/0+$/g, '').length;
    v = Math.round(v / this.step) * this.step;
    v = Math.min(Math.max(v, this.min), this.max);
    return parseFloat(v.toFixed(precision));
  }
  _setFromX(x) {
    const r = this._rect;
    if (!r || !r.width) return;
    const rtl = getComputedStyle(this).direction === 'rtl';
    const rel = rtl ? r.right - x : x - r.left;
    const old = this.value;
    this.value = this._round(this.min + (this.max - this.min) * (rel / r.width));
    if (this.value !== old) this.dispatchEvent(new InputEvent('input', { bubbles: true, composed: true }));
  }
  // Web Awesome's handleKeyDown: arrows a step, Page keys a tenth, Home and End the ends; `input`, then `change`.
  _key(ev) {
    if (this.disabled || this.readonly) return;
    const rtl = getComputedStyle(this).direction === 'rtl';
    const cur = this.value;
    let next = cur;
    switch (ev.key) {
      case 'ArrowUp': case (rtl ? 'ArrowLeft' : 'ArrowRight'): next = this._round(cur + this.step); break;
      case 'ArrowDown': case (rtl ? 'ArrowRight' : 'ArrowLeft'): next = this._round(cur - this.step); break;
      case 'Home': next = this.min; break;
      case 'End': next = this.max; break;
      case 'PageUp': next = this._round(Math.max(cur + (this.max - this.min) / 10, cur + this.step)); break;
      case 'PageDown': next = this._round(Math.min(cur - (this.max - this.min) / 10, cur - this.step)); break;
      default: return;
    }
    ev.preventDefault();
    if (next === cur) return;
    this.value = next;
    this.dispatchEvent(new InputEvent('input', { bubbles: true, composed: true }));
    this.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
  }
}
vitroDefine('ha-slider', VitroHaSlider);
vitroDefine('ha-switch', class extends HTMLElement {
  static get observedAttributes() { return ['checked', 'disabled']; }
  connectedCallback() { vitroUpgrade(this, ['checked', 'disabled']); this._ensure(); this._sync(); }
  attributeChangedCallback() { this._sync(); }
  _ensure() {
    if (this._input) return this._input;
    this.style.display = 'inline-flex';
    const i = document.createElement('input');
    i.type = 'checkbox';
    i.style.cssText = 'margin:0;accent-color:var(--switch-checked-color, var(--primary-color))';
    i.addEventListener('change', (ev) => {
      ev.stopPropagation();
      this._checked = i.checked;
      this.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
    });
    this._input = i;
    this.appendChild(i);
    return i;
  }
  _sync() { const i = this._ensure(); i.checked = this.checked; i.disabled = this.disabled; }
  get checked() { return this._checked !== undefined ? this._checked : this.hasAttribute('checked'); }
  set checked(v) { this._checked = !!v; this._sync(); }
  get disabled() { return this._disabled !== undefined ? this._disabled : this.hasAttribute('disabled'); }
  set disabled(v) { this._disabled = !!v; this._sync(); }
});
function vitroRelativeTime(when, now) {
  const t = when instanceof Date ? when.getTime() : (typeof when === 'number' ? when : Date.parse(String(when)));
  if (!isFinite(t)) return '';
  const delta = Math.round(((now === undefined ? Date.now() : now) - t) / 1000);
  const ahead = delta < 0;
  const abs = Math.abs(delta);
  if (abs < 45) return 'just now';
  const steps = [[60, 'second'], [3600, 'minute'], [86400, 'hour'], [604800, 'day'], [2592000, 'week'], [31536000, 'month']];
  let n = abs;
  let unit = 'year';
  let div = 31536000;
  for (let k = 1; k < steps.length; k++) {
    if (abs < steps[k][0]) { unit = steps[k][1]; div = steps[k - 1][0]; break; }
  }
  if (unit === 'year' && abs < 31536000) { unit = 'month'; div = 2592000; }
  n = Math.max(1, Math.round(abs / div));
  const label = n + ' ' + unit + (n === 1 ? '' : 's');
  return ahead ? 'in ' + label : label + ' ago';
}
window.vitroRelativeTime = vitroRelativeTime;
vitroDefine('ha-relative-time', class extends HTMLElement {
  static get observedAttributes() { return ['datetime']; }
  connectedCallback() { vitroUpgrade(this, ['datetime', 'hass']); this._render(); this._timer = setInterval(() => this._render(), 60000); }
  disconnectedCallback() { clearInterval(this._timer); }
  attributeChangedCallback() { this._render(); }
  set datetime(v) { this._datetime = v; this._render(); }
  get datetime() { return this._datetime !== undefined ? this._datetime : this.getAttribute('datetime'); }
  set hass(v) { this._hass = v; }
  get hass() { return this._hass; }
  _render() {
    const v = this.datetime;
    this.textContent = v === null || v === undefined || v === '' ? '' : vitroRelativeTime(v);
  }
});
// HA's action-handler (action-handler-directive.ts), which cards bind their gestures to (Mushroom-style cards look it up
// in document.body and call bind(element, options)): a tap, a hold (500 ms) or a double tap (250 ms) fires `action`
// on the element, and a move, scroll or wheel cancels a press, as in HA. Without it such a card threw on render.
vitroDefine('action-handler', class extends HTMLElement {
  constructor() { super(); this.holdTime = 500; this.cancelled = false; this.scrolled = false; }
  connectedCallback() {
    this.style.display = 'none';
    if (this._wired) return;
    this._wired = true;
    ['touchcancel', 'mouseout', 'mouseup', 'touchmove', 'mousewheel', 'wheel', 'scroll'].forEach((type) => {
      document.addEventListener(type, () => {
        this.cancelled = true;
        // A scroll or a move, unlike the mouseup every click has: the press was a scroll, never a tap or a hold.
        if (type !== 'mouseup' && type !== 'mouseout' && type !== 'touchcancel') this.scrolled = true;
        if (this.timer) { clearTimeout(this.timer); this.timer = undefined; }
      }, { passive: true });
    });
  }
  bind(element, options) {
    const opts = options || {};
    const fire = (target, action) => target.dispatchEvent(new CustomEvent('action', { detail: { action }, bubbles: true, composed: true }));
    const prev = element.actionHandler;
    if (prev && JSON.stringify(prev.options) === JSON.stringify(opts)) return;
    // The taps the old binding still holds back for a double tap (one per click, on any of its descendants) never fire
    // under the new one (disabled, say). Only this element's: another element's pending taps stay.
    if (prev && prev.pendingTaps) {
      for (const id of prev.pendingTaps) {
        clearTimeout(id);
        if (this.dblClickTimeout === id) { this.dblClickTimeout = undefined; this.dblClickTarget = undefined; }
      }
      prev.pendingTaps.clear();
    }
    if (prev && prev.start) {
      element.removeEventListener('touchstart', prev.start);
      element.removeEventListener('touchend', prev.end);
      element.removeEventListener('touchcancel', prev.end);
      element.removeEventListener('mousedown', prev.start);
      element.removeEventListener('click', prev.end);
      element.removeEventListener('keydown', prev.key);
    }
    const handler = { options: opts, pendingTaps: new Set() };
    element.actionHandler = handler;
    if (opts.disabled) return;
    handler.start = () => {
      this.cancelled = false;
      this.scrolled = false;
      if (opts.hasHold) {
        this.held = false;
        this.timer = setTimeout(() => { this.held = true; }, this.holdTime);
      }
    };
    handler.end = (ev) => {
      if (ev.type === 'touchcancel' || (ev.type === 'touchend' && this.cancelled)) return;
      // A mouse press a wheel or scroll cancelled: its click is no hold (or tap) either.
      if (ev.type === 'click' && this.scrolled) { this.scrolled = false; return; }
      const target = ev.target;
      if (ev.cancelable) ev.preventDefault();
      if (opts.hasHold) { clearTimeout(this.timer); this.timer = undefined; }
      if (opts.hasHold && this.held) {
        fire(target, 'hold');
      } else if (opts.hasDoubleClick) {
        if ((ev.type === 'click' && ev.detail < 2) || !this.dblClickTimeout || this.dblClickTarget !== target) {
          const id = setTimeout(() => {
            handler.pendingTaps.delete(id);
            if (this.dblClickTimeout === id) { this.dblClickTimeout = undefined; this.dblClickTarget = undefined; }
            if (opts.hasTap !== false) fire(target, 'tap');
          }, 250);
          handler.pendingTaps.add(id);
          this.dblClickTimeout = id;
          this.dblClickTarget = target;
        } else {
          clearTimeout(this.dblClickTimeout);
          handler.pendingTaps.delete(this.dblClickTimeout);
          this.dblClickTimeout = undefined;
          this.dblClickTarget = undefined;
          fire(target, 'double_tap');
        }
      } else if (opts.hasTap !== false) {
        fire(target, 'tap');
      }
    };
    // Enter or Space is a tap: never the hold an earlier press left behind, and never one a pointer is timing now.
    handler.key = (ev) => {
      if (ev.key !== 'Enter' && ev.key !== ' ') return;
      clearTimeout(this.timer);
      this.timer = undefined;
      this.held = false;
      handler.end(ev);
    };
    if (!opts.keyboardOnly) {
      element.addEventListener('touchstart', handler.start, { passive: true });
      element.addEventListener('touchend', handler.end);
      element.addEventListener('touchcancel', handler.end);
      element.addEventListener('mousedown', handler.start, { passive: true });
      element.addEventListener('click', handler.end);
    }
    element.addEventListener('keydown', handler.key);
  }
});
vitroDefine('ha-ripple', class extends HTMLElement {});
vitroDefine('ha-spinner', class extends HTMLElement {});
vitroDefine('ha-formfield', class extends HTMLElement {});
// Web Awesome's tooltip, which HA's frontend defines (frontend 20261125.1, @home-assistant/webawesome, MIT): button-card
// draws its `tooltip` in one beside the card. HA's host is `display: inline-block; position: absolute`, out of the flow,
// and its popup shows the text only while it's open (a pointer hovers its anchor, or focuses it). Undefined, it drew its
// text in the card's flow under the name: an island 22 px taller than HA's card. The stand-in takes no room and its
// shadow root has no slot, so the text doesn't draw, and it never opens: a panel's finger doesn't hover.
vitroDefine('wa-tooltip', class extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: 'open' }).innerHTML = '<style>:host { display: inline-block; position: absolute; }</style>';
  }
});
vitroDefine('mwc-menu', class extends HTMLElement {});
vitroDefine('mwc-list-item', class extends HTMLElement {});
vitroDefine('ha-input', class extends HTMLElement {
  static get observedAttributes() { return ['value', 'placeholder', 'type', 'disabled']; }
  connectedCallback() { vitroUpgrade(this, ['value']); this._ensure(); this._sync(); }
  attributeChangedCallback() { this._sync(); }
  _ensure() {
    if (this._input) return this._input;
    this.style.display = 'inline-block';
    const i = document.createElement('input');
    i.style.cssText = 'width:100%;box-sizing:border-box;font:inherit;color:inherit';
    i.addEventListener('input', () => { this._value = i.value; });
    i.addEventListener('change', () => { this._value = i.value; });
    this._input = i;
    this.appendChild(i);
    return i;
  }
  _sync() {
    const i = this._ensure();
    i.type = this.getAttribute('type') || 'text';
    i.placeholder = this.getAttribute('placeholder') || '';
    i.disabled = this.hasAttribute('disabled');
    i.value = this.value;
  }
  get value() { return this._value !== undefined ? this._value : (this.getAttribute('value') || ''); }
  set value(v) { this._value = v === null || v === undefined ? '' : String(v); this._sync(); }
});
// The latest hass object, for elements cards create through loadCardHelpers().
window.__vitroHass = null;
// HA element tag name for a built-in (non-`custom:`) card or hui element requested through loadCardHelpers():
// e.g. `vertical-stack` -> `hui-vertical-stack-card`, `state-badge` -> `hui-state-badge-element`.
function vitroHaCardTag(type, suffix) {
  const sfx = suffix || 'card';
  const slug = String(type || '').toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 58 - sfx.length).replace(/-+$/, '');
  return slug ? 'hui-' + slug + '-' + sfx : 'hui-' + sfx;
}
function vitroCreateCardElement(c, kind) {
  const cfg = c || {};
  const type = String(cfg.type || '');
  if (!type.startsWith('custom:')) {
    // An island has no HA frontend: when a custom card builds an HA-native card through loadCardHelpers, hand the
    // card's view to HA's frontend through the existing needsFrontend path instead of laying it out or summarizing it.
    const haTag = vitroHaCardTag(type, kind || 'card');
    const el = document.createElement(haTag);
    el.setConfig = () => {};
    el.getCardSize = () => 1;
    if (typeof window.__vitroFrontendElement === 'function') window.__vitroFrontendElement(haTag, el);
    else (window.__vitroPendingFrontend = window.__vitroPendingFrontend || []).push([haTag, el]);
    return el;
  }
  const t = type.slice(7);
  const el = document.createElement(t);
  const configure = () => {
    try { if (typeof el.setConfig === 'function') el.setConfig(cfg); } catch (e) { console.warn('setConfig', t, e); }
    if (window.__vitroHass && !el.hass) el.hass = window.__vitroHass;
  };
  if (customElements.get(t)) configure();
  else customElements.whenDefined(t).then(() => { if (customElements.upgrade) customElements.upgrade(el); configure(); });
  return el;
}
window.loadCardHelpers = () => Promise.resolve({
  showEnterCodeDialog: (node, params) => window.__vitroCode?.(node, params, 'pin') ?? Promise.resolve(null),
  showPromptDialog: (node, params) => window.__vitroCode?.(node, params, 'password') ?? Promise.resolve(null),
  createCardElement: (c) => vitroCreateCardElement(c, 'card'),
  createHuiElement: (c) => vitroCreateCardElement(c, 'element'),
  importMoreInfoControl: () => Promise.resolve(),
});
