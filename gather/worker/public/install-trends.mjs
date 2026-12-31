import { part } from './uplight.mjs';
import {
  times,
  phases,
  lastSteps,
  errors,
  abandonReasons,
  apkLines,
  apkAbis,
  kilnBuildTime,
  steps,
  systems,
  tryRanges,
  undoSteps,
  versionLabel,
} from './install-stats.mjs';
import { fewest } from './install-tries.mjs';

const week = 7 * 86400_000;
const step = new Map(Object.entries(phases));
const places = new Map(Object.entries(steps));
const systemNames = new Map(Object.entries(systems));
const reasons = new Map([...Object.entries(errors), ...Object.entries(abandonReasons)]);
// Kilns that didn't name the step yet gave this reason to every error they had no name for.
const reasonOf = (row) =>
  row.reason === 'loaderStart' && !row.step ? 'Loader step (older Kiln, cause unknown)' : reasons.get(row.reason);
const milestones = new Map(Object.entries(lastSteps));
const lineNames = new Map(Object.entries(apkLines));
const abiNames = new Map(Object.entries(apkAbis));
const number = (n) => n.toLocaleString();
// Five digits don't fit over a column on a phone. The exact count is in the week's label.
const short = (n) => (n < 10_000 ? number(n) : n.toLocaleString(undefined, { notation: 'compact' }));
const day = (at) => new Date(at).toLocaleDateString(undefined, { month: 'short', day: 'numeric', timeZone: 'UTC' });
const total = (rows) => rows.reduce((sum, row) => sum + row.count, 0);
const only = (rows, result) => rows.filter((row) => row.result === result);
const byText = (a, b) => a.localeCompare(b, undefined, { numeric: true });

function box(cls, ...children) {
  const item = part('div', '', cls);
  item.append(...children);
  return item;
}

// Largest group first. Equal groups keep the order of the rows, which the Worker sorts.
function groups(rows, keyOf) {
  const found = new Map();
  for (const row of rows) {
    const key = keyOf(row);
    if (found.has(key)) found.get(key).push(row);
    else found.set(key, [row]);
  }
  return [...found].sort((a, b) => total(b[1]) - total(a[1]));
}

// One stop in 500 is not 100%, and one success in 500 is not 0%. One of two says nothing yet, and neither do thirteen
// tries of one install: `installs` is how many there were.
function rate(done, all, installs = all) {
  if (!all) return '—';
  if (installs < fewest) return 'Too few';
  const percent = Math.round((100 * done) / all);
  if (done < all) return Math.min(99, done ? Math.max(1, percent) : 0) + '%';
  return percent + '%';
}

function share(done, stopped) {
  const bar = box('share');
  bar.setAttribute('aria-hidden', 'true');
  for (const [cls, count] of [
    ['success', done],
    ['failure', stopped],
  ]) {
    if (!count) continue;
    const piece = part('i', '', cls);
    piece.style.flexGrow = String(count);
    bar.append(piece);
  }
  return bar;
}

function middle(done) {
  const half = total(done) / 2;
  let seen = 0;
  return times.find((_, bucket) => {
    seen += total(done.filter((row) => row.duration === bucket));
    return seen >= half;
  });
}

function stat(label, value, detail, cls = '') {
  return box('stat ' + cls, part('span', label), part('strong', value), part('small', detail));
}

// As far as the counts say: a result that doesn't say which try it was counts as an install of its own. Installs are
// counted apart from versions, so of one version only the finished ones are known to be separate.
function installsIn(rows, starts, version) {
  if (version) return total(only(rows, 'success'));
  return groups(rows, (row) => row.frame).reduce((n, [frame, some]) => {
    const own = starts.find((x) => x.frame === frame);
    return n + (own ? own.started + own.untracked : total(some));
  }, 0);
}

