import { redact } from '../../../tools/remote-bench/policy.mjs';

// The complete session log. Snapshots only carry a recent window, so a bring-up
// that runs for days can still be read back, searched and exported.
// `direct` is for people only: the owner and the maintainers. No agent may read it, or learn that something is there.
const channels = {
  maintainer: ['', 'all', 'direct', 'notes'],
  owner: ['', 'all', 'direct'],
  delegate: ['', 'all', 'notes'],
  agent: ['', 'all'],
  observer: ['', 'all'],
};
const channelOf = (e) => (e.type === 'chat' ? e.channel || 'all' : '');
/** Who is behind a socket. A maintainer's coding agent has their role, so its grant sets it apart. */
export const audience = ({ role, delegation }) => (role === 'maintainer' && delegation ? 'delegate' : role);
/** `reader` comes from audience(). An unknown one sees nothing. */
export const visible = (reader, e) => !!channels[reader]?.includes(channelOf(e));

const table = 'CREATE TABLE IF NOT EXISTS events (seq INTEGER PRIMARY KEY, channel TEXT NOT NULL, body TEXT NOT NULL)';
const keep = 20000;
export function append(sql, room) {
  const fresh = room.events.filter((e) => e.seq > (room.logged ?? 0));
  if (!fresh.length) return;
  sql.exec(table);
  for (const e of fresh)
    sql.exec('INSERT OR IGNORE INTO events VALUES (?, ?, ?)', e.seq, channelOf(e), JSON.stringify(e));
  room.logged = room.seq;
  if (room.seq > keep) sql.exec('DELETE FROM events WHERE seq <= ?', room.seq - keep);
}
export function page(sql, reader, before, count = 250, bytes = 400000) {
  const allowed = channels[reader] ?? [];
  sql.exec(table);
  const marks = allowed.map(() => '?').join(',');
  const query = 'SELECT body FROM events WHERE seq < ? AND channel IN (' + marks + ') ORDER BY seq DESC LIMIT ?';
  const events = [];
  let size = 0,
    more = false;
  for (const row of sql.exec(query, before, ...allowed, count + 1)) {
    size += row.body.length;
    if (events.length === count || (events.length && size > bytes)) {
      more = true;
      break;
    }
    events.unshift(JSON.parse(row.body));
  }
  return { events, more };
}

// Names come from people's computers. Keep the last path segment, drop anything
// that could spoof a layout or header, and filter identifiers like chat text.
export function fileName(value) {
  const base = String(value ?? '')
    .split(/[\\/]/)
    .pop()
    .replace(/[^\p{L}\p{N} ._()+-]/gu, '_')
    .replace(/^\.+/, '')
    .trim();
  return redact(base).replace(/[[\]]/g, '').slice(-100) || 'file';
}
export function imageKind(head) {
  const at = (...bytes) => bytes.every((v, i) => head[i] === v);
  if (at(255, 216, 255) || at(137, 80, 78, 71, 13, 10, 26, 10)) return true;
  return at(82, 73, 70, 70) && String.fromCharCode(...head.slice(8, 12)) === 'WEBP';
}
