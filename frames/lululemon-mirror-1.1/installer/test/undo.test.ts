// Undo on a simulated Mirror 1.1: Kiln's real link and recipe, and the RAM helper's real script run over files in place
// of the eMMC. A write is only on the eMMC for good after a real flush: until then a power cut may keep all of it, none,
// half, or only the last one. The power goes after every write, flush and sync, and then the Mirror starts the way its
// boot chain does (research/undo.md).
//
// With GW_TOYBOX=<path to AOSP android-10.0.0's toybox> everything runs a second time with the tools the Mirror has.
import { execFileSync } from 'node:child_process';
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, describe, expect, it } from 'vitest';
import type { PanelShell } from '@glassworks/adb';
import { BackupRefused, PendingReset, StorageNotErased, restoreFromBackup } from '@glassworks/kiln-core';
import { RAMHELPER_OPS_SH, blankUbootEnv, buildUbootEnvImage, isGlassworksUbootEnv, mirror11Recipe } from '../src/index';
import { Mirror11AdbInstallerLink } from '../src/usb';

const ENV_AT = 0x400000;
const START = 4 << 20;
const enc = new TextEncoder();
const fill = (n: number, v: number) => new Uint8Array(n).fill(v);
const STOCK = { boot_a: fill(65536, 0xa1), boot_b: fill(65536, 0xb1), vbmeta_a: fill(4096, 0x5b), misc: new Uint8Array(4096), dtbo_a: fill(4096, 0xd1), uboot_env: blankUbootEnv() };
const PATCHED = fill(65536, 0xee);
const GW_ENV = buildUbootEnvImage({ glassworks_frame: 'lululemon-mirror-1.1', bootcmd: 'booti' });
const plan = { ...mirror11Recipe().backup, isPatched: async (b: Uint8Array) => b[0] === 0xee };
const backup = (): Map<string, Uint8Array> => new Map(Object.entries({ ...STOCK, boot: STOCK.boot_a }).map(([k, v]) => [k, v.slice()]));
const BLOCKS = ['boot_a', 'boot_b', 'vbmeta_a', 'misc', 'dtbo_a', 'mmcblk2', 'userdata'] as const;

const dirs: string[] = [];
afterEach(() => { for (const d of dirs.splice(0)) rmSync(d, { recursive: true, force: true }); });

/** A file system as this model has it: whose keys made it, and whether Glassworks is in it. Data in both halves of the first 4 KiB, as f2fs has. */
const storage = (by: 'software' | 'hardware', app = false) => {
  const b = fill(8 << 20, 0x77);
  b.fill(0, 0, 1024);
  b.set(enc.encode(`${by}${app ? '+app' : '    '}`), 1024);
  return b;
};
/** The message Android leaves in misc when it can't open its storage. */
const TO_RECOVERY = (() => { const m = new Uint8Array(4096); m.set(enc.encode('boot-recovery')); m.set(enc.encode('recovery\n--prompt_and_wipe_data\n'), 64); return m; })();

type Block = (typeof BLOCKS)[number];
type State = Map<Block, Uint8Array>;
/** What a power cut leaves of the writes nobody has flushed. */
const KEPT = ['none', 'all', 'last', 'half of the last'] as const;
type Kept = (typeof KEPT)[number];
/** The eMMC after that. */
function after({ disk, open }: NonNullable<Mirror['crash']>, kept: Kept): State {
  const state: State = new Map([...disk].map(([n, b]) => [n, b.slice()]));
  open.forEach(({ name, at, data }, i) => {
    const last = i === open.length - 1;
    const n = kept === 'all' || (kept === 'last' && last) ? data.length : kept === 'half of the last' && last ? data.length >> 1 : 0;
    state.get(name)!.set(data.subarray(0, n), at);
  });
  return state;
}
const same = (a: State, b: State) => BLOCKS.every((n) => Buffer.compare(a.get(n)!, b.get(n)!) === 0);
type Cut = { event: number; kept: Kept } | { failRead: number };
/** What the Mirror does when it's plugged in. `launcher`: the patched Android on fresh storage, with the Mirror's own launcher and no Glassworks. */
type Started = 'stock' | 'glassworks' | 'launcher' | 'recovery' | 'restart loop' | 'nothing';

