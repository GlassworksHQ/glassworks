import { Fastboot } from '@glassworks/fastboot';
import { FelDevice } from '@glassworks/fel';
import { FakeBrom, FakeUboot, makeSpl, u32 } from '@glassworks/fel/fakes';
import type { KilnFrame } from '@glassworks/kiln-core';
import { bootResource, otherBootlogo, ourBootlogo } from '../../../../../frames/aqara-s1-plus/installer/test/fakes';
import { demoBootImage } from '../../src/wizard/demo';
import type { Fixture, Panel } from './panel';
import { check, equal } from './recorder';

function loader(p: Panel) {
  const rom = new FakeBrom();
  const out = rom.out.bind(rom);
  let payload = false;
  rom.out = async bytes => {
    if (bytes.length === 32 && u32(bytes, 0) === 0x43555741) return out(bytes);
    if (payload) {
      payload = false;
      return p.rec.command('FEL RAM chunk', () => out(bytes), () => out(bytes.slice(0, bytes.length >>> 1)));
    }
    if (bytes.length !== 16) return out(bytes); // AWUC framing
    const code = u32(bytes, 0);
    payload = code === 0x101;
    const name = new Map([[1, 'version'], [0x101, 'write'], [0x102, 'exec'], [0x103, 'read']]).get(code);
    return p.rec.command(`FEL ${name} @${u32(bytes, 4)}`, async () => {
      await out(bytes);
      if (rom.resetEntry) p.disk.mode = 'loader';
    });
  };
  return new FelDevice(rom);
}

function installer(p: Panel) {
  check(p.disk.mode === 'loader', 'RAM bootloader gone');
  const u = new FakeUboot([...p.disk.parts]);
  u.parts.set('super', { size: 0x60000000, start: 0x100000 });
  const out = u.out.bind(u);
  let download = 0, read = '';
  u.out = async bytes => {
    if (download) {
      download -= bytes.length;
      return p.rec.command('fastboot download chunk', () => out(bytes), () => out(bytes.slice(0, bytes.length >>> 1)));
    }
    const cmd = new TextDecoder().decode(bytes);
    if (cmd.startsWith('flash:')) {
      const part = cmd.slice(6);
      return p.rec.command(cmd, async () => {
        await out(bytes);
        p.write(part, u.buf, false);
      }, async () => p.write(part, u.buf, true));
    }
    return p.rec.command(cmd === 'upload' ? `upload ${read}` : cmd, async () => {
      await out(bytes);
      if (cmd.startsWith('download:')) download = parseInt(cmd.slice(9), 16);
      if (cmd.startsWith('oem run:part start')) read = cmd.split(' ').at(-2)!;
      if (cmd === 'upload') p.read(read, u.buf);
      if (cmd === 'reboot') p.restart();
    });
  };
  return new Fastboot(u);
}

export function fastboot(frame: KilnFrame): Fixture {
  const stock = new Map<string, Uint8Array>(frame.recipe.backup.parts.map(n => [n, new Uint8Array(4096)]));
  const boot = demoBootImage(16 * 1024);
  stock.set('boot', boot);
  stock.get('vbmeta')!.set(new TextEncoder().encode('AVB0'));
  // Keep the actual FAT chain and BMP headers with a small synthetic payload.
  const logo = ourBootlogo().slice(0, 4096);
  stock.set('bootloader', bootResource(otherBootlogo().slice(0, logo.length)));
  stock.get('misc')!.fill(17, 2048);
  const patched = boot.slice();
  // like the real patch, change only the image id and the ramdisk: Undo's comparison leaves both out
  patched[576] = 42;
  patched.fill(42, 4096);
  const spl = makeSpl(4096);
  return {
    stock, patched,
    asset: n => n === 'bootlogo' ? logo : n === 'uboot-spl' ? spl : new Uint8Array(4096),
    recipe: () => ({
      ...frame.recipe,
      backup: { ...frame.recipe.backup, isPatched: async b => !equal(b, boot) },
      patchBoot: async () => patched.slice(),
      // Report full geometry for the product gate, then transfer only fixture bytes.
      checkLayout: link => frame.recipe.checkLayout({
        ...link, getvar: n => link.getvar(n),
        partitionSize: async n => {
          await link.partitionSize(n);
          return n === 'super' ? 0x60000000 : 0x2000000;
        },
      }),
    }),
    connect(p) {
      return { loader: loader(p), installer: async () => installer(p) };
    },
  };
}