function summary(rows, { frame, version }, nameOf, starts) {
  const done = total(only(rows, 'success'));
  const stops = only(rows, 'failure');
  const stopped = total(stops);
  const abandoned = only(rows, 'abandoned');
  const abandonedCount = total(abandoned);
  const downloads = only(rows, 'download');
  const downloadCount = total(downloads);
  const all = done + stopped;
  const completionDetail = all
    ? number(done) +
      ' of ' +
      number(all) +
      ' tries finished' +
      (abandonedCount ? ' (excl. ' + number(abandonedCount) + ' abandoned)' : '')
    : 'No completed or failed installs yet';
  const known = installsIn([...only(rows, 'success'), ...stops], starts, version);
  const completion = stat('Tries that finished', rate(done, all, known), completionDetail);
  if (all && known >= fewest) completion.append(share(done, stopped));
  const [cause] = groups(stops, reasonOf);
  const installRows = rows.filter((row) => row.result !== 'download');
  const [largest] = groups(installRows.length ? installRows : rows, frame ? versionLabel : (row) => nameOf(row.frame));
  const kinds = groups(rows, frame ? versionLabel : (row) => row.frame).length;
  const resultDetail =
    'Every try: ' +
    number(done) +
    '\u00a0completed, ' +
    number(stopped) +
    '\u00a0stopped' +
    (abandonedCount ? ', ' + number(abandonedCount) + '\u00a0abandoned' : '');
  const cards = [
    stat('Results', number(all + abandonedCount), resultDetail),
    completion,
    cause
      ? stat(
          'Most common stop',
          cause[0],
          number(total(cause[1])) + ' of ' + number(stopped) + ' stopped tries',
          'words',
        )
      : stat('Most common stop', 'None', 'Nothing stopped in this period', 'words'),
  ];
  if (abandonedCount) {
    const byReason = groups(abandoned, (row) => reasonOf(row) ?? row.reason)
      .map(([label, some]) => label + ' (' + number(total(some)) + ')')
      .join(' · ');
    cards.push(stat('Abandoned', number(abandonedCount), byReason));
  }
  if (downloadCount) {
    const byLine = groups(downloads, (row) => lineNames.get(row.apkLine) ?? row.apkLine)
      .map(([label, some]) => label + ' (' + number(total(some)) + ')')
      .join(' · ');
    cards.push(stat('APK downloads', number(downloadCount), byLine));
  }
  cards.push(stat(frame ? 'Versions' : 'Frames', number(kinds), (kinds > 1 ? 'Most results: ' : '') + largest[0]));
  const cls = cards.length === 4 ? 'stats' : 'stats cols-' + cards.length;
  return box(cls, ...cards);
}

function trend(weeks, from) {
  const slots = [0, 1, 2, 3].map((i) => {
    const start = from + i * week;
    const rows = weeks.filter((row) => row.week === start);
    return {
      start,
      current: i === 3,
      done: total(only(rows, 'success')),
      stopped: total(only(rows, 'failure')),
      abandoned: total(only(rows, 'abandoned')),
      downloaded: total(only(rows, 'download')),
    };
  });
  const hasAbandoned = slots.some((slot) => slot.abandoned > 0);
  const hasDownloads = slots.some((slot) => slot.downloaded > 0);
  // A floor on the scale keeps one or two results from filling the chart.
  const ceiling = Math.max(
    5,
    ...slots.flatMap((slot) => [
      slot.done,
      slot.stopped,
      ...(hasAbandoned ? [slot.abandoned] : []),
      ...(hasDownloads ? [slot.downloaded] : []),
    ]),
  );
  const chart = box('chart');
  for (const { start, current, done, stopped, abandoned, downloaded } of slots) {
    const plot = box('plot');
    const empty = !done && !stopped && !abandoned && !downloaded;
    const series = [
      ['success', done],
      ['failure', stopped],
      ...(hasAbandoned ? [['abandoned', abandoned]] : []),
      ...(hasDownloads ? [['download', downloaded]] : []),
    ];
    for (const [cls, count] of series) {
      if (empty) continue;
      const column = box('column', part('span', short(count), count ? '' : 'zero'));
      if (count) {
        const bar = part('i', '', cls);
        bar.style.setProperty('--part', String(count / ceiling));
        column.append(bar);
      }
      plot.append(column);
    }
    if (empty) plot.append(part('span', 'No results', 'zero'));
    const slot = box('week', plot, part('b', day(start)), part('small', current ? 'So far' : ''));
    slot.role = 'img';
    slot.title =
      'Week of ' +
      day(start) +
      (current ? ', so far' : '') +
      ': ' +
      number(done) +
      ' completed, ' +
      number(stopped) +
      ' stopped' +
      (hasAbandoned ? ', ' + number(abandoned) + ' abandoned' : '') +
      (hasDownloads ? ', ' + number(downloaded) + ' APK downloads' : '');
    slot.setAttribute('aria-label', slot.title);
    chart.append(slot);
  }
  const key = box(
    'key',
    part('span', 'Completed', 'success'),
    part('span', 'Stopped', 'failure'),
    ...(hasAbandoned ? [part('span', 'Abandoned', 'abandoned')] : []),
    ...(hasDownloads ? [part('span', 'APK downloads', 'download')] : []),
  );
  return box('panel', box('head', part('h2', 'By week'), key), chart);
}