class Mirror {
  readonly dir = mkdtempSync(join(tmpdir(), 'mirror11-'));
  mounts = '/dev/block/ram0 /data ext4 rw 0 0\n';
  script = RAMHELPER_OPS_SH;
  kept: Uint8Array[] = [];
  /** Every write to the eMMC in this session: block device, offset, length. */
  writes: string[] = [];
  events = 0;
  restarted = false;
  /** The eMMC as it was flushed when the power went, and the writes nobody had flushed, oldest first. */
  crash?: { disk: State; open: { name: Block; at: number; data: Uint8Array }[] };

  constructor(toybox?: string, from?: State) {
    dirs.push(this.dir);
    for (const d of ['dev', 'disk', 'bin', 'k', 'j']) mkdirSync(join(this.dir, d));
    const disk = fill(ENV_AT + 8192, 0x11);
    disk.set(GW_ENV, ENV_AT); // as an install and some use leave it
    const now: Record<Block, Uint8Array> = { ...STOCK, boot_b: PATCHED, mmcblk2: disk, userdata: storage('software', true) };
    for (const n of BLOCKS) this.put(n, from?.get(n) ?? now[n]);
    const real = toybox ? `${toybox} dd` : '/usr/bin/dd';
    const bin = (name: string, sh: string) => { writeFileSync(join(this.dir, 'bin', name), `#!/bin/bash\n${sh}`); chmodSync(join(this.dir, 'bin', name), 0o755); };
    for (const n of ['chown', 'chcon', 'sleep']) bin(n, 'exit 0\n');
    if (toybox) for (const n of ['cat', 'grep', 'head', 'mv', 'readlink', 'rm', 'stat', 'tail', 'tr', 'wc']) bin(n, `exec "${toybox}" ${n} "$@"\n`);
    bin('setprop', `echo "$2" > "${this.dir}/restart"\n`);
    bin('blockdev', '[ "$1" = --getsize64 ] && stat -c %s "$2"; exit 0\n');
    // One thing that happened to the eMMC. The power goes right after the one asked for.
    const event = `
      event() {
        n=$(( $(/usr/bin/cat "${this.dir}/n") + 1 )); echo $n > "${this.dir}/n"
        [ "$n" != "\${CUT_AFTER:-}" ] || { /usr/bin/touch "${this.dir}/dead"; kill -9 $PPID; exit 137; }
      }
      # entries of the journal: j/<number>.<state>.<device>.<offset>, holding the bytes. page: only in the kernel. card: in the eMMC's cache.
      keep() { IFS=. read -r _ _ d_ o_ <<<"\${1##*/}"; /usr/bin/dd if="$1" of="${this.dir}/disk/$d_" bs=512 seek=$((o_ / 512)) conv=notrunc 2>/dev/null && /usr/bin/rm -f "$1"; }
      shopt -s nullglob\n`;
    bin('sync', `${event}
      for e in "${this.dir}"/j/*.page.*; do /usr/bin/mv "$e" "\${e/.page./.card.}"; done
      event; exit 0\n`); // toybox's answers 0 whatever happens
    bin('dd', `${event}
      for a in "$@"; do case "$a" in if=*) in=\${a#if=};; of=*) out=\${a#of=};; bs=*) bs=\${a#bs=};; count=*) count=\${a#count=};; seek=*) seek=\${a#seek=};; conv=*) conv=\${a#conv=};; esac; done
      case "\${out:-}" in
        "${this.dir}/dev/"*)
          # the real dd does the write; without conv=notrunc it would cut a file short, which it can't do to a block device
          case ",\${conv:-}," in *,notrunc,*) set -- "$@" ;; *) set -- "$@" conv=notrunc ;; esac
          ${real} "$@" 2>/dev/null || exit 1
          name=\${out##*/}; at=$(( \${seek:-0} * bs ))
          if [ "$in" = /dev/null ]; then len=0; elif [ "$in" = /dev/zero ]; then len=$(( count * bs )); else len=$(/usr/bin/stat -c %s "$in"); [ -z "\${count:-}" ] || [ $((count * bs)) -ge "$len" ] || len=$((count * bs)); fi
          if [ "$len" -gt 0 ]; then
            echo "$name $at $len" >> "${this.dir}/writes"
            id=$(/usr/bin/printf %04d $(( $(/usr/bin/cat "${this.dir}/n") + 1 )))
            /usr/bin/dd if="$out" of="${this.dir}/j/$id.page.$name.$at" bs=512 skip=$((at / 512)) count=$((len / 512)) 2>/dev/null
            event
          fi
          case ",\${conv:-}," in *,fsync,*) for e in "${this.dir}"/j/*.page.$name.* "${this.dir}"/j/*.card.*; do keep "$e"; done; event ;; esac
          exit 0 ;;
      esac
      case "\${in:-}" in "${this.dir}/dev/"*)
        r=$(( $(/usr/bin/cat "${this.dir}/r") + 1 )); echo $r > "${this.dir}/r"
        [ "$r" != "\${FAIL_READ:-}" ] || exit 1 ;;
      esac
      exec ${real} "$@"\n`);
  }

