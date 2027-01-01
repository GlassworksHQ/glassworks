// @vitest-environment jsdom
// Reading guide (#5432): every frame in ENGINE renders its real steps and illustrations without WebUSB
// (or without Web Serial when the current route needs it), never shows fake buttons/telemetry/bench
// announcements, adapts phrasing across all 9 languages on handhelds, and leaves capable browsers untouched.
import { ENGINE, INSTALLERS } from '@glassworks/frames/catalog';
import { KILN } from '@glassworks/frames/kiln';
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';

let mockPathname = '/';
vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));
vi.mock('next/navigation', () => ({
  usePathname: () => mockPathname,
  useRouter: () => ({ replace() {}, push() {} }),
}));

import { encodeQr } from '../src/components/QrCode';
import { DeviceReadingGuide, forReader, UsbReadingGuide, WizardReadingGuide } from '../src/components/ReadingGuide';
import { Shell } from '../src/components/Shell';
import { detectInstallSupport, frameNeedsSerial, resetInstallerOpened } from '../src/components/browserSupport';
import { DevicePage } from '../src/device/DevicePage';
import { UsbPage } from '../src/device/UsbPage';
import { I18nProvider } from '../src/i18n/I18n';
import { loadKiln } from '../src/i18n/kiln';
import { loadSetup } from '../src/i18n/setup';
import { progress, useBench, watchProgress } from '../src/report/progress';
import { FrameWizard } from '../src/wizard/FrameWizard';
import { registry } from '../src/wizard/registry';
import { fromHash } from '../src/wizard/routes';
import { canProveOriginal } from '../src/wizard/truth';
import { mirrorEntry, mirrorFrame, MIRROR_BASE } from './mirror-frame';
import { demoFrame as s1Demo, frame as s1Frame } from './s1-frame';

const setUsb = (on: boolean) => {
  if (on) Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  else delete (navigator as { usb?: unknown }).usb;
};

const setSerial = (on: boolean) => {
  if (on) Object.defineProperty(navigator, 'serial', { configurable: true, value: {} });
  else delete (navigator as { serial?: unknown }).serial;
};

/** Emulate viewport width + coarse pointer for `matchMedia` queries. */
const setViewport = ({ width, coarse = false }: { width: number; coarse?: boolean }) => {
  window.matchMedia = ((q: string) => {
    const maxMatch = /max-width:\s*(\d+)px/.exec(q);
    const widthOk = maxMatch ? width <= Number(maxMatch[1]) : true;
    const coarseOk = q.includes('pointer: coarse') ? coarse : true;
    const hoverOk = q.includes('hover: none') ? coarse : true;
    const reducedOk = q.includes('prefers-reduced-motion') ? false : true;
    return {
      matches: widthOk && coarseOk && hoverOk && reducedOk,
      media: q,
      addEventListener() {},
      removeEventListener() {},
    };
  }) as never;
};

// ---- Pure ISO/IEC 18004 QR decoder (verifies format bits, unmasking, RS syndrome = 0, byte payload) ----
const QR_VERSIONS = [
  { version: 1, size: 21, totalData: 19, blocks: 1, ecPerBlock: 7 },
  { version: 2, size: 25, totalData: 34, blocks: 1, ecPerBlock: 10, align: 18 },
  { version: 3, size: 29, totalData: 55, blocks: 1, ecPerBlock: 15, align: 22 },
  { version: 4, size: 33, totalData: 80, blocks: 1, ecPerBlock: 20, align: 26 },
  { version: 5, size: 37, totalData: 108, blocks: 1, ecPerBlock: 26, align: 30 },
  { version: 6, size: 41, totalData: 136, blocks: 2, ecPerBlock: 18, align: 34 },
] as const;

const GF_EXP = new Uint8Array(512);
const GF_LOG = new Uint8Array(256);
{
  let x = 1;
  for (let i = 0; i < 255; i++) {
    GF_EXP[i] = x;
    GF_LOG[x] = i;
    x <<= 1;
    if (x & 0x100) x ^= 0x11d;
  }
  for (let i = 255; i < 512; i++) GF_EXP[i] = GF_EXP[i - 255]!;
}
const gfMul = (a: number, b: number) => (a === 0 || b === 0 ? 0 : GF_EXP[GF_LOG[a]! + GF_LOG[b]!]!);

function maskBit(mask: number, r: number, c: number): boolean {
  switch (mask) {
    case 0: return (r + c) % 2 === 0;
    case 1: return r % 2 === 0;
    case 2: return c % 3 === 0;
    case 3: return (r + c) % 3 === 0;
    case 4: return (Math.floor(r / 2) + Math.floor(c / 3)) % 2 === 0;
    case 5: return ((r * c) % 2) + ((r * c) % 3) === 0;
    case 6: return (((r * c) % 2) + ((r * c) % 3)) % 2 === 0;
    default: return (((r + c) % 2) + ((r * c) % 3)) % 2 === 0;
  }
}

