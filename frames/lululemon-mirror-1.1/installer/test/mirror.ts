// A Mirror 1.1 on files: Kiln's real link and the RAM helper's real script run over them in place of the eMMC. A write is
// only on the eMMC for good after a real flush: until then a power cut may keep all of it, none, half, or only the last
// one. The Mirror then starts the way its boot chain does (research/undo.md). For undo.test.ts and install.test.ts.
import { execFileSync } from 'node:child_process';
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, expect } from 'vitest';
import type { PanelShell } from '@glassworks/adb';
import { RAMHELPER_OPS_SH, blankUbootEnv, buildUbootEnvImage, isGlassworksUbootEnv, mirror11Recipe } from '../src/index';
import { Mirror11AdbInstallerLink } from '../src/usb';

export const ENV_AT = 0x400000;
export const START = 4 << 20;
const enc = new TextEncoder();
export const fill = (n: number, v: number) => new Uint8Array(n).fill(v);
export const STOCK = { boot_a: fill(65536, 0xa1), boot_b: fill(65536, 0xb1), vbmeta_a: fill(4096, 0x5b), misc: new Uint8Array(4096), dtbo_a: fill(4096, 0xd1), uboot_env: blankUbootEnv() };
export const PATCHED = fill(65536, 0xee);
/** The patched image of an older Glassworks. */
export const OLDER = (() => { const b = fill(65536, 0xe0); b[0] = 0xee; return b; })();
export const GW_ENV = buildUbootEnvImage({ glassworks_frame: 'lululemon-mirror-1.1', bootcmd: 'booti' });
export const plan = { ...mirror11Recipe().backup, isPatched: async (b: Uint8Array) => b[0] === 0xee };
export const backup = (): Map<string, Uint8Array> => new Map(Object.entries({ ...STOCK, boot: STOCK.boot_a }).map(([k, v]) => [k, v.slice()]));
export const BLOCKS = ['boot_a', 'boot_b', 'vbmeta_a', 'misc', 'dtbo_a', 'mmcblk2', 'userdata'] as const;

const dirs: string[] = [];
afterEach(() => { for (const d of dirs.splice(0)) rmSync(d, { recursive: true, force: true }); });

/** A file system as this model has it: whose keys made it, and whether Glassworks is in it. Data in both halves of the first 4 KiB, as f2fs has. */
export const storage = (by: 'software' | 'hardware', app = false) => {
  const b = fill(8 << 20, 0x77);
  b.fill(0, 0, 1024);
  b.set(enc.encode(`${by}${app ? '+app' : '    '}`), 1024);
  return b;
};
/** The message Android leaves in misc when it can't open its storage. */
export const TO_RECOVERY = (() => { const m = new Uint8Array(4096); m.set(enc.encode('boot-recovery')); m.set(enc.encode('recovery\n--prompt_and_wipe_data\n'), 64); return m; })();

export type Block = (typeof BLOCKS)[number];
export type State = Map<Block, Uint8Array>;
/** What a power cut leaves of the writes nobody has flushed. */
export const KEPT = ['none', 'all', 'last', 'half of the last'] as const;
export type Kept = (typeof KEPT)[number];
/** The eMMC after that. */
export function after({ disk, open }: NonNullable<Mirror['crash']>, kept: Kept): State {
  const state: State = new Map([...disk].map(([n, b]) => [n, b.slice()]));
  open.forEach(({ name, at, data }, i) => {
    const last = i === open.length - 1;
    const n = kept === 'all' || (kept === 'last' && last) ? data.length : kept === 'half of the last' && last ? data.length >> 1 : 0;
    state.get(name)!.set(data.subarray(0, n), at);
  });
  return state;
}
export const same = (a: State, b: State) => BLOCKS.every((n) => Buffer.compare(a.get(n)!, b.get(n)!) === 0);
export type Cut = { event: number; kept: Kept } | { failRead: number };
/** What the Mirror does when it's plugged in. `launcher`: the patched Android on fresh storage, with the Mirror's own launcher and no Glassworks. */
export type Started = 'stock' | 'glassworks' | 'launcher' | 'recovery' | 'restart loop' | 'nothing';

export class Mirror {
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
    for (const n of ['boot_1', 'boot_2']) writeFileSync(k(`${n}.img`), this.bytes('boot_a'));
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
        if (cmd.includes('sizes.txt')) return { code: 0, out: (['boot_b', 'vbmeta_a', 'misc', 'dtbo_a'] as const).map((n) => `${n}=${this.bytes(n).length}`).concat(`boot=${this.bytes('boot_a').length}`).join('\n') };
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
    // a stock image doesn't start with Glassworks' environment, and half of one image over another starts with none
    if (ours && ![PATCHED, OLDER].some((x) => Buffer.compare(x, this.bytes('boot_b')) === 0)) return 'nothing';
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
