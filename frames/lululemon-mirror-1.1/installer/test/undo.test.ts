// Undo on a simulated Mirror 1.1: Kiln's real link and recipe, and the RAM helper's real script run by bash over files in
// place of the eMMC. The power goes at every write, and then the Mirror starts the way its boot chain does.
import { execFileSync } from 'node:child_process';
import { chmodSync, copyFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, describe, expect, it } from 'vitest';
import type { PanelShell } from '@glassworks/adb';
import { BackupRefused, StorageNotErased, restoreFromBackup } from '@glassworks/kiln-core';
import { RAMHELPER_OPS_SH, blankUbootEnv, buildUbootEnvImage, isGlassworksUbootEnv, mirror11Recipe } from '../src/index';
import { Mirror11AdbInstallerLink } from '../src/usb';

const ENV_AT = 0x400000;
const enc = new TextEncoder();
const fill = (n: number, v: number) => new Uint8Array(n).fill(v);
const STOCK = { boot_a: fill(65536, 0xa1), boot_b: fill(65536, 0xb1), vbmeta_a: fill(4096, 0x5b), misc: new Uint8Array(4096), dtbo_a: fill(4096, 0xd1), uboot_env: blankUbootEnv() };
const PATCHED = fill(65536, 0xee);
const GW_ENV = buildUbootEnvImage({ glassworks_frame: 'lululemon-mirror-1.1', bootcmd: 'booti' });
const plan = { ...mirror11Recipe().backup, isPatched: async (b: Uint8Array) => b[0] === 0xee };
const backup = () => new Map(Object.entries({ ...STOCK, boot: STOCK.boot_a }).map(([k, v]) => [k, v.slice()]));

type When = 'before' | 'half' | 'after';
const dirs: string[] = [];
afterEach(() => { for (const d of dirs.splice(0)) rmSync(d, { recursive: true, force: true }); });

/** What a file system made by a system's keys looks like here: its name where a superblock is, and data in both halves of the first 4 KiB. */
const storage = (by: string) => { const b = fill(8 << 20, 0x77); b.fill(0, 0, 1024); b.set(enc.encode(by), 1024); return b; };

class Mirror {
  readonly dir = mkdtempSync(join(tmpdir(), 'mirror11-'));
  mounts = '/dev/block/ram0 /data ext4 rw 0 0\n';
  /** The power goes at the n-th write of this session, or its n-th read-back fails. */
  cut?: { write: number; when: When } | { failReadBack: number };
  writes: string[] = [];
  restarted = false;

  constructor() {
    dirs.push(this.dir);
    for (const d of ['dev', 'bin', 'k']) mkdirSync(join(this.dir, d));
    for (const [n, b] of Object.entries(STOCK)) if (n !== 'uboot_env') writeFileSync(this.dev(n), b);
    // as an install and some use leave it
    writeFileSync(this.dev('boot_b'), PATCHED);
    const disk = fill(ENV_AT + 8192, 0x11);
    disk.set(GW_ENV, ENV_AT);
    writeFileSync(this.dev('mmcblk2'), disk);
    writeFileSync(this.dev('userdata'), storage('software'));
    const bin = (name: string, sh: string) => { writeFileSync(join(this.dir, 'bin', name), `#!/bin/bash\n${sh}`); chmodSync(join(this.dir, 'bin', name), 0o755); };
    for (const n of ['chown', 'chcon', 'sleep', 'sync']) bin(n, 'exit 0\n');
    bin('setprop', `echo "$2" > "${this.dir}/restart"\n`);
    bin('blockdev', '[ "$1" = --getsize64 ] && stat -c %s "$2"; exit 0\n');
    bin('dd', `
      for a in "$@"; do case "$a" in if=*) in=\${a#if=};; of=*) out=\${a#of=};; bs=*) bs=\${a#bs=};; count=*) count=\${a#count=};; seek=*) seek=\${a#seek=};; esac; done
      case "\${out:-}" in
        "${this.dir}/dev/"*)
          [ -n "\${count:-}" ] || count=$(( ($(stat -c %s "$in") + bs - 1) / bs ))
          n=$(( $(cat "${this.dir}/n") + 1 )); echo $n > "${this.dir}/n"
          echo "\${out##*/} $(( \${seek:-0} * bs )) $(( count * bs ))" >> "${this.dir}/writes"
          if [ "$n" = "\${CUT_WRITE:-}" ]; then
            touch "${this.dir}/dead"
            case "$CUT_WHEN" in
              half) /usr/bin/dd if="$in" of="$out" bs=512 seek=$(( \${seek:-0} * bs / 512 )) count=$(( count * bs / 1024 )) conv=notrunc 2>/dev/null;;
              after) /usr/bin/dd "$@" conv=notrunc;;
            esac
            kill -9 $PPID; exit 1
          fi
          exec /usr/bin/dd "$@" conv=notrunc;;
      esac
      case "\${in:-}" in "${this.dir}/dev/"*)
        r=$(( $(cat "${this.dir}/r") + 1 )); echo $r > "${this.dir}/r"
        [ "$r" = "\${FAIL_READ:-}" ] && exit 1;;
      esac
      exec /usr/bin/dd "$@"
    `);
  }

