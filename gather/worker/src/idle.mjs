// A session ends after a week without activity. A room and its row in the team's list keep the
// same end, and `idle` says how long they were given.
export const idleMs = 7 * 24 * 60 * 60_000;
const oldIdleMs = 24 * 60 * 60_000;
// Sessions that were still open here got the longer time. A fixed moment, so a room and its row always
// agree, however late either of them wakes.
const since = Date.UTC(2026, 11, 31, 17);

/** Give a room or row from when sessions lasted a day the rest of its week. What wakes a quiet one is
 * the alarm for its old end, so that end has often just passed. */
export function lengthen(row) {
  if (row.idle || !(row.expires > since)) return false;
  row.expires += idleMs - oldIdleMs;
  row.idle = idleMs;
  return true;
}
