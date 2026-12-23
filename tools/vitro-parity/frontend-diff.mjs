// Compare two home-assistant/frontend builds against this checkout's Vitro ports. Read-only.
import { execFileSync } from 'node:child_process';
import { openAsBlob, realpathSync } from 'node:fs';
import { opendir } from 'node:fs/promises';
import { basename, dirname, isAbsolute, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { flatten, usedKeys, within } from './lib/localestrings.mjs';

const moduleFile = fileURLToPath(import.meta.url);
const checkout = fileURLToPath(new URL('../../', import.meta.url));
const ha = 'https://github.com/home-assistant/frontend';
const evaluator = 'src/common/controllers/condition-evaluator-controller.ts';
const translations = 'src/translations/en.json';
const paths = ['src/panels/lovelace/', 'src/dialogs/more-info/', 'src/panels/history/', 'src/panels/logbook/',
  'src/components/', 'src/common/', 'src/state-control/', 'src/mixins/', 'src/data/'];

// Check the physical path as well as the lexical boundary. A link back into the tree is still a link.
export function checkedPath(root, name) {
  if (isAbsolute(name) || name.split(/[\\/]/).includes('..')) throw new Error('Path outside root: ' + name);
  const path = within(realpathSync.native(root), name);
  if (relative(path, realpathSync.native(path))) throw new Error('Unexpected symlink: ' + name);
  return path;
}

function commitId(value) {
  if (!/^[0-9a-f]{40}$/.test(value)) throw new Error('Expected a full frontend commit ID');
  return value;
}

function git(repo, ...args) {
  const path = resolve(repo);
  const cwd = checkedPath(dirname(path), basename(path));
  return execFileSync('git', args, { cwd, encoding: 'utf8', maxBuffer: 64 * 1024 * 1024 });
}

export function resolveBuild(repo, build) {
  const tag = /^\d{8}\.\d+$/.test(build);
  if (!tag && !/^[0-9a-f]{7,40}$/i.test(build)) throw new Error(`Invalid frontend build: ${build}`);
  if (git(repo, 'rev-parse', '--show-prefix').trim()) throw new Error('Expected the frontend checkout root');
  const ref = tag ? `refs/tags/${build}` : build;
  return commitId(git(repo, 'rev-parse', '--verify', '--end-of-options', `${ref}^{commit}`).trim());
}

export function changedKeys(before, after, keys) {
  const a = flatten(before);
  const b = flatten(after);
  const out = { added: [], removed: [], changed: [] };
  for (const k of keys) {
    if (a[k] === b[k]) continue;
    out[!Object.hasOwn(a, k) ? 'added' : !Object.hasOwn(b, k) ? 'removed' : 'changed'].push(k);
  }
  return out;
}

const unique = items => [...new Set(items)].sort();
const stem = file => file.split('/').at(-1).replace(/\.[^.]+$/, '');

// Use the branch table first. These conventions also cover new files and ports outside its card set.
function targetsFor(file, table) {
  const found = Object.entries(table).filter(([, t]) => t.source === 'frontend' && t.files.includes(file)).map(([key]) => key);
  if (found.length) return found;
  if (file === evaluator) return ['card:conditional', 'row:conditional'];
  const control = file.match(/^src\/state-control\/(\w+)\//);
  if (control) return ['more-info:' + control[1]];
  const name = stem(file);
  if (name === 'hui-root') return ['view:*'];
  if (file === 'src/dialogs/more-info/const.ts') return ['more-info:*'];
  for (const [pattern, kind] of [
    [/^hui-(.+)-card-feature$/, 'feature'], [/^hui-(.+)-card$/, 'card'], [/^hui-(.+)-row$/, 'row'],
    [/^hui-(.+)-header-footer$/, 'header-footer'], [/^(.+)-(?:dashboard|view|section)-strategy$/, 'strategy'],
    [/^hui-(.+)-badge$/, 'badge'], [/^more-info-([\w]+)$/, 'more-info'], [/^hui-(.+)-view$/, 'view'],
  ]) {
    const match = name.match(pattern);
    if (match) return [kind + ':' + match[1]];
  }
  const panel = file.match(/^src\/panels\/(history|logbook)\//);
  return panel ? ['panel:' + panel[1]] : [];
}

// Walk only render configs. A fixture's states and an action's service data can also have a "type".
function caseTargets(c) {
  const out = new Set();
  function walk(value, kind) {
    if (Array.isArray(value)) return value.forEach(v => walk(v, kind));
    if (!value) return;
    if (kind === 'view') {
      out.add('view:*');
      if (!value.type) out.add('view:masonry');
    }
    if (kind === 'badge' && !value.type) out.add('badge:entity');
    if (kind === 'row' && (typeof value === 'string' || !value.type)) {
      out.add('row:(entity)');
      if (String(value.entity ?? value).startsWith('sensor.')) out.add('row:(entity:sensor)');
    }
    if (typeof value !== 'object') return;
    if (value.type) out.add(kind + ':' + value.type);
    walk(value.strategy, 'strategy');
    walk(value.header, 'header-footer');
    walk(value.footer, 'header-footer');
    walk(value.features, 'feature');
    walk(value.badges, 'badge');
    walk(value.sections, 'section');
    walk(value.cards, 'card');
    walk(value.card, 'card');
    if (value.type === 'entities') walk(value.entities, 'row');
    if (kind === 'row') walk(value.row, 'row');
  }
  walk(c.card, 'card');
  walk(c.view_config, 'view');
  if (typeof c.more_info === 'string') {
    out.add('more-info:' + c.more_info.split('.')[0]);
    out.add('more-info:*');
  }
  if (typeof c.panel === 'string') out.add('panel:' + c.panel.split(/[/?]/)[1]);
  return out;
}

// Match complete source names, not e.g. ha-player-control-more for ha-player-control.
// A short basename like const.ts needs the directory too.
function namesIn(text) {
  const names = new Set();
  for (const [token] of text.matchAll(/[\w/-]+(?:\.tsx|\.ts)?/g)) {
    for (const name of token.split(/\/{2,}/)) {
      if (name) names.add(name.startsWith('/') ? name.slice(1) : name);
    }
  }
  return names;
}

function references(names, file, name) {
  if (names.has(file) || names.has(file.slice(4))) return true;
  if (file === evaluator && (names.has('hui-conditional-base') || names.has('hui-conditional-base.ts'))) return true;
  // Some ports cite a directory, including the whole cover drawing and its shapes.
  for (let i = file.lastIndexOf('/'); i > 3; i = file.lastIndexOf('/', i - 1)) {
    if (names.has(file.slice(0, i + 1))) return true;
  }
  return name.includes('-') && (names.has(name) || names.has(name + '.ts') || names.has(name + '.tsx'));
}

export function mapChanges(files, { branches, reads, native, sources, cases }) {
  const table = branches.targets;
  const byCase = Object.entries(cases).map(([id, c]) => [id, caseTargets(c)]);
  const bySource = Object.entries(sources).map(([path, text]) => ({
    path, names: namesIn(text),
    declarations: [...text.matchAll(/^(?:(?:internal|public|data|sealed|abstract) )*(?:class|interface|object) (\w+)/gm)].map(m => m[1]),
  }));
  const owners = new Map();
  for (const [key, t] of Object.entries(table)) {
    if (t.source !== 'frontend') continue;
    for (const file of t.files) {
      const name = stem(file);
      if (!name.startsWith('hui-')) continue;
      if (!owners.has(name)) owners.set(name, new Set());
      owners.get(name).add(key);
    }
  }
  for (const type of Object.keys(native.cards)) {
    const name = 'hui-' + type + '-card';
    if (!owners.has(name)) owners.set(name, new Set(['card:' + type]));
  }
  function addOwners(targets, names) {
    for (const token of names) {
      const name = token.replace(/\.ts$/, '');
      for (const owner of owners.get(name) ?? []) targets.add(owner);
      if (/^ha-panel-(history|logbook)$/.test(name)) targets.add('panel:' + name.slice(9));
      if (/^more-info-\w+$/.test(name) && !['more-info-view', 'more-info-content'].includes(name)) targets.add('more-info:' + name.slice(10));
    }
  }
  return files.map(file => {
    const name = stem(file);
    const direct = targetsFor(file, table);
    const targets = new Set(direct);
    const kotlin = [];
    const helpers = new Set();
    for (const { path, names, declarations } of bySource) {
      if (!references(names, file, name)) continue;
      kotlin.push(path);
      if (direct.length) continue;
      if (declarations.includes('MoreInfoSheet')) targets.add('more-info:*');
      addOwners(targets, names);
      for (const type of declarations) helpers.add(type);
    }
    // One hop only, and only without direct matches. A picker's caller can name the HA panel.
    if (!targets.size && helpers.size) {
      for (const caller of bySource) {
        if ([...helpers].some(type => caller.names.has(type))) addOwners(targets, caller.names);
      }
    }
    if (targets.has('more-info:*')) {
      for (const t of targets) if (t.startsWith('more-info:') && t !== 'more-info:*') targets.delete(t);
    }
    const keys = [];
    for (const key of targets) {
      if (!key.startsWith('card:')) continue;
      const card = key.slice(5);
      const spec = native.cards[card] ?? {};
      const declared = Object.assign({}, spec.keys, ...Object.values(spec.cases ?? {}).map(c => c?.keys));
      for (const k of reads.cards[card] ?? []) if (Object.hasOwn(declared, k)) keys.push(k);
    }
    const matched = byCase.filter(([, covered]) => [...targets].some(k => covered.has(k))).map(([id]) => id);
    return { file, targets: unique(targets), kotlin: unique(kotlin), cases: unique(matched), keys: unique(keys) };
  });
}

// Keep directory entries and fixed JSON inputs behind the same guard. Only regular files
// are read. The async directory iterator closes its handle even on a rejected entry.
async function readText(root, name) {
  return (await openAsBlob(checkedPath(root, name))).text();
}

async function loadIndex() {
  const engine = checkedPath(checkout, 'engines/engine-vitro/src');
  const kotlin = checkedPath(engine, 'main/java/dev/glassworks/engine/vitro');
  const corpus = checkedPath(engine, 'test/parity/corpus');
  const sources = {};
  async function walk(dir) {
    for await (const entry of await opendir(dir)) {
      if (entry.isSymbolicLink()) throw new Error('Unexpected symlink: ' + entry.name);
      if (entry.isDirectory()) await walk(checkedPath(dir, entry.name));
      else if (entry.isFile() && entry.name.endsWith('.kt')) {
        const path = relative(kotlin, within(dir, entry.name)).replaceAll('\\', '/');
        sources[path] = await readText(kotlin, path);
      }
    }
  }
  await walk(kotlin);
  const json = async (root, name) => JSON.parse(await readText(root, name));
  const cases = Object.create(null);
  for await (const entry of await opendir(corpus)) {
    if (entry.isSymbolicLink()) throw new Error('Unexpected symlink: ' + entry.name);
    if (entry.isFile() && entry.name.endsWith('.json')) cases[entry.name.slice(0, -5)] = await json(corpus, entry.name);
  }
  const resources = checkedPath(engine, 'main/resources/dev/glassworks/engine/vitro/compat');
  return { sources, cases, branches: await json(engine, 'test/parity/branches.json'),
    reads: await json(resources, 'ha-reads.json'), native: await json(resources, 'native-options.json') };
}

export function compare(repo, from, to, index) {
  const base = resolveBuild(repo, from);
  const head = resolveBuild(repo, to);
  git(repo, 'merge-base', '--is-ancestor', base, head);
  const history = git(repo, 'log', '--reverse', '--diff-merges=first-parent', '--no-renames', '--name-only', '-z',
    '--format=%x1e%H%x00%s', base + '..' + head, '--');
  const commits = history.split('\x1e').slice(1).map(record => {
    const [sha, title, ...names] = record.split('\0');
    return { sha: commitId(sha), title, files: names.filter(Boolean).map(f => f.replace(/^\n/, '')) };
  });
  const listed = new Set(Object.values(index.branches.targets).filter(t => t.source === 'frontend').flatMap(t => t.files));
  // Filter Git's output. A branch-table entry is a literal filename, never a Git pathspec.
  const files = git(repo, 'diff', '--no-renames', '--name-only', '-z', base, head, '--').split('\0')
    .filter(f => f === translations || listed.has(f) || paths.some(prefix => f.startsWith(prefix)));
  const changes = mapChanges(files, index).map(row => ({ ...row,
    commits: commits.filter(c => c.files.includes(row.file)).map(c => c.sha) }));
  const words = sha => JSON.parse(git(repo, 'show', sha + ':' + translations));
  const keys = files.includes(translations) ? changedKeys(words(base), words(head), usedKeys(index.sources).keys)
    : { added: [], removed: [], changed: [] };
  return { from, to, base, head, changes, keys, commits: commits.map(({ sha, title }) => ({ sha, title })) };
}

const code = s => '`' + s.replaceAll('`', '') + '`';
const list = items => items.map(code).join(', ') || 'none';
const commitLink = sha => `[${sha.slice(0, 8)}](${ha}/commit/${sha})`;

export function report({ from, to, base, head, changes, keys, commits }) {
  const cards = changes.filter(c => c.file.startsWith('src/panels/lovelace/cards/') && /\/hui-[^/]+-card\.ts$/.test(c.file));
  const lines = [`## HA frontend [${from} → ${to}](${ha}/compare/${base}...${head})`, '',
    `${commits.length} commits, ${changes.length} changed files in scope, ${cards.length} card sources.`, '',
    '### Card sources', '', list(cards.map(c => c.file)), '', '### Port and case candidates', '',
    'Names and configuration matches are review leads. A match does not prove that a case takes the changed branch.',
    'Use `--json` for complete lists and the HA configuration keys also declared native.', ''];
  for (const row of changes) {
    lines.push(`- **${code(row.file)}** ${row.commits.map(commitLink).join(', ')}`);
    if (row.file === translations) {
      for (const [kind, names] of Object.entries(keys)) lines.push(`  - ${kind} keys read by Vitro: ${list(names)}`);
      continue;
    }
    lines.push('  - ' + (row.kotlin.length ? list(row.kotlin) : '**unmapped**'));
    if (row.targets.length) lines.push('  - Targets: ' + list(row.targets));
    lines.push(`  - Cases (${row.cases.length}): ${list(row.cases.slice(0, 6))}${row.cases.length > 6 ? ' …' : ''}`);
  }
  lines.push('', '### Commits', '');
  for (const { sha, title } of commits) {
    const safe = title.replace(/#\d+|[!#$&()*+<=>?@\[\\\]^`_{|}~]/g, token => token.length > 1
      ? `[${token}](${ha}/pull/${token.slice(1)})` : '&#' + token.charCodeAt(0) + ';');
    lines.push(`- ${commitLink(sha)} ${safe}`);
  }
  return lines.join('\n');
}

if (process.argv[1] && resolve(process.argv[1]) === moduleFile) {
  const [repo, from, to, format, ...extra] = process.argv.slice(2);
  if (!to || (format && format !== '--json') || extra.length) {
    throw new Error('Usage: node tools/vitro-parity/frontend-diff.mjs FRONTEND_CHECKOUT FROM TO [--json]');
  }
  const result = compare(repo, from, to, await loadIndex());
  console.log(format ? JSON.stringify(result, null, 2) : report(result));
}
