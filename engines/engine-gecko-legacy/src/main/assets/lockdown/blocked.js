/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// blocked.html, in place of a frame the lockdown blocked (#198): names the host from the fragment, in the panel's
// language (the background script has the words).
/* global browser */
"use strict";
browser.runtime.sendMessage({ type: "words" }).then((words) => {
  let host = "";
  try { host = decodeURIComponent(location.hash.slice(1)); } catch (e) { /* a bad fragment: no name */ }
  document.getElementById("what").textContent = host ? words.blocked.split("{host}").join(host) : words.blockedUnknown;
  document.getElementById("why").textContent = words.why;
}).catch(() => { /* the page's own English stays */ });
