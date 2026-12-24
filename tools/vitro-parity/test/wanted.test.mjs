import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { hasTemplate, notCollected } from '../lib/wanted.mjs';

const styled = { id: 'styled', card: { type: 'tile', card_mod: { style: 'ha-card { {% if x %} color: red; {% endif %} }' } } };
const view = { id: 'view', view_config: { cards: [{ type: 'markdown', content: '{{ 1 }}' }] } };
const plain = { id: 'plain', card: { type: 'tile', card_mod: { style: 'ha-card { color: red; }' } } };

test('a case with a template needs the collect step', () => {
  assert.deepEqual([styled, view, plain].map(hasTemplate), [true, true, false]);
  assert.equal(notCollected([plain], {}), null);
  const why = notCollected([styled, plain, view], {});
  assert.match(why, /^styled, view: /);
  assert.match(why, /run\.sh --refresh --cases styled,view$/);
});

test('a case that was asked passes, also when Vitro wants none of its templates', () => {
  assert.equal(notCollected([styled, view], { styled: ['a'], view: [] }), null);
});

test('a list left by a run for other cases is not enough', () => {
  assert.match(notCollected([styled, view], { view: ['a'] }), /^styled: /);
});

test('capture.mjs stops on it, before it draws anything', () => {
  const capture = readFileSync(fileURLToPath(new URL('../capture.mjs', import.meta.url)), 'utf8');
  const stop = capture.indexOf('if (uncollected) fail(uncollected)');
  assert.ok(stop > 0 && stop < capture.indexOf('mkdirSync(refs'), 'the check comes before the references are touched');
});
