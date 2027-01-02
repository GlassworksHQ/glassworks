// @vitest-environment jsdom
// Every failure explain.ts tells apart has its own ?demo=error-… (#672), so the error screen can be reviewed for each:
// each demo lands on the error screen with that rule's title, and none falls through to the generic one by accident.
import { act, cleanup, render } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { frame as s1PlusUi, demoFrame as s1Demo } from './s1-frame';
import { DEMOS, demoSession, enterDemo, type Demo } from '../src/wizard/demo';
import type { Session } from '../src/wizard/session';
import { Wizard } from '../src/wizard/Wizard';

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: q.includes('reduce'), media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
  vi.spyOn(console, 'error').mockImplementation(() => {});
});
const open: Session[] = [];
afterEach(() => { cleanup(); for (const s of open.splice(0)) s.close(); });

/** Each error demo and the title explain.ts gives its failure. */
const TITLES: [Demo, string][] = [
  ['error-no-recovery', 'Kiln can\'t see your panel'],
  ['error-in-android', 'Put your panel in recovery mode first'],
  ['error-no-answer', 'Unplug your panel, then start again'],
  ['error-stopped-again', 'Unplug your panel, then start again'],
  ['error-maskrom', 'Disconnect all power, including USB'],
  ['error-maskrom-again', 'Disconnect all power, including USB'],
  ['error-serial-nothing', 'Check the port you picked and the wires'],
  ['error-serial-unreadable', 'Connect GND and check the adapter\'s voltage'],
  ['error-serial-started', 'Switch your panel off, then try again'],
  ['error-serial-passed', 'Check the wire from TX on the adapter'],
  ['error-serial-held', 'Close the program that uses the serial adapter'],
  ['error-serial-gone', 'Plug the serial adapter back in'],
  ['error-denied', 'Your computer blocked USB access'],
  ['error-denied-written', 'Your computer blocked USB access'],
  ['error-undo-backup-refused', 'This backup can\'t undo the install'],
  ['error-undo-wipe-refused', 'Kiln can\'t factory-reset your panel right now'],
  ['error-undo-no-room', 'This browser couldn’t save the copy'],
  ['error-writes-refused', 'Kiln stopped before writing anything'],
  ['error-writes-stopped', 'Kiln stopped before the install was finished'],
  ['error-undo-other-request', 'Another request is waiting on your panel'],
  ['error-undo-denied', 'Your computer blocked USB access'],
  ['error-pending-reset', 'A factory reset is still waiting on your panel'],
  ['error-pending-recovery', 'Something is already waiting on your panel'],
  ['error-loader', 'Your panel disconnected'],
  ['error-loader-put-back', 'Kiln found extra data in the boot image'],
  ['error-loader-copy', 'Kiln couldn’t save a copy of your panel’s startup software'],
  ['error-secure-boot', 'This panel only runs signed software'],
  ['error-not-this-panel', 'Kiln doesn\'t recognize this panel'],
  ['error-wrong-chip', 'Check which panel you have'],
  ['error-wrong-chip-known', 'Check which panel you have'],
  ['error-layout', 'Kiln doesn\'t support this version of your panel yet'],
  ['error-usb-unreliable', 'The two boot image reads didn’t match'],
  ['error-splash-logo', 'A startup logo is missing'],
  ['error-backup-verify', 'Kiln couldn’t verify the saved backup'],
  ['error-loader-unconfirmed', 'Check your panel’s recovery options'],
  ['error-download', 'Kiln couldn\'t download a file'],
  ['error-release', 'Kiln couldn\'t download a file'],
  ['error-no-release', 'Glassworks isn\'t available to download yet'],
  ['error-not-started', 'Kiln couldn’t confirm startup'],
  ['error-not-started-again', 'Kiln couldn’t confirm startup'],
  ['error-adb-held', 'Another program is using your panel'],
  ['error-backup-refused', 'This backup can\'t undo the install'],
  ['error-boot-interrupted', 'Your restore stopped partway'],
  ['error-boot-mismatch', 'This backup doesn\'t match your panel'],
  ['error-nothing-picked', 'Nothing was picked'],
  ['error-earlier', 'Your panel disconnected'],
  ['error-unknown', 'Kiln couldn\'t finish'],
  ['error-unknown-written', 'Kiln couldn\'t finish writing'],
];

describe('the error screen, one demo per failure', () => {
  it('every error demo is in the list', () => {
    expect(DEMOS.filter((d) => d.startsWith('error-') && d !== 'error-written').sort()).toEqual(TITLES.map(([d]) => d).sort());
  });

  it.each(TITLES)('%s: %s', async (which, title) => {
    const s = demoSession(s1Demo, which);
    open.push(s);
    render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
    await act(() => enterDemo(s, s1Demo, which));
    expect(s.store.state.screen).toBe('error');
    expect(document.querySelector('h1')?.textContent).toBe(title);
  }, 20_000);

  it('a failure after the new software is in place says so, as the session\'s own does (fail with installed)', async () => {
    for (const which of ['error-not-started', 'error-adb-held', 'error-nothing-picked'] as Demo[]) {
      const s = demoSession(s1Demo, which);
      open.push(s);
      await enterDemo(s, s1Demo, which);
      expect(s.store.state.failure?.body, which).toMatch(/^The new software is already on your panel\./);
    }
  });

  it('error-boot-interrupted tells the user recovery mode stays open and the screen stays dark', async () => {
    const s = demoSession(s1Demo, 'error-boot-interrupted');
    open.push(s);
    await enterDemo(s, s1Demo, 'error-boot-interrupted');
    expect(s.store.state.failure?.loaderKept).toBe(true);
    expect(s.store.state.failure?.happened).toContain('screen stays dark until the restore is finished');
  });
});
