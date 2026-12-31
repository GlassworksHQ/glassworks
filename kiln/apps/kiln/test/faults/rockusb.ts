import {
  RockUsbDirectInstaller, RockUsbInstaller, RockUsbLoader, RockUsbMaskromLoader, copyAName,
  type KilnFrame, type MakeLoader, type RockUsbDirectLayout, type RockUsbLayout,
} from '@glassworks/kiln-core';
import { Opcode, type RockUsbTransport } from '@glassworks/rockusb';
import { FakeRockUsbDevice, buildGpt, buildLoaderImage, buildUbootFit } from '@glassworks/rockusb/fakes';
import { chipInfo } from '@glassworks/sonoff-nspanel-pro-gen2-installer/fakes';
import { demoBootImage } from '../../src/wizard/demo';
import type { Fixture, Panel } from './panel';
import { check, equal } from './recorder';

type Layout = RockUsbLayout | RockUsbDirectLayout;
const COPY = 8192;
type Factory = (options: { layout: Layout; isPatched: (bytes: Uint8Array) => Promise<boolean> }) => KilnFrame['recipe'];

export async function rockusb(
  frame: KilnFrame,
  opts?: { bootSectors?: number; boot?: { stock: Uint8Array; patched: Uint8Array } },
): Promise<Fixture> {
  // Frame packages expose their own scaled geometry, recipe constructor and (where needed) loader patch.
  const exports: Record<string, unknown> = await import(`../../../../../frames/${frame.id}/installer/src/index.ts`);
  const factories = [
    exports.gen2Recipe, exports.nspanelRecipe, exports.vthRecipe,
    exports.xlRecipe, exports.x1iRecipe, exports.x2iRecipe,
  ].filter((candidate): candidate is Factory => typeof candidate === 'function');
  const [factory] = factories;
  check(factory && factories.length === 1, `expected one named RockUSB recipe factory for ${frame.id}`);
  const sim = exports.SIM_LAYOUT as Layout;
  const make = exports.temporaryLoader as MakeLoader | undefined;
  const bootSectors = opts?.bootSectors ?? 132;
  const parts = Object.fromEntries(Object.entries(sim.parts).map(([n, part]) =>
    [n, { ...part, sectors: n === 'boot' ? bootSectors : 8 }]));
  const layout: Layout = { ...sim, parts };
  const stock = new Map<string, Uint8Array>();
  let copy: string | undefined, temporary: Uint8Array | undefined;
  if ('loader' in layout) {
    check(make, 'missing loader patch');
    const size = COPY;
    layout.loader = { ...layout.loader, copyBytes: size };
    parts[layout.loader.part]!.sectors = 2 * size / 512;
    copy = copyAName(layout);
    const bytes = new Uint8Array(size);
    const legacy = (await buildLoaderImage({ compact: true, size: 4096, autoLoader: true })).copy.slice(0, size);
    bytes.set(legacy);
    try { temporary = await make(bytes); }
    catch {
      bytes.fill(0);
      bytes.set((await buildUbootFit({ autoLoader: true })).fit);
      temporary = await make(bytes);
    }
    stock.set(copy, bytes);
    stock.set('copy B', bytes.slice());
  }
  for (const [name, part] of Object.entries(parts)) {
    if ('loader' in layout && name === layout.loader.part) continue;
    const size = part.sectors * 512;
    stock.set(name, name === 'boot' ? (opts?.boot?.stock.slice() ?? demoBootImage(size)) : new Uint8Array(size).fill(name.length));
  }
  const boot = stock.get('boot')!;
  const patched = opts?.boot?.patched.slice() ?? (() => {
    const p = boot.slice();
    // Undo compares the boot header, kernel and DTB: like the real patch, change only the image id and the ramdisk.
    p[576] = 42;
    p.fill(42, 4096);
    return p;
  })();
  const gpt = buildGpt(Object.entries(parts).map(([name, part]) => ({ name, ...part })));
  const recipe = () => ({
    ...factory({ layout, isPatched: async b => !equal(b, boot) }),
    patchBoot: async () => patched.slice(),
  });
  check(recipe().backup.db === frame.recipe.backup.db, 'wrong recipe');
  return {
    recipe, stock, patched, copy,
    connect(p) {
      const fake = new FakeRockUsbDevice({
        gpt, chipInfo: chipInfo(layout.chips[0]!), copySectors: COPY / 512,
        bootCopyA: async bytes => ({
          copy: temporary && (equal(bytes, temporary) || equal(bytes, stock.get(copy!)!)) ? 'copyA' : 'copyB',
          unlocked: !!temporary && equal(bytes, temporary),
        }),
      });
      const regions = [...stock].map(([name, bytes]) => {
        const lba = name === copy || name === 'copy B'
          ? parts[(layout as RockUsbLayout).loader.part]!.startLba + (name === copy ? 0 : COPY / 512)
          : parts[name]!.startLba;
        fake.writeSectors(lba, p.bytes(name));
        return { name, lba, sectors: bytes.length / 512 };
      });
      const wire = transport(p, fake, regions);
      if ('loader' in layout) return {
        loader: new RockUsbLoader(wire),
        installer: () => RockUsbInstaller.open(wire, layout, make!),
      };
      return {
        loader: new RockUsbMaskromLoader({ ...wire, isMaskrom: true }, async () => {}),
        installer: () => RockUsbDirectInstaller.open(wire, layout),
      };
    },
  };
}

