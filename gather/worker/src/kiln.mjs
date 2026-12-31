// The room's Kiln: a panel owner's own installer tab, telling the room where the install is. Kiln in production speaks
// two messages, `share` and `stop`, and is told one thing, the key its tab resumes with. Every field is checked by the
// rules Kiln sends by (progress-rules.mjs), and nothing here asks Kiln for anything. The simulated checks the local
// demo adds (index.mjs, `kiln`) are the local room's alone.
import { readProgress } from '../../../kiln/apps/kiln/src/report/progress-rules.mjs';

const production = 'https://kiln.glassworks.dev';
const demo = 'http://127.0.0.1:5174';
const demoFrame = 'aqara-s1-plus';
/** Messages from one Kiln in ten seconds. Kiln sends at most one a second. */
const limit = 30;

/** The one origin a room's Kiln may connect from. */
export const kilnOrigin = (isLocal) => (isLocal ? demo : production);

/**
 * Where Kiln installs each frame, from frame.json: its `kiln` route, which is on a frame only when it has an
 * installer.json with the same route (kiln/apps/kiln/test/frame-designs.test.ts), or for a tested device its `base`'s
 * (packages/frames kilnRoute). Null for a frame Kiln doesn't install.
 */
export function kilnRoutes(frames) {
  const own = new Map(
    frames
      .filter((f) => typeof f.kiln === 'string' && /^\/[a-z0-9][a-z0-9.-]{0,80}$/.test(f.kiln))
      .map((f) => [f.id, f.kiln]),
  );
  return (f) => own.get(f.id) ?? (f.kind === 'tested' ? own.get(f.base) : undefined) ?? null;
}

/** The frame's name in Kiln, its route: what a link opens, and the only one its Kiln may tell of. */
const kilnFrame = (room) =>
  room.local ? (room.frame.id === demoFrame ? demoFrame : null) : (room.frame.kiln?.slice(1) ?? null);

/** Puts a new single-use link in the room, when Kiln has an installer for its frame. */
export function offerKiln(room, key) {
  if (kilnFrame(room)) room.keys.kiln = key;
}

/**
 * Moves the room to another frame. False while a Kiln shares an install, which can only tell of the old one. A link or
 * tab for the old frame ends here, and the new frame's link takes its place.
 */
export function moveKiln(room, frame, newKey) {
  const changes = kilnFrame(room) !== kilnFrame({ ...room, frame });
  if (changes && room.connection) return false;
  room.frame = frame;
  if (changes) {
    delete room.keys.kiln;
    delete room.kiln;
    if (room.joined) offerKiln(room, newKey);
  }
  return true;
}

/** The owner's "Open Kiln". The key is in the fragment, which a browser never sends. */
export const kilnLink = (room) =>
  kilnOrigin(room.local) + '/' + kilnFrame(room) + (room.local ? '?demo=app' : '') + '#gather=' + room.keys.kiln;

/** A connection's right to be the room's Kiln: the unused link, or the tab that used it coming back. */
export const isKilnKey = (room, key) => !!key && (room.keys.kiln === key || room.kiln?.resume === key);

/** Takes the connection in, or not. The link is spent here. A tab coming back takes over from its own old socket. */
export function admitKiln(room, key, connection, sockets) {
  if (room.device) return false;
  const back = room.kiln?.resume === key;
  if (room.connection && !back) return false;
  for (const old of sockets) if (old.readyState === 1) old.close(4001, 'Continued elsewhere');
  room.connection = connection;
  delete room.keys.kiln;
  if (!back) delete room.kiln;
  return true;
}

export const tooMany = (room, b, count) => count > limit && (!room.local || b.op === 'share');

/**
 * A `share` or `stop`. `resume`: taken, and the tab needs its key. `ignore`: nothing new. `refuse`: not this room's
 * frame. Only a new step or state goes in the room's history: the rest is where Kiln is now.
 */
export function kilnMessage(room, b, connection, newKey, record) {
  if (b.op === 'stop') {
    const shared = !!room.kiln;
    closeKiln(room, newKey);
    delete room.kiln;
    if (shared) record(room, 'paused');
    return 'stop';
  }
  if (b.op !== 'share') return false;
  const said = readProgress(b);
  if (!said) return false;
  if (said.frame !== kilnFrame(room)) return 'refuse';
  const { frame: _, ...progress } = said;
  const first = room.kiln?.connection !== connection;
  if (!first && JSON.stringify(room.progress) === JSON.stringify(progress)) return 'ignore';
  const moved = room.kiln?.step !== progress.step || room.kiln?.state !== progress.state;
  room.kiln = {
    resume: room.kiln?.resume ?? newKey,
    connection,
    step: progress.step,
    state: progress.state,
    at: Date.now(),
  };
  room.progress = progress;
  if (moved) {
    const { step, state, at, total } = progress;
    // `at` is when an event happened, so the step's place has its own name here.
    record(room, 'progress', { step, state, ...(total && { place: at, total }) });
  }
  return first ? 'resume' : true;
}

/** Kiln's socket is gone. One that was sharing may be back (a reload, a lost network); the room keeps its last step. */
export function closeKiln(room, newKey) {
  delete room.connection;
  delete room.progress;
  if (room.kiln) {
    room.kiln.at = Date.now();
    delete room.kiln.connection;
  }
  offerKiln(room, newKey);
}

/** What the room's people see of the sharing itself, beside `progress`. */
export function kilnView(room) {
  if (!room.kiln) return null;
  const { step, state, at } = room.kiln;
  return { sharing: !!room.connection, step, state, at };
}
