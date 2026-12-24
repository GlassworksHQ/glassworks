// Remember one room per T3 thread, on this computer only. The file holds a room
// capability, so it is private to the user, and useless once the room ends or
// either person disconnects Gather AI.
import { mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { join } from 'node:path';

const folder = process.env.GATHER_STATE_DIR || join(homedir(), '.glassworks', 'gather');
const thread = /^[a-f0-9-]{36}$/i.test(process.env.T3CODE_THREAD_ID || '') ? process.env.T3CODE_THREAD_ID : undefined;
const file = thread && join(folder, thread + '.json');
let written;

export function remember(state) {
  const text = JSON.stringify(state);
  if (!file || text === written) return;
  try {
    mkdirSync(folder, { recursive: true, mode: 0o700 });
    writeFileSync(file, text, { mode: 0o600 });
    written = text;
  } catch {
    /* Without a state folder, a restart simply needs a new pairing. */
  }
}
export function recall(origin) {
  if (!file) return;
  try {
    const state = JSON.parse(readFileSync(file, 'utf8'));
    if (state.origin === origin && /^[a-f0-9]{64}$/.test(state.key)) return state;
  } catch {
    /* Nothing saved. */
  }
}
export function forget() {
  written = undefined;
  if (file) rmSync(file, { force: true });
}
