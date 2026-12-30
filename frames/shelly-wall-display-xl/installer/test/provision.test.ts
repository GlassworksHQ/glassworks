// Provisioning over adb on the panel's Android: Glassworks in, Shelly's launcher disabled (never uninstalled), Glassworks
// read back as HOME so Android shows no chooser; and undo's give-back, the same in reverse.
import { withNewer } from '@glassworks/app-adb/fakes';
import { describe, expect, it } from 'vitest';
import { HOME, PKG, VENDOR_ADMIN, VENDOR_APPS, XL_APP } from '../src/app';
import { kilnFrame } from '../src/kiln';
import { provision, unprovision } from '../src/provision';
import { FakeXlAndroid } from './fakes';

const apk = new TextEncoder().encode('apk');

describe('provision', () => {
  it('installs, grants, disables Shelly\'s launcher and placeholder, sets HOME and reads it back, then starts the app', async () => {
    const a = new FakeXlAndroid();
    const phases: string[] = [];
    await provision(a, { apk, locale: 'en-US', timezone: 'America/New_York', clock24: false, onPhase: (p) => phases.push(p.step) });
    const at = (re: RegExp) => a.cmds.findIndex((c) => re.test(c));
    expect(at(/^pm install -r -g /)).toBeGreaterThanOrEqual(0);
    expect(a.cmds).toContain(`pm grant ${PKG} android.permission.RECORD_AUDIO`);
    expect(a.cmds).toContain(`dpm set-active-admin ${XL_APP.admin}`);
    expect(a.cmds).toContain(`dpm set-device-owner ${XL_APP.admin}`);
    for (const p of VENDOR_APPS) expect(a.cmds).toContain(`pm disable-user --user 0 ${p}`);
    expect(at(/^dpm set-device-owner /)).toBeGreaterThan(at(/disable-user --user 0 cloud\.shelly\.stargate/));
    expect(at(/^cmd package set-home-activity dev\.glassworks\.shelly_xl\/dev\.glassworks\.shellyxl\.Launcher$/)).toBeGreaterThan(at(/disable-user --user 0 cloud\.shelly\.placeholder/));
    expect(at(/^am start -n dev\.glassworks\.shelly_xl\/dev\.glassworks\.MainActivity/)).toBeGreaterThan(at(/set-home-activity/));
    expect(a.home).toBe(HOME);
    expect(a.deviceOwner).toBe(true);
    expect(phases).toEqual(['apk', 'apk', 'home', 'prefs', 'start']);
  });

  it('logs the error and falls back to active admin when set-device-owner fails', async () => {
    const a = new FakeXlAndroid({ deviceOwnerFails: 'java.lang.IllegalStateException: Trying to set the device owner, but device owner is already set.\n' });
    const details: string[] = [];
    await provision(a, { apk }, (_step, detail) => { if (detail) details.push(detail); });
    expect(a.deviceOwner).toBe(false);
    expect(a.admin).toBe(true);
    expect(details.some((d) => d.includes('device owner failed: java.lang.IllegalStateException:'))).toBe(true);
    expect(details).toContain('active admin: ok');
  });

  it('throws when both set-device-owner and set-active-admin fail', async () => {
    const a = new FakeXlAndroid({
      deviceOwnerFails: 'java.lang.IllegalStateException: Trying to set the device owner, but device owner is already set.\n',
      activeAdminFails: 'java.lang.SecurityException: Admin cannot be activated\n',
    });
    await expect(provision(a, { apk })).rejects.toThrow(/could not obtain device admin/);
    expect(a.admin).toBe(false);
    expect(a.deviceOwner).toBe(false);
  });

  it('treats an already-set Glassworks Device Owner as healthy on re-install', async () => {
    const a = new FakeXlAndroid();
    await provision(a, { apk });
    const details: string[] = [];
    await provision(a, { apk }, (_step, detail) => { if (detail) details.push(detail); });
    expect(a.deviceOwner).toBe(true);
    expect(details).toContain('device owner: already set');
    expect(details.some((d) => d.includes('device owner failed'))).toBe(false);
  });

  it('leaves an already disabled package alone', async () => {
    const a = new FakeXlAndroid();
    a.disabled.add('cloud.shelly.placeholder');
    await provision(a, { apk });
    expect(a.cmds).not.toContain('pm disable-user --user 0 cloud.shelly.placeholder');
  });

  it('reports another home screen a person installed, and leaves it on', async () => {
    const a = new FakeXlAndroid({ otherHome: 'com.example.kiosk' });
    expect(await provision(a, { apk })).toEqual({ otherLaunchers: ['com.example.kiosk'] });
    expect(a.cmds.some((c) => /(disable|uninstall|force-stop).*com\.example\.kiosk/.test(c))).toBe(false);
    expect(await provision(new FakeXlAndroid(), { apk })).toEqual({});
  });

  it('stops when Android still opens another home screen', async () => {
    const a = new FakeXlAndroid({ homeIgnored: true });
    await expect(provision(a, { apk })).rejects.toThrow(/still opens com\.android\.settings\/\.FallbackHome/);
  });
});