function decodeQr(qr: { size: number; modules: Uint8Array }): string {
  const spec = QR_VERSIONS.find((v) => v.size === qr.size);
  if (!spec) throw new Error(`Unsupported QR size ${qr.size}`);
  const { size, modules } = qr;
  const at = (r: number, c: number) => modules[r * size + c]!;

  // Read both 15-bit format strips and verify they match
  const tlCoords: readonly [number, number][] = [
    [8, 0], [8, 1], [8, 2], [8, 3], [8, 4], [8, 5], [8, 7], [8, 8],
    [7, 8], [5, 8], [4, 8], [3, 8], [2, 8], [1, 8], [0, 8],
  ];
  let fmt1 = 0;
  for (const [r, c] of tlCoords) fmt1 = (fmt1 << 1) | at(r, c);
  let fmt2 = 0;
  for (let i = 0; i < 7; i++) fmt2 = (fmt2 << 1) | at(size - 1 - i, 8);
  for (let i = 0; i < 8; i++) fmt2 = (fmt2 << 1) | at(8, size - 8 + i);
  expect(fmt1).toBe(fmt2);

  const unmaskedFmt = fmt1 ^ 0x5412;
  const ecLevel = (unmaskedFmt >> 13) & 0b11;
  const mask = (unmaskedFmt >> 10) & 0b111;
  expect(ecLevel).toBe(0b01); // Level L

  // Mark function modules (finders, timing, alignment, format, dark module)
  const fixed = new Uint8Array(size * size);
  const mark = (r: number, c: number) => {
    if (r >= 0 && c >= 0 && r < size && c < size) fixed[r * size + c] = 1;
  };
  for (const [tr, tc] of [[0, 0], [0, size - 7], [size - 7, 0]] as const) {
    for (let dr = -1; dr <= 7; dr++) for (let dc = -1; dc <= 7; dc++) mark(tr + dr, tc + dc);
  }
  if ('align' in spec) {
    for (let dr = -2; dr <= 2; dr++) for (let dc = -2; dc <= 2; dc++) mark(spec.align + dr, spec.align + dc);
  }
  for (let i = 0; i < size; i++) { mark(6, i); mark(i, 6); }
  for (let i = 0; i < 9; i++) { mark(8, i); mark(i, 8); }
  for (let i = size - 8; i < size; i++) { mark(8, i); mark(i, 8); }
  mark(size - 8, 8);

  // Extract raw bits in zigzag order and unmask
  const bits: number[] = [];
  let upward = true;
  for (let col = size - 1; col > 0; col -= 2) {
    if (col === 6) col--;
    for (let step = 0; step < size; step++) {
      const r = upward ? size - 1 - step : step;
      for (let dc = 0; dc < 2; dc++) {
        const c = col - dc;
        if (fixed[r * size + c]) continue;
        bits.push(at(r, c) ^ (maskBit(mask, r, c) ? 1 : 0));
      }
    }
    upward = !upward;
  }

  const totalCodewords = spec.totalData + spec.blocks * spec.ecPerBlock;
  const codewords = new Uint8Array(totalCodewords);
  for (let i = 0; i < totalCodewords; i++) {
    let b = 0;
    for (let j = 0; j < 8; j++) b = (b << 1) | bits[i * 8 + j]!;
    codewords[i] = b;
  }

  // De-interleave blocks and verify Reed-Solomon syndromes are all 0
  const blockLen = spec.totalData / spec.blocks;
  const dataBytes: number[] = [];
  for (let b = 0; b < spec.blocks; b++) {
    const block = new Uint8Array(blockLen + spec.ecPerBlock);
    for (let i = 0; i < blockLen; i++) {
      const val = codewords[i * spec.blocks + b]!;
      block[i] = val;
      dataBytes.push(val);
    }
    for (let i = 0; i < spec.ecPerBlock; i++) {
      block[blockLen + i] = codewords[spec.totalData + i * spec.blocks + b]!;
    }
    // Evaluate polynomial at alpha^0 .. alpha^(ecPerBlock-1)
    for (let s = 0; s < spec.ecPerBlock; s++) {
      const root = GF_EXP[s]!;
      let acc = 0;
      for (let i = 0; i < block.length; i++) acc = gfMul(acc, root) ^ block[i]!;
      expect(acc).toBe(0);
    }
  }

  // Parse byte-mode stream
  const dataBits: number[] = [];
  for (const byte of dataBytes) for (let i = 7; i >= 0; i--) dataBits.push((byte >> i) & 1);
  let pos = 0;
  const read = (n: number) => {
    let v = 0;
    for (let i = 0; i < n; i++) v = (v << 1) | dataBits[pos++]!;
    return v;
  };
  expect(read(4)).toBe(0b0100); // Byte mode
  const len = read(8);
  const out = new Uint8Array(len);
  for (let i = 0; i < len; i++) out[i] = read(8);
  return new TextDecoder().decode(out);
}

beforeAll(() => {
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
  vi.spyOn(console, 'error').mockImplementation(() => {});
});

beforeEach(() => {
  mockPathname = '/';
  resetInstallerOpened();
  setViewport({ width: 1280, coarse: false });
  setUsb(false);
  setSerial(false);
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  vi.stubGlobal('fetch', vi.fn(async () => Response.json({ release: null })));
});

afterEach(() => {
  cleanup();
  registry.clear();
  resetInstallerOpened();
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
  history.replaceState(null, '', '/');
});

function assertNoForbiddenControls(container: HTMLElement) {
  expect(container.querySelectorAll('input[type="file"]').length).toBe(0);
  expect(container.querySelectorAll('button:disabled').length).toBe(0);
  const text = container.textContent ?? '';
  expect(text).not.toMatch(/anonymous install|install counts|ADB key/i);
  expect(text).not.toMatch(/\bConnected\b/);
  expect(progress()?.snapshot.frame).not.toBe('aqara-s1-plus');
}

function assertSafeIds(container: HTMLElement) {
  const sections = [...container.querySelectorAll('article section[id]')];
  expect(sections.length).toBeGreaterThan(0);
  for (const s of sections) {
    expect(s.id).toMatch(/^guide-/);
    expect(fromHash(`#${s.id}`)).toBeUndefined();
  }
}

/** Verify no pre-USB step tells a reader without Kiln to click Connect / Restart into Loader / rely on Kiln sending Enter. */
function assertNoPreUsbKilnButtons(container: HTMLElement) {
  const preBlocks = [...container.querySelectorAll('[data-steps="pre-usb"]')];
  for (const block of preBlocks) {
    const text = block.textContent ?? '';
    expect(text).not.toMatch(/\b(Click Connect|Connect below|Click Restart into Loader|Kiln sends)\b/i);
  }
}