  /** Puts bytes on the eMMC for good, as something other than Undo did. */
  /** What tools/uart-booti-test.html does to a waiting request: only the first 0x400 bytes of misc. */
  clearRequest() { const misc = this.bytes('misc'); misc.fill(0, 0, 0x400); this.put('misc', misc); }
  put(n: Block, b: Uint8Array) { for (const d of ['dev', 'disk']) writeFileSync(join(this.dir, d, n), b); }
  bytes(n: Block) { return new Uint8Array(readFileSync(join(this.dir, 'dev', n))); }
  env() { return this.bytes('mmcblk2').slice(ENV_AT, ENV_AT + 4096); }
  /** `software+app`, `software`, `hardware`; `empty`, Android sets it up fresh; `torn`, no system can use it. */
  storage() {
    const head = this.bytes('userdata').subarray(0, 4096);
    if (head.every((b) => b === 0)) return 'empty';
    if (!head.subarray(2048).every((b) => b === 0x77)) return 'torn';
    const by = new TextDecoder().decode(head.subarray(1024, 1036)).trim();
    return ['software+app', 'software', 'hardware'].includes(by) ? by : 'torn';
  }

  state(): State { return new Map(BLOCKS.map((n) => [n, this.bytes(n)])); }

  /** The power is gone: only what was flushed is left, and of the rest what `kept` says. */
  private powerOff(kept: Kept) {
    const j = join(this.dir, 'j');
    const disk: State = new Map(BLOCKS.map((n) => [n, new Uint8Array(readFileSync(join(this.dir, 'disk', n)))]));
    const open = readdirSync(j).sort().map((e) => {
      const [, , name, at] = e.split('.');
      const data = new Uint8Array(readFileSync(join(j, e)));
      rmSync(join(j, e));
      return { name: name as Block, at: Number(at), data };
    });
    this.crash = { disk, open };
    for (const [n, b] of after(this.crash, kept)) this.put(n, b);
  }

