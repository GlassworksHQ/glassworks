/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// The Copy button beside a token that was just made (ManagePages.madeToken). Without scripts there's no button, and a tap
// still selects the whole token.

const button = document.querySelector('#new-token button');
const token = document.querySelector('#new-token [data-token]');

button.hidden = false;
button.addEventListener('click', async () => {
  if (await copied()) button.textContent = button.dataset.copied;
});

/** The clipboard's own interface is for https only, and a panel's page is http: there the selection is copied, as Ctrl+C would. */
async function copied() {
  try {
    await navigator.clipboard.writeText(token.textContent);
    return true;
  } catch {
    getSelection().selectAllChildren(token);
    return document.execCommand('copy');
  }
}
