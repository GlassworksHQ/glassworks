// @vitest-environment jsdom
// The Undo flow's screens: Step 1 (Backup — choice, backup links, refused/unreadable notes, Continue),
// Step 2 (Remove Glassworks — BrowserAsk, factory Skip, still-on Switch to factory reset, reset-no-usb Try again / Continue),
// and Step 3 (Recovery — green confirmation after apps are back, or skipped note in factory mode).
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { kilnFrame as pro120 } from '@glassworks/sonoff-nspanel-pro-120-installer/kiln';
import { kilnSim as sim120 } from '@glassworks/sonoff-nspanel-pro-120-installer/sim';
import { kilnFrame as gen2 } from '@glassworks/sonoff-nspanel-pro-gen2-installer/kiln';
import { kilnSim as simGen2 } from '@glassworks/sonoff-nspanel-pro-gen2-installer/sim';
import { kilnFrame as xlFrame } from '@glassworks/shelly-wall-display-xl-installer/kiln';
import { kilnSim as xlSim } from '@glassworks/shelly-wall-display-xl-installer/sim';
import { kilnFrame as x1iFrame } from '@glassworks/shelly-wall-display-x1i-installer/kiln';
import { kilnSim as x1iSim } from '@glassworks/shelly-wall-display-x1i-installer/sim';
import { kilnFrame as x2iFrame } from '@glassworks/shelly-wall-display-x2i-installer/kiln';
import { kilnSim as x2iSim } from '@glassworks/shelly-wall-display-x2i-installer/sim';
import { readFileSync } from 'node:fs';
import { frame as s1PlusUi, demoFrame as s1Demo } from './s1-frame';
import { I18nProvider } from '../src/i18n/I18n';
import { demoSession, enterDemo, type Demo } from '../src/wizard/demo';
import { Wizard } from '../src/wizard/Wizard';
import { undoDone } from '../src/wizard/state';
import type { UsbUndoLeft } from '@glassworks/kiln-core';

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: q.includes('reduce'), media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
});
afterEach(() => cleanup());

async function undo(which: Demo) {
  const s = demoSession(s1Demo, which);
  render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
  await act(() => enterDemo(s, s1Demo, which));
  return s;
}
const link = (name: RegExp) => screen.getByRole('button', { name }) as HTMLButtonElement;
const pick = (name: string) => fireEvent.change(document.querySelector('input[type=file]')!, { target: { files: [new File(['not a zip'], name)] } });

describe.each([{ frame: pro120, sim: sim120 }, { frame: gen2, sim: simGen2 }])('$frame.id radio recovery', (demo) => {
  it.each(['undo-done', 'undo-done-skipped'] as const)('%s reports only the work Android skipped', async (which) => {
    const s = demoSession(demo, which);
    render(<Wizard session={s} frame={demo.frame} base={`/${demo.frame.id}`} />);
    await act(() => enterDemo(s, demo, which));
    if (which === 'undo-done-skipped') {
      expect(s.store.state.done?.radioWarning).toBe('skipped');
      expect(document.body.textContent).toContain('U-Boot Copy A');
      expect(document.body.textContent).toContain('Thread or Zigbee router firmware');
      expect(document.body.textContent).toContain('reinstall Glassworks');
      expect(document.body.textContent).toContain('without skipping');
      expect(document.body.textContent).not.toContain('Every part checked');
      expect(document.body.textContent).not.toContain('eWeLink as the home screen');
    } else {
      expect(s.store.state.done?.radioWarning).toBeFalsy();
      expect(document.body.textContent).toContain(demo.frame.undoLauncher ? 'Android enabled eWeLink.' : demo.frame.undo.keep.restored);
      expect(document.body.textContent).not.toContain('radio recovery');
    }
    s.close();
  });
});

