import assert from 'node:assert/strict';
import { test } from 'node:test';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { changedKeys, compare, mapChanges, report, resolveBuild } from '../frontend-diff.mjs';

test('branch files, KDoc and native declarations link a shared component to nested cases', () => {
  const file = 'src/panels/lovelace/cards/hui-media-control-card.ts';
  const component = 'src/components/ha-player-control.ts';
  const newFile = 'src/panels/lovelace/cards/hui-future-card.ts';
  const index = {
    branches: { targets: { 'card:media-control': { source: 'frontend', files: [file] } } },
    reads: { cards: { 'media-control': ['entity', 'title'] } },
    native: { cards: { 'media-control': { keys: { entity: {} } } } },
    sources: { 'cards/Media.kt': '/** hui-media-control-card uses ha-player-control */',
      'cards/Other.kt': '// ha-player-control-more' },
    cases: { nested: { card: { type: 'grid', cards: [{ type: 'media-control' }] } },
      wrong: { card: { type: 'media-control-extra' }, fixture: { type: 'media-control' } } },
  };
  const [card, shared, unknown] = mapChanges([file, component, newFile], index);
  assert.deepEqual(card.kotlin, ['cards/Media.kt']);
  assert.deepEqual(card.cases, ['nested']);
  assert.deepEqual(card.targets, ['card:media-control']);
  assert.deepEqual(card.keys, ['entity']);
  assert.deepEqual(shared.cases, ['nested']);
  assert.deepEqual(shared.kotlin, ['cards/Media.kt']);
  assert.deepEqual(unknown.kotlin, []);
  assert.deepEqual(unknown.cases, []);
});

test('More Info matches the domain, tile features and entity rows keep separate targets', () => {
  const files = ['src/dialogs/more-info/controls/more-info-media_player.ts',
    'src/panels/lovelace/card-features/hui-light-color-card-feature.ts',
    'src/panels/lovelace/entity-rows/hui-button-row.ts'];
  const rows = mapChanges(files, {
    branches: { targets: { 'row:button': { source: 'frontend', files: [files[2]] } } },
    reads: { cards: {} }, native: { cards: {} }, sources: {},
    cases: { media: { more_info: 'media_player.demo' }, fan: { more_info: 'fan.demo' },
      tile: { card: { type: 'tile', features: [{ type: 'light-color' }] } },
      button: { card: { type: 'button' } }, row: { card: { type: 'entities', entities: [{ type: 'button' }] } } },
  });
  assert.deepEqual(rows.map(r => r.cases), [['media'], ['tile'], ['row']]);
});

test('translation changes include each direction and only keys read by Vitro', () => {
  assert.deepEqual(changedKeys({ ui: { a: 'A', b: 'B', unused: 'C' } }, { ui: { a: 'D', c: 'E' } },
    ['ui.a', 'ui.b', 'ui.c', 'ui.d']), { added: ['ui.c'], removed: ['ui.b'], changed: ['ui.a'] });
});

test('build arguments only accept a release tag or a commit', () => {
  for (const ref of ['--help', 'main~3', '1..2']) assert.throws(() => resolveBuild('.', ref), /build/);
});

test('a shared source can reach a panel through its Kotlin caller without matching unrelated text', () => {
  const [indicator] = mapChanges(['src/components/ha-tree-indicator.ts'], {
    branches: { targets: {} }, reads: { cards: {} }, native: { cards: {} },
    sources: { 'picker.kt': '/** ha-tree-indicator */\ninternal class TargetPickerView',
      'pane.kt': '/** ha-panel-history */ val picker = TargetPickerView()' },
    cases: { graph: { panel: '/history?x=1' }, wrong: { panel: '/logbook' } },
  });
  assert.deepEqual(indicator.cases, ['graph']);
  assert.deepEqual(indicator.kotlin, ['picker.kt']);
});

test('compare resolves tags, associates commits with changed paths and reports deletions', t => {
  const repo = mkdtempSync(join(tmpdir(), 'frontend-test-'));
  t.after(() => rmSync(repo, { recursive: true, force: true }));
  const git = (...args) => execFileSync('git', ['-C', repo, ...args], { encoding: 'utf8' }).trim();
  git('init', '-q');
  const commit = title => {
    git('add', '-A');
    git('-c', 'user.name=Fixture', '-c', 'user.email=test@example.org', '-c', 'commit.gpgsign=false', 'commit', '-qm', title);
    return git('rev-parse', 'HEAD');
  };
  const file = 'src/components/ha-gone.ts';
  mkdirSync(join(repo, 'src/components'), { recursive: true });
  writeFileSync(join(repo, file), 'before');
  commit('old');
  git('tag', '20260101.0');
  rmSync(join(repo, file));
  const gone = commit('Remove the component (#42)');
  writeFileSync(join(repo, 'outside'), 'new');
  const head = commit('Not a Vitro file');
  const result = compare(repo, '20260101.0', head, {
    branches: { targets: {} }, reads: { cards: {} }, native: { cards: {} }, sources: {}, cases: {},
  });
  assert.equal(result.commits.length, 2);
  assert.equal(result.changes.length, 1);
  assert.equal(result.changes[0].file, file);
  assert.deepEqual(result.changes[0].commits, [gone]);
  assert.match(report(result), /frontend\/pull\/42/);
  assert.match(report(result), /unmapped/);
});

test('maps headers, strategies, badges, default views and shared More Info without treating helpers as cards', () => {
  const prefix = 'src/panels/lovelace/';
  const files = ['header-footer/hui-buttons-header-footer.ts', 'strategies/home/home-dashboard-strategy.ts',
    'badges/hui-entity-badge.ts', 'views/hui-masonry-view.ts', 'hui-root.ts'].map(f => prefix + f);
  const rows = mapChanges([...files, 'src/dialogs/more-info/const.ts'], {
    branches: { targets: {} }, reads: { cards: {} }, native: { cards: {} }, sources: {},
    cases: { h: { card: { type: 'entities', footer: { type: 'buttons' } } },
      view: { view_config: { badges: ['light.one'], strategy: { type: 'home' } } }, info: { more_info: 'light.one' } },
  });
  assert.deepEqual(rows.map(x => x.cases), [['h'], ['view'], ['view'], ['view'], ['view'], ['info']]);
});