function transport(p: Panel, fake: FakeRockUsbDevice, regions: { name: string; lba: number; sectors: number }[]): RockUsbTransport {
  let write: { name: string; lba: number; offset: number } | undefined;
  let read: { name: string; lba: number; offset: number } | undefined;
  const back = new Map<string, Uint8Array>();
  return {
    close: async () => {},
    controlOut: async (_, index, bytes) => p.rec.command(`RAM ${index} (${bytes.length})`, async () => {}, async () => {}),
    async bulkOut(bytes) {
      if (write) {
        const { name, lba, offset } = write;
        write = undefined;
        const send = async (half: boolean) => {
          const data = fake.rawSectors(lba, bytes.length / 512);
          data.set(half ? bytes.subarray(0, bytes.length >>> 1) : bytes);
          await fake.bulkOut(data);
          p.write(name, bytes, half, offset);
          back.delete(name);
        };
        return p.rec.command(`write ${name} +${offset}`, () => send(false), () => send(true));
      }
      const opcode = bytes[15]!;
      const lba = new DataView(bytes.buffer, bytes.byteOffset).getUint32(17);
      const region = regions.find(r => r.lba <= lba && lba < r.lba + r.sectors);
      const range = region && { name: region.name, offset: (lba - region.lba) * 512, lba };
      const op = Object.keys(Opcode).find(k => Opcode[k as keyof typeof Opcode] === opcode);
      await p.rec.command(`${op} ${region?.name ?? ''} @${lba}`, async () => {
        await fake.bulkOut(bytes);
        if (opcode === Opcode.WriteLba) {
          check(range, 'write outside fixture');
          write = range;
        }
        if (opcode === Opcode.ReadLba) read = range;
        if (opcode === Opcode.ResetDevice) {
          if (bytes[16] === 6) fake.unlocked = true; // direct stock Loader
          if (fake.unlocked) {
            p.rec.require(!p.pending.size, 'loader reset before read-back');
            p.disk.mode = 'loader';
          } else p.restart();
        }
      });
    },
    async bulkIn(n) {
      const data = await fake.bulkIn(n);
      if (read) {
        const { name, offset } = read;
        read = undefined;
        if (p.pending.has(name)) {
          const got = back.get(name) ?? new Uint8Array(p.bytes(name).length);
          got.set(data, offset);
          back.set(name, got);
          // The loader is verified one changed run at a time, then as a whole.
          p.read(name, got);
        }
      }
      return data;
    },
  };
}
