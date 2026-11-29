/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// The device parity run's helper in HA's page (engine-vitro's androidTest, DeviceParityRun; tools/vitro-parity/device.mjs).
// Test only: it never ships in an app. On the parity harness's fake Home Assistant (127.0.0.1) it does what
// tools/vitro-parity/capture.mjs's init scripts do in Chromium, before HA's code runs:
//   - signs the page in with a made-up token (the fake accepts any) and docks the sidebar away;
//   - picks HA's default theme, dark or light as the URL's `gw_dark` says (1 or 0);
//   - hides HA's header as the kiosk's own extension does (HUI_CSS, as in engines/engine-gecko's content.js);
// and on the test's {type: "probe", id, src} it runs `src` (an expression, tools/vitro-parity/lib/devicepage.mjs) in
// the page and answers {type: "probe", id, json}.
"use strict";

(() => {
  if (window.top !== window) return;
  const params = new URLSearchParams(location.search);
  const dark = params.get("gw_dark") !== "0";
  const origin = location.origin;
  const HUI_CSS = ":host { --header-height: 0px !important; } .header { display: none !important; } #view { padding-top: 0 !important; min-height: 100vh !important; }";

  // In the page's own world, so HA's code sees it as its own state.
  const boot = `(() => {
    const origin = ${JSON.stringify(origin)};
    try {
      localStorage.removeItem('selectedLanguage');
      localStorage.setItem('hassTokens', JSON.stringify({ access_token: 'device-parity', token_type: 'Bearer', expires_in: 1e9, hassUrl: origin, clientId: origin + '/', expires: Date.now() + 1e12, refresh_token: 'x' }));
      localStorage.setItem('dockedSidebar', '"always_hidden"');
      localStorage.setItem('selectedTheme', JSON.stringify({ theme: 'default', dark: ${dark} }));
    } catch (e) {}
    const css = ${JSON.stringify(HUI_CSS)};
    setInterval(() => {
      const sr = (el) => el && el.shadowRoot;
      const ha = document.querySelector('home-assistant');
      const main = sr(ha) && sr(ha).querySelector('home-assistant-main');
      const panel = sr(main) && sr(main).querySelector('ha-panel-lovelace');
      const hui = sr(sr(panel) && sr(panel).querySelector('hui-root'));
      if (hui && !hui.querySelector('style#gw-kiosk')) {
        const st = document.createElement('style'); st.id = 'gw-kiosk'; st.textContent = css; hui.appendChild(st);
      }
    }, 100);
  })();`;
  const inject = (code) => {
    const s = document.createElement("script");
    s.textContent = code;
    (document.head || document.documentElement).appendChild(s);
    s.remove();
  };
  inject(boot);

  // The app registers its side of the port when the page's session has its extension, which can be after this
  // script runs at document_start: a port opened before then closes at once, so it's opened again until one stays.
  let port = null;
  const connect = () => {
    let p;
    try {
      p = browser.runtime.connectNative("glassworks-parity");
    } catch (e) {
      setTimeout(connect, 300);
      return;
    }
    port = p;
    p.onDisconnect.addListener(() => { if (port === p) port = null; setTimeout(connect, 300); });
    p.onMessage.addListener((m) => {
      if (!m || m.type !== "probe" || typeof m.src !== "string") return;
      const id = JSON.stringify(String(m.id || ""));
      inject(`(async () => {
        let out;
        try { out = { id: ${id}, result: await (${m.src}) }; } catch (e) { out = { id: ${id}, error: String(e && e.stack || e) }; }
        document.dispatchEvent(new CustomEvent('gw-parity-result', { detail: JSON.stringify(out) }));
      })();`);
    });
    try { p.postMessage({ type: "hello", url: location.href }); } catch (e) { /* closed already: onDisconnect reconnects */ }
  };
  // The page's answer comes back as a DOM event with a string detail: a string crosses from the page's world to
  // this one unchanged.
  document.addEventListener("gw-parity-result", (e) => {
    try { if (port) port.postMessage({ type: "probe", json: String(e.detail) }); } catch (err) { /* port gone */ }
  });
  connect();
})();
