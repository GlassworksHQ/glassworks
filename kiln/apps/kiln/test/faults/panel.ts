import { BackupStore, wipeMessage, type BackupMeta, type BackupPlan, type InstallerLink, type LoaderDevice, type KilnFrame, type UndoDepth } from '@glassworks/kiln-core';
import { check, equal, Recorder } from './recorder';

export type Flow = 'install' | UndoDepth;
export type Parts = Map<string, Uint8Array>;
export interface Fixture {
  stock: Parts;
  recipe(): KilnFrame['recipe'];
  connect(p: Panel): { loader: LoaderDevice; installer(): Promise<InstallerLink> };
  asset?(name: string): Uint8Array;
  patched: Uint8Array;
  copy?: string;
  /** Why the device wouldn't start with these partitions, if it wouldn't: checked wherever a run stops, or has `finished`. */
  wontStart?(parts: Parts, finished: boolean): string | undefined;
}

export function clone(parts: Parts): Parts {
  return new Map([...parts].map(([name, data]) => [name, data.slice()]));
}

/** Only these bytes and the boot outcome survive between sessions. The reset request lives in misc. */
export class Disk {
  resets = 0;
  mode: 'off' | 'recovery' | 'loader' | 'android' = 'recovery';
  slot = 'a';
  constructor(readonly parts: Parts) {}
}

/** Independent of UI progress and logs. Observe the actual storage reads and the wire. */
export class Panel {
  readonly pending = new Map<string, Uint8Array>();
  readonly verified = new Set<string>();
  readonly saved = new Set<string>();
  checkpoint = false;
  checkpointAtFirstWrite?: boolean;
  checkedMain = false;
  writes = 0;
  readonly backups: BackupStore;
  readonly plan: BackupPlan;
  readonly wipe?: string;

  constructor(readonly fixture: Fixture, frame: KilnFrame, readonly disk: Disk, readonly rec: Recorder, readonly flow: Flow) {
    this.plan = frame.recipe.backup;
    this.wipe = frame.wayBack?.wipe?.part;
    this.backups = new BackupStore(this.plan.db);
    const files = this.backups.files.bind(this.backups);
    this.backups.files = async (meta: BackupMeta) => {
      const result = await files(meta);
      this.sawLoaderCopy(result);
      if (!meta.checkpoint) this.checkedMain = true;
      if (!meta.checkpoint && !meta.bootWasPatched && this.plan.parts.every(part => result.some(f => f.part === part))
        && this.plan.restore.every(part => result.some(f => f.part === part && equal(f.data, this.stock(part))))) {
        this.saved.add(meta.id);
      }
      return result;
    };
    // A later connect reuses a copy an earlier one saved: it reads that one part back.
    const file = this.backups.file.bind(this.backups);
    this.backups.file = async (meta: BackupMeta, part: string) => {
      const result = await file(meta, part);
      if (result) this.sawLoaderCopy([result]);
      return result;
    };
  }

  /** The stock loader came back from storage in this session, from its own checkpoint or from a full backup. */
  private sawLoaderCopy(read: { data: Uint8Array }[]) {
    const { copy } = this.fixture;
    if (!copy) return;
    const stock = this.stock(copy);
    if (read.some(f => equal(f.data.slice(-stock.length), stock))) this.checkpoint = true;
  }

  stock(name: string) {
    const data = this.fixture.stock.get(name);
    check(data, `missing stock ${name}`);
    return data;
  }

  bytes(name: string) {
    const data = this.disk.parts.get(name);
    check(data, `unknown partition ${name}`);
    return data;
  }

  get pendingReset() {
    return this.wipe && equal(this.bytes(this.wipe).subarray(0, 2048), wipeMessage());
  }

  write(part: string, data: Uint8Array, half: boolean, offset = 0) {
    const { rec, fixture, plan } = this;
    this.writes++;
    rec.require(!this.pending.size || this.pending.has(part), 'advanced before read-back');
    if (part === fixture.copy) {
      this.checkpointAtFirstWrite ??= this.checkpoint;
      rec.require(equal(this.bytes('copy B'), this.stock(part)), 'lost stock Copy B');
      if (this.plan.restore.includes(part) && this.fixture.recipe().fel.checkpoint)
        rec.require(this.checkpoint, 'loader written before checkpoint verified');
    } else if (part === this.wipe) {
      rec.require(this.flow === 'factory', 'unrequested wipe');
      rec.require(plan.restore.every(n => this.verified.has(n) && equal(this.bytes(n), this.stock(n))), 'wipe before verified restore');
    } else {
      rec.require(plan.restore.includes(part), `protected partition ${part}`);
      rec.require(this.checkedMain && this.saved.size, 'write without verified stock backup');
    }
    this.verified.delete(part);
    this.bytes(part).set(half ? data.subarray(0, data.length >>> 1) : data, offset);
    this.pending.set(part, this.bytes(part).slice());
  }

  read(part: string, data: Uint8Array) {
    const want = this.pending.get(part);
    if (want && equal(data, want)) {
      this.pending.delete(part);
      this.verified.add(part);
    }
  }

  restart() {
    this.rec.require(!this.pending.size, `restart without read-back of ${[...this.pending.keys()]}`);
    if (this.pendingReset) {
      this.disk.resets++;
      this.bytes(this.wipe!).fill(0, 0, 2048);
    }
    if (this.disk.parts.has('uboot_env')) this.disk.slot = equal(this.bytes('uboot_env'), this.stock('uboot_env')) ? 'a' : 'b';
    this.disk.mode = 'android';
  }

  assertState(success: boolean, expected?: Parts) {
    const { disk, plan, flow } = this;
    const stuck = this.fixture.wontStart?.(disk.parts, success);
    check(!stuck, stuck ?? '');
    if (flow !== 'factory') check(!disk.resets, 'settings erased');
    if (this.wipe) check(equal(this.bytes(this.wipe).subarray(2048), this.stock(this.wipe).subarray(2048)), 'changed misc outside reset request');
    for (const [part, data] of this.fixture.stock) {
      if (!plan.restore.includes(part) && part !== this.wipe)
        check(equal(this.bytes(part), data), `changed protected ${part}`);
    }
    if (!success) return;
    check(!this.pending.size, 'success before reading back writes');
    check(disk.mode === 'android', 'success without restart');
    check(!this.pendingReset, 'reset still pending');
    if (flow === 'factory') check(disk.resets, 'factory reset did not run');
    if (plan.restoreBoot) check(disk.slot === (flow === 'install' ? 'b' : 'a'), 'wrong slot');
    if (flow === 'install') {
      check(equal(this.bytes(plan.restoreBoot ?? 'boot'), this.fixture.patched), 'wrong installed boot');
      if (this.fixture.copy) check(equal(this.bytes(this.fixture.copy), this.stock(this.fixture.copy)), 'temporary loader left behind');
    }
    for (const part of plan.restore) {
      const want = flow === 'install' ? expected?.get(part) : this.stock(part);
      if (want) check(equal(this.bytes(part), want), `wrong ${part}`);
    }
  }
}
