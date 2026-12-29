import { part } from './uplight.mjs';
import { times, phases, lastSteps, errors } from './install-stats.mjs';

function trend({ weeks, from }) {
  const box = part('div', '', 'trend');
  const ceiling = Math.max(1, ...weeks.map((row) => row.count));
  for (let i = 0; i < 4; i++) {
    const start = from + i * 7 * 86400_000;
    const label = new Date(start).toLocaleDateString(undefined, { month: 'short', day: 'numeric', timeZone: 'UTC' });
    const line = part('div', '', 'week');
    line.append(part('span', label));
    for (const [result, description] of [
      ['success', 'Completed'],
      ['failure', 'Stopped'],
    ]) {
      const row = weeks.find((item) => item.week === start && item.result === result);
      const group = part('div', '', 'period');
      const bar = part('progress', '', result);
      bar.max = ceiling;
      bar.value = row?.count ?? 0;
      bar.setAttribute('aria-label', label + ' · ' + description);
      group.append(bar, part('span', row ? row.count.toLocaleString() : '—'));
      line.append(group);
    }
    box.append(line);
  }
  return box;
}

export function installs(view, data) {
  const { rows, threshold } = data;
  const title = part('h1', 'Shared installs');
  const intro = part(
    'p',
    'Results from people who opted in to Kiln statistics. Counts cover four calendar weeks and may differ from overall reliability.',
  );
  const note = part(
    'small',
    'Only groups with at least ' +
      threshold +
      ' matching results in a week are shown. No raw device logs, report links or individual installation records.',
  );
  const key = part('div', '', 'tools legend');
  key.append(
    part('b', 'Weekly totals'),
    part('span', 'Completed', 'flag success'),
    part('span', 'Stopped', 'flag failure'),
  );
  const line = part('div', '', 'tools filters');
  const select = part('select');
  select.setAttribute('aria-label', 'Filter by frame');
  select.append(new Option('All frames', ''));
  for (const frame of [...new Set(rows.map((r) => r.frame))].sort()) select.append(new Option(frame, frame));
  line.append(part('h2', 'By frame'), select);
  const items = part('div', '', 'results');
  function filter() {
    items.replaceChildren();
    const filtered = rows.filter((r) => !select.value || r.frame === select.value);
    for (const [outcome, label] of [
      ['failure', 'Stopped'],
      ['success', 'Completed'],
    ]) {
      const data = filtered.filter((r) => r.result === outcome);
      const column = part('div', '', 'stack');
      const total = data.reduce((n, r) => n + r.count, 0);
      column.append(part('h2', label + ' · ' + total.toLocaleString()));
      if (!data.length) column.append(part('p', 'No groups to show yet.'));
      for (const row of data) {
        const card = part('div', '', 'entry');
        const text =
          outcome === 'failure'
            ? phases[row.phase] + ' · ' + errors[row.reason]
            : (row.android ? 'Android ' + row.android : 'Android version unknown') + ' · ' + times[row.duration];
        card.append(part('b', row.frame), part('strong', row.count.toLocaleString()), part('span', text));
        if (outcome === 'failure') card.append(part('small', 'Last milestone · ' + lastSteps[row.last]));
        column.append(card);
      }
      items.append(column);
    }
  }
  select.onchange = filter;
  filter();
  view.replaceChildren(title, intro, key, trend(data), note, line, items);
}