function durations(done) {
  const counts = times.map((_, bucket) => total(done.filter((row) => row.duration === bucket)));
  const ceiling = Math.max(5, ...counts);
  const head = box('head', part('h2', 'Time to complete'));
  const panel = box('panel', head);
  if (!done.length) {
    panel.append(part('p', 'No completed installs to time yet.'));
    return panel;
  }
  head.append(part('small', 'Median ' + middle(done).toLowerCase()));
  const list = part('dl', '', 'times');
  counts.forEach((count, bucket) => {
    const value = part('dd', number(count), count ? '' : 'zero');
    const track = part('i', '', 'success');
    track.style.setProperty('--part', String(count / ceiling));
    track.hidden = !count;
    value.prepend(box('track', track));
    list.append(box('', part('dt', times.at(bucket)), value));
  });
  panel.append(list);
  return panel;
}

function stops(rows) {
  const list = part('ul', '', 'outcomes');
  for (const [, same] of groups(rows, (row) => [row.phase, row.reason, row.last, row.step].join())) {
    const { phase, last } = same[0];
    const versions = groups(same, versionLabel);
    const item = part('li');
    const path = part('p', '', 'path');
    path.append(part('span', places.get(same[0].step) ?? step.get(phase)), part('b', reasonOf(same[0])));
    item.append(
      part('strong', number(total(same))),
      path,
      part('small', last === 'none' ? lastSteps.none : 'Last milestone: ' + milestones.get(last)),
      part(
        'small',
        versions
          .map(([label, some]) => label + (versions.length > 1 ? ' (' + number(total(some)) + ')' : ''))
          .join(' · '),
      ),
    );
    for (const [detail, entries] of groups(same.filter((r) => r.detail), (r) => r.detail)) {
      // part uses textContent. Detail is untrusted, even when it looks like markup.
      item.append(part('small', number(total(entries)) + ' × ' + detail, 'error-detail'));
    }
    list.append(item);
  }
  return list;
}

function completions(rows) {
  const list = part('ul', '', 'outcomes');
  for (const [label, same] of groups(rows, versionLabel)) {
    const counts = times.map((_, bucket) => total(same.filter((row) => row.duration === bucket)));
    const spread = box('spread');
    spread.role = 'img';
    spread.title = times
      .map((text, bucket) => [text, counts.at(bucket)])
      .filter(([, count]) => count)
      .map(([text, count]) => text + ': ' + number(count))
      .join(', ');
    spread.setAttribute('aria-label', spread.title);
    const ceiling = Math.max(...counts);
    for (const count of counts) {
      const bar = part('i', '', count ? 'success' : '');
      bar.style.setProperty('--part', String(count / ceiling));
      spread.append(bar);
    }
    const item = part('li');
    item.append(
      part('strong', number(total(same))),
      part('b', label),
      part('small', total(same) > 1 ? 'Median ' + middle(same).toLowerCase() : middle(same)),
      spread,
    );
    list.append(item);
  }
  return list;
}

