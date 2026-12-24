import assert from 'node:assert/strict';
import { test } from 'node:test';
import { expandFilter } from '../lib/panel-filter.mjs';

test('a second capture attempt leaves an expanded filter open', async () => {
  const host = { expanded: false };
  const filter = {
    evaluate: (read) => read(host),
    locator: () => ({ evaluate: (tap) => tap({ click() { host.expanded = !host.expanded; } }) }),
  };
  await expandFilter(filter);
  assert.ok(host.expanded);
  await expandFilter(filter);
  assert.ok(host.expanded);
});
