// Undo's factory reset, done by the device's own recovery: Kiln writes Android's bootloader message (the "BCB") to
// `misc`, asking for `recovery --wipe_data` at the next start, the same request Android's Settings → Factory reset
// writes. The device's bootloader sees `boot-recovery`, starts its own recovery, which wipes data (and cache), clears
// the message and restarts into the device's software, as new. Frame-neutral: the frame names the partition
// (installer.json `wayBack.wipe.part`); where its bootloader reads the message is the frame's research to confirm.
//
// Read first, write second: the message is written only where no request waits and nobody else's instruction is left
// (nothingWaits), and not again over this same request (a run that stopped after it). It is always written whole, so no
// old instruction can end up beside the command. The rest of the partition is written back as it was read. Recovery
// zeroes the message when it is done, so leftovers it held, an old status, say, are gone then. The write is read back whole.
import type { InstallerLink } from './recipe';

/** AOSP's `struct bootloader_message`, at offset 0 of misc: command[32], status[32], recovery[768], stage[32], reserved[1184]. */
export const BCB_BYTES = 2048;
const COMMAND = { at: 0, size: 32 };
const RECOVERY = { at: 64, size: 768 };

/** The message that asks the bootloader for recovery, and recovery for a data wipe (bootable/recovery's own format). */
export function wipeMessage(): Uint8Array {
  const m = new Uint8Array(BCB_BYTES);
  const enc = new TextEncoder();
  m.set(enc.encode('boot-recovery'), COMMAND.at);
  m.set(enc.encode('recovery\n--wipe_data\n'), RECOVERY.at);
  return m;
}

/** `checkWipe`'s refusal: the reset can't be asked for, and nothing was written. */
export class WipeRefused extends Error {
  constructor(message: string) { super(message); this.name = 'WipeRefused'; }
}

/** The reset request didn't take, after the original software was restored (`restoreFromBackup`). */
export class WipeFailed extends Error {
  constructor(message: string) { super(message); this.name = 'WipeFailed'; }
}

export type PendingResetKind = 'own-wipe' | 'other' | 'clear-first' | 'ask-first';

/**
 * A waiting bootloader command in the frame's wipe partition (`misc`) stopped Keep or Install before any write.
 * `kind`: `'own-wipe'` when the BCB is byte-equal to `wipeMessage()`, `'other'` for any other non-empty command.
 * On a frame whose Undo needs the original system to start by itself (BackupPlan.bootMessage): `'clear-first'`, a request
 * for recovery, which the frame's guide clears; `'ask-first'`, any other command, which that guide can't.
 */
export class PendingReset extends Error {
  readonly kind: PendingResetKind;
  readonly command: string;
  constructor(kind: PendingResetKind, cmd: string, message: string) {
    super(message);
    this.name = 'PendingReset';
    this.kind = kind;
    this.command = cmd;
  }
}

/**
 * Undo's erase of the app storage (InstallerLink.eraseStorage) didn't finish or couldn't be confirmed, so nothing was
 * restored. `started` false: it was refused before its first write. Running Undo again starts over with the erase.
 * `why`, where the same try would stop at the same place: `copy`, this browser couldn't save what would be erased;
 * `flush`, the device can't confirm that a write is stored.
 */
export class StorageNotErased extends Error {
  constructor(message: string, readonly started: boolean, readonly why?: 'copy' | 'flush') { super(message); this.name = 'StorageNotErased'; }
}

/**
 * An install stopped before a write, because the device can't take or keep it: before its first one (InstallerLink.checkWrites),
 * with nothing written, or `wrote`, before a later one. `why`: `flush`, the device can't confirm that a write is stored,
 * so the same try would stop at the same place.
 */
export class WritesRefused extends Error {
  constructor(message: string, readonly why?: 'flush', readonly wrote = false) { super(message); this.name = 'WritesRefused'; }
}

/** A waiting bootloader message: its command, and what it asks of recovery, line by line (`--wipe_data`, `--reason=…`). */
export interface BootMessage { command: string; args: string[] }

const equal = (a: Uint8Array, b: Uint8Array) => a.length === b.length && a.every((x, i) => x === b[i]);

/** A field's C string as text. Line breaks stay; anything else that isn't printable ASCII becomes `?`. */
function text(head: Uint8Array, field: { at: number; size: number }): string {
  const c = head.subarray(field.at, field.at + field.size);
  const end = c.indexOf(0);
  return new TextDecoder().decode(c.subarray(0, end < 0 ? c.length : end)).replace(/[^\x20-\x7e\n]/g, '?');
}

/** The command field as text, for a refusal: what someone else asked of the bootloader. */
const command = (head: Uint8Array): string => text(head, COMMAND).replace(/\n/g, '?');

/** Whether the command field holds one: a NUL-started string and unwritten flash (0xFF) mean nothing is waiting. */
const waits = (head: Uint8Array): boolean =>
  head[COMMAND.at] !== 0 && !head.subarray(COMMAND.at, COMMAND.at + COMMAND.size).every((b) => b === 0xff);