describe('Gen 2 removal results', () => {
  it.each([
    ['undo-apps-back', 'Glassworks was removed', 'Android enabled eWeLink.'],
    ['undo-disabled', 'Glassworks is disabled but still installed', 'Android enabled eWeLink.'],
    ['undo-launcher-unknown', 'Glassworks was removed', 'couldn’t confirm whether Android enabled eWeLink'],
    ['undo-still-on', 'Glassworks is still active', 'didn’t try to enable eWeLink'],
    ['undo-admin', 'Glassworks is still active', 'still a device administrator'],
    ['undo-done', 'Glassworks was removed', 'Android enabled eWeLink.'],
    ['undo-done-disabled', 'Glassworks is disabled but still installed', 'couldn’t confirm whether Android enabled eWeLink'],
  ] as const)('%s separates removal from launcher status', async (which, heading, status) => {
    const demo = { frame: gen2, sim: simGen2 };
    const s = demoSession(demo, which);
    render(<Wizard session={s} frame={gen2} base={`/${gen2.id}`} />);
    await act(() => enterDemo(s, demo, which));
    if (which.startsWith('undo-done')) {
      expect(s.store.state.undo.removal).toBeUndefined();
      expect(s.store.state.done?.removal?.title).toBe(heading);
    }
    expect(screen.getByText(heading)).toBeTruthy();
    expect(document.body.textContent).toContain(status);
    expect(document.body.textContent).not.toContain('removed or turned off');
    if (which === 'undo-admin') expect(document.body.textContent).toContain('didn’t try to enable eWeLink');
    if (which === 'undo-done-disabled') expect(document.body.textContent).not.toContain('eWeLink as the home screen');
    s.close();
  });
});

// The first start turns Shelly's launcher off, before Glassworks is on: skipping the step that turns it back on can
// leave no home app at all (frame-agent/glassworks_shelly_stargate_lib.sh, docs/restore-rockusb.md "After restoring").
describe.each([{ frame: xlFrame, sim: xlSim }, { frame: x1iFrame, sim: x1iSim }, { frame: x2iFrame, sim: x2iSim }])('$frame.id without Remove Glassworks', (demo) => {
  const show = async (which: Demo, lang?: string) => {
    const s = demoSession(demo, which);
    const words = (l: string, ns: string) => JSON.parse(readFileSync(`${process.cwd()}/src/i18n/catalogs/${ns}/${l}.json`, 'utf8')) as Record<string, string>;
    const wizard = <Wizard session={s} frame={demo.frame} base={`/${demo.frame.id}`} />;
    render(lang ? <I18nProvider loaders={{}} initial={{ lang, catalogs: { setup: words(lang, 'setup'), kiln: words(lang, 'kiln') } }}>{wizard}</I18nProvider> : wizard);
    await act(() => enterDemo(s, demo, which));
    return s;
  };
  const text = () => document.body.textContent ?? '';

  it('the step says when to skip it, and what it does', async () => {
    const s = await show('undo-remove');
    expect(link(/Skip/)).toBeTruthy();
    expect(text()).toContain('Only skip this step if your panel won’t start');
    expect(text()).toContain('turns Shelly’s home screen back on');
    expect(text()).not.toContain('stays off');
    s.close();
  });

  it('Done says what brings Shelly\'s home screen back, true whether it is off or not, with the way to the install', async () => {
    const s = await show('undo-done-skipped');
    expect(text()).toContain('Don’t see Shelly’s home screen?');
    expect(text()).toContain('Install Glassworks again, then run Undo without skipping a step');
    expect(text()).not.toMatch(/still off|recovery menu/);
    expect(screen.getAllByRole('button', { name: 'Install Glassworks again' })).toHaveLength(1);
    await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Install Glassworks again' })); });
    expect(s.store.state).toMatchObject({ screen: 'connect', flow: 'install' });
    s.close();
  });

  it('Done says nothing of it when Glassworks was removed', async () => {
    const s = await show('undo-done');
    expect(text()).not.toContain('Don’t see');
    s.close();
  });

  it('a Remove Glassworks that stopped never says the launcher is back on: it comes after Glassworks', () => {
    expect(demo.frame.undo.giveBack.stillOn).toBe('Glassworks is still active');
  });

  it.each(['de', 'es', 'fr', 'it', 'nl', 'pl', 'pt-BR', 'sv'])('both pages say it in %s', async (lang) => {
    const say: Record<string, string> = JSON.parse(readFileSync(`${process.cwd()}/src/i18n/catalogs/kiln/${lang}.json`, 'utf8'));
    const fill = (key: string) => say[key]!.replaceAll('{maker}', 'Shelly').replaceAll('{app}', 'Glassworks');
    let s = await show('undo-remove', lang);
    expect(text()).toContain(fill('undo.remove.skipLauncher'));
    s.close(); cleanup();
    s = await show('undo-done-skipped', lang);
    expect(text()).toContain(fill('undo.done.launcherOff'));
    expect(text()).toContain(fill('undo.done.launcherOffBody'));
    s.close();
  });
});

