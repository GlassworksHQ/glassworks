import { test } from 'node:test';
import assert from 'node:assert/strict';
import { join } from 'node:path';
import { mkdirSync, mkdtempSync, realpathSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { FIXTURE_PREFIX, fixtureBody, fixtureFile, fixtureResources, OVERSIZED_BYTES } from '../lib/fixtures.mjs';

test('a case lists fixtures of its own only', () => {
  assert.deepEqual(fixtureResources({ id: 'a' }), []);
  assert.deepEqual(fixtureResources({ id: 'a', resources: [{ type: 'css', url: `${FIXTURE_PREFIX}fonts/x.css` }] }),
    [{ type: 'css', url: `${FIXTURE_PREFIX}fonts/x.css` }]);
  // A module only where the fake HA serves the page, on the device: elsewhere it would run in a real one's. And never a
  // path HA serves for real.
  const module = { type: 'module', url: `${FIXTURE_PREFIX}icons/x.js` };
  assert.deepEqual(fixtureResources({ id: 'a', frames: [], resources: [module] }), [module]);
  assert.throws(() => fixtureResources({ id: 'a', frames: ['s1'], resources: [module] }));
  assert.throws(() => fixtureResources({ id: 'a', frames: [], resources: [{ type: 'css', url: module.url }] }));
  assert.throws(() => fixtureResources({ id: 'a', frames: [], resources: [{ type: 'module', url: `${FIXTURE_PREFIX}x.css` }] }));
  assert.throws(() => fixtureResources({ id: 'a', resources: [{ type: 'module', url: `${FIXTURE_PREFIX}x.js` }] }));
  assert.throws(() => fixtureResources({ id: 'a', resources: [{ type: 'css', url: '/local/theme.css' }] }));
  assert.throws(() => fixtureResources({ id: 'a', resources: 'x' }));
  // A path that normalizes out of the fixtures would reach HA itself.
  assert.throws(() => fixtureResources({ id: 'a', resources: [{ type: 'css', url: `${FIXTURE_PREFIX}../theme.css` }] }));
  assert.throws(() => fixtureResources({ id: 'a', resources: [{ type: 'css', url: `${FIXTURE_PREFIX}fonts/./x.css` }] }));
  assert.throws(() => fixtureResources({ id: 'a', resources: [{ type: 'css', url: `${FIXTURE_PREFIX}%2e%2e/theme.css` }] }));
  assert.throws(() => fixtureResources({ id: 'a', resources: [{ type: 'css', url: FIXTURE_PREFIX }] }));
  assert.throws(() => fixtureResources({ id: 'a', resources: [{ type: 'css', url: `${FIXTURE_PREFIX}fonts//brand.css` }] }));
  // Encoded names are refused on both sides (ParityModel reads the path as it stands).
  assert.throws(() => fixtureResources({ id: 'a', resources: [{ type: 'css', url: `${FIXTURE_PREFIX}fonts/My%20Font.css` }] }));
});

test('a fixture request stays inside fixtures/ and serves fonts and sheets', () => {
  const dir = mkdtempSync(join(tmpdir(), 'fixtures-'));
  mkdirSync(join(dir, 'fonts'));
  for (const f of ['a.woff', 'a.css', 'OFL.txt']) writeFileSync(join(dir, 'fonts', f), 'x');
  const outside = mkdtempSync(join(tmpdir(), 'outside-'));
  writeFileSync(join(outside, 'secret.css'), 'x');
  symlinkSync(join(outside, 'secret.css'), join(dir, 'fonts', 'link.css'));
  // A link that leads out of fixtures/ is never served.
  assert.equal(fixtureFile(dir, `${FIXTURE_PREFIX}fonts/link.css`), null);
  // A file that isn't there is no fixture.
  assert.equal(fixtureFile(dir, `${FIXTURE_PREFIX}fonts/missing.css`), null);
  assert.deepEqual(fixtureFile(dir, `${FIXTURE_PREFIX}fonts/a.woff`), { file: realpathSync(join(dir, 'fonts/a.woff')), type: 'font/woff' });
  assert.equal(fixtureFile(dir, `${FIXTURE_PREFIX}fonts/a.css`).type, 'text/css; charset=utf-8');
  assert.equal(fixtureFile(dir, `${FIXTURE_PREFIX}../refs/s1/x.json`), null);
  assert.equal(fixtureFile(dir, `${FIXTURE_PREFIX}fonts/%2e%2e/%2e%2e/x.css`), null);
  assert.equal(fixtureFile(dir, `${FIXTURE_PREFIX}fonts/OFL.txt`), null);
  assert.equal(fixtureFile(dir, '/local/other.css'), null);
  assert.equal(fixtureFile(dir, FIXTURE_PREFIX), null);
  assert.equal(fixtureFile(dir, `${FIXTURE_PREFIX}fonts/%.css`), null);
});

test('an oversized fixture is its picture padded past the in-memory cap, the same bytes as the fake HA and the host make', async () => {
  // #1783. The hash is fakehome.py's and ParityFixtures.kt's too (test_fakehome.py, ParityFixturesTest.kt).
  const { createHash } = await import('node:crypto');
  const { fileURLToPath } = await import('node:url');
  const dir = fileURLToPath(new URL('../../../engines/engine-vitro/src/test/parity/fixtures', import.meta.url));
  const big = fixtureBody(dir, `${FIXTURE_PREFIX}images/banner.oversized.png`);
  assert.equal(big.type, 'image/png');
  assert.equal(big.body.length, OVERSIZED_BYTES);
  assert.equal(createHash('sha256').update(big.body).digest('hex'), '731eb2ecca7d38c194bb85a6b1d0ea937e8753a9626d88bf67228d6fa3fd5f03');
  assert.equal(fixtureBody(dir, `${FIXTURE_PREFIX}images/nothing.oversized.png`), null, 'no picture to make it from');
  assert.equal(fixtureBody(dir, `${FIXTURE_PREFIX}../images/banner.oversized.png`), null, 'never outside the fixtures');
  assert.equal(fixtureBody(dir, `${FIXTURE_PREFIX}images/plan.svg`).type, 'image/svg+xml');
});
