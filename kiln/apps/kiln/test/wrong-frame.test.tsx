// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { PanelShell } from '@glassworks/adb';
import { detectFrameFromIdentity } from '@glassworks/frames/catalog';
import { WrongFrameDialog } from '../src/components/WrongFrameDialog';
import { detectWrongFrame } from '../src/standard/detectFrame';
import { StandardSession } from '../src/standard/session';
import { standardOf } from '../src/standard/frame';
import { demoFrame as s1Demo } from './s1-frame';

afterEach(cleanup);

function fakePanel(answers: Record<string, string>, onClose = vi.fn()): PanelShell & { close: ReturnType<typeof vi.fn> } {
  return {
    run: vi.fn(async (cmd: string) => ({ code: 0, out: answers[cmd] ?? '' })),
    push: vi.fn(async () => {}),
    close: onClose,
  };
}

describe('detectFrameFromIdentity & detectWrongFrame', () => {
  it('detects a mismatched frame by ro.glassworks.frame.id and marks hasGlassworks=true', async () => {
    const p = fakePanel({ 'getprop ro.glassworks.frame.id': 'sonoff-nspanel-pro-120\n' });
    expect(await detectWrongFrame(p, 'aqara-s1-plus')).toEqual({
      id: 'sonoff-nspanel-pro-120',
      name: 'SONOFF NSPanel Pro 120',
      route: '/sonoff-nspanel-pro-120',
      hasGlassworks: true,
    });
    expect(await detectWrongFrame(p, 'sonoff-nspanel-pro-120')).toBeUndefined();
  });

  it('detects a stock panel by hardware / product version with hasGlassworks=false', async () => {
    const ns = fakePanel({ 'getprop ro.product.version': 'NSPanel120P_4.5.3\n' });
    expect(await detectWrongFrame(ns, 'generic-android')).toMatchObject({
      id: 'sonoff-nspanel-pro-120',
      route: '/sonoff-nspanel-pro-120',
      hasGlassworks: false,
    });
    const s1 = fakePanel({ 'getprop ro.hardware': 'sun50iw10p1\n' });
    expect(await detectWrongFrame(s1, 'sonoff-nspanel-pro-120')).toMatchObject({
      id: 'aqara-s1-plus',
      route: '/aqara-s1-plus',
      hasGlassworks: false,
    });
  });

  it('detects a frame-specific installed package while ignoring shared generic packages', async () => {
    const p = fakePanel({ 'pm list packages': 'package:android\npackage:dev.glassworks.nspanel_pro_120\n' });
    expect(await detectWrongFrame(p, 'aqara-s1-plus')).toMatchObject({
      id: 'sonoff-nspanel-pro-120',
      hasGlassworks: true,
    });
    expect(detectFrameFromIdentity({ packages: ['dev.glassworks.generic_android'] })).toBeUndefined();
  });

  it('uses package evidence for setup without mistaking a stray app for the hardware', async () => {
    const answers = { 'getprop ro.product.version': 'NSPanel120P_4.5.3', 'pm list packages': 'package:sh.edm.s1kiosk\npackage:dev.glassworks.nspanel_pro_120' };
    await expect(detectWrongFrame(fakePanel(answers), 'aqara-s1-plus')).resolves.toMatchObject({ id: 'sonoff-nspanel-pro-120', hasGlassworks: true });
    expect(detectFrameFromIdentity({ packages: ['dev.glassworks.generic_android.legacy'] })).toBeUndefined();
    expect(detectFrameFromIdentity({ packages: ['dev.glassworks.shelly_xl'] })?.id).toBe('shelly-wall-display-xl');
    expect(detectFrameFromIdentity({ packages: ['sh.edm.s1kiosk'] })?.id).toBe('aqara-s1-plus');
    expect(() => detectFrameFromIdentity({ packages: ['sh.edm.s1kiosk', 'dev.glassworks.shelly_xl'] })).toThrow(/Several/);
  });

  it('propagates aborted, rejected and unsuccessful identity checks', async () => {
    const panel = fakePanel({});
    await expect(detectWrongFrame(panel, 'other', AbortSignal.abort(new Error('cancelled')))).rejects.toThrow(/cancelled/);
    expect(panel.run).not.toHaveBeenCalled();
    vi.mocked(panel.run).mockRejectedValueOnce(new Error('timed out'));
    await expect(detectWrongFrame(panel, 'other')).rejects.toThrow(/timed out/);
    vi.mocked(panel.run).mockResolvedValueOnce({ code: 1, out: '' });
    await expect(detectWrongFrame(panel, 'other')).rejects.toThrow(/verify/);
  });

  function sessionFor(p: PanelShell) {
    return new StandardSession({
      standard: standardOf(s1Demo.frame),
      devices: {
        knownAdb: async () => p,
        requestAdb: async () => p,
      },
      loadKey: async () => ({ publicKey: 'QAAAAtest', store: { generateKey: () => ({ buffer: new Uint8Array(), name: 't' }), iterateKeys: () => [] } }),
      sleep: async () => {},
    });
  }

  it.each([false, true])('waits for USB release and only offers the switch on a live session (closed=%s)', async closed => {
    let release = () => {};
    const closing = new Promise<void>(resolve => { release = resolve; });
    let markStarted = () => {};
    const started = new Promise<void>(resolve => { markStarted = resolve; });
    const session = sessionFor(fakePanel({ 'getprop ro.glassworks.frame.id': 'sonoff-nspanel-pro-120' }, vi.fn(() => {
      markStarted();
      return closing;
    })));
    const connected = session.connectPanel();
    await started;
    expect(session.store.state.wrongFrame).toBeUndefined();
    if (closed) session.close();
    release();
    expect(await connected).toBe(false);
    expect(session.store.state.wrongFrame?.id).toBe(closed ? undefined : 'sonoff-nspanel-pro-120');
    session.close();
  });

  it('does not invent an installer for an unknown frame or a prototype property', () => {
    expect(detectFrameFromIdentity({ frameId: 'unknown-model' })).toBeUndefined();
    expect(detectFrameFromIdentity({ frameId: 'constructor' })).toBeUndefined();
  });

  it('withholds the switch and allows retry if the device cannot close', async () => {
    const close = vi.fn(async () => { throw new Error('cannot close'); });
    const session = sessionFor(fakePanel({ 'getprop ro.glassworks.frame.id': 'sonoff-nspanel-pro-120' }, close));
    expect(await session.connectPanel()).toBe(false);
    expect(session.store.state.screen).toBe('error');
    expect(session.store.state.wrongFrame).toBeUndefined();
    session.close();
  });

  it('StandardSession.connectPanel closes a mismatched panel, sets wrongFrame, and refuses to proceed', async () => {
    const close = vi.fn(async () => {});
    const p = fakePanel({ 'getprop ro.glassworks.frame.id': 'sonoff-nspanel-pro-120\n' }, close);
    const session = sessionFor(p);
    const ok = await session.connectPanel();
    expect(ok).toBe(false);
    expect(close).toHaveBeenCalled();
    expect(session.store.state.wrongFrame).toMatchObject({
      id: 'sonoff-nspanel-pro-120',
      name: 'SONOFF NSPanel Pro 120',
      route: '/sonoff-nspanel-pro-120',
      hasGlassworks: true,
    });
    session.dismissWrongFrame();
    expect(session.store.state.wrongFrame).toBeUndefined();
    expect(session.store.state.screen).toBe('error');
    expect(session.store.state.failure).toMatchObject({ at: 3, wrote: false });
    session.close();
  });
});

