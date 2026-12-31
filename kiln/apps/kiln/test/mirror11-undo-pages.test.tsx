// @vitest-environment jsdom
// The lululemon Mirror 1.1's Undo pages: it erases the app storage, and says so before it starts, in every language; what
// it says when the erase fails, when it was never started, and when a request for recovery is waiting.
import { readFileSync } from 'node:fs';
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import { BackupStore, PendingReset, StorageNotErased, backupFile, type InstallerLink } from '@glassworks/kiln-core';
import { installFakeIdb } from '../../../packages/kiln-core/test/fakeIdb';
import { kilnFrame as frame } from '@glassworks/lululemon-mirror-1.1-installer/kiln';
import { kilnSim } from '@glassworks/lululemon-mirror-1.1-installer/sim';
import { I18nProvider } from '../src/i18n/I18n';
import { demoSession, enterDemo, type Demo } from '../src/wizard/demo';
import { explain } from '../src/wizard/explain';
import { undoDone } from '../src/wizard/state';
import { Wizard } from '../src/wizard/Wizard';

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: q.includes('reduce'), media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
});
afterEach(cleanup);
// telling a patched boot needs a WebAssembly file this DOM can't fetch; the demo's boot never is one
const sim = { ...kilnSim, recipe: { ...kilnSim.recipe, backup: { ...kilnSim.recipe.backup, isPatched: async () => false } } };
const LANGS = ['de', 'es', 'fr', 'it', 'nl', 'pl', 'pt-BR', 'sv'];
const catalog = (l: string, ns = 'kiln') => JSON.parse(readFileSync(`${process.cwd()}/src/i18n/catalogs/${ns}/${l}.json`, 'utf8')) as Record<string, string>;
const own = (l: string) => JSON.parse(readFileSync(`${process.cwd()}/../../../frames/lululemon-mirror-1.1/design/${l === 'en' ? 'installer.json' : `words/${l}.json`}`, 'utf8')) as { words: { undo: { keep: { detail: string; restored: string } } } };
const text = () => document.body.textContent ?? '';

async function show(which: Demo, lang?: string) {
  const s = demoSession({ frame, sim }, which);
  const wizard = <Wizard session={s} frame={frame} base={`/${frame.id}`} />;
  render(lang ? <I18nProvider loaders={{}} initial={{ lang, catalogs: { setup: catalog(lang, 'setup'), kiln: catalog(lang) } }}>{wizard}</I18nProvider> : wizard);
  await act(() => enterDemo(s, { frame, sim }, which));
  return s;
}

