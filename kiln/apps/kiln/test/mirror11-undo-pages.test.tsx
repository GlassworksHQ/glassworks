// @vitest-environment jsdom
// The lululemon Mirror 1.1's Undo pages: it erases the app storage, and says so before it starts, in every language; what
// it says when the erase fails, when it was never started, and when a request for recovery is waiting.
import { readFileSync } from 'node:fs';
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import { PendingReset, StorageNotErased } from '@glassworks/kiln-core';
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

  it.each([
    [true, 'Kiln couldn’t confirm that the app storage was erased', 'Undo isn’t finished, and your original software isn’t back yet. Run Undo again with the same backup'],
    [false, 'Kiln stopped before erasing anything', 'Restart your panel, connect it again'],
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

  it('Done says nothing of it when none was', async () => {
    const s = await show('undo-done');
    expect(text()).toContain('Its app storage was erased');
    expect(text()).not.toContain('recovery mode');
    s.close();
  });
});