it('skipping removal on the S1 explains how to restore Aqara’s radio after the reset', async () => {
  const s = await undo('undo-done-skipped');
  expect(s.store.state.done).toMatchObject({ radioWarning: 'skipped', body: s1PlusUi.undo.factory.restored });
  expect(document.body.textContent).toContain('Kiln skipped radio recovery');
  expect(document.body.textContent).toContain('Aqara’s original radio firmware');
  expect(document.body.textContent).toContain('reinstall Glassworks');
  expect(document.body.textContent).toContain('Remove Glassworks');
  expect(document.body.textContent).not.toMatch(/U-Boot Copy A|original Zigbee firmware|Every part checked/);
  expect(document.body.textContent).not.toContain('home screen?');
  s.close();
});

it('distinguishes an unconfirmed S1 radio restore from a deliberate skip', async () => {
  const s = await undo('undo-done');
  act(() => {
    const done = undoDone({ ready: true, appsBack: false, tried: true, depth: 'factory' }, s1PlusUi);
    s.store.dispatch({ type: 'done', done });
  });
  expect(document.body.textContent).toContain('Kiln couldn’t confirm radio recovery');
  expect(document.body.textContent).toContain('the radio may still be using it');
  expect(document.body.textContent).not.toMatch(/Kiln skipped|Every part checked/);
  s.close();
});

describe('what Undo could not put back on the S1', () => {
  const LEFT = [{ what: 'network-check', why: 'unconfirmed' }, { what: 'adb-key-timeout', why: 'unconfirmed' }] as const;
  const show = async (left: readonly UsbUndoLeft[] | undefined, lang?: string) => {
    const s = demoSession(s1Demo, 'undo-done');
    const words = (l: string, ns: string) => JSON.parse(readFileSync(`${process.cwd()}/src/i18n/catalogs/${ns}/${l}.json`, 'utf8')) as Record<string, string>;
    const wizard = <Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />;
    render(lang ? <I18nProvider loaders={{}} initial={{ lang, catalogs: { setup: words(lang, 'setup'), kiln: words(lang, 'kiln') } }}>{wizard}</I18nProvider> : wizard);
    act(() => {
      s.store.dispatch({ type: 'undo', patch: { depth: 'keep', appsBack: true, tried: true, ...(left ? { left } : {}) } });
      s.store.dispatch({ type: 'start', flow: 'undo', now: Date.now() });
      s.store.dispatch({ type: 'done', done: undoDone(s.store.state.undo, s1PlusUi) });
    });
    return s;
  };
  const text = () => document.body.textContent ?? '';

  it('Done names each one', async () => {
    const s = await show(LEFT);
    expect(text()).toContain('Android’s network check');
    expect(text()).toContain('7-day limit for computers allowed over USB');
    s.close(); cleanup();
    const one = await show([LEFT[1]]);
    expect(text()).not.toContain('Android’s network check');
    expect(text()).toContain('7-day limit');
    one.close();
  });

  it('and says nothing when all is back', async () => {
    const s = await show(undefined);
    expect(text()).not.toMatch(/couldn’t confirm/);
    s.close();
  });

  it('keeping the settings: Done says USB debugging is still on and how to turn it off', async () => {
    const s = await show(undefined);
    expect(text()).toContain('USB debugging is still on');
    expect(text()).toContain('that Factory reset turns it off too');
    expect(text()).not.toContain('adb shell');
    s.close();
    expect(s1PlusUi.undo.factory.restored).not.toContain('USB debugging');
  });

  it.each(['de', 'es', 'fr', 'it', 'nl', 'pl', 'pt-BR', 'sv'])('all of it in %s', async (lang) => {
    const say: Record<string, string> = JSON.parse(readFileSync(`${process.cwd()}/src/i18n/catalogs/kiln/${lang}.json`, 'utf8'));
    const s = await show(LEFT, lang);
    for (const k of ['undo.done.leftNetworkCheck', 'undo.done.leftKeyTimeout']) expect(text()).toContain(say[k]!);
    s.close();
    const words = JSON.parse(readFileSync(`${process.cwd()}/../../../frames/aqara-s1-plus/design/words/${lang}.json`, 'utf8')) as { words: { undo: { keep: { restored: string } } } };
    expect(words.words.undo.keep.restored).not.toMatch(/adb shell|adb_enabled/);
    expect(words.words.undo.keep.restored).toMatch(/USB/);
  });
});