  /** The RAM helper started again from U-Boot: its snapshots, and Kiln's link to it. */
  connect(cut?: Cut): Mirror11AdbInstallerLink {
    this.restarted = false; this.writes = [];
    const k = (n: string) => join(this.dir, 'k', n);
    for (const f of ['dead', 'writes', 'restart']) rmSync(join(this.dir, f), { force: true });
    writeFileSync(join(this.dir, 'n'), '0'); writeFileSync(join(this.dir, 'r'), '0');
    writeFileSync(join(this.dir, 'mounts'), this.mounts);
    writeFileSync(join(this.dir, 'cache'), 'write back\n');
    for (const n of ['boot_b', 'vbmeta_a', 'misc', 'dtbo_a'] as const) writeFileSync(k(`${n}.img`), this.bytes(n));
    writeFileSync(k('uboot_env.img'), this.env());
    const local = (s: string) => s.replaceAll('/data/local/tmp/kiln', join(this.dir, 'k'));
    const script = local(this.script).replaceAll('/dev/block/by-name/', `${this.dir}/dev/`).replaceAll('/dev/block/mmcblk2', join(this.dir, 'dev/mmcblk2'))
      .replaceAll('/proc/mounts', join(this.dir, 'mounts')).replaceAll('/sys/block/mmcblk2/queue/write_cache', join(this.dir, 'cache')).replaceAll('/proc/sys/vm/drop_caches', '/dev/null')
      .replaceAll('[ ! -b ', '[ ! -e ').replace('while true; do', 'while [ ! -e "$K/op.done" ]; do');
    writeFileSync(join(this.dir, 'ops.sh'), script);
    let off = false;
    const alive = () => { if (off || this.restarted) throw new Error('the device was disconnected'); };
    const shell: PanelShell = {
      push: async (p, d) => { alive(); writeFileSync(local(p), d); },
      pull: async (p) => { alive(); return new Uint8Array(readFileSync(local(p))); },
      run: async (cmd) => {
        alive();
        if (cmd.includes('sizes.txt')) return { code: 0, out: (['boot_b', 'vbmeta_a', 'misc', 'dtbo_a'] as const).map((n) => `${n}=${this.bytes(n).length}`).join('\n') };
        const out = execFileSync('/bin/bash', ['-c', local(cmd)]).toString();
        if (cmd.includes('op.req')) {
          try {
            execFileSync('/bin/bash', [join(this.dir, 'ops.sh')], { stdio: 'ignore', env: {
              PATH: `${this.dir}/bin:/usr/bin:/bin`,
              ...(cut && 'event' in cut ? { CUT_AFTER: String(cut.event) } : {}), ...(cut && 'failRead' in cut ? { FAIL_READ: String(cut.failRead) } : {}),
            } });
          } catch { /* the power went */ }
          this.events = Number(readFileSync(join(this.dir, 'n'), 'utf8'));
          this.writes = existsSync(join(this.dir, 'writes')) ? readFileSync(join(this.dir, 'writes'), 'utf8').trim().split('\n') : [];
          this.restarted = existsSync(join(this.dir, 'restart'));
          if (this.restarted) this.powerOff('all'); // Linux shuts down: everything is written out
          if (existsSync(join(this.dir, 'dead'))) { off = true; this.powerOff(cut && 'kept' in cut ? cut.kept : 'none'); }
          alive();
        }
        return { code: 0, out };
      },
      close: async () => {},
    };
    return new Mirror11AdbInstallerLink(shell);
  }

  /** Unplugged with the helper running and nothing being written. */
  unplug(kept: Kept) { this.powerOff(kept); }

  /**
   * Plugged in. U-Boot's saved environment picks the system: Glassworks' starts boot_b with software keys and never looks
   * at misc; anything else (blank, or a broken CRC) starts the stock boot_a with the hardware's keys, or recovery when
   * misc asks for it. Android sets empty storage up. Storage it can't open makes it ask for recovery in misc and restart.
   */
  async start(): Promise<Started> {
    const ours = await isGlassworksUbootEnv(this.env());
    if (ours && this.bytes('boot_b')[0] !== 0xee) return 'nothing';
    if (!ours && this.bytes('misc').subarray(0, 13).every((b, i) => b === TO_RECOVERY[i])) return 'recovery';
    const s = this.storage();
    if (s === 'empty') { this.put('userdata', storage(ours ? 'software' : 'hardware')); return ours ? 'launcher' : 'stock'; }
    if (s.startsWith(ours ? 'software' : 'hardware')) return ours ? (s === 'software+app' ? 'glassworks' : 'launcher') : 'stock';
    this.put('misc', TO_RECOVERY);
    return ours ? 'restart loop' : 'recovery';
  }

  /** Everything Undo must never change. */
  untouched() {
    for (const n of ['boot_a', 'vbmeta_a', 'dtbo_a'] as const) expect(this.bytes(n), n).toEqual(STOCK[n]);
    const disk = this.bytes('mmcblk2');
    expect(disk.subarray(0, ENV_AT).every((b) => b === 0x11) && disk.subarray(ENV_AT + 4096).every((b) => b === 0x11)).toBe(true);
    expect(this.bytes('userdata').subarray(START).every((b) => b === 0x77)).toBe(true);
  }
}

const undo = (m: Mirror, cut?: Cut, files = backup(), log: string[] = []) =>
  restoreFromBackup(plan, m.connect(cut), files, (l) => log.push(l), undefined, undefined, undefined, undefined, { keepStorage: async (start) => { m.kept.push(start); } });
