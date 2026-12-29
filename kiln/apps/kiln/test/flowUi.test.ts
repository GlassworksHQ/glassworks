// The FlowUi adapter, alone and under kiln-core's real InstallFlow on simulated hardware.
import { describe, expect, it, vi } from 'vitest';
import { s1Plus } from '@glassworks/aqara-s1-plus-installer';
import { FASTBOOT_FILTER, Fastboot } from '@glassworks/fastboot';
import { FelDevice } from '@glassworks/fel';
import { FakeBrom, FakeUboot, makeSpl } from '@glassworks/fel/fakes';
import { BCB_BYTES, webUsbDevices, wipeMessage, type BackupFile, type BackupMeta, type Devices } from '@glassworks/kiln-core';
import { frame as s1PlusUi } from './s1-frame';
import { demoBootImage } from '../src/wizard/demo';
import { AskBridge, Declined, flowUi } from '../src/wizard/flowUi';
import { Session } from '../src/wizard/session';
import { initial, reduce, type Action } from '../src/wizard/state';

function store() {
  let s = initial();
  const actions: Action[] = [];
  return { dispatch: (a: Action) => { actions.push(a); s = reduce(s, a); }, get: () => s, actions };
}

describe('AskBridge', () => {
  it('Not now ends a set-up connect ask with Declined, and the sheet goes; an install\'s own asks can\'t be declined', async () => {
    const st = store();
    const bridge = new AskBridge(st.dispatch);
    const connect = bridge.open('connect', () => new Promise<string>(() => {}), new AbortController().signal);
    expect(bridge.declinable()).toBe(true);
    expect(bridge.decline()).toBe(true);
    await expect(connect).rejects.toBeInstanceOf(Declined);
    expect(st.get().ask).toBeUndefined();
    void bridge.open('fastboot', () => new Promise<string>(() => {}), new AbortController().signal);
    expect(bridge.declinable()).toBe(false);
    expect(bridge.decline()).toBe(false);
    expect(st.get().ask?.kind).toBe('fastboot');
  });

  it('not while its picker is open: the list is the browser\'s, and it answers', () => {
    const st = store();
    const bridge = new AskBridge(st.dispatch);
    void bridge.open('connect', () => new Promise<string>(() => {}), new AbortController().signal);
    void bridge.click();
    expect(bridge.declinable()).toBe(false);
    expect(bridge.decline()).toBe(false);
  });

  it('starts the action inside click(), before anything is awaited', () => {
    const st = store();
    const bridge = new AskBridge(st.dispatch);
    const action = vi.fn(() => new Promise<string>(() => {}));
    void bridge.open('fastboot', action, new AbortController().signal);
    expect(st.get().ask).toEqual({ kind: 'fastboot', busy: false });
    void bridge.click();
    expect(action).toHaveBeenCalledTimes(1);
    expect(st.get().ask?.busy).toBe(true);
  });

  it('resolves the engine\'s ask with what was picked, and closes the sheet', async () => {
    const st = store();
    const bridge = new AskBridge(st.dispatch);
    const asked = bridge.open('adb', async () => 'panel', new AbortController().signal);
    await bridge.click();
    await expect(asked).resolves.toBe('panel');
    expect(st.get().ask).toBeUndefined();
  });

  it('keeps the sheet up when nothing was picked, so the next click tries again', async () => {
    const st = store();
    const bridge = new AskBridge(st.dispatch);
    let n = 0;
    const asked = bridge.open('fastboot', async () => {
      if (n++ === 0) throw new DOMException('No device selected.', 'NotFoundError');
      return 'fb';
    }, new AbortController().signal);
    await bridge.click();
    expect(st.get().ask).toEqual({ kind: 'fastboot', busy: false, error: 'Nothing was picked. Click the button again to open the list.' });
    await bridge.click();
    await expect(asked).resolves.toBe('fb');
    expect(st.get().ask).toBeUndefined();
  });

  it('starts one picker for two clicks in one tick', () => {
    const st = store();
    const bridge = new AskBridge(st.dispatch);
    const action = vi.fn(() => new Promise<string>(() => {}));
    void bridge.open('fastboot', action, new AbortController().signal);
    void bridge.click();
    void bridge.click();
    expect(action).toHaveBeenCalledTimes(1);
  });

  it('shows a synchronous throw and lets the next click try again', async () => {
    const st = store();
    const bridge = new AskBridge(st.dispatch);
    let n = 0;
    const asked = bridge.open('adb', () => {
      if (n++ === 0) throw new Error('this browser has no WebUSB (use Chrome or Edge)');
      return Promise.resolve('panel');
    }, new AbortController().signal);
    await bridge.click();
    expect(st.get().ask).toEqual({ kind: 'adb', busy: false, error: 'this browser has no WebUSB (use Chrome or Edge)' });
    await bridge.click();
    await expect(asked).resolves.toBe('panel');
  });

  it('after an ask is called off with its picker still open, the next ask\'s click starts its own picker', async () => {
    const st = store();
    const bridge = new AskBridge(st.dispatch);
    let refuseFirst: (e: unknown) => void = () => {};
    const first = vi.fn(() => new Promise<string>((_, reject) => { refuseFirst = reject; }));
    const stop = new AbortController();
    void bridge.open('fastboot', first, stop.signal);
    void bridge.click(); // its picker stays open
    stop.abort(); // the device turned up by itself
    const second = vi.fn(() => new Promise<string>(() => {}));
    void bridge.open('adb', second, new AbortController().signal);
    void bridge.click();
    expect(second).toHaveBeenCalledTimes(1);
    refuseFirst(new Error('the first picker closes late'));
    await Promise.resolve(); await Promise.resolve();
    expect(st.get().ask).toEqual({ kind: 'adb', busy: true });
  });

  it('closes the sheet when the device turns up by itself', () => {
    const st = store();
    const bridge = new AskBridge(st.dispatch);
    const stop = new AbortController();
    void bridge.open('fastboot', async () => 'x', stop.signal);
    stop.abort();
    expect(st.get().ask).toBeUndefined();
  });
});