function apkDownloads(rows) {
  const list = part('ul', '', 'outcomes');
  for (const [, same] of groups(rows, (row) => [row.apkLine, row.abi].join())) {
    const { apkLine, abi } = same[0];
    const versions = groups(same, versionLabel);
    const label = (lineNames.get(apkLine) ?? apkLine) + ' · ' + (abiNames.get(abi) ?? abi);
    const item = part('li');
    item.append(
      part('strong', number(total(same))),
      part('b', label),
      part(
        'small',
        versions
          .map(([v, some]) => v + (versions.length > 1 ? ' (' + number(total(some)) + ')' : ''))
          .join(' · '),
      ),
    );
    list.append(item);
  }
  return list;
}

function outcome(label, cls, rows, render, empty) {
  const title = part('h4', label, cls);
  title.append(part('span', number(total(rows))));
  return box('outcome', title, rows.length ? render(rows) : part('p', empty));
}

function breakdown(rows, nameOf, starts, version) {
  const list = groups(rows, (row) => row.frame).sort(
    (a, b) =>
      total(only(b[1], 'failure')) - total(only(a[1], 'failure')) ||
      total(only(b[1], 'abandoned')) - total(only(a[1], 'abandoned')),
  );
  const section = part('section', '', 'breakdown');
  const head = box('head', part('h2', 'By frame'));
  head.append(part('small', list.length > 1 ? 'Every try, most stopped first' : 'Every try'));
  section.append(head);
  for (const [frame, own] of list) {
    const done = only(own, 'success');
    const stopped = only(own, 'failure');
    const abandoned = only(own, 'abandoned');
    const downloaded = only(own, 'download');
    const resultCount = total(done) + total(stopped);
    const known = installsIn([...done, ...stopped], starts, version);
    const abandonedCount = total(abandoned);
    const downloadCount = total(downloaded);
    const extraOutcomes = (abandonedCount ? 1 : 0) + (downloadCount ? 1 : 0);
    const card = part('article', '', extraOutcomes ? 'device extra-' + extraOutcomes : 'device');
    const parts = [];
    if (resultCount > 0) {
      parts.push(
        number(resultCount) +
          (resultCount === 1 ? ' try' : ' tries') +
          (known < fewest ? '' : ' · ' + rate(total(done), resultCount, known) + ' finished'),
      );
    }
    if (abandonedCount > 0) parts.push(number(abandonedCount) + ' abandoned');
    if (downloadCount > 0) {
      parts.push(number(downloadCount) + (downloadCount === 1 ? ' APK download' : ' APK downloads'));
    }
    const about = box('about', part('h3', nameOf(frame)), part('small', parts.join(' · ')));
    if (resultCount > 0 && known >= fewest) about.append(share(total(done), total(stopped)));
    card.append(
      about,
      outcome('Stopped', 'failure', stopped, stops, 'No stopped installs.'),
      outcome('Completed', 'success', done, completions, 'No completed installs yet.'),
      ...(abandonedCount ? [outcome('Abandoned', 'abandoned', abandoned, stops, '')] : []),
      ...(downloadCount ? [outcome('APK downloads', 'download', downloaded, apkDownloads, '')] : []),
    );
    section.append(card);
  }
  return section;
}

const plural = (n, one, many) => number(n) + ' ' + (n === 1 ? one : many);

function buildName(kiln) {
  const at = kilnBuildTime(kiln);
  if (at === undefined) return kiln === 'other' ? 'Other builds' : 'Build unknown';
  const time = new Date(at).toLocaleTimeString('en-US', {
    hour: '2-digit',
    minute: '2-digit',
    hourCycle: 'h23',
    timeZone: 'UTC',
  });
  return day(at) + ', ' + time;
}
const commit = (kiln) => kiln.slice(-7);

