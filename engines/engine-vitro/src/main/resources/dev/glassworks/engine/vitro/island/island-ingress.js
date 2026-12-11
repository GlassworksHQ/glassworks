/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// A card's WebSocket to Home Assistant's ingress (#1923): an add-on's pages are served from an origin of their own
// (IslandIngressServer), never this one, and the island server sends a request for one there by a redirect, which a
// WebSocket doesn't follow. So a socket the card opens to an ingress path on this page's own origin (scrypted-camera-
// card's engine.io, its base `location.origin` + the add-on's ingress entry) opens on the ingress origin instead: its
// path and query as they are, the session cookie going with it as it does for its requests. Every other socket opens
// where the card said. Called before the card's scripts load: engine.io-client keeps the page's WebSocket as it loads.
function vitroIngressSockets(win, ingress, base) {
  if (!ingress || typeof win.WebSocket !== 'function') return;
  const Native = win.WebSocket;
  const to = new win.URL(ingress);
  const PREFIX = '/api/hassio_ingress/';
  function target(url) {
    let u;
    try { u = new win.URL(String(url), win.location.href); } catch (e) { return url; }
    if (u.host !== win.location.host) return url;
    // Under the island's capability, as a card that builds its address from the page's would: the same path.
    let path = u.pathname;
    if (base && path.startsWith(base + '/')) path = path.slice(base.length);
    // Written plainly, as the ingress origin serves it (an escaped one is refused there as here).
    if (!path.startsWith(PREFIX)) return url;
    return (to.protocol === 'https:' ? 'wss://' : 'ws://') + to.host + path + u.search;
  }
  function WebSocket(url, protocols) {
    return arguments.length > 1 ? new Native(target(url), protocols) : new Native(target(url));
  }
  WebSocket.prototype = Native.prototype;
  for (const k of ['CONNECTING', 'OPEN', 'CLOSING', 'CLOSED']) WebSocket[k] = Native[k];
  win.WebSocket = WebSocket;
}