  dev(n: string) { return join(this.dir, 'dev', n); }
  bytes(n: string) { return new Uint8Array(readFileSync(this.dev(n))); }
  env() { return this.bytes('mmcblk2').slice(ENV_AT, ENV_AT + 4096); }
  /** Whose keys the app storage was made with; `empty`, Android sets it up fresh; `torn`, neither. */
  storage() {
    const head = this.bytes('userdata').subarray(0, 4096);
    if (head.every((b) => b === 0)) return 'empty';
    if (!head.subarray(2048).every((b) => b === 0x77)) return 'torn';
    return ['software', 'hardware'].find((k) => new TextDecoder().decode(head.subarray(1024, 1032)) === k) ?? 'torn';
  }

  /** The RAM helper started again from U-Boot: its snapshots, and Kiln's link to it. */
  connect(cut?: Mirror['cut']): Mirror11AdbInstallerLink {
    this.cut = cut; this.restarted = false;
    const k = (n: string) => join(this.dir, 'k', n);
    for (const f of ['dead', 'writes', 'restart']) rmSync(join(this.dir, f), { force: true });
    writeFileSync(join(this.dir, 'n'), '0'); writeFileSync(join(this.dir, 'r'), '0');
    writeFileSync(join(this.dir, 'mounts'), this.mounts);
    for (const n of ['boot_b', 'vbmeta_a', 'misc', 'dtbo_a']) copyFileSync(this.dev(n), k(`${n}.img`));
    writeFileSync(k('uboot_env.img'), this.env());
    const local = (s: string) => s.replaceAll('/data/local/tmp/kiln', join(this.dir, 'k'));
    const script = local(RAMHELPER_OPS_SH).replaceAll('/dev/block/by-name/', `${this.dir}/dev/`).replaceAll('/dev/block/mmcblk2', this.dev('mmcblk2'))
      .replaceAll('/proc/mounts', join(this.dir, 'mounts')).replaceAll('/proc/sys/vm/drop_caches', '/dev/null')
      .replaceAll('[ ! -b ', '[ ! -e ').replace('while true; do', 'while [ ! -e "$K/op.done" ]; do');
    writeFileSync(join(this.dir, 'ops.sh'), script);
    const alive = () => { if (existsSync(join(this.dir, 'dead')) || this.restarted) throw new Error('the device was disconnected'); };
    const shell: PanelShell = {
      push: async (p, d) => { alive(); writeFileSync(local(p), d); },
      pull: async (p) => { alive(); return new Uint8Array(readFileSync(local(p))); },
      run: async (cmd) => {
        alive();
        if (cmd.includes('sizes.txt')) return { code: 0, out: ['boot_b', 'vbmeta_a', 'misc', 'dtbo_a'].map((n) => `${n}=${this.bytes(n).length}`).join('\n') };
        const out = execFileSync('/bin/bash', ['-c', local(cmd)]).toString();
        if (cmd.includes('op.req')) {
          const c = this.cut;
          try {
            execFileSync('/bin/bash', [join(this.dir, 'ops.sh')], { stdio: 'ignore', env: {
              PATH: `${this.dir}/bin:/usr/bin:/bin`,
              ...(c && 'write' in c ? { CUT_WRITE: String(c.write), CUT_WHEN: c.when } : {}),
              ...(c && 'failReadBack' in c ? { FAIL_READ: String(c.failReadBack) } : {}),
            } });
          } catch { /* the power went */ }
          this.restarted = existsSync(join(this.dir, 'restart'));
          this.writes = existsSync(join(this.dir, 'writes')) ? readFileSync(join(this.dir, 'writes'), 'utf8').trim().split('\n') : [];
          alive();
        }
        return { code: 0, out };
      },
      close: async () => {},
    };
    return new Mirror11AdbInstallerLink(shell);
  }