describe('reading guide covers every frame in ENGINE', () => {
  it.each(ENGINE)('%s: install guide has real steps, safe IDs, no pre-USB fake buttons, and honest copy', async (id) => {
    const entry = await KILN[id]!();
    const inst = INSTALLERS[id]!;
    mockPathname = inst.route;
    history.replaceState(null, '', inst.route);

    const view = entry.kind === 'device'
      ? render(<DeviceReadingGuide frame={entry.frame} base={inst.route} pathname={inst.route} />)
      : entry.kind === 'usb'
        ? render(<UsbReadingGuide dev={entry.frame} base={inst.route} pathname={inst.route} />)
        : render(<WizardReadingGuide frame={entry.frame} base={inst.route} pathname={inst.route} />);

    expect(screen.getByRole('heading', { level: 1 }).textContent?.trim().length).toBeGreaterThan(5);
    expect(screen.getAllByText(/Chrome or Edge/i).length).toBeGreaterThan(0);
    expect(screen.getByText(/USB connection starts here/i)).toBeTruthy();

    assertSafeIds(view.container);
    assertNoPreUsbKilnButtons(view.container);

    if (entry.kind === 'usb') {
      expect(view.container.querySelector('.usb-guide svg')).toBeTruthy();
      expect(view.container.querySelector('.tab .dlg')).toBeTruthy();
      expect(screen.getByRole('heading', { name: /Turn on USB debugging/i })).toBeTruthy();
      // Item 1: never claim the user can uninstall from Android Settings
      expect(view.container.textContent).not.toMatch(/uninstall.*Android Settings|Android Settings.*uninstall/i);
      // Item 7: USB handoff appears BEFORE "Tap Allow"
      const usbBox = view.container.querySelector('[data-handoff="usb"]')!;
      const allowSection = view.container.querySelector('#guide-allow')!;
      expect(usbBox.compareDocumentPosition(allowSection) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
      // Item 9: Android guides include Set up
      expect(view.container.querySelector('#guide-setup')).toBeTruthy();
      // Item 10: screen-lock note is conditional, never claiming a detected lock
      expect(view.container.textContent).not.toMatch(/This (Fire )?(tablet|calendar) has a (PIN|lock screen)/i);
      if (entry.frame.onDevice) {
        expect(screen.getAllByRole('link', { name: /Install from the tablet/i }).length).toBeGreaterThan(0);
      }
    } else if (entry.kind === 'device') {
      expect(view.container.querySelectorAll('.isteps li').length).toBeGreaterThanOrEqual(4);
      expect(view.container.querySelector('svg')).toBeTruthy();
      const inPlaceTab = screen.getByRole('tab', { name: /On its own system/i });
      const imageTab = screen.getByRole('tab', { name: /A whole new system/i });
      expect(inPlaceTab).toBeTruthy();
      expect(imageTab).toBeTruthy();
      // Item 7: neither tab contains "Click Connect now" or "click Connect, and pick it"
      expect(view.container.textContent).not.toMatch(/Click Connect now|click Connect, and pick it/i);
      fireEvent.click(imageTab);
      expect(view.container.textContent).not.toMatch(/Click Connect now|click Connect, and pick it/i);
    } else {
      const expectedSteps = entry.frame.recoveryMethods?.[0]?.steps ?? entry.frame.recoverySteps ?? [];
      expect(expectedSteps.length).toBeGreaterThan(0);
      expect(view.container.querySelectorAll('.isteps li').length).toBe(expectedSteps.length);
      expect(screen.getByRole('button', { name: /Show me a photo/i })).toBeTruthy();
      // Item 6: loader-writing frames must NEVER say "Nothing changes until your backup is saved"
      if (entry.frame.recipe.fel.writes) {
        expect(view.container.textContent).not.toMatch(/Nothing changes until your backup is saved/i);
      }
      // Safety: any mains warning must be visible (not folded) BEFORE the first USB handoff on Install
      if (entry.frame.recoveryNote && /mains/i.test(`${entry.frame.recoveryNote.title} ${entry.frame.recoveryNote.body}`)) {
        const noteEl = [...view.container.querySelectorAll('[role="note"]')].find((el) => /mains/i.test(el.textContent ?? ''));
        const usbBox = view.container.querySelector('[data-handoff="usb"]')!;
        expect(noteEl, `${id} install mains warning`).toBeTruthy();
        expect(noteEl!.closest('[hidden]')).toBeNull();
        expect(noteEl!.compareDocumentPosition(usbBox) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
      }
      // Check every recovery method tab too
      if (entry.frame.recoveryMethods && entry.frame.recoveryMethods.length > 1) {
        for (const m of entry.frame.recoveryMethods) {
          fireEvent.click(screen.getByRole('tab', { name: m.title }));
          expect(view.container.querySelectorAll('.isteps li').length).toBe(m.steps.length);
          assertNoPreUsbKilnButtons(view.container);
        }
      }
    }

    assertNoForbiddenControls(view.container);
  });

  const undoFrames = ENGINE.filter((id) => {
    const inst = INSTALLERS[id]!;
    return inst.wayBack?.how === 'restore-backup' || Object.values(inst.flows ?? {}).some((f) => f.wayBack?.how === 'restore-blocks');
  });

  it.each(undoFrames)('%s: undo guide has truthful heading, banner, skip consequence, and auto-recovery priority', async (id) => {
    const entry = await KILN[id]!();
    const inst = INSTALLERS[id]!;
    mockPathname = `${inst.route}/undo`;
    history.replaceState(null, '', `${inst.route}/undo`);

    const view = entry.kind === 'device'
      ? render(<DeviceReadingGuide frame={entry.frame} base={inst.route} pathname={`${inst.route}/undo`} undo />)
      : entry.kind === 'wizard'
        ? render(<WizardReadingGuide frame={entry.frame} base={inst.route} pathname={`${inst.route}/undo`} undo />)
        : null;

    expect(view).not.toBeNull();
    assertSafeIds(view!.container);
    // Item 10: Undo banner says "Undo runs in Chrome or Edge", not "Install runs"
    expect(screen.getByText(/Undo runs in Chrome or Edge/i)).toBeTruthy();
    expect(screen.queryByText(/Install runs in Chrome or Edge/i)).toBeNull();

    if (entry.kind === 'device') {
      // Item 3: Mirror Undo leads with "Restart over USB" and folds the 18-screw manual fastboot steps
      expect(screen.getByText(/Restart over USB/i)).toBeTruthy();
      expect(view!.container.querySelectorAll('.isteps li').length).toBe(0);
      fireEvent.click(screen.getByRole('button', { name: /Use buttons instead/i }));
      expect(view!.container.querySelectorAll('.isteps li').length).toBeGreaterThanOrEqual(4);
      // Re-check #5: Original Mirror Undo exposes Windows / Linux driver tips
      if (entry.frame.drivers) {
        const driverToggle = screen.getByRole('button', { name: /USB cable & Windows \/ Linux driver tips/i });
        fireEvent.click(driverToggle);
        expect(view!.container.textContent).toContain('18d1:d00d');
      }
    } else if (entry.kind === 'wizard') {
      const proveOrig = canProveOriginal(entry.frame);
      const skipsRemove = Boolean(entry.frame.recipe.backup.erasesStorage);
      // Item 10: neutral Undo title when frame cannot prove original software (Mirror 1.1)
      expect(screen.getByRole('heading', { level: 1 }).textContent).toBe(
        proveOrig ? 'Put your original software back' : 'Go back to your saved backup',
      );
      // Re-check #1: "USB connection starts here" is in Step 2 (Remove Glassworks when present, else Recovery)
      const usbBox = view!.container.querySelector('[data-handoff="usb"]')!;
      expect(usbBox).toBeTruthy();
      expect(usbBox.closest(skipsRemove ? '#guide-recovery' : '#guide-remove')).toBeTruthy();

      // Safety must-fix: any mains warning must be visible (never folded) BEFORE the first USB handoff on Undo
      if (entry.frame.recoveryNote && /mains/i.test(`${entry.frame.recoveryNote.title} ${entry.frame.recoveryNote.body}`)) {
        const noteEl = [...view!.container.querySelectorAll('[role="note"]')].find((el) => /mains/i.test(el.textContent ?? ''));
        expect(noteEl, `${id} undo mains warning`).toBeTruthy();
        expect(noteEl!.closest('[hidden]')).toBeNull();
        expect(noteEl!.compareDocumentPosition(usbBox) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
      }
      // Safety must-fix: internal-USB panels show how to open the cover (+ plug in USB) BEFORE USB handoff in step 2
      if (!skipsRemove && entry.frame.usbAccessSteps) {
        const accessSteps = [...view!.container.querySelectorAll('#guide-remove [data-steps="pre-usb"] .isteps li')];
        const expectedCount = entry.frame.usbAccessSteps + (entry.frame.usbConnectStep ? 1 : 0);
        expect(accessSteps.length).toBe(expectedCount);
        expect(accessSteps[0]!.compareDocumentPosition(usbBox) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
        // Last access step before picking the ADB device must plug in the USB cable (and wait to start when needed)
        expect(accessSteps.at(-1)!.textContent).toMatch(/USB/i);
      }

      // Recovery-only notes (scope === 'recovery', e.g. TP1-TP2 bridge) must NOT appear in Step 2 Remove Glassworks
      if (!skipsRemove && entry.frame.recoveryNote?.scope === 'recovery') {
        expect(view!.container.querySelector('#guide-remove')!.textContent).not.toContain(entry.frame.recoveryNote.title);
      }
      // Power/cable notes (scope === 'power' | 'cable') MUST appear unfolded in Step 2 Remove Glassworks
      if (!skipsRemove && (entry.frame.recoveryNote?.scope === 'power' || entry.frame.recoveryNote?.scope === 'cable')) {
        expect(view!.container.querySelector('#guide-remove')!.textContent).toContain(entry.frame.recoveryNote.title);
      }

      // Item 3 + safety wording: frames that reboot automatically into recovery fold manual hardware steps
      if (entry.frame.rebootsToRecoveryOnRemoval) {
        expect(screen.getByText(/No need to bridge pads or hold any buttons this time/i)).toBeTruthy();
        expect(view!.container.textContent).not.toMatch(/No need to open the case/i);
        expect(view!.container.querySelectorAll('#guide-recovery .isteps li').length).toBe(0);
        fireEvent.click(screen.getByRole('button', { name: /Panel didn’t show up\?/i }));
        expect(view!.container.querySelectorAll('#guide-recovery .isteps li').length).toBeGreaterThan(0);
        if (entry.frame.recoveryNote?.scope === 'recovery') {
          expect(view!.container.querySelector('#guide-recovery')!.textContent).toContain(entry.frame.recoveryNote.title);
        }
      } else if (!skipsRemove && entry.frame.usbAccessSteps) {
        // Already opened in step 2 (e.g. NSPanel Gen 2): step 3 starts with unplugging USB, not re-unscrewing the case
        const recSection = view!.container.querySelector('#guide-recovery')!;
        expect(recSection.textContent).toMatch(/Skipped step 2\? Open the panel first/i);
        const recSteps = [...recSection.querySelectorAll('.isteps li')].map((li) => li.textContent ?? '');
        expect(recSteps[0]).toMatch(/Unplug the USB cable/i);
        expect(recSteps.join(' ')).not.toMatch(/Remove the 4 corner screws/i);
      } else {
        expect(view!.container.querySelectorAll('#guide-recovery .isteps li').length).toBeGreaterThanOrEqual(3);
      }
      // Item 2: skip consequence matches wizard rules
      if (entry.frame.launcherOffIfSkipped) {
        expect(view!.container.textContent).toContain(`${entry.frame.launcherOffIfSkipped}’s home screen back on`);
      }
      if (entry.frame.id === s1Frame.id) {
        expect(view!.container.textContent).toContain('Aqara’s original radio firmware');
      } else if (entry.frame.restoresControllerFirmwareOnRemoval) {
        expect(view!.container.textContent).toMatch(/Thread or Zigbee router firmware may still be on the radio/i);
      }
    }

    assertNoForbiddenControls(view!.container);
  });
});

describe('printing a reading guide', () => {
  const print = (event: 'beforeprint' | 'afterprint') => act(() => { window.dispatchEvent(new Event(event)); });

  it('prints the URL, QR code, drivers and restore command and preserves the reader’s disclosures', () => {
    const { container } = render(<WizardReadingGuide frame={s1Frame} base="/aqara-s1-plus" pathname="/aqara-s1-plus/undo" undo />);
    const drivers = screen.getByRole('button', { name: /driver tips/i });
    fireEvent.click(drivers);
    const command = s1Frame.help.undoCli!;
    expect(container.textContent).not.toContain(command);
    print('beforeprint');
    const top = container.querySelector('[data-handoff="top"]')!;
    expect(top.textContent).toContain('kiln.glassworks.dev/aqara-s1-plus/undo');
    expect(top.querySelector('svg[role="img"]')).toBeTruthy();
    expect(container.textContent).toContain(command);
    expect(container.textContent).toContain(s1Frame.drivers.win);
    print('afterprint');
    expect(container.textContent).not.toContain(command);
    expect(drivers.getAttribute('aria-expanded')).toBe('true');
  });

  it('prints all recovery methods with their own steps and leaves the selected method alone', async () => {
    const entry = await KILN['shelly-wall-display-x2i']!();
    if (entry.kind !== 'wizard') throw new Error('expected wizard');
    const { container } = render(<WizardReadingGuide frame={entry.frame} base="/shelly-wall-display-x2i" />);
    expect(container.querySelector('#method-panel-bridge')).toBeNull();
    // Check before React's test wrapper has a chance to flush any deferred effects.
    act(() => {
      window.dispatchEvent(new Event('beforeprint'));
      expect(container.querySelector('#method-panel-bridge .recview #kr-bridge')?.getAttribute('opacity')).toBe('1');
    });
    for (const m of entry.frame.recoveryMethods!) {
      const panel = container.querySelector(`#method-panel-${m.id}`)!;
      expect(panel.querySelectorAll('.isteps li')).toHaveLength(m.steps.length);
      expect(panel.textContent).toContain(m.action === 'adb-loader' ? entry.frame.asks.connect.pick : entry.frame.felPick);
    }
    print('afterprint');
    expect(container.querySelector('#method-panel-bridge')).toBeNull();
    fireEvent.click(screen.getAllByRole('tab')[1]!);
    print('beforeprint');
    print('afterprint');
    expect(screen.getByRole('tabpanel').id).toBe('method-panel-bridge');
  });

  it('prints the Mirror 1.1 UART wiring in its static pose immediately', async () => {
    const entry = await KILN['lululemon-mirror-1.1']!();
    if (entry.kind !== 'wizard') throw new Error('expected wizard');
    const { container } = render(<WizardReadingGuide frame={entry.frame} base="/lululemon-mirror-1.1" undo />);
    act(() => {
      window.dispatchEvent(new Event('beforeprint'));
      expect(container.querySelector('article .recview #kr-lead0')?.getAttribute('opacity')).toBe('1');
    });
    print('afterprint');
  });

  it('includes manual recovery, both Mirror install paths and all tablet brands', async () => {
    const view = render(<DeviceReadingGuide frame={mirrorFrame} base={MIRROR_BASE} undo />);
    act(() => {
      window.dispatchEvent(new Event('beforeprint'));
      expect(view.container.querySelector('article .recview #kr-all')?.getAttribute('opacity')).toBe('1');
    });
    expect(view.container.querySelectorAll('.isteps li').length).toBeGreaterThan(3);
    view.rerender(<DeviceReadingGuide frame={mirrorFrame} base={MIRROR_BASE} />);
    expect(view.container.querySelector('#device-panel-inPlace')).toBeTruthy();
    expect(view.container.querySelector('#device-panel-image')).toBeTruthy();
    print('afterprint');
    view.unmount();
    const entry = await KILN['generic-android']!();
    if (entry.kind !== 'usb') throw new Error('expected tablet');
    const tablet = render(<UsbReadingGuide dev={entry.frame} base="/android" />);
    print('beforeprint');
    expect(tablet.container.querySelectorAll('#guide-debug ol.num')).toHaveLength(entry.frame.brands.length + 1);
    print('afterprint');
    expect(tablet.container.querySelectorAll('#guide-debug ol.num')).toHaveLength(1);
  });
});

describe('review findings: targeted regressions', () => {
  it('Item 4: Share/Copy/QR URL updates when navigating between Install and Undo', () => {
    const support = { canInstall: false, secure: true, missingSerial: false, handheld: true, canShare: true, preferGuide: false };
    const { rerender } = render(
      <WizardReadingGuide frame={s1Frame} base="/aqara-s1-plus" pathname="/aqara-s1-plus" support={support} />,
    );
    fireEvent.click(screen.getByRole('button', { name: /Show QR code/i }));
    expect(document.querySelector('svg[aria-label*="kiln.glassworks.dev/aqara-s1-plus"]')).toBeTruthy();
    expect(document.querySelector('svg[aria-label*="/undo"]')).toBeNull();

    rerender(
      <WizardReadingGuide frame={s1Frame} base="/aqara-s1-plus" pathname="/aqara-s1-plus/undo" undo support={support} />,
    );
    expect(document.querySelector('svg[aria-label*="kiln.glassworks.dev/aqara-s1-plus/undo"]')).toBeTruthy();
  });

  it('Item 5: single click opens installer on phone WebUSB; touch laptop/Chromebook gets real wizard; active session never reverts', async () => {
    // (a) Phone with WebUSB: ONE click switches from guide to real wizard Connect button (.btn.ember)
    setUsb(true);
    setViewport({ width: 390, coarse: true });
    mockPathname = '/aqara-s1-plus';
    const { container } = render(<FrameWizard frame={s1Frame} demo={s1Demo} base="/aqara-s1-plus" />);
    expect(await screen.findByRole('heading', { level: 1, name: /How to install Glassworks on Aqara S1 Plus/i })).toBeTruthy();
    expect(container.querySelector('button.btn.ember')).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: /Plugged in over USB\? Open the installer/i }));
    const emberConnect = await screen.findByRole('button', { name: 'Connect' });
    expect(emberConnect.className).toContain('ember');
    expect(screen.queryByText(/Reading guide/i)).toBeNull();

    // (b) Touch laptop / Chromebook in tablet mode (> 760 px coarse touch + WebUSB) gets real wizard directly
    cleanup();
    registry.clear();
    resetInstallerOpened();
    setViewport({ width: 1024, coarse: true });
    expect(detectInstallSupport('aqara-s1-plus').preferGuide).toBe(false);
    render(<FrameWizard frame={s1Frame} demo={s1Demo} base="/aqara-s1-plus" />);
    const tabletConnect = await screen.findByRole('button', { name: 'Connect' });
    expect(tabletConnect.className).toContain('ember');
    expect(screen.queryByText(/Reading guide/i)).toBeNull();

    // (c) Returning to an active session in registry on a phone never reverts back to the guide
    cleanup();
    resetInstallerOpened();
    setViewport({ width: 390, coarse: true });
    expect(registry.get()?.base).toBe('/aqara-s1-plus');
    render(<FrameWizard frame={s1Frame} demo={s1Demo} base="/aqara-s1-plus" />);
    expect((await screen.findByRole('button', { name: 'Connect' })).className).toContain('ember');
    expect(screen.queryByText(/Reading guide/i)).toBeNull();
  });

  it('Minor: tablist supports ArrowRight/ArrowLeft keyboard navigation with tabpanel linkage', async () => {
    const x2i = await KILN['shelly-wall-display-x2i']!();
    if (x2i.kind !== 'wizard') throw new Error('expected wizard');
    render(<WizardReadingGuide frame={x2i.frame} base="/shelly-wall-display-x2i" pathname="/shelly-wall-display-x2i" />);
    const tabs = screen.getAllByRole('tab');
    expect(tabs.length).toBe(2);
    expect(tabs[0]!.getAttribute('aria-selected')).toBe('true');
    expect(tabs[0]!.getAttribute('aria-controls')).toBe('method-panel-adb');
    fireEvent.keyDown(tabs[0]!, { key: 'ArrowRight' });
    expect(tabs[1]!.getAttribute('aria-selected')).toBe('true');
    expect(screen.getByRole('tabpanel').id).toBe('method-panel-bridge');
  });

  it('Item 7: Mirror 1.1 splits steps around USB handoff; X2i adb shows Jenna pick and splits step 4; Dahua has no clicking Connect', async () => {
    const mirror11 = await KILN['lululemon-mirror-1.1']!();
    if (mirror11.kind !== 'wizard') throw new Error('expected wizard');
    const m11View = render(<WizardReadingGuide frame={mirror11.frame} base="/lululemon-mirror-1.1" pathname="/lululemon-mirror-1.1" />);
    expect(m11View.container.querySelectorAll('[data-steps="pre-usb"] .isteps li').length).toBe(2);
    expect(m11View.container.querySelectorAll('[data-steps="in-kiln"] .isteps li').length).toBe(2);
    expect(m11View.container.querySelector('[data-steps="in-kiln"] ol')?.getAttribute('start')).toBe('3');
    cleanup();

    const x2i = await KILN['shelly-wall-display-x2i']!();
    if (x2i.kind !== 'wizard') throw new Error('expected wizard');
    const x2iView = render(<WizardReadingGuide frame={x2i.frame} base="/shelly-wall-display-x2i" pathname="/shelly-wall-display-x2i" />);
    expect(x2iView.container.querySelectorAll('[data-steps="pre-usb"] .isteps li').length).toBe(3);
    expect(x2iView.container.querySelectorAll('[data-steps="in-kiln"] .isteps li').length).toBe(1);
    expect(x2iView.container.querySelector('[data-steps="in-kiln"] ol')?.getAttribute('start')).toBe('4');
    // X2i adb method prompt shows Jenna (2207:0006), not Rockchip Loader
    expect(x2iView.container.textContent).toContain('pick Jenna (2207:0006)');
    cleanup();

    const dahua = await KILN['dahua-vth5341g']!();
    if (dahua.kind !== 'wizard') throw new Error('expected wizard');
    const dView = render(<WizardReadingGuide frame={dahua.frame} base="/dahua-vth5341g" pathname="/dahua-vth5341g" />);
    expect(dView.container.textContent).not.toMatch(/before clicking Connect/i);
  });

  it('Item 8: #guide-undo never collides with routes.ts OLD_HASH (#undo)', () => {
    expect(fromHash('#undo')).toBe('undo');
    expect(fromHash('#guide-undo')).toBeUndefined();
    expect(fromHash('#guide-install')).toBeUndefined();
    expect(fromHash('#guide-setup')).toBeUndefined();
  });

  it('Item 9: /android/set-up renders and selects Set up section on UsbPage reading guide', async () => {
    setUsb(false);
    const android = await KILN['generic-android']!();
    if (android.kind !== 'usb') throw new Error('expected usb');
    mockPathname = '/android/set-up';
    const scrolled: string[] = [];
    const origScrollIntoView = Element.prototype.scrollIntoView;
    Element.prototype.scrollIntoView = function scrollSpy() { scrolled.push(this.id); };
    try {
      const view = render(<UsbPage frame={android.frame} base="/android" />);
      expect(await screen.findByRole('heading', { name: 'Set up' })).toBeTruthy();
      expect(view.container.querySelector('#guide-setup')).toBeTruthy();
      const currentStep = view.container.querySelector('li[aria-current="step"]');
      expect(currentStep?.textContent).toContain('Set up');
      expect(scrolled).toContain('guide-setup');
    } finally {
      Element.prototype.scrollIntoView = origScrollIntoView;
    }
  });

  it('Item 10 & re-check #2: S1 Plus Undo shows Keep + Factory outcomes and scopes Skip to factory reset only', () => {
    const { container } = render(<WizardReadingGuide frame={s1Frame} base="/aqara-s1-plus" pathname="/aqara-s1-plus/undo" undo />);
    expect(screen.getByText(/Keep it plugged in until then/i)).toBeTruthy();
    expect(screen.getByText(/your Wi-Fi and settings were kept/i)).toBeTruthy();
    expect(container.textContent).toMatch(/Only offered with “Reset to Aqara factory settings”.*“Keep your settings”/i);
  });

  it('Item 11: portrait tablet width (800 px, between 761 and 860 px) renders only one RecoveryStage', () => {
    setViewport({ width: 800, coarse: false });
    const { container } = render(
      <WizardReadingGuide frame={s1Frame} base="/aqara-s1-plus" pathname="/aqara-s1-plus" initialSection="guide-connect" />,
    );
    expect(container.querySelectorAll('[aria-label*="recovery mode"]').length).toBe(1);
  });

  it('Item 12: Mirror 1.1 /set-up works on WebUSB-only browsers without Web Serial', () => {
    setUsb(true);
    setSerial(false);
    expect(frameNeedsSerial('lululemon-mirror-1.1', '/lululemon-mirror-1.1')).toBe(true);
    expect(frameNeedsSerial('lululemon-mirror-1.1', '/lululemon-mirror-1.1/undo')).toBe(true);
    expect(frameNeedsSerial('lululemon-mirror-1.1', '/lululemon-mirror-1.1/set-up')).toBe(false);
    expect(frameNeedsSerial('lululemon-mirror-1.1', '/lululemon-mirror-1.1/set-up/wifi')).toBe(false);

    const onInstall = detectInstallSupport('lululemon-mirror-1.1', '/lululemon-mirror-1.1');
    expect(onInstall.canInstall).toBe(false);
    expect(onInstall.missingSerial).toBe(true);

    const onSetup = detectInstallSupport('lululemon-mirror-1.1', '/lululemon-mirror-1.1/set-up');
    expect(onSetup.canInstall).toBe(true);
    expect(onSetup.missingSerial).toBe(false);
  });

  it('#5467 & re-check #3/#4: Mirror 1.1 Undo names later picks and /set-up in Safari still calls UART a serial port', async () => {
    const mirror11 = await KILN['lululemon-mirror-1.1']!();
    if (mirror11.kind !== 'wizard') throw new Error('expected wizard');
    expect(mirror11.frame.recipe.backup.erasesStorage).toBe(true);
    const { container } = render(
      <WizardReadingGuide frame={mirror11.frame} base="/lululemon-mirror-1.1" pathname="/lululemon-mirror-1.1/undo" undo />,
    );
    expect(container.querySelector('#guide-remove')).toBeNull();
    const h2s = [...container.querySelectorAll('article section h2')].map((el) => el.textContent);
    expect(h2s).toEqual(['1. Backup', '2. Recovery', '3. Restore']);
    expect(container.textContent).toMatch(/Before it erases anything, Kiln saves a copy/i);
    expect(container.textContent).toMatch(/USB download gadget.*Mirror v1\.1/i);
    expect(screen.queryByRole('button', { name: /Prefer the command line/i })).toBeNull();
    expect(screen.getByRole('link', { name: /Manual restore guide/i })).toBeTruthy();
    cleanup();

    // Re-check #4: arriving at /lululemon-mirror-1.1/set-up in Safari still describes the UART adapter as a serial port
    const setupView = render(
      <WizardReadingGuide frame={mirror11.frame} base="/lululemon-mirror-1.1" pathname="/lululemon-mirror-1.1/set-up" initialSection="guide-setup" />,
    );
    expect(setupView.container.textContent).toMatch(/which serial port to connect/i);
    expect(setupView.container.textContent).not.toMatch(/1\.8 V USB-TTL Serial Port \(A53_UART\) when the browser asks which USB device/i);
  });

  it('Re-check #6: Original Mirror community-image note mentions using a USB mouse to choose Allow', () => {
    const { container } = render(<DeviceReadingGuide frame={mirrorFrame} base={MIRROR_BASE} pathname={MIRROR_BASE} />);
    expect(container.textContent).toMatch(/choose Allow with a USB mouse/i);
  });

  it('Round 4 step order: NSPanel Pro 120, Gen 2, and Dahua Undo step 2/3 order and note scoping', async () => {
    // 1. NSPanel Pro 120: step 2 opens cover, plugs in micro-USB + waits to start before px30_evb
    const ns120 = await KILN['sonoff-nspanel-pro-120']!();
    if (ns120.kind !== 'wizard') throw new Error('expected wizard');
    const v120 = render(<WizardReadingGuide frame={ns120.frame} base="/sonoff-nspanel-pro-120" pathname="/sonoff-nspanel-pro-120/undo" undo />);
    const s2_120 = [...v120.container.querySelectorAll('#guide-remove .isteps li')].map((el) => el.textContent ?? '');
    expect(s2_120.length).toBe(4);
    expect(s2_120[0]).toMatch(/Disconnect all power/i);
    expect(s2_120[3]).toMatch(/Plug a micro-USB data cable.*wait for the panel to start/i);
    cleanup();

    // 2. Dahua: step 2 has NO TP1-TP2 bridge note; opening "Panel didn't show up?" reveals it
    const dahua = await KILN['dahua-vth5341g']!();
    if (dahua.kind !== 'wizard') throw new Error('expected wizard');
    const vDahua = render(<WizardReadingGuide frame={dahua.frame} base="/dahua-vth5341g" pathname="/dahua-vth5341g/undo" undo />);
    expect(vDahua.container.querySelector('#guide-remove')!.textContent).not.toMatch(/Release the TP1–TP2 bridge/i);
    expect(vDahua.container.querySelector('#guide-recovery')!.textContent).not.toMatch(/Release the TP1–TP2 bridge/i);
    fireEvent.click(screen.getByRole('button', { name: /Panel didn’t show up\?/i }));
    expect(vDahua.container.querySelector('#guide-recovery')!.textContent).toMatch(/Release the TP1–TP2 bridge/i);
    cleanup();

    // 3. NSPanel Gen 2: step 2 opens cover + plugs in USB-C + waits to start; step 3 skips re-opening and starts by unplugging USB
    const gen2 = await KILN['sonoff-nspanel-pro-gen2']!();
    if (gen2.kind !== 'wizard') throw new Error('expected wizard');
    const vGen2 = render(<WizardReadingGuide frame={gen2.frame} base="/sonoff-nspanel-pro-gen2" pathname="/sonoff-nspanel-pro-gen2/undo" undo />);
    const s2_g2 = [...vGen2.container.querySelectorAll('#guide-remove .isteps li')].map((el) => el.textContent ?? '');
    expect(s2_g2.length).toBe(4);
    expect(s2_g2[3]).toMatch(/Plug a USB-C data cable.*wait for the panel to start/i);
    const s3_g2 = [...vGen2.container.querySelectorAll('#guide-recovery .isteps li')].map((el) => el.textContent ?? '');
    expect(s3_g2.length).toBe(3);
    expect(s3_g2[0]).toMatch(/Unplug the USB cable/i);
    expect(s3_g2[1]).toMatch(/Press and hold the UBOOT button/i);
    expect(s3_g2[2]).toMatch(/Let go after about 2 seconds/i);
  });
});

describe('phone phrasing (all 9 languages), QR round-trip decode, and localization', () => {
  it('rewrites computer-centric prose across all 9 languages while preserving quoted strings', () => {
    expect(forReader('Plug the cable in from this computer.', true)).toBe('Plug the cable in from the computer.');
    expect(forReader('Plugged straight into this computer', true)).toBe('Plugged straight into a computer');
    expect(forReader('The tablet asks if it should trust this computer. Check “Always allow from this computer”, then tap Allow.', true))
      .toBe('The tablet asks if it should trust the computer. Check “Always allow from this computer”, then tap Allow.');
    expect(forReader('Plug the cable in from this computer.', false)).toBe('Plug the cable in from this computer.');
    // Other 8 languages
    expect(forReader('Öffne diese Seite auf diesem Computer.', true)).toBe('Öffne diese Seite auf einem Computer.');
    expect(forReader('Abre esta página en este ordenador.', true)).toBe('Abre esta página en un ordenador.');
    expect(forReader('Ouvre cette page sur cet ordinateur.', true)).toBe('Ouvre cette page sur un ordinateur.');
    expect(forReader('Apri questa pagina su questo computer.', true)).toBe('Apri questa pagina su un computer.');
    expect(forReader('Open deze pagina op deze computer.', true)).toBe('Open deze pagina op een computer.');
    expect(forReader('Otwórz tę stronę na tym komputerze.', true)).toBe('Otwórz tę stronę na komputerze.');
    expect(forReader('Abra esta página neste computador.', true)).toBe('Abra esta página em um computador.');
    expect(forReader('Öppna den här sidan på den här datorn.', true)).toBe('Öppna den här sidan på en dator.');
  });

  it('QR encoder round-trips every frame URL through ISO 18004 unmasking and Reed-Solomon verification', () => {
    const urls = [
      'https://kiln.glassworks.dev',
      'https://kiln.glassworks.dev/aqara-s1-plus',
      'https://kiln.glassworks.dev/shelly-wall-display-xl/undo',
      'https://kiln.glassworks.dev/sonoff-nspanel-pro-gen2/undo',
      'https://kiln.glassworks.dev/beta/5432/shelly-wall-display-x2i/undo',
      ...ENGINE.map((id) => `https://kiln.glassworks.dev${INSTALLERS[id]!.route}`),
    ];
    for (const url of urls) {
      const qr = encodeQr(url);
      expect(qr, url).not.toBeNull();
      expect(decodeQr(qr!)).toBe(url);
    }
    expect(encodeQr('x'.repeat(200))).toBeNull();
  });

  it('DevicePage without WebUSB renders the Mirror reading guide without downloading or showing ember buttons', async () => {
    setUsb(false);
    mockPathname = MIRROR_BASE;
    history.replaceState(null, '', MIRROR_BASE);
    const { container } = render(<DevicePage frame={mirrorFrame} demo={mirrorEntry} base={MIRROR_BASE} />);
    const expectedHeading = `How to install Glassworks on ${mirrorFrame.name}`.toLowerCase();
    expect(await screen.findByRole('heading', {
      level: 1,
      name: (text) => text.toLowerCase().includes(expectedHeading),
    })).toBeTruthy();
    expect(container.querySelectorAll('.btn.ember').length).toBe(0);
    assertNoForbiddenControls(container);
  });

  it('DevicePage preserves app-only mode (/lululemon-mirror/app and ?mode=app) without fastboot steps and keeps ?mode=app in handoff URL', async () => {
    setUsb(false);
    mockPathname = `${MIRROR_BASE}/app`;
    history.replaceState(null, '', `${MIRROR_BASE}/app`);
    const appPathView = render(<DevicePage frame={mirrorFrame} demo={mirrorEntry} base={MIRROR_BASE} />);
    expect(await screen.findByRole('heading', { level: 2, name: mirrorFrame.connect.title })).toBeTruthy();
    expect(appPathView.container.textContent).not.toMatch(/Take off the back cover/i);
    appPathView.unmount();

    mockPathname = MIRROR_BASE;
    history.replaceState(null, '', `${MIRROR_BASE}?mode=app&browser=no-usb`);
    const queryView = render(<DevicePage frame={mirrorFrame} demo={mirrorEntry} base={MIRROR_BASE} />);
    expect(await screen.findByRole('heading', { level: 2, name: mirrorFrame.connect.title })).toBeTruthy();
    expect(queryView.container.textContent).not.toMatch(/Take off the back cover/i);
    expect(queryView.container.textContent).toContain('kiln.glassworks.dev/lululemon-mirror?mode=app');
    expect(queryView.container.textContent).not.toContain('browser=no-usb');
  });

  it('forReader rewrites real Portuguese catalog entries (nesse/neste computador) for handhelds', async () => {
    const ptBr = await loadKiln('pt-BR');
    for (const key of ['guide.banner.bodyComputer', 'guide.banner.undoComputer', 'guide.tablet.browserComputer']) {
      const value = ptBr[key];
      expect(value, key).toBeTruthy();
      const rewritten = forReader(value!, true);
      expect(rewritten, key).not.toMatch(/\b(neste|nesse) computador\b/i);
      expect(rewritten, key).toContain('em um computador');
    }
  });

  it('Shell in readOnly mode labels the Steps button with the active section and focuses the jumped heading after closing the sheet', async () => {
    let jumped = false;
    const steps = [
      { name: 'Panel', mark: 'todo' as const, go: { href: '/' } },
      { name: 'Before you start', mark: 'todo' as const, go: { run: () => {} } },
      {
        name: 'Install',
        mark: 'now' as const,
        go: {
          run: () => {
            jumped = true;
            document.getElementById('guide-install-h')?.focus();
          },
        },
      },
    ];
    const { container } = render(
      <Shell readOnly steps={steps} level={0} stage={<div />}>
        <h2 id="guide-install-h" tabIndex={-1}>Install</h2>
      </Shell>,
    );
    const trigger = container.querySelector('button[aria-label^="Steps:"]');
    expect(trigger?.getAttribute('aria-label')).toBe('Steps: Install');
    fireEvent.click(trigger!);
    const dialog = document.querySelector('[role="dialog"]');
    expect(dialog).not.toBeNull();
    const installBtn = [...dialog!.querySelectorAll('button')].find((b) => b.textContent === 'Install');
    expect(installBtn).toBeTruthy();
    fireEvent.click(installBtn!);
    await waitFor(() => {
      expect(jumped).toBe(true);
      expect(document.querySelector('[role="dialog"]')).toBeNull();
      expect(document.activeElement).toBe(document.getElementById('guide-install-h'));
    });
  });

  it('entering a read-only guide invalidates a prior live progress snapshot and notifies watchers', () => {
    function BenchProbe({ enabled }: { enabled: boolean }) {
      useBench('Connect', 'In progress', undefined, { log: [] }, 1, 3, enabled);
      return null;
    }
    let notifications = 0;
    const unwatch = watchProgress(() => { notifications++; });
    try {
      const { rerender } = render(<BenchProbe enabled />);
      expect(progress()?.snapshot.step).toBe('Connect');
      const before = notifications;
      rerender(<BenchProbe enabled={false} />);
      expect(progress()).toBeUndefined();
      expect(notifications).toBeGreaterThan(before);
    } finally {
      unwatch();
    }
  });

  it('renders translated reading guide copy in German without untranslated English summary', async () => {
    const [kilnDe, setupDe] = await Promise.all([loadKiln('de'), loadSetup('de')]);
    const { container } = await act(async () => render(
      <I18nProvider loaders={{ kiln: loadKiln, setup: loadSetup }} initial={{ lang: 'de', catalogs: { kiln: kilnDe, setup: setupDe } }}>
        <WizardReadingGuide frame={s1Frame} base="/aqara-s1-plus" pathname="/aqara-s1-plus" />
      </I18nProvider>,
    ));
    expect(screen.getByRole('heading', { level: 1, name: /So installierst du Glassworks auf Aqara S1 Plus/i })).toBeTruthy();
    expect(screen.getAllByRole('button', { name: 'Link kopieren' }).length).toBeGreaterThan(0);
    // Header lede must be German, not the English frame.json summary
    expect(container.querySelector('header p')?.textContent).not.toMatch(/touchscreen with a Zigbee/i);
  });

  it('does not repeat the header lede verbatim in lower sections', () => {
    const count = (haystack: string, needle: string) => haystack.split(needle).length - 1;

    // Wizard install guide
    const wizardView = render(<WizardReadingGuide frame={s1Frame} base="/aqara-s1-plus" pathname="/aqara-s1-plus" />);
    const wizardLede = wizardView.container.querySelector('article header p')?.textContent?.trim() ?? '';
    expect(wizardLede.length).toBeGreaterThan(20);
    expect(count(wizardView.container.textContent ?? '', wizardLede)).toBe(1);
    cleanup();

    // Mirror install guide (both tabs)
    const mirrorView = render(<DeviceReadingGuide frame={mirrorFrame} base={MIRROR_BASE} />);
    const inPlaceLede = mirrorView.container.querySelector('article header p')?.textContent?.trim() ?? '';
    expect(inPlaceLede.length).toBeGreaterThan(20);
    expect(count(mirrorView.container.textContent ?? '', inPlaceLede)).toBe(1);
    fireEvent.click(screen.getByRole('tab', { name: /A whole new system/i }));
    const imageLede = mirrorView.container.querySelector('article header p')?.textContent?.trim() ?? '';
    expect(imageLede.length).toBeGreaterThan(20);
    expect(count(mirrorView.container.textContent ?? '', imageLede)).toBe(1);
    cleanup();

    // Mirror undo guide
    const undoView = render(<DeviceReadingGuide frame={mirrorFrame} base={MIRROR_BASE} undo />);
    const undoLede = undoView.container.querySelector('article header p')?.textContent?.trim() ?? '';
    expect(undoLede.length).toBeGreaterThan(20);
    expect(count(undoView.container.textContent ?? '', undoLede)).toBe(1);
  });
});