const isBack = (m: Mirror) => {
  expect(m.env()).toEqual(STOCK.uboot_env);
  expect(m.bytes('boot_b')).toEqual(STOCK.boot_b);
  m.untouched();
};
/** The power goes after each event of a whole Undo, and the eMMC keeps each of KEPT: what starts then. From every different state left, Undo again has to finish. */
async function sweep(mirror: (from?: State) => Mirror, until?: Started) {
  const whole = mirror();
  await undo(whole);
  const known: { state: State; started: Started }[] = [];
  const seen: { event: number; kept: Kept; started: Started }[] = [];
  for (let event = 1; event <= whole.events; event++) {
    const cut = mirror();
    // the last one is the restart's own sync: Undo is done by then, and a lost connection is what it expects
    const err = await undo(cut, { event, kept: 'none' }).catch((e: unknown) => e);
    if (event < whole.events) expect(err).toBeInstanceOf(Error); else expect(err).toBeUndefined();
    for (const kept of KEPT) {
      const state = after(cut.crash!, kept);
      let hit = known.find((x) => same(x.state, state));
      if (!hit) {
        const m = mirror(state);
        m.untouched();
        hit = { state, started: await m.start() };
        known.push(hit);
        if (until) { if (hit.started === until) return { events: whole.events, seen: [{ event, kept, started: hit.started }] }; seen.push({ event, kept, started: hit.started }); continue; }
        // a request that this start left in misc has to be cleared first (the tool in tools/uart-booti-test.html), and Undo
        // has to run before the next start, which would only ask again
        const again = await undo(m).catch((e: unknown) => e);
        if (again instanceof PendingReset) {
          expect(['restart loop', 'recovery']).toContain(hit.started);
          m.clearRequest();
          expect(await m.start()).toBe(hit.started);
          await expect(undo(m)).rejects.toBeInstanceOf(PendingReset);
          m.clearRequest();
          await undo(m);
        } else expect(again).toBeUndefined();
        expect(await m.start()).toBe('stock');
        isBack(m);
      }
      seen.push({ event, kept, started: hit.started });
    }
  }
  return { events: whole.events, seen };
}

