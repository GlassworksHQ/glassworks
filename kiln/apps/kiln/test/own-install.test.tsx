// @vitest-environment jsdom
// Set-up goes on only where the frame's own install ran, on every frame whose install backs up the boot image and writes
// ours. A device without it gets nothing, whichever way set-up was reached; one with any of our images, an old or a
// half-finished install too, goes on as before.
import type { PanelShell } from '@glassworks/adb';
import { KILN } from '@glassworks/frames/kiln';
import type { KilnFrame } from '@glassworks/kiln-core';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import { usbStandard } from '../src/device/UsbPage';
import { standardOfDevice, type StandardFrame } from '../src/standard/frame';
import { ownInstallRan } from '../src/standard/ownInstall';
import { StandardSession } from '../src/standard/session';
import { onNavigate, status } from '../src/wizard/routes';
import { NeedsInstallScreen } from '../src/wizard/screens';
import { Session } from '../src/wizard/session';
import { waitingForPick } from '../src/wizard/state';
import { wizardNav } from '../src/wizard/Wizard';
import { android } from './android-frame';
import { mirrorFrame } from './mirror-frame';

afterEach(cleanup);

type Props = Record<string, string>;
const entries = await Promise.all(Object.values(KILN).map((load) => load()));
const wizards = entries.flatMap((e) => (e.kind === 'wizard' ? [e.frame] : []));
const frameOf = (id: string): KilnFrame => wizards.find((f) => f.id === id)!;
const UP = { 'sys.boot_completed': '1' };
/** What each maker's own Android says of itself. */
const STOCK: Record<string, Props> = {
  'aqara-s1-plus': { 'ro.hardware': 'sun50iw10p1' },
  'shelly-wall-display-x1i': { 'ro.product.version': 'shelly_x1i_2.7.4' },
  'shelly-wall-display-x2i': { 'ro.hardware': 'rk30board', 'ro.product.version': 'shelly_x2_2.7.4' },
  'sonoff-nspanel-pro-120': { 'ro.product.version': 'NSPanel120P_3.7.0' },
  'sonoff-nspanel-pro-gen2': { 'ro.product.version': 'ns_relay_4.7.0' },
};
const READS = /^(getprop [\w.]+|pm list packages|pm path [\w.]+|true)$/;

/** A panel with these properties, and our app on it or not. `sent`: everything that isn't a read. */
function panelOf(f: KilnFrame, props: Props, o: { app?: boolean } = {}) {
  const sent: string[] = [];
  const p = {
    serial: 'one', closed: 0, sent, props,
    run: async (cmd: string) => {
      if (!READS.test(cmd)) sent.push(cmd);
      const prop = /^getprop (\S+)$/.exec(cmd)?.[1];
      return { code: 0, out: prop ? props[prop] ?? '' : cmd === `pm path ${f.appId.package}` && o.app ? `package:/data/app/${f.appId.package}/base.apk\n` : '' };
    },
    push: async () => { sent.push('push'); },
    openStream: async (service: string) => { sent.push(service); throw new Error('no app'); },
    close: async () => { p.closed++; },
  };
  return p;
}
const stock = (f: KilnFrame, o?: { app?: boolean }) => panelOf(f, { ...UP, ...STOCK[f.id] }, o);

function sessionOn(f: KilnFrame, p: PanelShell) {
  const s = new Session({
    recipe: f.recipe, frame: f, requestFel: () => new Promise(() => {}), asset: async () => new Uint8Array(), hasAsset: async () => false,
    backups: { save: async () => {}, original: async () => undefined, files: async () => [] },
    loadKey: async () => ({ publicKey: 'QAAA kiln@test' }) as never, sleep: async () => {},
    devices: { knownFastboot: async () => undefined, requestFastboot: () => new Promise(() => {}), knownAdb: async () => p, requestAdb: async () => p },
  });
  return s;
}
const stoppedAt = (s: StandardSession) => s.store.state.needsInstall;

it('covers every frame the wizard installs', () => {
  expect(wizards.map((f) => f.id).sort()).toEqual(['aqara-s1-plus', 'dahua-vth5341g', 'lululemon-mirror-1.1', 'shelly-wall-display-x1i', 'shelly-wall-display-x2i',
    'shelly-wall-display-xl', 'sonoff-nspanel-pro-120', 'sonoff-nspanel-pro-gen2']);
});