describe('flowUi', () => {
  it('turns the engine\'s calls into wizard actions', () => {
    const st = store();
    const ui = flowUi(st.dispatch, new AskBridge(st.dispatch));
    ui.progress({ overall: 0.3, phase: 'backup', phasePct: 0.5, title: 'Backing up your panel', sub: 'Saving boot · 1 of 9' });
    ui.partition('boot', 'cur', { size: 32, pct: 0.5 });
    ui.log('10:00:00 boot saved, 32 MiB');
    expect(st.actions.map((a) => a.type)).toEqual(['progress', 'partition', 'log']);
    expect(st.get().progress).toMatchObject({ overall: 0.3, phase: 'backup', title: 'Backing up your panel' });
    expect(st.get().parts).toEqual([['boot', { state: 'cur', size: 32, pct: 0.5 }]]);
  });
});

/** A Session on the real S1 recipe and InstallFlow, with simulated USB devices. `backup`: the one this browser holds. */
function session(uboot: FakeUboot, backup?: { meta: BackupMeta; files: BackupFile[] }, usb?: Devices) {
  const saved: BackupMeta[] = [];
  const s = new Session({
    recipe: s1Plus,
    frame: s1PlusUi,
    requestFel: async () => new FelDevice(new FakeBrom()),
    asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(200_000).fill(7)),
    hasAsset: async () => true,
    backups: { save: async (m) => { saved.push(m); }, original: async () => backup?.meta, files: async () => backup?.files ?? [] },
    loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
    // a macrotask, so the engine's device polling can't starve the test's own timers
    sleep: () => new Promise((r) => setTimeout(r, 0)),
    devices: usb ?? {
      knownFastboot: async () => undefined, // first time: the browser must ask
      requestFastboot: async () => new Fastboot(uboot),
      knownAdb: async () => undefined,
      requestAdb: async () => { throw new Error('unused'); },
    },
  });
  vi.spyOn(console, 'error').mockImplementation(() => {});
  return { s, saved };
}

const until = async (f: () => boolean) => { for (let i = 0; i < 2000 && !f(); i++) await new Promise((r) => setTimeout(r, 1)); expect(f()).toBe(true); };