  /**
   * Power on. U-Boot's saved environment picks the system: Glassworks' starts boot_b with software keys, anything else
   * (blank, or a broken CRC) starts boot_a with the hardware's. Android sets empty storage up, opens its own, and waits in
   * recovery for the other's.
   */
  async start(): Promise<'stock' | 'glassworks' | 'recovery' | 'nothing'> {
    const ours = await isGlassworksUbootEnv(this.env());
    if (ours && this.bytes('boot_b')[0] !== 0xee) return 'nothing';
    const keys = ours ? 'software' : 'hardware';
    const s = this.storage();
    if (s === 'empty') writeFileSync(this.dev('userdata'), storage(keys));
    else if (s !== keys) return 'recovery';
    return ours ? 'glassworks' : 'stock';
  }

  /** Everything Undo must never change. */
  untouched() {
    for (const n of ['boot_a', 'vbmeta_a', 'dtbo_a'] as const) expect(this.bytes(n), n).toEqual(STOCK[n]);
    const disk = this.bytes('mmcblk2');
    expect(disk.subarray(0, ENV_AT).every((b) => b === 0x11) && disk.subarray(ENV_AT + 4096).every((b) => b === 0x11)).toBe(true);
    expect(this.bytes('userdata').subarray(4 << 20).every((b) => b === 0x77)).toBe(true);
  }
}

const undo = (m: Mirror, cut?: Mirror['cut'], files = backup(), log: string[] = []) => restoreFromBackup(plan, m.connect(cut), files, (l) => log.push(l));
const isBack = (m: Mirror) => {
  expect(m.env()).toEqual(STOCK.uboot_env);
  expect(m.bytes('boot_b')).toEqual(STOCK.boot_b);
  m.untouched();
};

