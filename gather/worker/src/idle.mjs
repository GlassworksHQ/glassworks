// How long a session or a private report stays without activity. A room and its row in the team's list keep the same
// end, and `idle` says how long they were given.
const day = 24 * 60 * 60_000;
export const idleMs = 30 * day;
/** A link nobody used, a guest AI and observers end once a session was quiet this long. The session goes on. */
export const guestMs = 7 * day;
// Sessions lasted a day at first, without an `idle`. The ones still open here went on. A fixed moment, so a room and its
// row always agree, however late either of them wakes.
const since = Date.UTC(2026, 11, 31, 17);

/** Give a room or row from when sessions lasted a day or a week the rest of its month, once. What wakes a quiet one is
 * the alarm for its old end, so that end has often just passed. */
export function lengthen(row) {
  const had = row.idle ?? day;
  if (had >= idleMs || !(row.idle || row.expires > since)) return false;
  row.expires += idleMs - had;
  row.idle = idleMs;
  return true;
}
/** When a room's links and guests end, if nobody uses it until then. */
export const guestsEnd = (room) => room.expires - idleMs + guestMs;
