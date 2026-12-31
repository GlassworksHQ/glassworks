// A session ends after a week without activity. A room and its row in the team's list keep the
// same end, and `idle` says how long they were given.
export const idleMs = 7 * 24 * 60 * 60_000;
const oldIdleMs = 24 * 60 * 60_000;

/** Give a room or row from when sessions lasted a day the rest of its week. The alarm for its old end
 * is what wakes a quiet one, so that end may just have passed. One long over stays over: its files are gone. */
export function lengthen(row) {
  if (row.idle || !(row.expires > Date.now() - 60 * 60_000)) return false;
  row.expires += idleMs - oldIdleMs;
  row.idle = idleMs;
  return true;
}