/** The request waiting in raw bytes read from the bootloader message's partition, or undefined when none is. */
export function readBootMessage(data: Uint8Array): BootMessage | undefined {
  if (data.length < BCB_BYTES) throw new Error(`the bootloader message is ${data.length} bytes, not ${BCB_BYTES}`);
  if (!waits(data)) return undefined;
  const [first, ...args] = text(data, RECOVERY).split('\n').map((l) => l.trim());
  return { command: command(data), args: first === 'recovery' ? args.filter(Boolean) : [] };
}

const every = (b: Uint8Array, x: number) => b.every((y) => y === x);
const fieldOf = (head: Uint8Array, f: { at: number; size: number }) => head.subarray(f.at, f.at + f.size);

/** Whether a field holds nothing at all: every byte cleared, or never written. Stricter than `waits`: a leftover behind a cleared first byte could show again in a write that breaks off. */
const blank = (head: Uint8Array, f: { at: number; size: number }): boolean => every(fieldOf(head, f), 0) || every(fieldOf(head, f), 0xff);

/**
 * Whether the factory reset may be written over this message. More than Keep and Install ask (`waits`), as they leave the
 * message alone: no command, and in the recovery field nothing but Kiln's own text. A bootloader that clears the command
 * before it starts recovery leaves that text behind when the power goes in between.
 * Someone else's text without a command starts nothing, but it isn't Kiln's to erase, and in a write that breaks off it
 * could stand beside Kiln's command. The other fields start nothing.
 */
const nothingWaits = (head: Uint8Array): boolean =>
  blank(head, COMMAND) && (blank(head, RECOVERY) || equal(fieldOf(head, RECOVERY), fieldOf(wipeMessage(), RECOVERY)));

/**
 * Reads `part` and checks the message can be written: the partition holds one, and nothing waits in it (nothingWaits) or
 * it is already this request. Throws, with nothing written, otherwise. Returns what it read, for `queueWipe`.
 */
export async function checkWipe(fb: InstallerLink, part: string): Promise<Uint8Array> {
  const now = await fb.readPartition(part);
  if (now.length < BCB_BYTES) throw new WipeRefused(`Kiln couldn't schedule a factory reset because the panel's reset area is smaller than expected (${now.length} bytes). Nothing was changed.`);
  const head = now.subarray(0, BCB_BYTES);
  if (nothingWaits(head) || equal(head, wipeMessage())) return now;
  if (blank(head, COMMAND)) throw new WipeRefused(`No command is waiting on the panel, but its reset area still holds a recovery instruction that Kiln didn't write, so Kiln stopped before scheduling a factory reset. Nothing was changed.`);
  const cmd = command(head);
  throw new WipeRefused(`The panel already has a pending recovery command${cmd ? ` ("${cmd}")` : ''}, so Kiln stopped before scheduling a factory reset. Nothing was changed.`);
}

/**
 * Checks raw bytes read from the frame's wipe partition (`misc`) before Keep or Install writes anything.
 * Only the 32-byte BCB `command` field decides: all-0x00 / NUL-started empty C strings and all-0xFF
 * (unwritten flash) mean nothing is waiting regardless of leftovers in status/recovery/stage/reserved.
 * Throws `PendingReset` when a command is waiting, or a plain `Error` if the partition is smaller than a BCB.
 */
export function assertNoPendingReset(data: Uint8Array, part: string): void {
  if (data.length < BCB_BYTES) {
    throw new Error(`Kiln couldn't check ${part} for a waiting reset because it is smaller than expected (${data.length} bytes). Nothing was changed.`);
  }
  const head = data.subarray(0, BCB_BYTES);
  if (!waits(head)) return;
  const cmd = command(head);
  if (equal(head, wipeMessage())) {
    throw new PendingReset(
      'own-wipe',
      cmd,
      `The panel still has a waiting factory reset in ${part} ("${cmd}"), so Kiln stopped before writing anything.`,
    );
  }
  throw new PendingReset(
    'other',
    cmd,
    `The panel has a waiting request in ${part}${cmd ? ` ("${cmd}")` : ''}, so Kiln stopped before writing anything.`,
  );
}

/** Reads `part` and throws unless no bootloader command is waiting in its BCB command field. */
export async function checkNoPendingReset(fb: InstallerLink, part: string): Promise<void> {
  const now = await fb.readPartition(part);
  assertNoPendingReset(now, part);
}

/**
 * Writes the wipe request over the message `checkWipe` read, the rest of the partition as it was, and reads it back
 * whole. If the read-back differs, puts back what it read and throws.
 */
export async function queueWipe(fb: InstallerLink, part: string, read: Uint8Array, log: (s: string) => void): Promise<void> {
  const want = read.slice();
  want.set(wipeMessage(), 0);
  if (equal(want, read)) {
    log(`${part}: factory reset already requested for the next start`);
    return;
  }
  try {
    await fb.flashVerified(part, want);
  } catch (e) {
    // a message half written could send the next start somewhere nobody asked for: put back what was there. `want`
    // differs from `read` only in the message (the first 2 KiB), so a write that stopped partway changed nothing else.
    try {
      await fb.flashVerified(part, read);
      log(`${part}: the request didn't read back; ${part} put back as it was and read back`);
    } catch {
      log(`${part}: the request didn't read back, and putting ${part} back didn't either`);
      throw new Error(`${(e as Error).message}; putting ${part} back as it was didn't read back either`);
    }
    throw e;
  }
  log(`${part}: factory reset requested for the next start (recovery --wipe_data), written and read back`);
}