describe.each(wizards.map((f) => [f.id, f] as const))('%s', (_, f) => {
  it.each(['resume', 'wifi', 'home-assistant', 'shards', 'panes', 'radio'])('the maker\'s own software: stops with nothing sent, by way of %s', async (route) => {
    const p = stock(f);
    const s = sessionOn(f, p);
    await s.route(route);
    expect(stoppedAt(s)).toEqual({ app: false });
    expect(p.sent).toEqual([]);
    expect(p.closed).toBe(1);
  });

  it('a set-up already under way in this tab: stops before it asks whether it is the same one', async () => {
    const p = stock(f);
    const s = sessionOn(f, p);
    s.goOnFromEarlier();
    await s.route('resume');
    expect(stoppedAt(s)).toEqual({ app: false });
    expect(s.store.state.samePanel).toBeUndefined();
    expect(p.sent).toEqual([]);
  });

  it('only our app on it: no proof of the install', async () => {
    const p = stock(f, { app: true });
    const s = sessionOn(f, p);
    await s.route('resume');
    expect(stoppedAt(s)).toEqual({ app: true });
    expect(p.sent).toEqual([]);
  });

  it('another one picked after an install: stops there too', async () => {
    const p = stock(f);
    const s = sessionOn(f, p);
    await (s as unknown as { waitForPanel(flow: unknown): Promise<void> }).waitForPanel({ connectAdb: async () => p });
    expect(stoppedAt(s)).toEqual({ app: false });
    expect(p.sent).toEqual([]);
    expect(p.closed).toBe(1);
  });

  it('a panel that didn\'t answer right after the install is looked at again before the app goes on', async () => {
    const p = stock(f);
    const s = sessionOn(f, p);
    const run = p.run;
    p.run = async () => { throw new Error('adbd restarted'); };
    await (s as unknown as { waitForPanel(flow: unknown): Promise<void> }).waitForPanel({ connectAdb: async () => p });
    expect(s.store.state.setup.phase).toBe('settings');
    p.run = run;
    await s.installApp({ clock24: true, keyboard: false });
    expect(stoppedAt(s)).toEqual({ app: false });
    expect(p.sent).toEqual([]);
  });

  it.each([['the app missing or removed, or the install stopped after its boot image', false], ['the app on it', true]])('our install, %s: goes on', async (_what, app) => {
    const s = sessionOn(f, panelOf(f, { ...UP, ...STOCK[f.id], 'ro.glassworks.frame.id': f.id }, { app }));
    await s.route('resume');
    expect(stoppedAt(s)).toBeUndefined();
    expect(s.store.state.setup).toMatchObject({ phase: 'settings', update: app });
  });

  it('our install, without a frame id or an agent that says anything: the service init started is enough', async () => {
    const s = sessionOn(f, panelOf(f, { ...UP, ...STOCK[f.id], 'init.svc.glassworks_agent': 'stopped' }));
    await s.route('resume');
    expect(s.store.state.setup.phase).toBe('settings');
  });
});

describe('the S1\'s images from before the frame loader', () => {
  const s1 = frameOf('aqara-s1-plus');
  it.each(['init.svc.s1kiosk_radio', 'init.svc.s1kiosk_netwatch', 'init.svc.s1kiosk_firstboot', 'sys.s1kiosk.update.version'])('%s: goes on', async (prop) => {
    const s = sessionOn(s1, panelOf(s1, { ...UP, ...STOCK[s1.id], [prop]: '1' }));
    await s.route('resume');
    expect(s.store.state.setup.phase).toBe('settings');
  });

  it('a setting that stays after the original software is back is no proof', async () => {
    const s = sessionOn(s1, panelOf(s1, { ...UP, ...STOCK[s1.id], 'persist.s1kiosk.radio_mode': 'off', 'persist.glassworks.radio_mode': 'off' }));
    await s.route('resume');
    expect(stoppedAt(s)).toEqual({ app: false });
  });

  it('no other frame counts them', async () => {
    const xl = frameOf('shelly-wall-display-xl');
    const s = sessionOn(xl, panelOf(xl, { ...UP, 'init.svc.s1kiosk_radio': 'running' }));
    await s.route('resume');
    expect(stoppedAt(s)).toEqual({ app: false });
  });
});

