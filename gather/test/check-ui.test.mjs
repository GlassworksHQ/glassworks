import { test } from 'node:test';
import { readFileSync } from 'node:fs';
import { JSDOM } from 'jsdom';
import assert from 'node:assert/strict';

for (const [fragment, input, expected] of [
  ['sonoff-layout-v1', '7981056\n6961119', 'Original size — Different'],
  ['shelly-startup-v1', '0\npackage:com.android.provision', 'Provision package — Found'],
  ['android-startup-v1', '27\n1', 'Android API — 27'],
  ['unreviewed', '1\n1', null],
]) {
  test('manual check · ' + fragment, (t) => {
    const read = (file) => readFileSync(new URL('../worker/public/' + file, import.meta.url), 'utf8');
    const doc = read('check.html');
    assert.ok(doc.includes("connect-src 'none'"));
    const { window } = new JSDOM(doc, {
      url: 'https://gather.glassworks.dev/check#' + fragment,
      runScripts: 'outside-only',
    });
    t.after(() => window.close());
    const el = (id) => window.document.getElementById(id);
    const network = () => assert.fail('Unexpected network access');
    Object.assign(window, {
      ReadableStream,
      WritableStream,
      TransformStream,
      TextEncoder,
      TextDecoder,
      fetch: network,
      WebSocket: network,
      XMLHttpRequest: network,
    });
    window.HTMLElement.prototype.scrollIntoView = () => {};
    // nosemgrep: javascript_eval_rule-eval-with-expression -- runs this checkout's own built bundle in a test DOM
    window.eval(read('checks/client.js'));
    if (!expected) {
      assert.ok(el('checkPage').hidden);
      return;
    }
    assert.equal(el('checkPage').hidden, false);
    el('values').value = input + '\nprivate-detail';
    el('compare').click();
    assert.equal(el('results').hidden, false);
    assert.ok(el('reply').value.includes(expected));
    assert.ok(!el('reply').value.includes('private-detail'));
    el('clear').click();
    assert.equal(el('reply').value, '');
    assert.equal(el('values').value, '');
  });
}