describe('unprovision (undo, keep its settings)', () => {
  it('enables Shelly\'s apps again, drops Glassworks admin, removes Glassworks, and restores Stargate Device Owner', async () => {
    const a = new FakeXlAndroid();
    await provision(a, { apk });
    const details: string[] = [];
    const r = await unprovision(a, (_s, d) => { if (d) details.push(d); }, async () => {});
    for (const p of VENDOR_APPS) expect(a.cmds).toContain(`pm enable ${p}`);
    expect(a.disabled.size).toBe(0);
    expect(a.installed.has(PKG)).toBe(false);
    expect(a.vendorDeviceOwner).toBe(true);
    expect(details).toContain('device owner: restored to Shelly');
    expect(r.app).toBe('removed');
  });

  it('removes Glassworks before Stargate comes back, restores Device Owner via dpm.jar, and does not launch Stargate under Glassworks boot', async () => {
    const a = new FakeXlAndroid();
    await provision(a, { apk });
    a.cmds.length = 0;
    await unprovision(a, () => {}, async () => {});
    const at = (c: string) => a.cmds.indexOf(c);
    const dpmVendor = `CLASSPATH=/system/framework/dpm.jar app_process /system/bin com.android.commands.dpm.Dpm set-device-owner ${VENDOR_ADMIN}`;
    expect(at('pm enable cloud.shelly.placeholder')).toBeGreaterThan(at(`pm uninstall ${PKG}`));
    expect(at('pm enable cloud.shelly.stargate')).toBeGreaterThan(at('pm enable cloud.shelly.placeholder'));
    expect(at(dpmVendor)).toBeGreaterThan(at('pm enable cloud.shelly.stargate'));
    expect(a.cmds.some((c) => c.startsWith('am start -a android.intent.action.MAIN'))).toBe(false);
    expect(a.home).toBeUndefined();
  });

  it('after a restore that skipped Remove Glassworks, installing again and a full Undo bring Stargate back', async () => {
    const panel = new FakeXlAndroid({ stargateKillsAdb: true });
    await provision(panel, { apk: apk });
    // the restore put stock boot back and nothing else: Stargate stays off, Glassworks stays installed and Device Owner
    expect(panel.disabled.has('cloud.shelly.stargate')).toBe(true);
    await provision(panel, { apk: apk });
    expect(panel.home).toBe(HOME);
    expect(await kilnFrame.giveBack(panel, () => {})).toMatchObject({ app: 'removed', inRecovery: true });
    expect(panel.disabled.size).toBe(0);
    expect(panel.vendorDeviceOwner).toBe(true);
    expect(panel.installed.has(PKG)).toBe(false);
  });

  it('succeeds cleanly on older Shelly firmware without ShellyDeviceAdminReceiver', async () => {
    const a = new FakeXlAndroid({ vendorOwnerFails: 'java.lang.IllegalArgumentException: Unknown admin\n' });
    await provision(a, { apk });
    const details: string[] = [];
    const r = await unprovision(a, (_s, d) => { if (d) details.push(d); }, async () => {});
    expect(a.installed.has(PKG)).toBe(false);
    expect(a.disabled.size).toBe(0);
    expect(a.vendorDeviceOwner).toBe(false);
    expect(details).toContain('device owner: skipped (older Shelly firmware or already set)');
    expect(r.app).toBe('removed');
  });

  it('finishes when Stargate turns USB debugging off as it starts (adb never answers again)', async () => {
    const a = new FakeXlAndroid({ stargateKillsAdb: true });
    await provision(a, { apk });
    const log: string[] = [];
    const r = await unprovision(a, (s, d) => log.push(s || d || ''), async () => {}, 20);
    expect(a.adbOff).toBe(true);
    expect(a.installed.has(PKG)).toBe(false);
    expect(a.disabled.size).toBe(0);
    expect(r.app).toBe('removed');
    expect(r.adbDropped).toBe(true);
    expect(log.at(-1)).toMatch(/turns USB debugging off/);
  });

  it('kiln giveBack queues detached graceful svc power reboot loader atomically with pm enable', async () => {
    const a = new FakeXlAndroid({ stargateKillsAdb: true });
    await provision(a, { apk });
    const r = await kilnFrame.giveBack(a, () => {});
    expect(r).toMatchObject({ app: 'removed', inRecovery: true });
    expect(a.loaderRebootQueued).toBe(true);
    expect(a.vendorDeviceOwner).toBe(true);
    expect(a.disabled.size).toBe(0);
  });

  it('retrying Undo after a partial failure (app already uninstalled, enable disconnected) reaches Loader', async () => {
    const base = new FakeXlAndroid();
    await provision(base, { apk });
    let failEnable = true;
    const flaky = {
      push: () => Promise.resolve(),
      run: async (cmd: string) => {
        if (failEnable && cmd.startsWith('pm enable ')) {
          failEnable = false;
          throw new Error('USB disconnected');
        }
        return base.run(cmd);
      },
    };
    await expect(kilnFrame.giveBack(flaky, () => {})).rejects.toThrow('USB disconnected');
    expect(base.loaderRebootQueued).toBe(false);
    const retry = await kilnFrame.giveBack(flaky, () => {});
    expect(retry).toMatchObject({ app: 'removed', inRecovery: true });
    expect(base.loaderRebootQueued).toBe(true);
  });
});

