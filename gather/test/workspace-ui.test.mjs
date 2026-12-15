import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { JSDOM } from 'jsdom';
import { setTimeout as delay } from 'node:timers/promises';

const read = (file) => readFileSync(new URL('../worker/public/' + file, import.meta.url), 'utf8');

test('a directory error can be retried without signing out or requiring a live catalog', async (t) => {
  const { window } = new JSDOM(read('index.html'), {
    url: 'https://gather.glassworks.dev/',
    runScripts: 'outside-only',
  });
  t.after(() => window.close());
  let attempts = 0;
  window.fetch = async (path) => {
    if (path === '/checks/index.json') return Response.json({ error: 'Unavailable' }, { status: 503 });
    assert.equal(path, '/workspace');
    if (++attempts === 1) return Response.json({ error: 'Session directory unavailable' }, { status: 503 });
    return Response.json({
      frames: [{ id: 'example', name: 'Example panel', status: 'alpha' }],
      rooms: [],
      login: 'demo',
      sha: null,
      fallback: true,
    });
  };
  const el = (id) => window.document.getElementById(id);
  window.eval(read('app.js'));
  await delay(0);
  assert.match(el('error').textContent, /session directory/);
  el('error').querySelector('button').click();
  await delay(0);
  assert.equal(attempts, 2);
  assert.equal(el('error').textContent, '');
  assert.equal(el('start').hidden, false);
  assert.equal(el('name').textContent, 'Example panel');
  assert.match(el('source').textContent, /Saved catalog/);
  assert.equal(el('checks').textContent, 'No checks available.');
});