describe('Mirror 1.1 Undo, on a simulated Mirror', () => {
  it('writes the start of userdata, then the U-Boot environment, then boot_b, and nothing else; the stock system starts', async () => {
    const m = new Mirror();
    expect(await m.start()).toBe('glassworks');
    expect(await undo(m)).toEqual({});
    expect(m.writes).toEqual([
      'userdata 0 4096',
      `userdata 0 ${4 << 20}`,
      `mmcblk2 ${ENV_AT} 4096`,
      `boot_b 0 ${1 << 20}`, // one 1 MiB block of a 64 KiB image
    ]);
    expect(m.restarted).toBe(true);
    expect(await m.start()).toBe('stock');
    isBack(m);
  });

  it('without the erase, the stock system would wait in recovery (why it goes first)', async () => {
    const m = new Mirror();
    const link = m.connect();
    await link.flashVerified('uboot_env', STOCK.uboot_env);
    expect(await m.start()).toBe('recovery');
  });

  const stops: [number, When][] = [1, 2, 3, 4].flatMap((n) => (['before', 'half', 'after'] as const).map((w): [number, When] => [n, w]));
  it.each(stops)('the power goes at write %i (%s): the Mirror starts, and Undo again finishes', async (write, when) => {
    const m = new Mirror();
    const err = await undo(m, { write, when }).catch((e: unknown) => e);
    expect(err).toBeInstanceOf(Error);
    if (write <= 2) expect(err).toMatchObject({ name: 'StorageNotErased', started: true });
    // half of the very first 4 KiB is the one moment with neither the old storage nor an empty one
    const torn = write === 1 && when === 'half';
    const started = await m.start();
    expect(started).toBe(torn ? 'recovery' : write < 3 || (write === 3 && when === 'before') ? 'glassworks' : 'stock');
    m.untouched();
    await undo(m);
    expect(await m.start()).toBe('stock');
    isBack(m);
  });

  it.each([1, 2, 3])('read-back %i fails: Undo stops with an error, the Mirror starts, and Undo again finishes', async (failReadBack) => {
    const m = new Mirror();
    const err = await undo(m, { failReadBack }).catch((e: unknown) => e);
    expect(err).toBeInstanceOf(Error);
    expect(err instanceof StorageNotErased).toBe(failReadBack === 1);
    expect(m.writes.length).toBe(failReadBack + 1);
    expect(m.restarted).toBe(false);
    expect(['stock', 'glassworks']).toContain(await m.start());
    await undo(m);
    expect(await m.start()).toBe('stock');
    isBack(m);
  });

  it('unplugged after the last write, before the restart: the stock system starts', async () => {
    const m = new Mirror();
    const link = m.connect();
    link.reboot = async () => { throw new Error('the device was disconnected'); };
    await expect(restoreFromBackup(plan, link, backup(), () => {})).rejects.toThrow('disconnected');
    expect(await m.start()).toBe('stock');
    isBack(m);
  });

  it.each([
    ['/data on the eMMC', '/dev/block/mmcblk2p9 /data f2fs rw 0 0\n'],
    ['/data mounted over the RAM one', '/dev/block/ram0 /data ext4 rw 0 0\n/dev/block/dm-3 /data f2fs rw 0 0\n'],
    ['no /data at all', 'tmpfs /dev tmpfs rw 0 0\n'],
    ['userdata mounted elsewhere', '/dev/block/ram0 /data ext4 rw 0 0\nUSERDATA /mnt/x f2fs rw 0 0\n'],
  ])('refuses with nothing written: %s', async (_what, mounts) => {
    const m = new Mirror();
    m.mounts = mounts.replace('USERDATA', m.dev('userdata'));
    await expect(undo(m)).rejects.toMatchObject({ name: 'StorageNotErased', started: false });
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
    const m = new Mirror();
    const files = backup();
    change(files);
    await expect(undo(m, undefined, files)).rejects.toBeInstanceOf(BackupRefused);
    expect(m.writes).toEqual([]);
    expect(m.storage()).toBe('software');
  });

  it('a link that can\'t erase the storage writes nothing', async () => {
    const m = new Mirror();
    const link = m.connect();
    Object.defineProperty(link, 'eraseStorage', { value: undefined });
    await expect(restoreFromBackup(plan, link, backup(), () => {})).rejects.toMatchObject({ name: 'StorageNotErased', started: false });
    expect(m.writes).toEqual([]);
  });

  it('reads a request for recovery that is waiting in misc, reports it, and leaves misc alone', async () => {
    const m = new Mirror();
    const misc = new Uint8Array(4096);
    misc.set(enc.encode('boot-recovery'), 0);
    misc.set(enc.encode('recovery\n--prompt_and_wipe_data\n--reason=example\n'), 64);
    writeFileSync(m.dev('misc'), misc);
    const log: string[] = [];
    expect(await undo(m, undefined, undefined, log)).toEqual({ waiting: { command: 'boot-recovery', args: ['--prompt_and_wipe_data', '--reason=example'] } });
    expect(log).toContain('misc: a request is waiting for the next start: boot-recovery --prompt_and_wipe_data --reason=example');
    expect(m.bytes('misc')).toEqual(misc);
    isBack(m);
  });

  it('the install\'s own format step is the one a real Mirror has run', () => {
    const step = /\n {6}format-userdata\)\n([\s\S]*?)\n {8};;/.exec(RAMHELPER_OPS_SH)![1];
    expect(step).toBe(`        dst=/dev/block/by-name/userdata
        if [ ! -b "$dst" ]; then
          done_msg "err: userdata block device missing"
        elif ! dd if=/dev/zero of="$dst" bs=1048576 count=4 2>/dev/null; then
          done_msg "err: userdata wipe failed"
        else
          sync
          blockdev --flushbufs "$dst" 2>/dev/null || true
          done_msg "ok"
        fi`);
  });
});
