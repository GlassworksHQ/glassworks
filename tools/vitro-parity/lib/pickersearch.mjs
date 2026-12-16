/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

/**
 * Typing a search into HA's Add target picker on the host capture (`panel_search`, #2815).
 */

/**
 * The page's deepest focused element, through open shadow roots: `{ tag, hosts }`, where `hosts` lists the shadow
 * hosts it sits in, innermost first. Null when nothing is focused.
 */
export const FOCUS_JS = `(() => {
  let a = document.activeElement;
  while (a && a.shadowRoot && a.shadowRoot.activeElement) a = a.shadowRoot.activeElement;
  if (!a) return null;
  const hosts = [];
  for (let r = a.getRootNode(); r && r.host; r = r.host.getRootNode()) hosts.push(r.host.localName);
  return { tag: a.localName, hosts };
})()`;

/** Whether [focus] ([FOCUS_JS]) is the picker's search field: the `input` inside its `ha-input-search`. */
export function searchHasFocus(focus) {
  return !!focus && focus.tag === 'input' && focus.hosts.includes('ha-input-search') && focus.hosts.includes('ha-picker-combo-box');
}

/**
 * Types [search] into the open picker's search field as keys, as a user types, and waits until the field holds it.
 * [valueJs] reads the field's value in the page. Throws when it doesn't take within [valueTimeoutMs].
 */
export async function typePickerSearch(page, search, { valueJs, valueTimeoutMs = 5000, now = Date.now } = {}) {
  await page.keyboard.type(search, { delay: 20 });
  const t1 = now();
  while ((await page.evaluate(valueJs)) !== search) {
    if (now() - t1 > valueTimeoutMs) throw new Error(`HA's picker search didn't take "${search}"`);
    await page.waitForTimeout(100);
  }
}
