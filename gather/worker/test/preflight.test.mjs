import { test } from 'node:test';
import assert from 'node:assert/strict';
import { verifyStorage } from '../preflight.mjs';
const defaults = {
  list: '',
  'dev-url': 'Public access via the r2.dev URL is disabled.',
  domain: 'There are no custom domains connected to this bucket.',
  lifecycle: 'name:     gather-expiry\nenabled:  Yes\nprefix:   (all prefixes)\naction:   Expire objects after 1 days',
};
const read =
  (overrides = {}) =>
  (command) =>
    ({ ...defaults, ...overrides })[command];
test('the upload deployment requires a private bucket and a one-day cleanup rule', () => {
  assert.doesNotThrow(() => verifyStorage(read()));
  for (const overrides of [
    { 'dev-url': 'Public access is enabled.' },
    { domain: 'example.com' },
    { lifecycle: defaults.lifecycle.replace('Yes', 'No') },
    { lifecycle: defaults.lifecycle.replace('(all prefixes)', 'test/') },
    { lifecycle: defaults.lifecycle.replace('1 days', '11 days') },
    { lifecycle: defaults.lifecycle.replace('Yes', 'No') + '\n\n' + defaults.lifecycle.replace('1 days', '5 days') },
    { lifecycle: 'unknown' },
  ])
    assert.throws(() => verifyStorage(read(overrides)));
});