function markOf({ jump }) {
  if (!jump || typeof jump !== 'object') return;
  const { kiln, before, after } = jump;
  const mark = box('mark', part('b', 'Stops more often since ' + buildName(kiln) + ' UTC'));
  const text = part(
    'small',
    number(after.stopped) +
      ' of ' +
      number(after.of) +
      ' first tries stopped, before ' +
      number(before.stopped) +
      ' of ' +
      number(before.of) +
      '. ',
  );
  // the same commit deployed again changed nothing
  if (commit(before.kiln) !== commit(kiln)) {
    const link = part('a', 'What changed in Kiln');
    link.href = 'https://github.com/GlassworksHQ/glassworks/compare/' + commit(before.kiln) + '...' + commit(kiln);
    link.target = '_blank';
    link.rel = 'noreferrer';
    text.append(link);
  }
  mark.append(text);
  return mark;
}

function numbers(own) {
  const list = part('dl', '', 'numbers');
  // more can finish than start: an install from before these four weeks
  const share = own.started >= fewest && own.finished <= own.started ? rate(own.finished, own.started) : '';
  for (const [label, count, cls, detail] of [
    ['Started', own.started, ''],
    ['Finished', own.finished, 'success', share],
    ['Stopped tries', own.stopped, 'failure'],
    ['Left', own.left, 'abandoned'],
  ]) {
    const value = part('dd', number(count));
    if (detail) value.append(part('small', detail));
    list.append(box('', part('dt', label, cls), value));
  }
  return list;
}

function install(own, nameOf) {
  const item = part('li');
  item.append(part('h3', nameOf(own.frame)), numbers(own));
  const mark = markOf(own);
  if (mark) item.append(mark);
  const notes = [];
  if (own.stopped >= 3 && own.stopped >= 2 * own.started)
    notes.push(
      own.started
        ? number(own.stopped) + ' stopped tries from about ' + plural(own.started, 'install.', 'installs.')
        : number(own.stopped) + ' stopped tries from installs that started earlier.',
    );
  if (own.finished)
    notes.push(
      'Finished after ' +
        own.after
          .map((count, i) => [tryRanges[i], count])
          .filter(([, count]) => count)
          .map(([range, count]) => range + ': ' + number(count))
          .join(' · '),
    );
  if (own.untracked)
    notes.push(
      own.untracked === 1
        ? '1 more result doesn’t say which try it was, so it isn’t in these numbers.'
        : number(own.untracked) + ' more results don’t say which try they were, so they aren’t in these numbers.',
    );
  for (const note of notes) item.append(part('p', note));
  return item;
}

function table(first, rows) {
  const body = part('table', '', 'split');
  const head = part('tr');
  for (const label of [first, 'Started', 'Finished', 'Stopped tries', 'Left']) {
    const cell = part('th', label);
    cell.scope = 'col';
    head.append(cell);
  }
  const top = part('thead');
  top.append(head);
  const list = part('tbody');
  for (const { name, detail, own } of rows) {
    const line = part('tr');
    const cell = part('th', name);
    cell.scope = 'row';
    if (detail) cell.append(part('small', detail));
    line.append(cell);
    for (const count of [own.started, own.finished, own.stopped, own.left])
      line.append(part('td', number(count), count ? '' : 'zero'));
    list.append(line);
  }
  body.append(top, list);
  return body;
}

