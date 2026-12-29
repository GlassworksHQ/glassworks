import { afterEach, expect, it, vi } from 'vitest';
import { backupFile, webUsbDevices, type BackupFile, type KilnFrame } from '@glassworks/kiln-core';
import { RockUsbDevice, WebUsbRockUsb } from '@glassworks/rockusb';
import { GEN2_LAYOUT } from '@glassworks/sonoff-nspanel-pro-gen2-installer';
import { kilnFrame as gen2 } from '@glassworks/sonoff-nspanel-pro-gen2-installer/kiln';
import { fakeGen2, gptFor } from '@glassworks/sonoff-nspanel-pro-gen2-installer/fakes';
import { kilnFrame as x1i } from '@glassworks/shelly-wall-display-x1i-installer/kiln';
import { kilnFrame as x2i } from '@glassworks/shelly-wall-display-x2i-installer/kiln';
import { Session } from '../src/wizard/session';

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

// All three present the same USB vendor, chip, boot and loader geometry. Use the full
// measured GPT ranges, with the small fake's storage behind the shared loader LBAs.
const table = (mib: number) => gptFor(GEN2_LAYOUT, { stback: { startLba: 0x1d8800, sectors: mib * 2048 } });

async function connect(frame: KilnFrame, mib: number, undo?: 'legacy' | number) {
  vi.spyOn(console, 'error').mockImplementation(() => {});
  const x = await fakeGen2({ gpt: table(mib) });
  if (undo) {
    // The previous attempt stopped during the temporary loader write.
    const first = x.temporary.findIndex((b, i) => b !== x.stock[i]);
    const partial = x.stock.slice();
    partial[first] = x.temporary[first]!;
    await new RockUsbDevice(x.device).writeLba(0x4000, partial);
  }
  const pick = vi.fn(async () => ({ vendorId: 0x2207 }));
  vi.stubGlobal('navigator', { usb: { requestDevice: pick } });
  vi.spyOn(WebUsbRockUsb, 'open').mockResolvedValue(x.device as never);
  // Stop at the very first USB write. A later logo check can't protect Copy A.
  const write = vi.spyOn(RockUsbDevice.prototype, 'writeLba').mockRejectedValue(new Error('link lost'));
  let saved: BackupFile[] = [];
  if (undo) {
    saved = [await backupFile('boot', x.boot), await backupFile('uboot_a', x.stock)];
    if (undo !== 'legacy') saved.push(await backupFile('gpt', table(undo)));
  }
  const original = {
    id: frame.recipe.backup.idPrefix + '-20261201-090000', created: '', bootWasPatched: false,
    files: saved.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })),
  };
  const session = new Session({
    frame, recipe: frame.recipe, requestFel: () => frame.usb!.requestLoader(), devices: webUsbDevices(frame.usb),
    asset: async () => new Uint8Array(1), hasAsset: async () => false,
    backups: { original: async () => original, save: async (_, files) => { saved = files; }, files: async () => saved },
    loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
  });
  if (undo) {
    await session.openUndo();
    await session.undoContinue();
    await session.undoSkipRemove();
    expect(session.store.state.screen).toBe('connect');
  }
  await session.connectFel();
  expect(pick).toHaveBeenCalledWith({ filters: [{ vendorId: 0x2207 }] });
  return { write, failure: session.store.state.failure, log: session.store.state.log.join('\n') };
}

it.each([{ frame: gen2, mib: 128 }, { frame: x1i, mib: 1500 }, { frame: x2i, mib: 1500 }])('$frame.id refuses the other layout before writing Copy A', async ({ frame, mib }) => {
  const { write, failure } = await connect(frame, mib);
  expect(write.mock.calls.length).toBe(0);
  expect(failure?.raw).toContain('stback');
});

it.each([{ frame: gen2, mib: 1500 }, { frame: x1i, mib: 128 }, { frame: x2i, mib: 128 }])('$frame.id admits its own layout', async ({ frame, mib }) => {
  expect((await connect(frame, mib)).write).toHaveBeenCalled();
});

it.each([128, 'legacy'] as const)('allows a pre-fix wrong-route Undo with matching or missing backup GPT (%s)', async (undo) => {
  const { write, log } = await connect(gen2, 128, undo);
  expect(write).toHaveBeenCalled();
  if (undo === 'legacy') expect(log).toContain('no stback layout');
});

it('refuses Undo when the backup GPT positively identifies the other layout', async () => {
  const { write, failure } = await connect(gen2, 128, 1500);
  expect(write.mock.calls.length).toBe(0);
  expect(failure?.raw).toContain('stback');
});