describe('the frame for Kiln', () => {
  it('passes the settings to provision, with this computer\'s clock', () => {
    const onPhase = () => {};
    expect(kilnFrame.appOptions({ locale: 'de-DE', timezone: 'Europe/Berlin', clock24: true, keyboard: false }, () => true, onPhase))
      .toMatchObject({ locale: 'de-DE', timezone: 'Europe/Berlin', clock24: true, onPhase, now: expect.any(Number) });
  });

  it('reads Silent updates as a state the words have', async () => {
    await expect(kilnFrame.updates(new FakeXlAndroid())).resolves.toEqual({ state: 'on', log: 'silent updates: update service in place' });
    await expect(kilnFrame.updates(new FakeXlAndroid({ updates: false }))).resolves.toEqual({ state: 'missing', log: 'silent updates: update service missing' });
    for (const s of kilnFrame.updateStates) expect(kilnFrame.silent[s]).toBeDefined();
  });

  it('names the panel in its own words, and has its own USB', () => {
    expect(kilnFrame.id).toBe('shelly-wall-display-xl');
    expect(kilnFrame.felPick).toBe('Rockchip Loader (2207:350a)');
    expect(kilnFrame.recovery.steps).toEqual(['hold', 'plug']);
    expect(kilnFrame.usb).toBeDefined();
    expect(kilnFrame.apk).toEqual({ line: 'shelly-wall-display-xl', asset: 'xl-apk' });
    expect(kilnFrame.recipe.fel.writes?.sub).toMatch(/Copy B stays as it is/);
    expect(kilnFrame.recipe.backup.restore).toEqual(['boot', 'uboot_a']);
  });
});