const shownBuilds = 8;
function splits(own) {
  const builds = box('panel', box('head', part('h2', 'By Kiln build'), part('small', 'Newest first, UTC')));
  const newest = own.builds.slice(0, shownBuilds);
  builds.append(
    table(
      'Build',
      newest.map((b) => ({
        name: buildName(b.kiln),
        detail: kilnBuildTime(b.kiln) === undefined ? '' : commit(b.kiln),
        own: b,
      })),
    ),
  );
  if (own.builds.length > shownBuilds)
    builds.append(part('small', 'And ' + plural(own.builds.length - shownBuilds, 'more build.', 'more builds.')));
  if (own.jump === 'few')
    builds.append(
      part('small', 'Too few to compare builds. That takes ' + number(fewest) + ' first tries before and after.'),
    );
  const by = box('panel', box('head', part('h2', 'By computer system')));
  if (own.systems === 'few')
    by.append(
      part('p', 'Shown from ' + number(fewest) + ' started installs on. This frame has ' + number(own.started) + '.'),
    );
  else if (!own.systems.length) by.append(part('p', 'No result has said its computer system yet.'));
  else
    by.append(
      table(
        'System',
        own.systems.map((s) => ({
          name: systemNames.get(s.system),
          detail: [
            s.reason && 'Most common stop: ' + (reasons.get(s.reason) ?? s.reason),
            s.notPicked && 'Device list closed: ' + number(s.notPicked),
          ]
            .filter(Boolean)
            .join(' · '),
          own: s,
        })),
      ),
    );
  return box('panels', builds, by);
}

/** Installs by their first tries, above the results. Nothing at all from a Worker that doesn't count them yet. */
function starts(all, chosen, nameOf) {
  if (!all) return [];
  const own = all.filter((x) => !chosen.frame || x.frame === chosen.frame);
  const panel = box('panel', box('head', part('h2', 'Installs'), part('small', 'Counted by first tries')));
  if (chosen.version) {
    panel.append(part('p', 'Installs are counted apart from versions. Choose all versions to see them.'));
    return [panel];
  }
  if (!own.length) {
    panel.append(part('p', 'None of these results says which try it was. Newer versions of Kiln do.'));
    return [panel];
  }
  const worse = (x) => !!x.jump && typeof x.jump === 'object';
  const list = part('ul', '', 'installs');
  own.sort((a, b) => worse(b) - worse(a) || b.stopped - a.stopped || b.started - a.started);
  for (const x of own) list.append(install(x, nameOf));
  panel.append(list);
  return chosen.frame ? [panel, splits(own[0])] : [panel];
}

function picker(label, name) {
  const field = part('label', label, 'pick');
  const select = part('select');
  select.setAttribute('aria-label', name);
  const wrap = part('span');
  wrap.append(select);
  field.append(wrap);
  return { field, select };
}

function undoBlock(entry, name) {
  const panel = box('panel', part('h2', 'Undo · ' + name));
  panel.append(part('p', 'Started ' + number(entry.started) + ' · Finished ' + number(entry.finished) +
    ' · Stopped ' + number(entry.stopped) + ' · Left ' + number(entry.left)));
  const list = part('ul', '', 'outcomes');
  for (const row of entry.rows) {
    const item = part('li');
    const facts = [
      undoSteps[row.step], reasonOf(row), row.last === 'written' && 'May have written',
      row.choice === 'factory' ? 'Factory reset' : row.choice === 'keep' && 'Keep settings',
      row.source === 'browser' ? 'Browser backup' : row.source === 'file' && 'Backup file',
      row.skippedRemove && 'Remove Glassworks skipped',
      row.radio === 'restored' && 'Radio restored', row.radio === 'skipped' && 'Radio restore skipped',
      row.radio === 'unconfirmed' && 'Radio restore unconfirmed',
      row.check === 'readBack' && 'Read back and verified', row.check === 'accepted' && 'Writes accepted, no read-back',
      row.check === 'removed' && 'Removal checked', row.startup === 'unchecked' && 'Start not checked',
      row.startup === 'confirmed' && 'Start confirmed on screen',
    ];
    item.append(part('strong', number(row.count)), part('p', facts.filter(Boolean).join(' · ')));
    if (row.detail) item.append(part('small', row.detail, 'error-detail'));
    list.append(item);
  }
  panel.append(list);
  return panel;
}

