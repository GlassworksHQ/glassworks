// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AdbAuthTimeout, AdbBusy } from '@glassworks/adb';
import { OtherKey } from '@glassworks/app-adb';
import { AssetError, LoaderNotStarted, LoaderStopped, OwnFrameRefused, ProxyError, Refused, StartupUnconfirmed, WrongImage } from '@glassworks/kiln-core';
import { KeyBlocked } from '../src/device/usbKey';
import {
  appFailure,
  classifyError,
  countApkDownload,
  failureFacts,
  imageFailure,
  InstallMeasurement,
  shareInstalls,
  sharesInstalls,
  UsbDisconnectedError,
  usbFailure,
} from '../src/report/installs';
import { initial } from '../src/wizard/state';
import { explain } from '../src/wizard/explain';
import { forgetTries } from '../src/report/tries';

const send = vi.fn(async (_url: string, _init: RequestInit) => new Response(null, { status: 204 }));
/** What every result says besides: the first try, on a system jsdom's browser doesn't name. */
const first = { try: 1, system: 'other' };
beforeEach(() => {
  localStorage.clear();
  forgetTries();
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
  it('keeps an unknown failure and its original message', async () => {
    const attempt = new InstallMeasurement();
    attempt.begin('aqara-s1-plus');
    attempt.fail('flash', 'futureCode', 'written', undefined, new Error('future error'));
    await Promise.resolve();
    expect(JSON.parse(String(send.mock.calls[0]![1].body))).toMatchObject({
      result: 'failure', reason: 'other', detail: 'Error: future error',
    });
  });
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
      ...first,
    });
  });
  it('left for later: no result of its own, whatever closes after it, and going on is the same try, which counts once', async () => {
    shareInstalls(true);
    const attempt = new InstallMeasurement();
    attempt.begin('shelly-wall-display-xl', false, 'boot', 'connected');
    attempt.progress('startup', 'written');
    attempt.later();
    window.dispatchEvent(new PageTransitionEvent('pagehide', { persisted: false })); // the tab is closed on the page for later
    attempt.abandonCurrent('leftFlow');
    expect(attempt.fail('setup', 'usbLost', 'written')).toBeUndefined(); // Not now, or another stop before the app
    await Promise.resolve();
    expect(send).not.toHaveBeenCalled();
    attempt.goesOn('app', 'android');
    attempt.success();
    await Promise.resolve();
    expect(send).toHaveBeenCalledOnce();
    expect(JSON.parse(String(send.mock.calls[0]![1].body))).toMatchObject({ result: 'success', frame: 'shelly-wall-display-xl', try: 1 });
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
      ...first,
    });
    expect(sent[1]).toEqual({
      result: 'success',
      frame: 'aqara-s1-plus',
      build: 'eng.public.20261028.164315',
      firmware: '4.5.80_0016.0017',
      duration: 0,
      ...first,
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
    expect(results[0]).toEqual({ result: 'success', frame: 'generic-android', duration: 0, android: 13, ...first });
    expect(results[1]).toMatchObject({ result: 'failure', firmware: '4.10.0' });
    expect(results[2]).toEqual({
      result: 'failure',
      frame: 'sonoff-nspanel-pro-gen2',
      phase: 'backup',
      reason: 'bootInspect',
      last: 'none',
      try: 2,
      system: 'other',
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
      ...first,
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
      code: 'usbLost',
      last: 'connected',
    });
    expect(usbFailure('check', [], new Error('unexpected property format'))).toEqual({
      phase: 'connect',
      code: 'deviceCheck',
      last: 'connected',
    });
    expect(usbFailure('download', [], new Error('timeout'))).toEqual({
      phase: 'download',
      code: 'appDownload',
      last: 'connected',
    });
    expect(usbFailure('download', [], new Error('SHA-256 mismatch'))).toEqual({
      phase: 'download',
      code: 'assetMismatch',
      last: 'connected',
    });
    expect(usbFailure('download', [], new Refused('none'), true)).toEqual({
      phase: 'download',
      code: 'noRelease',
      last: 'connected',
    });
    expect(appFailure([{ step: 'read' }])).toEqual({ phase: 'connect', code: 'deviceCheck', last: 'connected' });
    expect(appFailure([{ step: 'read' }], new Refused('too old'))).toEqual({
      phase: 'connect',
      code: 'unsupportedDevice',
      last: 'connected',
    });
    expect(appFailure([{ step: 'apk', stage: 'copy' }])).toEqual({ phase: 'app', code: 'apkCopy', last: 'connected' });
    expect(appFailure([{ step: 'apk', stage: 'copy' }, { step: 'apk', stage: 'install' }])).toEqual({
      phase: 'app',
      code: 'apkInstall',
      last: 'copied',
    });
    expect(
      appFailure(
        [{ step: 'apk', stage: 'copy' }, { step: 'apk', stage: 'install' }],
        new Refused('INSTALL_FAILED_UPDATE_INCOMPATIBLE'),
      ),
    ).toEqual({ phase: 'app', code: 'apkConflict', last: 'copied' });
    expect(
      appFailure([{ step: 'apk', stage: 'install' }], new Refused('INSTALL_FAILED_USER_RESTRICTED')),
    ).toEqual({ phase: 'app', code: 'apkRestricted', last: 'copied' });
    expect(
      appFailure([{ step: 'apk', stage: 'install' }], new Refused('INSTALL_FAILED_INSUFFICIENT_STORAGE')),
    ).toEqual({ phase: 'app', code: 'storageFull', last: 'copied' });
    expect(
      appFailure([], new DOMException('A transfer error has occurred.', 'NetworkError')),
    ).toEqual({ phase: 'app', code: 'usbLost', last: 'connected' });
    expect(
      appFailure([], new AssetError('failed', 'assetDownload')),
    ).toEqual({ phase: 'download', code: 'assetDownload', last: 'connected' });
    expect(appFailure([{ step: 'apk', stage: 'install' }, { step: 'granted' }])).toEqual({
      phase: 'app',
      code: 'grants',
      last: 'installed',
    });
    expect(appFailure([{ step: 'apk', stage: 'install' }, { step: 'portrait' }])).toEqual({
      phase: 'setup',
      code: 'prefs',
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
  it('classifies wizard boot, reconnect, startup, and setup failures instead of reporting other', () => {
    const bootState = (err: unknown, stage?: 'boot' | 'reconnect' | 'waitAdb', at = 2) => {
      const s = initial();
      s.progress.phase = 'boot';
      s.failure = explain(err, at, 'none');
      const { step: _, ...facts } = failureFacts(s, err, stage);
      return facts;
    };
    expect(bootState(new DOMException('Access denied.', 'SecurityError'), 'boot')).toEqual({
      phase: 'boot',
      code: 'usbDenied',
      last: 'connected',
    });
    expect(bootState(new DOMException('Unable to claim interface.', 'NetworkError'), 'boot')).toEqual({
      phase: 'boot',
      code: 'usbClaimed',
      last: 'connected',
    });
    expect(bootState(new DOMException('No device selected.', 'NotFoundError'), 'reconnect')).toEqual({
      phase: 'boot',
      code: 'usbNotPicked',
      last: 'connected',
    });
    expect(classifyError(new Error('no panel selected'))).toBe('usbNotPicked');
    expect(classifyError(undefined, 'No device selected.')).toBe('usbNotPicked');
    // Chromium rejects transfers on an unplugged device with NotFoundError("The device was disconnected.").
    // That is a real USB disconnect error, NEVER an abandoned/canceled picker.
    const unplugged = new DOMException('The device was disconnected.', 'NotFoundError');
    expect(bootState(unplugged, 'boot')).toEqual({
      phase: 'boot',
      code: 'usbLost',
      last: 'connected',
    });
    expect(imageFailure('flash-system', {}, unplugged)).toEqual({
      phase: 'flash',
      code: 'usbLost',
      last: 'connected',
    });
    // Localized UsbDisconnectedError and phrasing variants still classify as usbLost.
    expect(usbFailure('check', [], new UsbDisconnectedError('Gerät getrennt'))).toEqual({
      phase: 'connect',
      code: 'usbLost',
      last: 'connected',
    });
    expect(classifyError(new Error('the copy to the device stopped at 40%: its USB connection dropped'))).toBe('usbLost');
    expect(classifyError(new Error('the panel did not answer in time'))).toBe('usbLost');
    expect(classifyError(new Error("the panel isn't on USB right now"))).toBe('usbLost');

    expect(bootState(new DOMException('Transfer failed', 'NetworkError'), 'boot')).toEqual({
      phase: 'boot',
      code: 'usbLost',
      last: 'connected',
    });
    expect(
      bootState(new Error("the chip says 330C, not 3566. This isn't the device Kiln expects; nothing was changed."), 'boot'),
    ).toEqual({ phase: 'boot', code: 'wrongPanel', last: 'connected' });
    expect(bootState(new Error("the partition table can't be read (bad header). Nothing was changed."), 'boot')).toEqual({
      phase: 'boot',
      code: 'layout',
      last: 'connected',
    });
    expect(
      bootState(new Error("the stock loader (Copy B) can't take Kiln's temporary change: signed. Nothing was changed."), 'boot'),
    ).toEqual({ phase: 'boot', code: 'loaderCheck', last: 'connected' });
    expect(
      bootState(new LoaderNotStarted("reads past LBA 65536 still come back filled (0xcc): the temporary loader isn't running."), 'reconnect'),
    ).toEqual({ phase: 'boot', code: 'loaderStart', last: 'connected' });
    expect(bootState(new Error('Copy A read back differs from the temporary loader at byte 0x10.'), 'boot')).toEqual({
      phase: 'boot',
      code: 'verify',
      last: 'connected',
    });
    expect(bootState(new Error('secure boot is enabled on this device'), 'boot')).toEqual({
      phase: 'boot',
      code: 'secureBoot',
      last: 'connected',
    });
    expect(bootState(new Error('Cannot verify browser storage. Nothing was written.'), 'boot')).toEqual({
      phase: 'boot',
      code: 'backupSave',
      last: 'connected',
    });
    expect(bootState(new Error('Could not save the loader in browser storage. Nothing was written.'), 'boot')).toEqual({
      phase: 'boot',
      code: 'backupSave',
      last: 'connected',
    });
    expect(bootState(new Error('The saved loader does not match the panel. Nothing was written.'), 'boot')).toEqual({
      phase: 'boot',
      code: 'backupVerify',
      last: 'connected',
    });
    // Unnamed: nothing is claimed but the step it was at. A loader that didn't start is only said when the panel showed it.
    expect(bootState(new Error('unrecognized loader error'), 'boot')).toEqual({ phase: 'boot', code: 'other', last: 'connected' });
    for (const [overall, step] of [[0, 'read'], [0.005, 'read'], [0.008, 'copy'], [0.01, 'write'], [0.03, 'write'], [0.05, 'restart']] as const) {
      const at = initial();
      at.progress = { ...at.progress, overall };
      at.failure = explain(new Error('unrecognized loader error'), 2, 'none');
      expect(failureFacts(at, new Error('unrecognized loader error'), 'boot'), String(overall)).toMatchObject({ code: 'other', step });
    }
    for (const [error, at, stage, step] of [
      [new DOMException('No device selected.', 'NotFoundError'), 1, undefined, 'pick'],
      [new LoaderStopped('android', 'x'), 1, undefined, 'pick'],
      [new DOMException('Access denied.', 'SecurityError'), 1, undefined, 'open'],
      [new Error('this USB device has no vendor-specific bulk IN/OUT interface'), 1, undefined, 'open'],
      [new Error('gone'), 2, 'reconnect', 'return'],
      [new KeyBlocked('x'), 2, 'key', undefined],
      [new Error('gone'), 3, 'waitAdb', undefined],
    ] as const) {
      const s = initial();
      s.failure = explain(error, at, 'none');
      expect(failureFacts(s, error, stage).step, `${at} ${stage}`).toBe(step);
    }
    // a download that failed meanwhile belongs to no step
    const loading = initial();
    loading.failure = explain(new AssetError('HTTP 503', 'assetDownload'), 2, 'none');
    expect(failureFacts(loading, new AssetError('HTTP 503', 'assetDownload'), 'boot')).toEqual({ phase: 'download', code: 'assetDownload', last: 'connected' });
    for (const [why, code] of [['android', 'stillAndroid'], ['silent', 'usbSilent'], ['garbled', 'usbGarbled'], ['refused', 'loaderRefused'], ['lost', 'usbLost']] as const) {
      expect(bootState(new LoaderStopped(why, 'USB read timed out after 10 s'), 'boot'), why).toEqual({ phase: 'boot', code, last: 'connected' });
    }
    for (const [why, code] of [['silent', 'maskromSilent'], ['garbled', 'maskromGarbled'], ['refused', 'maskromRefused'], ['lost', 'maskromLost']] as const) {
      expect(bootState(new LoaderStopped(why, 'USB error', { maskromHint: true }), 'boot')).toEqual({ phase: 'boot', code, last: 'connected' });
    }
    for (const e of [new KeyBlocked('x'), new Error('The saved ADB key is damaged.'), new Error('Could not save the ADB key.')]) {
      expect(bootState(e).code, e.message).toBe('browserKey');
    }
    expect(bootState(new Error('Tap Allow for this ADB key on the panel: authentication failed'), 'boot').code).toBe('adbAuth');
    expect(bootState(new Error('unrecognized reconnect error'), 'reconnect')).toEqual({
      phase: 'boot',
      code: 'loaderReconnect',
      last: 'connected',
    });

    // Startup wait (at: 3, waiting for Android to boot)
    const waiting = initial();
    waiting.wrote = true;
    waiting.setup = { phase: 'waiting', note: 'Waiting' };
    waiting.failure = explain(new AdbAuthTimeout(), 3, 'verified', true);
    expect(failureFacts(waiting, new AdbAuthTimeout(), 'waitAdb')).toEqual({
      phase: 'startup',
      code: 'adbAuth',
      last: 'written',
    });

    // only a start that Kiln timed is called that; an error it doesn't know is counted without a name
    const facts = (e: Error) => failureFacts({ ...waiting, failure: explain(e, 3, 'verified', true) }, e, 'waitAdb');
    expect(facts(new StartupUnconfirmed())).toEqual({ phase: 'startup', code: 'startup', last: 'written' });
    expect(facts(new Error('unrecognized error'))).toEqual({ phase: 'startup', code: 'other', last: 'written' });

    // Setup step after Android started
    const setupErr = initial();
    setupErr.wrote = true;
    setupErr.setup = { phase: 'wifi', status: 'Scanning' };
    setupErr.failure = explain(new Error('Glassworks stopped responding'), 3, 'verified', true);
    expect(failureFacts(setupErr)).toEqual({
      phase: 'setup',
      code: 'appUnreachable',
      last: 'android',
    });
  });
  it('classifies image-flow failures without falling back to other', () => {
    expect(imageFailure('patch', {}, new WrongImage('bad sha'))).toEqual({
      phase: 'patch',
      code: 'assetMismatch',
      last: 'connected',
    });
    expect(imageFailure('patch', {}, new ProxyError('502'))).toEqual({
      phase: 'patch',
      code: 'assetDownload',
      last: 'connected',
    });
    expect(imageFailure('in-place', { bundleLost: true }, new Error('gone'))).toEqual({
      phase: 'patch',
      code: 'bundleLost',
      last: 'connected',
    });
    expect(imageFailure('app-install', { notTaken: true }, new Error('mismatch'))).toEqual({
      phase: 'verify',
      code: 'verify',
      last: 'written',
    });
    expect(imageFailure('wifi-on', { wifiOnFailed: true }, new Error('svc failed'))).toEqual({
      phase: 'setup',
      code: 'wifiSetup',
      last: 'android',
    });
    expect(imageFailure('restart', {}, new Error('reboot unconfirmed'))).toEqual({
      phase: 'verify',
      code: 'restart',
      last: 'written',
    });
    expect(imageFailure('first-boot', {}, new AdbBusy())).toEqual({
      phase: 'startup',
      code: 'usbClaimed',
      last: 'written',
    });
    for (const [message, code] of [['the Mirror didn\'t finish starting in 6 minutes', 'startup'], ['the panel did not finish starting up', 'startup'], ['the app isn\'t on it', 'other']]) {
      expect(imageFailure('first-boot', {}, new Error(message)), message).toEqual({ phase: 'startup', code, last: 'written' });
    }
    expect(imageFailure('flash-system', {}, new DOMException('Transfer error', 'NetworkError'))).toEqual({
      phase: 'flash',
      code: 'usbLost',
      last: 'connected',
    });
    expect(imageFailure('stage', {}, new Error('build failed'))).toEqual({
      phase: 'patch',
      code: 'bootPrepare',
      last: 'connected',
    });
    expect(classifyError(new Error('ordinary unrelated error'))).toBeUndefined();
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
      ...first,
    });
  });
  it('counts anonymous APK download clicks and respects opt-out and demo mode', async () => {
    shareInstalls(true);
    countApkDownload('generic-android', 'generic', 'arm64-v8a', '14.0.1');
    countApkDownload('generic-android', 'legacy', 'armeabi-v7a');
    // Dedicated frames with an on-device download page omit `android` so validOutcome accepts them.
    countApkDownload('apolosign-calendar', 'generic', 'arm64-v8a', '15');
    await Promise.resolve();
    expect(send).toHaveBeenCalledTimes(3);
    expect(JSON.parse(String(send.mock.calls[0]![1].body))).toEqual({
      frame: 'generic-android',
      result: 'download',
      apkLine: 'generic',
      abi: 'arm64-v8a',
      android: 14,
    });
    expect(JSON.parse(String(send.mock.calls[1]![1].body))).toEqual({
      frame: 'generic-android',
      result: 'download',
      apkLine: 'legacy',
      abi: 'armeabi-v7a',
    });
    expect(JSON.parse(String(send.mock.calls[2]![1].body))).toEqual({
      frame: 'apolosign-calendar',
      result: 'download',
      apkLine: 'generic',
      abi: 'arm64-v8a',
    });
    send.mockClear();
    shareInstalls(false);
    countApkDownload('generic-android', 'generic', 'arm64-v8a');
    await Promise.resolve();
    expect(send).not.toHaveBeenCalled();
    shareInstalls(true);
    vi.stubGlobal('location', { origin: 'https://kiln.glassworks.dev', search: '?demo=1' });
    countApkDownload('generic-android', 'generic', 'arm64-v8a');
    await Promise.resolve();
    expect(send).not.toHaveBeenCalled();
  });
  it('separates abandoned installs (picker cancel, tab close, left flow) from errors', async () => {
    shareInstalls(true);

    // Chromium cable pull (NotFoundError "The device was disconnected.") stays a failure, not abandoned.
    const pulled = new InstallMeasurement();
    pulled.begin('sonoff-nspanel-pro-gen2', false, 'boot', 'connected');
    pulled.fail('boot', classifyError(new DOMException('The device was disconnected.', 'NotFoundError')), 'connected');

    // Device picker canceled routes to abandoned instead of failure.
    const canceled = new InstallMeasurement();
    canceled.begin('sonoff-nspanel-pro-gen2', false, 'boot', 'connected');
    canceled.fail('boot', 'usbNotPicked', 'connected');

    // Back/forward cache (pagehide with persisted: true) does NOT abandon; real tab close does.
    const closing = new InstallMeasurement();
    closing.begin('sonoff-nspanel-pro-gen2', false, 'boot', 'connected');
    closing.progress('app', 'android');
    const cached = new Event('pagehide');
    Object.defineProperty(cached, 'persisted', { value: true });
    window.dispatchEvent(cached);
    expect(closing.active).toBe(true);
    window.dispatchEvent(new Event('pagehide'));
    closing.fail('app', 'usbLost', 'android'); // already disarmed

    // Discarded measurement (e.g. pendingReset stop) sends nothing on subsequent pagehide or exit.
    const discarded = new InstallMeasurement();
    discarded.begin('sonoff-nspanel-pro-gen2', false, 'backup', 'connected');
    discarded.discard();
    window.dispatchEvent(new Event('pagehide'));
    discarded.abandonCurrent('leftFlow');

    // Explicit exit via abandonCurrent reports leftFlow; a subsequent pagehide is a no-op.
    const left = new InstallMeasurement();
    left.begin('aqara-s1-plus', false, 'backup', 'connected');
    left.progress('flash', 'backup');
    left.abandonCurrent('leftFlow');
    window.dispatchEvent(new Event('pagehide'));

    // Completed installs detach their pagehide listener.
    const done = new InstallMeasurement();
    done.begin('generic-android', false, 'app', 'connected');
    done.usbDevice({ release: '14' });
    done.success();
    window.dispatchEvent(new Event('pagehide'));

    await Promise.resolve();
    const sent = send.mock.calls.map(([, init]) => JSON.parse(String(init.body)));
    expect(sent).toEqual([
      {
        frame: 'sonoff-nspanel-pro-gen2',
        result: 'failure',
        phase: 'boot',
        reason: 'usbLost',
        last: 'connected',
        ...first,
      },
      {
        frame: 'sonoff-nspanel-pro-gen2',
        result: 'abandoned',
        phase: 'boot',
        reason: 'usbNotPicked',
        last: 'connected',
        system: 'other',
      },
      {
        frame: 'sonoff-nspanel-pro-gen2',
        result: 'abandoned',
        phase: 'app',
        reason: 'tabClosed',
        last: 'android',
        try: 2,
        system: 'other',
      },
      {
        frame: 'aqara-s1-plus',
        result: 'abandoned',
        phase: 'flash',
        reason: 'leftFlow',
        last: 'backup',
        ...first,
      },
      {
        frame: 'generic-android',
        result: 'success',
        android: 14,
        duration: 0,
        ...first,
      },
    ]);
  });

  it('puts the shared install step\'s errors where they belong, by their own words', () => {
    expect(classifyError(new OtherKey('Glassworks 1.4.0'))).toBe('apkConflict');
    expect(classifyError(new Error('Free up space on the panel, then try again. There\'s no room for Glassworks (Failure [INSTALL_FAILED_INSUFFICIENT_STORAGE]).'))).toBe('storageFull');
    expect(classifyError(new Error('Check the cable, then try again. The connection ended during the install, so Kiln couldn\'t tell whether the app is on the device.'))).toBe('usbLost');
  });
});