describe('the Undo screens', () => {
  it('turns "Use browser backup" off while a file is checked', async () => {
    const s = await undo('undo');
    expect(s.store.state.undo.source).toBe('browser');
    pick('mine.zip');
    expect(link(/Use browser backup/).disabled).toBe(true);
    await vi.waitFor(() => expect(s.store.state.undo.checking).toBe(false)); // this file isn't a backup
    expect(link(/Use browser backup/).disabled).toBe(false);
    expect(link(/Choose another file/).disabled).toBe(false); // a file is always one click away, whatever this browser holds
    s.close();
  });

  it('turns "Choose another file" off while a file is checked', async () => {
    const s = await undo('connect'); // no backup in this browser
    await act(() => s.openUndo());
    expect(link(/Choose file|Use a backup ZIP instead/).disabled).toBe(false);
    pick('mine.zip');
    expect(link(/Choose another file/).disabled).toBe(true);
    await vi.waitFor(() => expect(s.store.state.undo.checking).toBe(false));
    expect(link(/Choose another file/).disabled).toBe(false);
    s.close();
  });

  it('Step 1 (Backup): offers the frame\'s depths in order and starts with Continue', async () => {
    const s = await undo('undo');
    const radios = screen.getAllByRole('radio');
    expect(radios.map((r) => r.textContent)).toEqual([expect.stringMatching(/^Keep your settings/), expect.stringMatching(/^Reset to Aqara factory settings/)]);
    expect(radios[0]!.getAttribute('aria-checked')).toBe('true');
    fireEvent.click(radios[1]!);
    expect(radios[1]!.getAttribute('aria-checked')).toBe('true');
    expect(link(/^Continue$/).disabled).toBe(false);
    s.close();
  });

  it('Step 1 (Backup): disables Continue on a refused backup and links the manual restore guide', async () => {
    const s = await undo('undo-refused');
    expect(screen.getByText('This backup can\'t undo the install')).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Manual restore guide' }).getAttribute('href')).toBe(s1PlusUi.help.undo);
    expect(link(/^Continue$/).disabled).toBe(true);
    s.close();
  });

  it('Step 1 (Backup): says when this browser\'s backup can\'t be read without duplicating the message', async () => {
    const s = await undo('undo-unreadable');
    expect(screen.getByText('Kiln couldn\'t open the saved backup')).toBeTruthy();
    expect(screen.queryByText(/No backup saved in this browser/)).toBeNull();
    expect(link(/Choose file|Use a backup ZIP instead/).disabled).toBe(false);
    expect(link(/^Continue$/).disabled).toBe(true);
    s.close();
  });

  it('Step 1 (Backup): turns the backup links off while an action runs', async () => {
    const s = await undo('undo');
    expect(link(/Choose file|Use a backup ZIP instead/).disabled).toBe(false);
    act(() => s.store.dispatch({ type: 'busy', busy: 'undo-continue' }));
    expect(link(/Choose file|Use a backup ZIP instead/).disabled).toBe(true);
    s.close();
  });

  it('Step 2 (Remove Glassworks): warns before the browser device list opens, and offers Skip only for factory reset', async () => {
    const s = await undo('undo-remove');
    expect(screen.getByRole('heading', { name: 'Remove Glassworks' })).toBeTruthy();
    expect(screen.getByText(s1PlusUi.undo.giveBack.lede)).toBeTruthy();
    expect(screen.getByText('Your browser asks next')).toBeTruthy();
    expect(screen.queryByRole('button', { name: /Skip/ })).toBeNull();
    expect(link(/^Remove Glassworks$/).disabled).toBe(false);
    s.close();
    cleanup();

    const f = await undo('undo-remove-factory');
    expect(link(/Panel won't start\? Skip this/).disabled).toBe(false);
    expect(link(/^Remove Glassworks$/).disabled).toBe(false);
    f.close();
  });

  it('Step 2 (Remove Glassworks): when Glassworks stayed active under Keep, offers Switch to factory reset and Try again', async () => {
    const s = await undo('undo-still-on');
    expect(screen.getByText(s1PlusUi.undo.giveBack.stillOn)).toBeTruthy();
    expect(screen.getByText(/would not turn Glassworks off/)).toBeTruthy();
    expect(link(/^Use factory reset$/).disabled).toBe(false);
    expect(link(/^Try again$/).disabled).toBe(false);
    s.close();
  });

  it('Step 2 (Remove Glassworks): in factory mode when USB wasn\'t reached, offers Try again and Go to recovery', async () => {
    const s = await undo('undo-reset-no-usb');
    expect(screen.getByText('Kiln can\'t see your panel')).toBeTruthy();
    expect(screen.getByText(/The factory reset will remove Glassworks instead/)).toBeTruthy();
    expect(link(/^Try again$/).disabled).toBe(false);
    expect(link(/^Go to recovery$/).disabled).toBe(false);
    fireEvent.click(link(/^Go to recovery$/));
    await vi.waitFor(() => expect(s.store.state.screen).toBe('connect'));
    s.close();
  });

  it('Step 3 (Recovery): confirms Glassworks is removed, and still allows picking another backup if returning to Backup', async () => {
    const s = await undo('undo-apps-back');
    expect(screen.getByRole('heading', { name: 'Let’s put the panel in recovery mode' })).toBeTruthy();
    expect(screen.getByText(s1PlusUi.undo.giveBack.back)).toBeTruthy();
    expect(link(/^Connect$/).disabled).toBe(false);
    fireEvent.click(link(/^Back$/));
    await vi.waitFor(() => expect(s.store.state.screen).toBe('undo'));
    expect(screen.getByText('App step done')).toBeTruthy();
    expect(await screen.findByText('Backup saved in this browser')).toBeTruthy();
    expect(link(/Choose file|Use a backup ZIP instead/).disabled).toBe(false);
    s.close();
  });

  it('Step 3 (Recovery): says the panel restarts into recovery mode on its own only when the give-back did that, collapsing manual steps until asked', async () => {
    const s = await undo('undo-apps-back');
    const note = /is restarting into recovery mode on its own/;
    expect(screen.queryByText(note)).toBeNull(); // the S1's give-back doesn't restart it: the steps stay the way
    expect(screen.getByRole('list', { name: 'Recovery mode steps' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Panel didn’t show up?' })).toBeNull();
    act(() => s.store.dispatch({ type: 'undo', patch: { inRecovery: true } }));
    expect(screen.getByText(note).textContent).toBe('The panel is restarting into recovery mode on its own');
    expect(screen.getByText(/No need to open the case this time/)).toBeTruthy();
    expect(screen.getByText(/open “Panel didn’t show up\?” below/)).toBeTruthy();
    expect(screen.queryByRole('list', { name: 'Recovery mode steps' })).toBeNull(); // collapsed until expanded
    const fallback = screen.getByRole('button', { name: 'Panel didn’t show up?' });
    expect(fallback.getAttribute('aria-expanded')).toBe('false');
    fireEvent.click(fallback);
    expect(fallback.getAttribute('aria-expanded')).toBe('true');
    expect(screen.getByRole('list', { name: 'Recovery mode steps' })).toBeTruthy();
    expect(link(/^Connect$/).disabled).toBe(false);
    s.close();
  });

  it('Step 3 (Recovery): says Remove Glassworks was skipped only when it was, not when it was tried and stopped short', async () => {
    const s = await undo('undo-connect');
    expect(screen.getByText('Skipped removing Glassworks')).toBeTruthy();
    act(() => s.store.dispatch({ type: 'undo', patch: { skipped: false } }));
    expect(screen.queryByText('Skipped removing Glassworks')).toBeNull();
    expect(screen.getByText('Kiln couldn’t remove Glassworks first')).toBeTruthy();
    s.close();
  });

  it('Step 1 (Backup): a browser backup that can\'t be read leaves the file in use ready to continue', async () => {
    const s = await undo('undo');
    act(() => s.store.dispatch({ type: 'undo', patch: { source: 'file', ready: true, file: 'b · 1 file · verified', note: { kind: 'err', title: 'Couldn\'t open the browser backup', sub: 'Kiln will keep using the backup you chose.', usable: true } } }));
    expect(screen.getByText('Couldn\'t open the browser backup')).toBeTruthy();
    expect(link(/^Continue$/).disabled).toBe(false);
    s.close();
  });
});

describe('the Undo screens on a non-wiping single-depth frame (Shelly Wall Display XL)', () => {
  const xlDemo = {
    frame: xlFrame,
    sim: { ...xlSim, recipe: { ...xlSim.recipe, backup: { ...xlSim.recipe.backup, isPatched: async () => false } } },
  };
  async function undoXl(which: Demo) {
    const s = demoSession(xlDemo, which);
    render(<Wizard session={s} frame={xlFrame} base="/shelly-wall-display-xl" />);
    await act(() => enterDemo(s, xlDemo, which));
    return s;
  }

  it('Step 1 (Backup): hides the radio group and describes the single restore flow', async () => {
    const s = await undoXl('undo');
    expect(screen.queryAllByRole('radio')).toHaveLength(0);
    expect(screen.getByText(new RegExp(xlFrame.undo.keep.detail.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')))).toBeTruthy();
    expect(link(/^Continue$/).disabled).toBe(false);
    s.close();
  });

  it('Step 2 (Remove Glassworks): Skip says when to use it, and Recovery warns the original home screen stays off and lets Back return to removal', async () => {
    const s = await undoXl('undo-remove');
    expect(screen.getByText(/Only skip this step if your panel won’t start\. It removes Glassworks/)).toBeTruthy();
    fireEvent.click(link(/Panel won't start\? Skip this/));
    await vi.waitFor(() => expect(s.store.state.screen).toBe('connect'));
    expect(s.store.state.undo).toMatchObject({ skipped: true, tried: true, appsBack: false });
    expect(screen.getByText('Skipped removing Glassworks')).toBeTruthy();
    expect(screen.getByText(/without touching app data, and won’t turn the original home screen back on/i)).toBeTruthy();
    expect(screen.getByText(/An earlier attempt may already have removed Glassworks from the panel/i)).toBeTruthy();
    expect(screen.getByText(/go back and run Remove Glassworks first/i)).toBeTruthy();
    fireEvent.click(link(/^Back$/));
    await vi.waitFor(() => expect(s.store.state.screen).toBe('undo-remove'));
    s.close();
  });

  it('Step 2 (Remove Glassworks): when Glassworks stayed active, never offers Switch to factory reset', async () => {
    const s = await undoXl('undo-still-on');
    expect(screen.queryByRole('button', { name: /Use factory reset|Switch to factory reset/ })).toBeNull();
    expect(screen.queryByText(/switch to a factory reset/i)).toBeNull();
    expect(link(/^Skip and restore$/).disabled).toBe(false);
    expect(link(/^Try again$/).disabled).toBe(false);
    s.close();
  });

  it('Step 1 (Backup): hints the expected ZIP prefix before picking and bolds it when a wrong model ZIP is chosen', async () => {
    const none = await undo('undo-none');
    expect(document.body.textContent).toContain('Look for the ZIP Kiln saved. Its name starts with s1-backup, unless you renamed it.');
    expect(document.querySelector('b')?.textContent).toBeTruthy();
    expect([...document.querySelectorAll('b')].some((el) => el.textContent === 's1-backup')).toBe(true);
    none.close();
    cleanup();

    const wrong = await undo('undo-wrong-backup');
    expect(document.body.textContent).toContain('This backup is for ');
    expect(document.body.textContent).toContain('Choose the one Kiln saved for this device. Its name starts with s1-backup, unless you renamed it.');
    expect(document.body.textContent).not.toContain('**');
    expect([...document.querySelectorAll('b')].some((el) => el.textContent === 's1-backup')).toBe(true);
    wrong.close();
  });
});