describe('Mirror 1.1 Undo', () => {
  it('says before it starts that it erases the app storage, and that every run does', async () => {
    const s = await show('undo');
    expect(text()).toContain('Removes Glassworks and all its settings, erases the Mirror\'s app storage with everything in it');
    expect(text()).toContain('Every run of Undo erases the storage again');
    s.close();
  });

  it.each(LANGS)('its own words are translated: %s', (l) => {
    for (const k of ['detail', 'restored'] as const) expect(own(l).words.undo.keep[k]).not.toBe(own('en').words.undo.keep[k]);
    // three sentences, as in English: the last one is what to do when it doesn't restart
    expect(own(l).words.undo.keep.restored.match(/\.(?= |$)/g)).toHaveLength(3);
    for (const k of ['explain.storageCopy.title', 'explain.storageCopy.fix', 'explain.storageRefused.fixFlush', 'explain.pendingReset.ask.title', 'explain.pendingReset.ask.fix']) {
      expect(catalog(l)[k], k).toBeTruthy();
      expect(catalog(l)[k], k).not.toBe(catalog('en')[k]);
    }
  });

  it('the demo\'s Undo goes all the way through, like a Mirror\'s', async () => {
    const s = await show('undo');
    await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Continue' })); });
    await vi.waitFor(() => { expect(s.store.state.screen).toBe('connect'); });
    void s.connectFel(); // it waits for the second device list below
    await vi.waitFor(() => { expect(s.store.state.ask).toMatchObject({ kind: 'fastboot', busy: false }); }, { timeout: 10_000 });
    void s.asks.click();
    await vi.waitFor(() => { expect(s.store.state.screen === 'error' ? s.store.state.failure?.raw : s.store.state.screen).toBe('done'); }, { timeout: 15_000 });
    s.close();
  }, 30_000);

  it('Done says what to do when it doesn\'t restart by itself', async () => {
    const s = await show('undo-done');
    expect(text()).toContain('If it doesn\'t restart, unplug it and plug it in again.');
    s.close();
  });

  // clearing the U-Boot environment alone starts the stock system on Glassworks' storage, and it waits in recovery
  it('offers no command line way, on the page or after an error, until one is tested', async () => {
    const s = await show('undo');
    expect(frame.help.undoCli).toBeUndefined();
    expect(text()).not.toMatch(/command line|mmc write/);
    s.close(); cleanup();
    const e = await show('error-undo-backup-refused');
    await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'More help' })); });
    expect(text()).not.toMatch(/command line|mmc write/);
    expect(screen.queryByRole('button', { name: 'Restore by hand' })).toBeNull();
    e.close();
  });

  it('has no Remove Glassworks step: the erase takes the app along, after every check', async () => {
    const s = await show('undo');
    expect(text()).toContain('Step 1 of 4');
    expect(text()).not.toContain('Remove Glassworks');
    await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Continue' })); });
    await vi.waitFor(() => { expect(s.store.state.screen).toBe('connect'); });
    expect(text()).toContain('Step 2 of 4');
    expect(text()).not.toMatch(/Skipped|without touching app data/);
    s.close();
  });

  it('Try again goes back to Connect, since there is no Remove Glassworks step to go back to', async () => {
    const s = await show('undo');
    await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Continue' })); });
    await vi.waitFor(() => { expect(s.store.state.screen).toBe('connect'); });
    await act(async () => {
      s.store.dispatch({ type: 'start', flow: 'undo', now: Date.now() });
      s.store.dispatch({ type: 'fail', failure: explain(new DOMException('The device was disconnected.', 'NetworkError'), 2, 'none', false, undefined, 2) });
    });
    fireEvent.click(screen.getByRole('button', { name: 'Try again' }));
    expect(s.store.state).toMatchObject({ screen: 'connect', flow: 'undo' });
    expect(text()).not.toContain('Remove Glassworks');
    s.close();
  });

  it.each([
    [true, 'Kiln couldn’t confirm that the app storage was erased', 'Undo isn’t finished, and your original software isn’t back yet. Run Undo again with the same backup'],
    [false, 'Kiln stopped before erasing anything', 'If Kiln stops here again, another try won’t help: ask for help'],
  ])('a failed erase (started: %s) says what is left to do, never that Undo is done', async (started, title, fix) => {
    const s = await show('undo-connect');
    await act(async () => {
      s.store.dispatch({ type: 'start', flow: 'undo', now: Date.now() });
      if (started) s.store.dispatch({ type: 'progress', p: { overall: 0.05, phase: 'flash', phasePct: 0, title: '', sub: '' } });
      s.store.dispatch({ type: 'fail', failure: explain(new StorageNotErased('RAM helper op "erase-userdata" failed', started), 3, started ? 'maybe' : 'none', false, undefined, 2) });
    });
    expect(text()).toContain(title);
    expect(text()).toContain(fix);
    expect(text()).not.toContain('software is back');
    s.close();
  });

  it.each([undefined, ...LANGS])('a waiting request: what to do first, the way to do it, and the request itself (%s)', async (lang) => {
    const s = await show('undo-connect', lang);
    await act(async () => {
      s.store.dispatch({ type: 'start', flow: 'undo', now: Date.now() });
      s.store.dispatch({ type: 'fail', failure: explain(new PendingReset('clear-first', 'boot-recovery --prompt_and_wipe_data', 'A request is waiting in misc: boot-recovery --prompt_and_wipe_data. Nothing was written.'), 3, 'none', false, undefined, 2) });
    });
    const say = catalog(lang ?? 'en');
    for (const k of ['title', 'said', 'fix']) expect(text()).toContain(say[`explain.pendingReset.first.${k}`]!);
    expect(screen.getByRole('link', { name: say['failure.getHelp']! }).getAttribute('href')).toBe(frame.help.pendingReset);
    expect(frame.help.pendingReset).toMatch(/lululemon-mirror-1\.1\/research\/undo\.md#clear-a-waiting-request$/);
    fireEvent.click(screen.getByRole('button', { name: say['failure.moreHelp']! }));
    expect(text()).toContain('boot-recovery --prompt_and_wipe_data');
    expect(text()).not.toContain(say['explain.tips.pendingReset.other.body']!); // here a restart sets nothing off
    fireEvent.click(screen.getByRole('button', { name: say['common.tryAgain']! }));
    expect(s.store.state).toMatchObject({ screen: 'connect', flow: 'undo' });
    s.close();
  });

  it.each([undefined, ...LANGS])('a dd that can\'t flush: no way to try again, and where to ask instead (%s)', async (lang) => {
    const s = await show('undo-connect', lang);
    await act(async () => {
      s.store.dispatch({ type: 'start', flow: 'undo', now: Date.now() });
      s.store.dispatch({ type: 'fail', failure: explain(new StorageNotErased('err: not started: dd can\'t flush here', false, 'flush'), 3, 'none', false, undefined, 2) });
    });
    const say = catalog(lang ?? 'en');
    for (const k of ['explain.storageRefused.title', 'explain.said.storageRefused', 'explain.storageRefused.fixFlush']) expect(text()).toContain(say[k]!);
    fireEvent.click(screen.getByRole('button', { name: say['failure.moreHelp']! }));
    for (const k of ['common.tryAgain', 'common.undoWithBackup']) expect(screen.queryByRole('button', { name: say[k]! }), k).toBeNull();
    expect(screen.getByRole('link', { name: say['failure.getHelp']! }).getAttribute('href')).toBe(frame.help.recovery);
    s.close();
  });

  it.each([undefined, ...LANGS])('a request that isn\'t for recovery: its own words, and no way to the tool that can\'t clear it (%s)', async (lang) => {
    const s = await show('undo-connect', lang);
    await act(async () => {
      s.store.dispatch({ type: 'start', flow: 'undo', now: Date.now() });
      s.store.dispatch({ type: 'fail', failure: explain(new PendingReset('ask-first', 'bootonce-bootloader', 'A request is waiting in misc: bootonce-bootloader. Nothing was written.'), 3, 'none', false, undefined, 2) });
    });
    const say = catalog(lang ?? 'en');
    for (const k of ['explain.pendingReset.ask.title', 'explain.pendingReset.first.said', 'explain.pendingReset.ask.fix']) expect(text()).toContain(say[k]!);
    expect(text()).not.toContain(say['explain.pendingReset.first.fix']!);
    expect(screen.getByRole('link', { name: say['failure.getHelp']! }).getAttribute('href')).toBe(frame.help.recovery);
    expect([...document.querySelectorAll('a')].filter((a) => a.href.includes('clear-a-waiting-request'))).toEqual([]);
    expect(screen.queryByRole('button', { name: say['common.tryAgain']! })).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: say['failure.moreHelp']! }));
    expect(text()).toContain('bootonce-bootloader');
    s.close();
  });

  it('a waiting request on a second Undo doesn\'t say the panel is as it was, and warns against a restart', async () => {
    const s = await show('undo-connect');
    await act(async () => {
      s.store.dispatch({ type: 'changed', by: 'written' });
      s.store.dispatch({ type: 'start', flow: 'undo', now: Date.now() });
      s.store.dispatch({ type: 'fail', failure: explain(new PendingReset('clear-first', 'boot-recovery', 'waiting'), 3, 'none', false, 'written', 2) });
    });
    expect(text()).toContain('This try changed nothing');
    expect(text()).not.toMatch(/Nothing on your panel has changed/);
    expect(text()).toMatch(/don’t unplug or restart/);
    s.close();
  });

  it('the README that Get help opens says where to ask', () => {
    expect(frame.help.recovery).toMatch(/lululemon-mirror-1\.1\/README\.md$/);
    expect(readFileSync(`${process.cwd()}/../../../frames/lululemon-mirror-1.1/README.md`, 'utf8')).toMatch(/\[open an issue\]\(https:\/\/github\.com\/GlassworksHQ\/glassworks\/issues\)/);
  });

  it('the guide it links to exists, and names the tool', () => {
    const guide = readFileSync(`${process.cwd()}/../../../frames/lululemon-mirror-1.1/research/undo.md`, 'utf8');
    expect(guide).toMatch(/^## Clear a waiting request$/m);
    expect(guide).toContain('../tools/uart-booti-test.html');
  });

  it('Done has the log with what Undo read, without the parts\' hashes', async () => {
    const s = await show('undo-connect');
    await act(async () => {
      s.store.dispatch({ type: 'start', flow: 'undo', now: Date.now() });
      s.store.dispatch({ type: 'partition', part: 'vbmeta_a', state: 'done', info: { size: 4096, sha256: 'ab'.repeat(32) } });
      s.store.dispatch({ type: 'log', line: 'misc: no request is waiting' });
      s.store.dispatch({ type: 'done', done: { ...undoDone(s.store.state.undo, frame), showLog: true } });
    });
    fireEvent.click(screen.getByRole('button', { name: 'Technical log' }));
    expect(text()).toContain('misc: no request is waiting');
    expect(text()).not.toMatch(/abab|vbmeta_a/);
    s.close();
  });

  /** Runs Undo's restore over a link that answers from memory. Returns what the page said while it ran. */
  async function restore(erase: () => Promise<void>, start = new Uint8Array(8192).fill(7), lang?: string) {
    const s = await show('undo-connect', lang);
    const inside = s as unknown as { d: { recipe: typeof sim.recipe; backups: BackupStore }; confirmedUndo: unknown; restore(fb: InstallerLink): Promise<void>; fail(at: number, e: unknown): void };
    const plan = { ...sim.recipe.backup, checkUndo: async () => {}, ours: undefined };
    inside.d.recipe = { ...sim.recipe, backup: plan };
    inside.d.backups = new BackupStore('mirror11-pages');
    inside.confirmedUndo = { files: new Map(plan.parts.map((p) => [p, new Uint8Array(4096)])) };
    const seen: { sub: string; touched: boolean }[] = [];
    const stop = s.store.subscribe(() => {
      const { progress: { sub }, touched } = s.store.state;
      if (seen.at(-1)?.sub !== sub) seen.push({ sub, touched });
    });
    await act(async () => {
      s.store.dispatch({ type: 'start', flow: 'undo', now: Date.now() });
      await inside.restore({
        log: () => {}, getvar: async () => '', partitionSize: async () => 4096, readPartition: async () => new Uint8Array(4096),
        flashVerified: async () => {}, reboot: async () => {}, readStorage: async () => start, eraseStorage: erase,
      }).catch((e: unknown) => { inside.fail(3, e); });
    });
    stop();
    return { s, seen, store: inside.d.backups };
  }

  it('saves a copy first, as a step of its own that writes nothing, and only then erases', async () => {
    const idb = installFakeIdb();
    try {
      const { s, seen } = await restore(async () => {});
      expect(seen.filter((x) => /copy|Erasing/.test(x.sub))).toEqual([
        { sub: 'Saving a copy of what it erases', touched: false }, { sub: 'Erasing the app storage', touched: true },
      ]);
      expect(s.store.state.screen).toBe('done');
      s.close();
    } finally { idb.restore(); }
  });

  it.each([[false, 'This try changed nothing'], [true, 'Kiln stopped while erasing the app storage']])('an erase that stopped (started: %s) counts as a write only once it began', async (started, said) => {
    const idb = installFakeIdb();
    vi.spyOn(console, 'error').mockImplementation(() => {});
    try {
      const { s } = await restore(async () => { throw new StorageNotErased('RAM helper op "erase-userdata" failed', started); });
      expect(s.store.state).toMatchObject({ screen: 'error', touched: started, failure: { wrote: started } });
      expect(s.store.state.changed).toBe(started ? 'written' : undefined);
      expect(text()).toContain(said);
      s.close();
    } finally { idb.restore(); vi.restoreAllMocks(); }
  });

  it.each([undefined, ...LANGS])('a browser with no room for the copy: nothing erased, and what to do about the browser, not the panel (%s)', async (lang) => {
    const idb = installFakeIdb();
    vi.spyOn(console, 'error').mockImplementation(() => {});
    try {
      idb.fake.faults = { onWriteError: () => new DOMException('', 'QuotaExceededError') };
      let erased = false;
      const { s, store } = await restore(async () => { erased = true; }, undefined, lang);
      expect(erased).toBe(false);
      expect(s.store.state).toMatchObject({ screen: 'error', touched: false, failure: { wrote: false } });
      const say = catalog(lang ?? 'en');
      for (const k of ['explain.storageCopy.title', 'explain.said.storageRefused', 'explain.storageCopy.fix']) expect(text()).toContain(say[k]!);
      expect(text()).not.toContain(say['explain.storageRefused.fix']!);
      expect(screen.queryByRole('button', { name: say['common.tryAgain']! })).toBeNull();
      // the Undo page, where an older copy can be deleted
      fireEvent.click(screen.getByRole('button', { name: say['failure.moreHelp']! }));
      await act(async () => { fireEvent.click(screen.getByRole('button', { name: say['common.undoWithBackup']! })); });
      await vi.waitFor(() => { expect(s.store.state).toMatchObject({ screen: 'undo', flow: 'undo' }); });
      idb.fake.faults = {};
      expect(await store.storageCopies()).toEqual([]);
      s.close();
    } finally { idb.restore(); vi.restoreAllMocks(); }
  });

  it('a refused Undo is separate from a stopped install on the same page', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    localStorage.clear();
    const sent: string[] = [];
    vi.stubGlobal('location', { origin: 'https://kiln.glassworks.dev', search: '', pathname: '/', hash: '', href: 'https://kiln.glassworks.dev/' });
    vi.stubGlobal('fetch', async (url: string, init?: RequestInit) => { if (url.endsWith('/kiln-stats')) sent.push(String(init?.body)); return new Response(null, { status: 204 }); });
    try {
      const s = await show('undo-connect');
      const inside = s as unknown as { fail(at: number, e: unknown): void };
      Object.defineProperty(s, 'simulated', { value: false });
      for (const e of [new StorageNotErased('full', false, 'copy'), new StorageNotErased('no flush', false, 'flush'), new PendingReset('ask-first', 'bootonce-bootloader', 'waiting'), new PendingReset('clear-first', 'boot-recovery', 'waiting')]) {
        await act(async () => { s.store.dispatch({ type: 'start', flow: 'undo', now: Date.now() }); inside.fail(3, e); });
        expect(s.store.state).toMatchObject({ screen: 'error', flow: 'undo' });
        await act(async () => { await s.undo(); });
      }
      await new Promise((r) => setTimeout(r, 20));
      expect(sent.map((row) => JSON.parse(row))).toEqual(Array.from({ length: 4 }, () =>
        expect.objectContaining({ flow: 'undo', result: 'failure', detail: expect.any(String) })));
      sent.length = 0;

      await act(async () => { s.store.dispatch({ type: 'start', flow: 'install', now: Date.now() }); inside.fail(2, new Error('gone')); });
      await vi.waitFor(() => { expect(sent).toHaveLength(2); });
      expect(JSON.parse(sent[0]!)).toMatchObject({ flow: 'undo', result: 'abandoned', reason: 'leftFlow' });
      expect(JSON.parse(sent[1]!)).toMatchObject({ result: 'failure', detail: 'Error: gone' });
      s.close();
    } finally { vi.unstubAllGlobals(); vi.restoreAllMocks(); localStorage.clear(); }
  });

  it('keeps both verified copies when a second tab runs Undo during the first erase, even in the same second', async () => {
    const idb = installFakeIdb();
    try {
      vi.useFakeTimers({ toFake: ['Date'], now: new Date('2026-12-30T12:00:00Z') });
      const first = await restore(async () => {
        const second = await restore(async () => {}, new Uint8Array(8192).fill(9));
        second.s.close();
      });
      expect(first.s.store.state.screen).toBe('done');
      first.s.close();
      const reopened = new BackupStore('mirror11-pages');
      const copies = await reopened.storageCopies();
      expect(await Promise.all(copies.map(async m => (await reopened.files(m))[0]!.data[0]))).toEqual([9, 7]);
    } finally { idb.restore(); vi.useRealTimers(); }
  });

  it('says before it starts that a copy stays in this browser and deletes it on request, without the backup', async () => {
    const idb = installFakeIdb();
    try {
      const u = await show('undo');
      expect(text()).toContain('saves a copy of the part it erases in this browser');
      u.close(); cleanup();

      const { s, store } = await restore(async () => {});
      const boot = await backupFile('boot', new Uint8Array(16));
      await store.save({ id: 'mirror11-backup-20261212-200000', created: '2026-12-12T20:00:00Z', bootWasPatched: false, files: [{ part: 'boot', size: 16, sha256: boot.sha256 }] }, [boot]);
      expect(await store.storageCopies()).toHaveLength(1);

      await vi.waitFor(() => { expect(text()).toContain('It can hold personal data'); });
      await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Delete the copy' })); });
      await vi.waitFor(() => { expect(text()).toContain('The copy is deleted'); });
      expect((await store.list()).map((m) => m.id)).toEqual(['mirror11-backup-20261212-200000']);
      s.close();
    } finally { idb.restore(); }
  });

  it.each<[string, number]>([['after its first 4 KiB', 4096], ['inside its first 4 KiB', 2048]])('an erase that stopped %s never costs the whole copy from before it', async (_what, zeroed) => {
    const idb = installFakeIdb();
    vi.spyOn(console, 'error').mockImplementation(() => {});
    const whole = new Uint8Array(8192).fill(7);
    const begun = whole.slice().fill(0, 0, zeroed);
    const held = async (store: BackupStore) => Promise.all((await store.storageCopies()).map(async (m) => (await store.files(m))[0]!.data));
    try {
      vi.useFakeTimers({ toFake: ['Date'], now: new Date('2026-12-12T12:00:00Z') });
      const a = await restore(async () => { throw new StorageNotErased('the power went', true); }, whole);
      a.s.close(); cleanup();
      vi.setSystemTime(new Date('2026-12-30T12:00:00Z'));
      const b = await restore(async () => {}, begun);
      expect(await held(b.store)).toEqual([begun, whole]);
      await vi.waitFor(() => { expect(text()).toContain('This browser has copies of the erased storage'); });
      expect(text()).toContain('the oldest from Dec 12, 2026');
      expect(screen.getByRole('button', { name: 'Delete the copies' })).toBeTruthy();
      b.s.close(); cleanup();

      const next = new Uint8Array(8192).fill(9); // the Mirror has started and set its storage up since
      const c = await restore(async () => {}, next);
      expect(await held(c.store)).toEqual([next, begun, whole]);
      await vi.waitFor(() => { expect(text()).toContain('This browser has copies of the erased storage'); });
      c.s.close(); cleanup();

      const d = await restore(async () => {}, begun);
      await vi.waitFor(() => { expect(screen.getByRole('button', { name: 'Delete the copies' })).toBeTruthy(); });
      await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Delete the copies' })); });
      await vi.waitFor(() => { expect(text()).toContain('The copies are deleted'); });
      expect(await d.store.storageCopies()).toEqual([]);
      d.s.close();
    } finally { idb.restore(); vi.useRealTimers(); vi.restoreAllMocks(); }
  });

  it('Done says nothing of it when none was', async () => {
    const s = await show('undo-done');
    expect(text()).toContain('Its app storage was erased');
    expect(text()).not.toContain('recovery mode');
    s.close();
  });
});