describe('Undo and a lost connection', () => {
  it.each([
    ['adb ended without an exit code', { out: '', code: -1 }],
    ['Android\'s package manager was away', { out: 'Error: Could not access the Package Manager.  Is the system running?\n', code: 1 }],
  ])('never takes it for a removed app: %s', async (_, answer) => {
    const panel = new FakeXlAndroid();
    await provision(panel, { apk: new Uint8Array([1, 2, 3]) });
    const off = new Set(panel.disabled);
    const run = panel.run.bind(panel);
    panel.run = async (cmd: string) => (/^pm (uninstall|path) /.test(cmd) ? answer : run(cmd));
    await expect(unprovision(panel, () => {}, async () => {}, undefined, { rebootToLoader: true })).rejects.toThrow(/Could not check whether .* is still installed/);
    expect(panel.disabled).toEqual(off);
    expect(panel.loaderRebootQueued).toBe(false);
  });
});

it('a newer Glassworks stays, with its settings, and set-up goes on with it', async () => {
  const panel = withNewer(new FakeXlAndroid(), PKG);
  panel.installed.add(PKG);
  expect(await provision(panel, { apk: new Uint8Array([1, 2, 3]) })).toMatchObject({ keptNewer: '9.9.9' });
  expect(panel.home).toBe(HOME);
  expect(panel.cmds.filter((c) => /^pm (?:uninstall|clear)/.test(c))).toEqual([]);
});

describe('a Glassworks that is there but can\'t run (our own Undo turns it off where it can\'t remove it)', () => {
  const apkOf = new Uint8Array([1, 2, 3]);
  const vendorOff = (cmds: string[]) => cmds.findIndex((c) => VENDOR_APPS.some((v) => c === `pm disable-user --user 0 ${v}`));

  it.each([['off', false], ['missing', false], ['off', true]] as const)('%s, Android takes the APK: %s: it is on again before Shelly\'s launcher goes off', async (state, installs) => {
    const panel = withNewer(new FakeXlAndroid(), PKG, { state, installs });
    panel.installed.add(PKG);
    const res = await provision(panel, { apk: apkOf });
    expect(res.keptNewer).toBe(installs ? undefined : '9.9.9');
    const on = panel.cmds.lastIndexOf(`pm list packages -e --user 0 ${PKG}`);
    expect(on).toBeGreaterThan(panel.cmds.findIndex((c) => /^pm (?:enable|install-existing) --user 0 /.test(c)));
    expect(vendorOff(panel.cmds)).toBeGreaterThan(on);
    expect(panel.home).toBe(HOME);
  });

  it.each(['stays off', 'has no answer'])('when it %s, nothing of Shelly\'s is touched', async (how) => {
    const panel = withNewer(new FakeXlAndroid(), PKG, { state: 'off', stuck: how === 'stays off' }), run = panel.run;
    panel.installed.add(PKG);
    let asked = false;
    panel.run = async (cmd: string) => { if (cmd.startsWith('pm enable ')) asked = true; return asked && how !== 'stays off' && cmd.startsWith('pm list ') ? { out: '', code: -1 } : run(cmd); };
    await expect(provision(panel, { apk: apkOf })).rejects.toThrow(how === 'stays off' ? /^Restart the panel, then try again/ : /^Check the cable, then try again/);
    expect(vendorOff(panel.cmds)).toBe(-1);
    expect(panel.disabled.size).toBe(0);
    expect(panel.cmds.filter((c) => /set-home-activity|^dpm |^pm grant/.test(c))).toEqual([]);
  });
});
