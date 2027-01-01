// Test images in the S1's own formats, built here so no Aqara bytes are needed.
import { appIsOn } from '@glassworks/app-adb/fakes';
import type { PanelShell } from '@glassworks/adb';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';

export const REPO = join(__dirname, '../../../..');

/** Our shipped splash (branding/glass-tile/bootlogo.bmp). */
export const ourBootlogo = () => new Uint8Array(readFileSync(join(REPO, 'branding/glass-tile/bootlogo.bmp')));

/** A BMP of the same size and header as ours with one pixel changed: a splash that isn't ours. */
export function otherBootlogo(): Uint8Array {
  const b = ourBootlogo();
  b[54 + 1000]! ^= 0xff;
  return b;
}

/**
 * A FAT16 boot-resource like the S1's `bootloader` partition: another file in the first cluster,
 * then `bmp` as BOOTLOGO.BMP in clusters laid out backwards, so a reader must follow the FAT chain.
 */
export function bootResource(bmp: Uint8Array): Uint8Array {
  const bps = 512, spc = 4, csize = bps * spc, reserved = 4, nfats = 2, nroot = 512;
  const n = Math.ceil(bmp.length / csize), total = n + 1;
  const spf = Math.ceil(((total + 2) * 2) / bps);
  const root = (reserved + nfats * spf) * bps, data = root + nroot * 32, fat = reserved * bps;
  const img = new Uint8Array(data + total * csize);
  const dv = new DataView(img.buffer);
  dv.setUint16(11, bps, true); img[13] = spc; dv.setUint16(14, reserved, true);
  img[16] = nfats; dv.setUint16(17, nroot, true); img[21] = 0xf8; dv.setUint16(22, spf, true);
  img.set(new TextEncoder().encode('FAT16   '), 54);
  const entry = (i: number, name: string, first: number, size: number) => {
    const e = root + i * 32;
    img.set(new TextEncoder().encode(name), e);
    img[e + 11] = 0x20;
    dv.setUint16(e + 26, first, true);
    dv.setUint32(e + 28, size, true);
  };
  entry(0, 'BAT     BMP', 2, 16);
  dv.setUint16(fat + 2 * 2, 0xffff, true);
  const clusters = Array.from({ length: n }, (_, i) => total + 1 - i);
  clusters.forEach((c, i) => {
    dv.setUint16(fat + 2 * c, clusters[i + 1] ?? 0xffff, true);
    img.set(bmp.subarray(i * csize, (i + 1) * csize), data + (c - 2) * csize);
  });
  entry(1, 'BOOTLOGOBMP', clusters[0]!, bmp.length);
  return img;
}

export class FakePanel implements PanelShell {
  cmds: string[] = [];
  pushed = new Map<string, Uint8Array>();
  disabled = new Set<string>(['com.aqara.inhome.vassistant']); // 4.5.80 ships it disabled (state 2)
  fail = new Set<string>();
  async run(cmd: string) {
    this.cmds.push(cmd);
    if ([...this.fail].some((f) => cmd.startsWith(f))) return { out: 'Error', code: 1 };
    if (cmd === 'getprop ro.product.model') return { out: 'Aqara S1 Plus\n', code: 0 };
    if (cmd === 'getprop ro.build.version.sdk') return { out: '29\n', code: 0 };
    if (cmd.startsWith('pm install')) return { out: 'Success\n', code: 0 };
    const on = appIsOn(cmd, 'sh.edm.s1kiosk');
    if (on) return on;
    if (cmd.startsWith('pm list packages -d ')) {
      const p = cmd.slice(20);
      return { out: this.disabled.has(p) ? `package:${p}\n` : '', code: 0 };
    }
    if (cmd === 'ime list -a -s') return { out: 'com.baidu.input_auto/.ImeService\nrkr.simplekeyboard.inputmethod/.latin.LatinIME\n', code: 0 };
    if (cmd.startsWith('ip -4')) return { out: '', code: 1 }; // no wlan0 on a fresh panel
    return { out: '', code: 0 };
  }
  async push(path: string, data: Uint8Array) { this.pushed.set(path, data); this.cmds.push(`push ${path}`); }
}

/** A panel with Glassworks installed as HOME and device admin (the app drops admin a moment after asked). */
export class UndoPanel implements PanelShell {
  cmds: string[] = [];
  adminPolls = 0;
  adminRemoveAsked = false;
  home = 'sh.edm.s1kiosk/.MainActivity';
  uninstallWorks = true;
  homeFollows = true;
  async run(cmd: string) {
    this.cmds.push(cmd);
    if (cmd === 'getprop sys.boot_completed') return { out: '1\n', code: 0 };
    if (cmd.includes('--ez remove_admin true')) { this.adminRemoveAsked = true; return { out: '', code: 0 }; }
    if (cmd === 'dumpsys device_policy') {
      const active = !this.adminRemoveAsked || ++this.adminPolls < 3;
      return { out: active ? 'Admin sh.edm.s1kiosk/.AdminReceiver\n' : 'no admins\n', code: 0 };
    }
    if (cmd.startsWith('cmd package set-home-activity com.aqara') && this.homeFollows) this.home = 'com.aqara.inhome.launcher/.MainActivity';
    if (cmd === 'pm uninstall sh.edm.s1kiosk') return this.uninstallWorks && this.adminPolls >= 3 ? { out: 'Success\n', code: 0 } : { out: 'Failure [DELETE_FAILED_DEVICE_POLICY_MANAGER]\n', code: 1 };
    if (cmd === 'pm list packages rkr.simplekeyboard.inputmethod') return { out: 'package:rkr.simplekeyboard.inputmethod\n', code: 0 };
    if (cmd.startsWith('cmd package resolve-activity')) return { out: `priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=true\n${this.home}\n`, code: 0 };
    return { out: '', code: 0 };
  }
  async push() {}
}