// `chosen` belongs to the caller, so a refresh keeps the current filters.
export function installs(view, data, chosen = { frame: '', version: '' }) {
  const { rows, weeks, from, undo = [] } = data;
  const names = new Map(Object.entries(data.names ?? {}));
  const nameOf = (frame) => names.get(frame) ?? frame;
  const title = part('h1', 'Shared installs');
  const intro = part('p', 'Install and Undo results from Kiln over four calendar weeks. Undo counts each attempt, across all versions.');
  const note = part(
    'p',
    'You can turn sharing off in Kiln. A first try is counted again after a reload or in another browser, ' +
      'so installs are about right, not exact. Results count every try. Counts are weekly aggregates only. ' +
      'No raw device logs, report links or individual installation records.',
    'fine',
  );
  if (!rows.length && !undo.length) {
    const empty = box(
      'panel vacant',
      part('h2', 'No results in the last four weeks'),
      part('p', 'Results appear here after an install completes or stops in Kiln with sharing on.'),
    );
    view.replaceChildren(title, intro, empty, note);
    return;
  }

  const frames = picker('Frame', 'Filter by frame');
  const versions = picker('Version', 'Filter by firmware or Android version');
  const clear = part('button', 'Clear filters', 'link');
  clear.type = 'button';
  const status = part('small');
  status.role = 'status';
  const line = box('filters', frames.field, versions.field, clear, status);
  const results = box('results');
  frames.select.append(new Option('All frames', ''));
  const ids = [...new Set([...rows, ...undo].map((row) => row.frame))].sort((a, b) => byText(nameOf(a), nameOf(b)));
  for (const id of ids) frames.select.append(new Option(nameOf(id), id));

  function draw() {
    const matches = (row) =>
      (!chosen.frame || row.frame === chosen.frame) && (!chosen.version || versionLabel(row) === chosen.version);
    const shown = rows.filter(matches);
    const installCount = total(shown.filter((row) => row.result !== 'download'));
    const downloadCount = total(only(shown, 'download'));
    clear.hidden = !chosen.frame;
    const summaryText =
      installCount > 0
        ? number(installCount) +
          (installCount === 1 ? ' result' : ' results') +
          (downloadCount ? ' · ' + number(downloadCount) + (downloadCount === 1 ? ' APK download' : ' APK downloads') : '')
        : number(downloadCount) + (downloadCount === 1 ? ' APK download' : ' APK downloads');
    const undos = undo.filter((entry) => !chosen.frame || chosen.frame === entry.frame);
    const labels = shown.length ? [summaryText] : [];
    if (undos.length) labels.push(number(undos.reduce((n, entry) => n + entry.started, 0)) + ' Undo attempts');
    status.textContent = labels.join(' · ') + ' since ' + day(from) + ', UTC';
    results.replaceChildren(...undos.map((entry) => undoBlock(entry, nameOf(entry.frame))));
    if (shown.length) results.append(
      ...starts(data.installs, chosen, nameOf),
      summary(shown, chosen, nameOf, data.installs ?? []),
      box('panels', trend(weeks.filter(matches), from), durations(only(shown, 'success'))),
      breakdown(shown, nameOf, data.installs ?? [], chosen.version),
    );
  }
  function choose(frame, version) {
    chosen.frame = ids.includes(frame) ? frame : '';
    frames.select.value = chosen.frame;
    const labels = [...new Set(rows.filter((row) => row.frame === chosen.frame).map(versionLabel))].sort(byText);
    versions.select.replaceChildren(new Option('All versions', ''));
    for (const label of labels) versions.select.append(new Option(label, label));
    chosen.version = labels.includes(version) ? version : '';
    versions.select.value = chosen.version;
    versions.field.hidden = !chosen.frame || !labels.length;
    draw();
  }
  frames.select.onchange = () => {
    choose(frames.select.value, '');
  };
  versions.select.onchange = () => {
    chosen.version = versions.select.value;
    draw();
  };
  clear.onclick = () => {
    choose('', '');
    frames.select.focus();
  };
  choose(chosen.frame, chosen.version);
  view.replaceChildren(title, intro, line, results, note);
}