describe('the real InstallFlow through the wizard', () => {
  it('boots over FEL, asks for the fastboot click, then shows a refusal with nothing written', async () => {
    const uboot = new FakeUboot([['boot', 0x1000000], ['vbmeta', 0x10000], ['super', 0x60000000]]);
    const { s, saved } = session(uboot);
    const done = s.connectFel();
    await until(() => !!s.store.state.ask);
    expect(s.store.state).toMatchObject({ screen: 'firing', ask: { kind: 'fastboot' } });
    expect(s.store.state.progress.overall).toBe(0.05);
    expect(s.store.state.log.some((l) => l.endsWith('U-Boot started from RAM; waiting for its fastboot'))).toBe(true);
    await s.asks.click();
    await done;
    expect(s.store.state.screen).toBe('error');
    expect(s.store.state.failure).toMatchObject({ title: 'Kiln doesn\'t recognize this panel', wrote: false, at: 2 });
    expect(s.store.state.failure!.body).toMatch(/^Don't worry, nothing was written to your panel\./);
    expect(uboot.flashed).toEqual([]);
    expect(saved).toEqual([]);
  });

  it('backs up every partition into the store before a later step fails, and says nothing was written', async () => {
    const layout: [string, number | Uint8Array][] = [
      ...s1Plus.backup.parts.map((p): [string, number | Uint8Array] => [p, p === 'boot' ? demoBootImage(0x2000000) : 0x4000]),
      ['super', 0x60000000],
    ];
    const uboot = new FakeUboot(layout);
    const { s, saved } = session(uboot);
    const done = s.connectFel();
    await until(() => !!s.store.state.ask);
    await s.asks.click();
    await done;
    const st = s.store.state;
    expect(st.parts.map(([p, x]) => [p, x.state])).toEqual(s1Plus.backup.parts.map((p) => [p, 'done']));
    expect(saved).toHaveLength(1);
    expect(st.log.some((l) => l.endsWith('boot read twice, hashes match'))).toBe(true);
    // the patch fails on these stand-in assets: after the backup, before any write
    expect(st.screen).toBe('error');
    expect(st.failure).toMatchObject({ wrote: false, at: 2 });
    expect(uboot.flashed).toEqual([]);
  }, 60_000);

  it('Factory Undo restores and resets only the picked panel, even if another is already in fastboot', async ({ onTestFinished }) => {
    const stock = (n: string, size: number) => new Uint8Array(size).map((_, i) => (i * 7 + n.length) & 0xff);
    const parts: [string, Uint8Array][] = [['boot', demoBootImage(0x2000000)], ['vbmeta', stock('vbmeta', 0x10000)], ['bootloader', stock('bootloader', 0x40000)]];
    const misc = new Uint8Array(0x10000).map((_, i) => (i < BCB_BYTES ? 0 : i & 0xff)); // an empty message, as the panel's is
    const uboot = new FakeUboot([...parts.map(([n, d]): [string, Uint8Array] => [n, new Uint8Array(d.length).fill(0x55)]), ['misc', misc], ['super', 0x60000000]]);
    const meta = { id: 's1-backup-20261202-090000', created: '2026-12-02T09:00:00Z', bootWasPatched: false, files: [] } as unknown as BackupMeta;
    const other = new FakeUboot([...parts.map(([n, d]): [string, number] => [n, d.length]), ['misc', misc], ['super', 0x60000000]]);
    const picked = { ...FASTBOOT_FILTER };
    const pick = vi.fn(async () => picked);
    vi.stubGlobal('navigator', { usb: { getDevices: async () => [{ ...FASTBOOT_FILTER }], requestDevice: pick } });
    const open = vi.spyOn(Fastboot, 'fromDevice').mockImplementation(async (d) => new Fastboot(d === picked ? uboot : other));
    onTestFinished(() => { open.mockRestore(); vi.unstubAllGlobals(); });
    const { s } = session(uboot, { meta, files: parts.map(([part, data]) => ({ part, data }) as BackupFile) }, {
      ...webUsbDevices(), requestAdb: async () => { throw new Error('Android is unreachable'); },
    });
    await s.openUndo();
    await until(() => s.store.state.undo.ready);
    s.store.dispatch({ type: 'undo', patch: { depth: 'factory' } });
    await new Promise((r) => setTimeout(r)); // the adb key loads
    await s.undoContinue(); // Step 1 (Backup) -> Step 2 (Remove Glassworks)
    expect(s.store.state.screen).toBe('undo-remove');
    await s.undoRemove(); // the clean-up over adb: this panel's Android isn't reachable, so Kiln lets it go on without it
    expect(s.store.state.undo).toMatchObject({ tried: true, note: { title: 'Kiln can\'t see your panel' } });
    await s.undoContinue();
    expect(s.store.state.screen).toBe('connect');
    const done = s.connectFel();
    await until(() => !!s.store.state.ask || s.store.state.screen === 'done');
    if (s.store.state.ask) await s.asks.click();
    await done;
    expect(other.flashed).toEqual([]);
    expect(pick).toHaveBeenCalledWith({ filters: [FASTBOOT_FILTER] });
    expect(s.store.state.screen).toBe('done');
    expect(uboot.flashed).toEqual(['boot', 'vbmeta', 'bootloader', 'misc']);
    expect(uboot.data('misc').subarray(0, BCB_BYTES)).toEqual(wipeMessage());
    expect(uboot.data('misc').subarray(BCB_BYTES)).toEqual(misc.subarray(BCB_BYTES));
    expect(s.store.state.done?.body).toBe(s1PlusUi.undo.factory.restored);
  }, 60_000);
});
