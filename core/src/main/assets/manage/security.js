/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// Gray out Manage -> Security action buttons while a form POST is in flight so the
// user gets immediate feedback during the frame agent's round-trip and can't double-submit.
let busy = false;

document.addEventListener("submit", (e) => {
  const form = e.target;
  if (!(form instanceof HTMLFormElement)) return;
  if (busy) {
    e.preventDefault();
    return;
  }
  const btn = e.submitter instanceof HTMLButtonElement
    ? e.submitter
    : form.querySelector("button[type='submit']");
  if (!btn || btn.disabled) return;
  busy = true;
  const working = btn.dataset.working;
  // Disable in the next task so the browser finishes constructing the POST payload first.
  setTimeout(() => {
    for (const b of document.querySelectorAll("form button[type='submit']")) {
      if (!b.dataset.label) b.dataset.label = b.textContent || "";
      b.disabled = true;
    }
    if (working) btn.textContent = working;
    btn.setAttribute("aria-busy", "true");
  }, 0);
});

window.addEventListener("pageshow", (e) => {
  busy = false;
  if (!e.persisted) return;
  for (const b of document.querySelectorAll("form button[type='submit']")) {
    b.disabled = false;
    b.removeAttribute("aria-busy");
    if (b.dataset.label) b.textContent = b.dataset.label;
  }
});