describe('a panel that is still starting', () => {
  const S1 = { id: 'aqara-s1-plus', older: ['init.svc.s1kiosk_radio'] };
  const look = (at: (n: number) => Props) => {
    let n = 0;
    return ownInstallRan({ run: async (cmd) => ({ code: 0, out: at(n)[cmd.slice('getprop '.length)] ?? '' }) }, S1, { sleep: async () => { n++; }, going: () => true }).then((ran) => ({ ran, n }));
  };
  it('waits for the services of an older image', async () => {
    expect(await look((n) => (n < 40 ? {} : n < 42 ? UP : { ...UP, 'init.svc.s1kiosk_radio': 'running' }))).toEqual({ ran: true, n: 42 });
  });
  it('doesn\'t keep one that has started waiting, or wait for ever for one that never does', async () => {
    expect(await look(() => UP)).toEqual({ ran: false, n: 3 });
    expect(await look(() => ({}))).toEqual({ ran: false, n: 89 });
  });
  it('another frame\'s id is no proof, and no answer is an error, not a no', async () => {
    expect((await look(() => ({ ...UP, 'ro.glassworks.frame.id': 'shelly-wall-display-xl' }))).ran).toBe(false);
    await expect(ownInstallRan({ run: async () => { throw new Error('closed'); } }, S1, { sleep: async () => {}, going: () => true })).rejects.toThrow('closed');
    await expect(ownInstallRan({ run: async () => ({ code: 1, out: '' }) }, S1, { sleep: async () => {}, going: () => true })).rejects.toThrow();
  });
});

describe('a frame without a boot image of ours', () => {
  it.each<[string, StandardFrame]>([
    ['the original Mirror', standardOfDevice(mirrorFrame)],
    ...[android, ...entries.flatMap((e) => (e.kind === 'usb' ? [e.frame] : []))].map((f): [string, StandardFrame] => [f.id, usbStandard(f, f.apps[0]!)]),
  ])('%s: goes on as before, and isn\'t asked for it', async (_name, standard) => {
    const asked: string[] = [];
    const p: PanelShell = { run: async (cmd) => { asked.push(cmd); return { out: '', code: 0 }; }, push: async () => {} };
    const s = new StandardSession({ standard, devices: { knownAdb: async () => p, requestAdb: async () => p }, loadKey: async () => ({ publicKey: 'QAAA kiln@test' }) as never, sleep: async () => {} });
    expect(await s.connectPanel()).toBe(true);
    expect(stoppedAt(s)).toBeUndefined();
    expect(asked.filter((c) => /init\.svc|boot_completed/.test(c))).toEqual([]);
  });
});

describe('the page', () => {
  it('leads to the install from its start, and nothing holds the person there', async () => {
    const f = frameOf('shelly-wall-display-xl');
    const p = stock(f);
    const s = sessionOn(f, p);
    await s.click('route', () => s.route('resume'));
    const st = s.store.state;
    expect(status(st)).toBe('idle');
    expect(onNavigate(st, true, 'start')).toEqual({ kind: 'enter', step: 'start', fresh: true });
    const steps = wizardNav(st, s);
    expect(steps.map((x) => x.mark)).toEqual(['done', 'now', 'todo', 'todo', 'todo']); // nothing says that the new software is on it
    expect(steps.some((x) => x.lock || x.sub)).toBe(false);
    expect(waitingForPick({ ...st, wrote: true, setup: { phase: 'waiting', note: '', appNext: true } })).toBe(false);
    render(<NeedsInstallScreen app={false} wrote={false} session={s} />);
    expect(screen.getByRole('heading').textContent).toBe('Start with the install');
    expect(screen.getByRole('alert').textContent).toContain('backup of the original software');
    expect(screen.getAllByRole('button')).toHaveLength(1);
    fireEvent.click(screen.getByRole('button'));
    expect(s.store.state).toMatchObject({ screen: 'connect', flow: 'install' });
    expect(stoppedAt(s)).toBeUndefined();
    expect(p.sent).toEqual([]);
  });

  it('says it when only the app is there, and never "nothing was changed" after a write', () => {
    const s = sessionOn(frameOf('shelly-wall-display-xl'), stock(frameOf('shelly-wall-display-xl')));
    render(<NeedsInstallScreen app wrote session={s} />);
    expect(screen.getByRole('alert').textContent).toMatch(/app is on this panel/);
    expect(screen.queryByText('Nothing was changed.')).toBeNull();
  });
});