describe('WrongFrameDialog', () => {
  it('shows the switch prompt linking to /set-up when Glassworks is already on the panel', () => {
    const onSwitch = vi.fn();
    const onDismiss = vi.fn();
    render(
      <WrongFrameDialog
        detected={{ id: 'sonoff-nspanel-pro-120', name: 'SONOFF NSPanel Pro 120', route: '/sonoff-nspanel-pro-120', hasGlassworks: true }}
        expectedName="Aqara S1 Plus"
        onSwitch={onSwitch}
        onDismiss={onDismiss}
      />,
    );
    expect(screen.getByText(/You selected Aqara S1 Plus, but Kiln detected SONOFF NSPanel Pro 120/)).toBeTruthy();
    const link = screen.getByRole('link', { name: 'Switch to SONOFF NSPanel Pro 120' });
    expect(link.getAttribute('href')).toBe('/sonoff-nspanel-pro-120/set-up');
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(onDismiss).toHaveBeenCalledTimes(1);
  });

  it('links to the frame install start when the detected panel is still on stock software', () => {
    render(
      <WrongFrameDialog
        detected={{ id: 'aqara-s1-plus', name: 'Aqara S1 Plus', route: '/aqara-s1-plus', hasGlassworks: false }}
        expectedName="Generic Android"
        onSwitch={() => {}}
        onDismiss={() => {}}
      />,
    );
    const link = screen.getByRole('link', { name: 'Switch to Aqara S1 Plus' });
    expect(link.getAttribute('href')).toBe('/aqara-s1-plus');
  });
});
