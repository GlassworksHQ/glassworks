// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { OwnFrameRefused, Refused } from '@glassworks/kiln-core';
import {
  appFailure,
  failureFacts,
  InstallMeasurement,
  shareInstalls,
  sharesInstalls,
  usbFailure,
} from '../src/report/installs';
import { initial } from '../src/wizard/state';
import { explain } from '../src/wizard/explain';

const send = vi.fn(async (_url: string, _init: RequestInit) => new Response(null, { status: 204 }));
beforeEach(() => {
  localStorage.clear();
  vi.stubGlobal('location', { origin: 'https://kiln.glassworks.dev', search: '' });
  vi.stubGlobal('fetch', send);
  send.mockClear();
});
afterEach(() => {
  vi.restoreAllMocks();
  shareInstalls(true);
  localStorage.clear();
  vi.unstubAllGlobals();
});
describe('optional install counts', () => {
  it('defaults to on without writing an identifier or sending on page load', async () => {
    expect(sharesInstalls()).toBe(true);
    expect(localStorage.length).toBe(0);
    expect(send).not.toHaveBeenCalled();
    const attempt = new InstallMeasurement();
    attempt.begin('aqara-s1-plus');
    expect(attempt.active).toBe(true);
    attempt.success();
    await Promise.resolve();
    expect(send).toHaveBeenCalledOnce();
    expect(localStorage.length).toBe(0);
  });
  it('remembers an explicit opt-out, skips simulations and never starts halfway through', async () => {
    expect(shareInstalls(false)).toBe(true);
    expect(localStorage.getItem('kiln:share-install-counts:v1')).toBe('no');
    expect(sharesInstalls()).toBe(false);
    const attempt = new InstallMeasurement();
    attempt.begin('aqara-s1-plus');
    const run = vi.fn();
    await attempt.readBuild({ run });
    expect(run).not.toHaveBeenCalled();
    shareInstalls(true);
    attempt.success();
    attempt.begin('aqara-s1-plus', true);
    attempt.success();
    attempt.begin('aqara-s1-plus');
    shareInstalls(false);
    attempt.fail('flash');
    await Promise.resolve();
    expect(send).not.toHaveBeenCalled();
  });
  it('honors an opt-out from a second tab before a version read or queued delivery', async () => {
    const attempt = new InstallMeasurement();
    const run = vi.fn();
    attempt.begin('aqara-s1-plus');
    localStorage.setItem('kiln:share-install-counts:v1', 'no');
    await attempt.readBuild({ run });
    expect(run).not.toHaveBeenCalled();
    shareInstalls(true);
    attempt.begin('aqara-s1-plus');
    attempt.fail('flash');
    shareInstalls(false);
    await Promise.resolve();
    expect(send).not.toHaveBeenCalled();
  });
  it('fails closed if browser storage is blocked, malformed or cannot save an opt-out', () => {
    const key = 'kiln:share-install-counts:v1';
    localStorage.setItem(key, 'invalid');
    expect(sharesInstalls()).toBe(false);
    localStorage.setItem(key, 'yes');
    const blocked = () => {
      throw new Error('Storage disabled');
    };
    vi.spyOn(Storage.prototype, 'getItem').mockImplementationOnce(blocked);
    expect(sharesInstalls()).toBe(false);
    vi.spyOn(Storage.prototype, 'setItem').mockImplementationOnce(blocked);
    expect(shareInstalls(false)).toBe(false);
    expect(sharesInstalls()).toBe(false);
    expect(shareInstalls(true)).toBe(true);
    expect(sharesInstalls()).toBe(true);
  });
  it('sends a single anonymous success using both recognized firmware and OS build from the current attempt', async () => {
    shareInstalls(true);
    const attempt = new InstallMeasurement();
    attempt.begin('sonoff-nspanel-pro-gen2');
    const run = vi.fn(async (cmd: string) => {
      if (cmd === 'getprop ro.build.id') return { code: 0, out: 'RD2A.211001.002\n' };
      if (cmd === 'getprop ro.build.display.id') return { code: 0, out: 'ns_relay_4.10.0\n' };
      return { code: 1, out: '' };
    });
    await attempt.readBuild({ run });
    attempt.success();
    attempt.success();
    attempt.fail('flash');
    await Promise.resolve();
    expect(send).toHaveBeenCalledOnce();
    const [url, init] = send.mock.calls[0]!;
    expect(url).toBe('https://gather.glassworks.dev/kiln-stats');
    expect(init).toMatchObject({ credentials: 'omit', referrerPolicy: 'no-referrer', redirect: 'error' });
    expect(init.headers).toEqual({ 'Content-Type': 'application/json' });
    expect(JSON.parse(String(init.body))).toEqual({
      result: 'success',
      frame: 'sonoff-nspanel-pro-gen2',
      build: 'RD2A.211001.002',
      firmware: '4.10.0',
      duration: 0,
    });
  });
  it('reads both Shelly OTA firmware (cloud.shelly.stargate) and OS build, and Aqara /vendor/etc/build.prop + incremental build', async () => {
    shareInstalls(true);
    const shelly = new InstallMeasurement();
    shelly.begin('shelly-wall-display-x2i');
    await shelly.readBuild({
      run: vi.fn(async (cmd: string) => {
        if (cmd === 'getprop ro.build.version.incremental') return { code: 0, out: 'vJenna.7e9d5e6\n' };
        if (cmd === 'dumpsys package cloud.shelly.stargate') return { code: 0, out: '    versionName=2.7.4-b7b6bc07\n' };
        return { code: 1, out: '' };
      }),
    });
    shelly.success();

    const s1 = new InstallMeasurement();
    s1.begin('aqara-s1-plus');
    await s1.readBuild({
      run: vi.fn(async (cmd: string) => {
        if (cmd === 'getprop ro.build.version.incremental') return { code: 0, out: 'eng.public.20261028.164315\n' };
        if (cmd.includes('/vendor/etc/build.prop')) {
          return { code: 0, out: 'ro.sys.fw_ver=4.5.80\nro.sys.build_num=0016\nzb_ver=0017\n' };
        }
        return { code: 1, out: '' };
      }),
    });
    s1.success();
    await Promise.resolve();
    const sent = send.mock.calls.map(([, init]) => JSON.parse(String(init.body)));
    expect(sent[0]).toEqual({
      result: 'success',
      frame: 'shelly-wall-display-x2i',
      build: 'vJenna.7e9d5e6',
      firmware: '2.7.4',
      duration: 0,
    });
    expect(sent[1]).toEqual({
      result: 'success',
      frame: 'aqara-s1-plus',
      build: 'eng.public.20261028.164315',
      firmware: '4.5.80_0016.0017',
      duration: 0,
    });
  });
  it('uses the Android major for Generic Android and never reuses a previous version', async () => {
    const attempt = new InstallMeasurement();
    attempt.begin('generic-android');
    attempt.usbDevice({ release: '13.0.2', fingerprint: 'private' });
    attempt.success();
    attempt.begin('sonoff-nspanel-pro-gen2');
    attempt.firmware('ns_relay_4.10.0');
    attempt.fail('app', 'apkInstall');
    attempt.begin('sonoff-nspanel-pro-gen2');
    attempt.firmware('unexpected build or personal text');
    attempt.fail('backup', 'bootInspect');
    await Promise.resolve();
    const results = send.mock.calls.map(([, init]) => JSON.parse(String(init.body)));
    expect(results[0]).toEqual({ result: 'success', frame: 'generic-android', duration: 0, android: 13 });
    expect(results[1]).toMatchObject({ result: 'failure', firmware: '4.10.0' });
    expect(results[2]).toEqual({
      result: 'failure',
      frame: 'sonoff-nspanel-pro-gen2',
      phase: 'backup',
      reason: 'bootInspect',
      last: 'none',
    });
  });
  it('reports the check and milestone without raw errors, user fields, technical log or timing', async () => {
    shareInstalls(true);
    const s = initial();
    s.putBack = true;
    s.log = ['private text'];
    s.failure = explain(new Error('private text'), 2, 'putBack', false, undefined, 1, {
      check: 'bootInspect',
      loader: 'restored',
    });
    s.progress.phase = 'backup';
    const { phase, code, last } = failureFacts(s);
    const a = new InstallMeasurement();
    a.begin('aqara-s1-plus');
    a.fail(phase, code, last);
    await Promise.resolve();
    expect(JSON.parse(String(send.mock.calls[0]![1].body))).toEqual({
      frame: 'aqara-s1-plus',
      result: 'failure',
      phase: 'backup',
      reason: 'bootInspect',
      last: 'restored',
    });
  });
  it('classifies USB pre-install refusals, downloads and post-install phases accurately', () => {
    const own = new OwnFrameRefused({ frame: 'aqara-s1-plus', name: 'Aqara S1 Plus', route: '/aqara-s1-plus', hardware: '' }, 'own');
    expect(usbFailure('check', [], own)).toEqual({ phase: 'connect', code: 'wrongFrame', last: 'connected' });
    expect(usbFailure('plan', [], new Refused('too old'))).toEqual({
      phase: 'connect',
      code: 'unsupportedDevice',
      last: 'connected',
    });
    expect(usbFailure('check', [], new Error('USB disconnected'))).toEqual({
      phase: 'connect',
      code: 'deviceCheck',
      last: 'connected',
    });
    expect(usbFailure('download', [], new Error('timeout'))).toEqual({
      phase: 'download',
      code: 'appDownload',
      last: 'connected',
    });
    expect(usbFailure('download', [], new Refused('none'), true)).toEqual({
      phase: 'download',
      code: 'noRelease',
      last: 'connected',
    });
    expect(appFailure([{ step: 'read' }])).toEqual({ phase: 'connect', code: 'deviceCheck', last: 'connected' });
    expect(appFailure([{ step: 'apk', stage: 'copy' }])).toEqual({ phase: 'app', code: 'apkCopy', last: 'connected' });
    expect(appFailure([{ step: 'apk', stage: 'copy' }, { step: 'apk', stage: 'install' }])).toEqual({
      phase: 'app',
      code: 'apkInstall',
      last: 'copied',
    });
    expect(appFailure([{ step: 'apk', stage: 'install' }, { step: 'granted' }])).toEqual({
      phase: 'app',
      code: 'grants',
      last: 'installed',
    });
    expect(appFailure([{ step: 'apk', stage: 'install' }, { step: 'home' }])).toEqual({
      phase: 'setup',
      code: 'home',
      last: 'installed',
    });
    expect(appFailure([{ step: 'apk', stage: 'install' }, { step: 'prefs' }])).toEqual({
      phase: 'setup',
      code: 'prefs',
      last: 'installed',
    });
    expect(appFailure([{ step: 'apk', stage: 'install' }, { step: 'start' }])).toEqual({
      phase: 'app',
      code: 'launch',
      last: 'installed',
    });
    expect(appFailure([{ step: 'apk', stage: 'install' }, { step: 'granted' }, { step: 'future-step' }])).toEqual({
      phase: 'setup',
      code: 'other',
      last: 'installed',
    });
  });
  it('reads Android version or USB build on pre-plan failure without re-reading once known', async () => {
    const attempt = new InstallMeasurement();
    attempt.begin('generic-android');
    const run = vi.fn().mockResolvedValue({ code: 0, out: '5.1.1\n' });
    await attempt.readUsbVersion({ run });
    expect(run).toHaveBeenCalledTimes(1);
    expect(run.mock.calls[0]?.[0]).toBe('getprop ro.build.version.release');
    await attempt.readUsbVersion({ run });
    expect(run).toHaveBeenCalledTimes(1);
    attempt.fail('connect', 'unsupportedDevice', 'connected');
    await Promise.resolve();
    expect(JSON.parse(String(send.mock.calls[0]![1].body))).toEqual({
      frame: 'generic-android',
      result: 'failure',
      android: 5,
      phase: 'connect',
      reason: 'unsupportedDevice',
      last: 'connected',
    });
  });
});
