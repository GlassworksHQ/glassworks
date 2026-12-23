// The device probe's slider-entity-row check (lib/devicepage.mjs, sliderRowSettle), on a stand-in page: a row that hid its
// state for a width it no longer has measures again, once, by the card's own `resized`.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { sliderRowSettle } from '../lib/devicepage.mjs';

function row(width, hidden, config = {}) {
  return {
    localName: 'slider-entity-row', parentElement: { clientWidth: width }, _config: config, hide_state: hidden, measured: 0,
    resized() { this.measured++; this.hide_state = this.parentElement.clientWidth <= (config.full_row ? 180 : 335); },
  };
}

test('a row measured in another width measures again, and the rest are left alone (#861)', () => {
  const rows = [row(634, true), row(634, false), row(286, true), row(286, true, { full_row: true }), row(150, true, { full_row: true }), row(0, true)];
  const before = globalThis.document;
  globalThis.document = { querySelectorAll: () => [{ localName: 'hui-entities-card', shadowRoot: { querySelectorAll: () => rows } }] };
  try {
    assert.deepEqual(sliderRowSettle(), { pending: 2 });
    assert.deepEqual(rows.map((r) => r.measured), [1, 0, 0, 1, 0, 0]);
    assert.deepEqual(rows.map((r) => r.hide_state), [false, false, true, false, true, true]);
    assert.deepEqual(sliderRowSettle(), { pending: 0 });
  } finally {
    globalThis.document = before;
  }
});