describe.each<[string, string | undefined]>([
  ['this computer\'s tools', undefined],
  ...(process.env.GW_TOYBOX ? [['Android 10\'s toybox', process.env.GW_TOYBOX] as [string, string]] : []),
])('Mirror 1.1 Undo, on a simulated Mirror (%s)', (_name, toybox) => {
  const mirror = (from?: State) => new Mirror(toybox, from);

  it('reads and keeps the start of userdata, erases it, then writes the U-Boot environment, then boot_b, and nothing else', async () => {
    const m = mirror();
    expect(await m.start()).toBe('glassworks');
    const log: string[] = [];
    await undo(m, undefined, undefined, log);
    expect(m.kept).toEqual([storage('software', true).slice(0, START)]);
    expect(m.writes).toEqual(['userdata 0 4096', `userdata 0 ${START}`, `mmcblk2 ${ENV_AT} 4096`, 'boot_b 0 65536']);
    // research/undo.md and the test plan ask for these lines, so each has to reach the log people see
    expect(log.filter((l) => /^(misc|app storage|(uboot_env|boot_b) restored)/.test(l))).toEqual([
      `misc: slot data at 0x800: ${Array(32).fill('00').join(' ')}`,
      'misc: no request is waiting',
      'app storage: the 4 MiB to erase are kept in this browser',
      'app storage flushed to the eMMC (its cache: write back)',
      'app storage erased and read back',
      'uboot_env restored and verified',
      'boot_b restored and verified',
    ]);
    expect(m.restarted).toBe(true);
    expect(await m.start()).toBe('stock');
    isBack(m);
  });

  it('the power goes after every write, flush and sync, and the eMMC keeps all, none, half or only the last of what nobody flushed', async () => {
    const { events, seen } = await sweep(mirror);
    expect(events).toBe(13); // erase: 2 writes and 2 flushes; each restore: 1 write, 1 sync, 2 flushes; the restart's sync
    // Half of the very first 4 KiB is the one moment that leaves storage no system can open
    expect(seen.filter((x) => !['glassworks', 'launcher', 'stock'].includes(x.started))).toEqual([{ event: 1, kept: 'half of the last', started: 'restart loop' }]);
    // the stock system only ever starts once its environment is back for good, or this cut kept it
    expect(new Set(seen.filter((x) => x.event <= 4).map((x) => x.started))).toEqual(new Set(['glassworks', 'launcher', 'restart loop']));
    expect(new Set(seen.filter((x) => x.event >= 7).map((x) => x.started))).toEqual(new Set(['stock']));
  }, 120_000);

  it('without the flushes, the same sweep finds a Mirror that waits in recovery', async () => {
    const { seen } = await sweep((from) => {
      const m = mirror(from);
      m.script = RAMHELPER_OPS_SH.replace(/(of="\$dst" bs=(?:4096|1048576) count=[14]) conv=notrunc,fsync/g, '$1 conv=notrunc');
      expect(m.script).not.toBe(RAMHELPER_OPS_SH);
      return m;
    }, 'recovery');
    expect(seen).toMatchObject([{ started: 'recovery' }]);
  }, 120_000);

  it.each([[1, 'read'], [2, 'erase'], [3, 'env'], [4, 'boot_b']] as const)('read %i fails (%s): Undo stops with an error, the Mirror starts, and Undo again finishes', async (failRead, what) => {
    const m = mirror();
    const err = await undo(m, { failRead }).catch((e: unknown) => e);
    expect(err).toBeInstanceOf(Error);
    expect(err instanceof StorageNotErased ? err.started : undefined).toBe(what === 'read' ? false : what === 'erase' ? true : undefined);
    if (what === 'read') expect(m.writes).toEqual([]);
    expect(m.restarted).toBe(false);
    m.unplug('none');
    expect(await m.start()).toBe(what === 'read' ? 'glassworks' : what === 'erase' || what === 'env' ? 'launcher' : 'stock');
    await undo(m);
    expect(await m.start()).toBe('stock');
    isBack(m);
  });

  it('unplugged after the last write, before the restart: the stock system starts', async () => {
    const m = mirror();
    const link = m.connect();
    link.reboot = async () => { throw new Error('the device was disconnected'); };
    await expect(restoreFromBackup(plan, link, backup(), () => {}, undefined, undefined, undefined, undefined, { keepStorage: async () => {} })).rejects.toThrow('disconnected');
    m.unplug('none');
    expect(await m.start()).toBe('stock');
    isBack(m);
  });

  it('a request waiting in misc stops Undo before anything is read, erased or removed', async () => {
    const m = mirror();
    m.put('misc', TO_RECOVERY);
    const err = await undo(m).catch((e: unknown) => e);
    expect(err).toMatchObject({ name: 'PendingReset', kind: 'clear-first', command: 'boot-recovery --prompt_and_wipe_data' });
    expect([m.writes, m.kept]).toEqual([[], []]);
    expect(m.bytes('misc')).toEqual(TO_RECOVERY);
    expect(await m.start()).toBe('glassworks'); // Glassworks' start doesn't look at misc
  });

  it.each<[string, Started, (m: Mirror) => void]>([
    ['half of the first 4 KiB erased', 'restart loop', (m) => { const u = m.bytes('userdata'); u.fill(0, 0, 2048); m.put('userdata', u); }],
    ['the Undo before this one, which left Glassworks\' storage', 'recovery', (m) => {
      const disk = m.bytes('mmcblk2'); disk.set(STOCK.uboot_env, ENV_AT);
      m.put('mmcblk2', disk); m.put('boot_b', STOCK.boot_b);
    }],
  ])('a Mirror that asks for recovery at every start (%s): clearing only helps when Undo runs before the next start', async (_what, started, state) => {
    const m = mirror();
    state(m);
    expect(await m.start()).toBe(started);
    await expect(undo(m)).rejects.toBeInstanceOf(PendingReset);
    m.clearRequest();
    expect(await m.start()).toBe(started); // the request is back
    await expect(undo(m)).rejects.toBeInstanceOf(PendingReset);
    m.clearRequest();
    await undo(m);
    expect(await m.start()).toBe('stock');
    isBack(m);
  });

  it.each([['uboot_env', [], 'launcher'], ['boot_b', ['boot_b 0 65536'], 'stock']] as const)('%s reads back with a wrong byte: Undo stops there, without a restart, and Undo again finishes', async (part, after_, started) => {
    const m = mirror();
    m.script = RAMHELPER_OPS_SH.replace(`mv -f "$K/verify-${part}.img.tmp"`, `printf x 1<> "$K/verify-${part}.img.tmp"; mv -f "$K/verify-${part}.img.tmp"`);
    expect(m.script).not.toBe(RAMHELPER_OPS_SH);
    const log: string[] = [];
    await expect(undo(m, undefined, undefined, log)).rejects.toThrow(`Read-back verification failed for ${part} at byte 0`);
    expect(m.writes.slice(2)).toEqual([`mmcblk2 ${ENV_AT} 4096`, ...after_]);
    expect(log).not.toContain(`${part} restored and verified`);
    expect(m.restarted).toBe(false);
    m.unplug('none');
    expect(await m.start()).toBe(started);
    m.script = RAMHELPER_OPS_SH;
    await undo(m);
    expect(await m.start()).toBe('stock');
    isBack(m);
  });

  it('a flush the eMMC doesn\'t confirm stops Undo before boot_b, and Undo again finishes', async () => {
    const m = mirror();
    m.script = RAMHELPER_OPS_SH.replace('if dd if=/dev/null of=/dev/block/mmcblk2', 'if false && dd if=/dev/null of=/dev/block/mmcblk2');
    expect(m.script).not.toBe(RAMHELPER_OPS_SH);
    await expect(undo(m)).rejects.toThrow('the eMMC did not confirm the write');
    expect(m.writes).toEqual(['userdata 0 4096', `userdata 0 ${START}`, `mmcblk2 ${ENV_AT} 4096`]);
    expect(m.restarted).toBe(false);
    m.unplug('none');
    expect(await m.start()).toBe('launcher');
    m.script = RAMHELPER_OPS_SH;
    await undo(m);
    expect(await m.start()).toBe('stock');
    isBack(m);
  });

  it.each<[string, Uint8Array, RegExp | undefined]>([
    ['blank', blankUbootEnv(), undefined],
    ['erased flash', fill(4096, 0xff), undefined],
    ['one of its own', buildUbootEnvImage({ bootcmd: 'run mine', note: 'private' }), /^uboot_env: the backup has a U-Boot environment of its own\. Until boot_b is back too/],
    ['other bytes U-Boot ignores', fill(4096, 0x42), /^uboot_env: the backup's isn't blank, but its checksum is wrong/],
  ])('a saved U-Boot environment (%s) goes back as it was, and the log says when it isn\'t blank, without what is in it', async (_what, env, line) => {
    const m = mirror();
    const log: string[] = [];
    await undo(m, undefined, new Map([...backup(), ['uboot_env', env]]), log);
    expect(m.env()).toEqual(env);
    expect(m.bytes('boot_b')).toEqual(STOCK.boot_b);
    const said = log.filter((l) => /^uboot_env: the backup/.test(l));
    expect(said).toHaveLength(line ? 1 : 0);
    if (line) expect(said[0]).toMatch(line);
    expect(log.join('\n')).not.toMatch(/run mine|private/);
  });

  it('logs the slot data from the one read of misc, also when a request stops it', async () => {
    const m = mirror();
    const misc = TO_RECOVERY.slice();
    misc.set([0x00, 0x41, 0x42, 0x30, 0x01], 0x800);
    m.put('misc', misc);
    const link = m.connect();
    const reads: string[] = [];
    const read = link.readPartition.bind(link);
    link.readPartition = (n, p) => { reads.push(n); return read(n, p); };
    const log: string[] = [];
    await expect(restoreFromBackup(plan, link, backup(), (l) => log.push(l), undefined, undefined, undefined, undefined, { keepStorage: async () => {} })).rejects.toBeInstanceOf(PendingReset);
    expect(log.find((l) => l.startsWith('misc: slot data'))).toMatch(/^misc: slot data at 0x800: 00 41 42 30 01 00( 00){26}$/);
    expect(reads.filter((n) => n === 'misc')).toHaveLength(1);
  });

  it('a helper whose dd can\'t flush writes nothing, and the error says that another try won\'t help', async () => {
    const m = mirror();
    m.script = RAMHELPER_OPS_SH.replace('bs=1 count=1 conv=notrunc,fsync', 'bs=1 count=1 conv=notrunc,nosuchflag');
    await expect(undo(m)).rejects.toMatchObject({ name: 'StorageNotErased', started: false, why: 'flush' });
    expect(m.writes).toEqual([]);
  });

  it('a copy of the storage that doesn\'t arrive whole stops Undo with nothing written', async () => {
    const m = mirror();
    m.script = RAMHELPER_OPS_SH.replace('done_msg "ok ${sum%% *}"', 'done_msg "ok 00"');
    await expect(undo(m)).rejects.toMatchObject({ name: 'StorageNotErased', started: false });
    expect([m.writes, m.kept]).toEqual([[], []]);
  });

  it.each([
    ['/data on the eMMC', '/dev/block/mmcblk2p9 /data f2fs rw 0 0\n'],
    ['/data mounted over the RAM one', '/dev/block/ram0 /data ext4 rw 0 0\n/dev/block/dm-3 /data f2fs rw 0 0\n'],
    ['no /data at all', 'tmpfs /dev tmpfs rw 0 0\n'],
    ['userdata mounted elsewhere', '/dev/block/ram0 /data ext4 rw 0 0\nUSERDATA /mnt/x f2fs rw 0 0\n'],
  ])('refuses with nothing written: %s', async (_what, mounts) => {
    const m = mirror();
    m.mounts = mounts.replace('USERDATA', join(m.dir, 'dev/userdata'));
    await expect(undo(m)).rejects.toMatchObject({ name: 'StorageNotErased', started: false });
    // and the erase refuses by itself too, whatever ran before it
    await expect(m.connect().eraseStorage()).rejects.toMatchObject({ name: 'StorageNotErased', started: false });
    expect(m.writes).toEqual([]);
    expect(await m.start()).toBe('glassworks');
  });

  it.each<[string, (f: Map<string, Uint8Array>) => void]>([
    ['no uboot_env', (f) => f.delete('uboot_env')],
    ['no boot_b', (f) => f.delete('boot_b')],
    ['a short boot_b', (f) => f.set('boot_b', STOCK.boot_b.slice(1))],
    ['a long uboot_env', (f) => f.set('uboot_env', new Uint8Array(8192))],
    ['Glassworks\' own uboot_env', (f) => f.set('uboot_env', GW_ENV)],
    ['a patched boot_b', (f) => f.set('boot_b', PATCHED)],
    ['no vbmeta_a', (f) => f.delete('vbmeta_a')],
    ['other firmware\'s vbmeta_a', (f) => f.set('vbmeta_a', fill(4096, 0x5c))],
  ])('refuses a backup with %s before anything is erased', async (_what, change) => {
    const m = mirror();
    const files = backup();
    change(files);
    await expect(undo(m, undefined, files)).rejects.toBeInstanceOf(BackupRefused);
    expect(m.writes).toEqual([]);
    expect(await m.start()).toBe('glassworks');
  });
});

it('the install\'s own steps are the ones a real Mirror has run', () => {
  const step = (name: string): string => {
    const head = `\n      ${name})\n`;
    const from = RAMHELPER_OPS_SH.indexOf(head);
    expect(from, name).toBeGreaterThan(-1);
    const rest = RAMHELPER_OPS_SH.slice(from + head.length);
    return rest.slice(0, rest.indexOf('\n        ;;'));
  };
  expect(step('format-userdata')).toBe(`        dst=/dev/block/by-name/userdata
        if [ ! -b "$dst" ]; then
          done_msg "err: userdata block device missing"
        elif ! dd if=/dev/zero of="$dst" bs=1048576 count=4 2>/dev/null; then
          done_msg "err: userdata wipe failed"
        else
          sync
          blockdev --flushbufs "$dst" 2>/dev/null || true
          done_msg "ok"
        fi`);
  expect(step('write-uboot-env')).toContain('dd if="$src" of="$dst" bs=4096 seek=1024 count=1 conv=notrunc 2>/dev/null');
  expect(step('write-boot-b')).toContain('dd if="$src" of="$dst" bs=1048576 2>/dev/null');
});
