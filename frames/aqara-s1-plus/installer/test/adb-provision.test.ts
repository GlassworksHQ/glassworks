import { describe, expect, it } from 'vitest';
import { FakePanel, UndoPanel } from './fakes';
import { DEBLOAT, kioskVersion, parseWifiScan, provision, q, unprovision, type AppPhase } from '../src/provision';

describe('provision (install.sh port)', () => {
  it('reports each APK\'s copy and install, and the other phases, at the commands that start them', async () => {
    const p = new FakePanel();
    const phases: string[] = [];
    const name = (ph: AppPhase) => (ph.step === 'apk' ? `${ph.apk} ${ph.stage}` : ph.step);
    await provision(p, { kioskApk: new Uint8Array(1), keyboardApk: new Uint8Array(1), timezone: 'Europe/Berlin',
      onPhase: (ph) => { phases.push(name(ph)); p.cmds.push(`# ${name(ph)}`); } });
    expect(phases).toEqual(['kiosk copy', 'kiosk install', 'home', 'keyboard copy', 'keyboard install', 'prefs', 'start']);
    const at = (c: string) => { const i = p.cmds.findIndex((x) => x.startsWith(c)); expect(i, c).toBeGreaterThanOrEqual(0); return i; };
    const order = ['# kiosk copy', 'push /data/local/tmp/glassworks.apk', '# kiosk install', 'pm install -r -g /data/local/tmp/glassworks.apk',
      '# home', 'pm grant', 'cmd package set-home-activity', 'pm disable-user --user 0 com.lumi.ota',
      '# keyboard copy', 'push /data/local/tmp/keyboard.apk', '# keyboard install', 'pm install -r /data/local/tmp/keyboard.apk',
      '# prefs', 'service call alarm', '# start', 'am start -n sh.edm.s1kiosk/.MainActivity'].map(at);
    expect(order).toEqual([...order].sort((x, y) => x - y));
    // every pm install has its own phase, so none goes in silently
    expect(p.cmds.filter((c) => c.startsWith('pm install')).length).toBe(phases.filter((x) => x.endsWith(' install')).length);
  });

  it('reads Glassworks\' version, or none when it isn\'t installed', async () => {
    const shell = (out: string) => ({ run: async () => ({ out, code: 0 }), push: async () => {} });
    expect(await kioskVersion(shell('Packages:\n  Package [sh.edm.s1kiosk] (1a2b):\n    versionCode=403 minSdk=29 targetSdk=29\n    versionName=0.4.3\n'))).toEqual({ name: '0.4.3', code: 403 });
    expect(await kioskVersion(shell('Unable to find package: sh.edm.s1kiosk\n'))).toBeUndefined();
    expect(await kioskVersion(shell('    versionCode=1 minSdk=26 targetSdk=34\n    versionName=null\n'))).toEqual({ name: undefined, code: 1 }); // a build without a version
  });

  it('without the keyboard, no keyboard phase', async () => {
    const phases: string[] = [];
    await provision(new FakePanel(), { kioskApk: new Uint8Array(1), onPhase: (ph) => phases.push(ph.step === 'apk' ? ph.apk : ph.step) });
    expect(phases).not.toContain('keyboard');
  });

  it('runs install.sh steps in order and skips already-disabled packages', async () => {
    const p = new FakePanel();
    const steps: string[] = [];
    const res = await provision(p, {
      kioskApk: new Uint8Array([1, 2, 3]), haUrl: 'http://ha.local:8123/panel', timezone: 'America/Los_Angeles',
      keyboardApk: new Uint8Array([4]),
    }, (s) => { if (s) steps.push(s); });
    expect(res).toEqual({});
    expect(steps).toEqual([
      'Device', 'Install kiosk app', 'Permissions', 'Make the kiosk the HOME app',
      'Disable Aqara DND screen-off (the kiosk handles night mode)', 'De-bloat (reversible pm disable-user)',
      'Keyboard', 'Time zone America/Los_Angeles', 'Start the kiosk', 'Compile the app in the background',
    ]);
    expect(p.cmds).toContain('pm install -r -g /data/local/tmp/glassworks.apk');
    expect(p.cmds).toContain('appops set sh.edm.s1kiosk REQUEST_INSTALL_PACKAGES allow');
    expect(p.cmds).not.toContain('pm disable-user --user 0 com.aqara.inhome.vassistant');
    expect(p.cmds).toContain('pm disable-user --user 0 com.lumi.ota');
    // the launcher only after the kiosk is HOME
    expect(p.cmds.indexOf('pm disable-user --user 0 com.aqara.inhome.launcher'))
      .toBeGreaterThan(p.cmds.indexOf('cmd package set-home-activity sh.edm.s1kiosk/.MainActivity'));
    expect(p.cmds).toContain(`ime set 'rkr.simplekeyboard.inputmethod/.latin.LatinIME'`);
    expect(p.cmds).toContain(`service call alarm 3 s16 'America/Los_Angeles'`);
    expect(p.cmds).toContain(`setprop persist.s1kiosk.timezone 'America/Los_Angeles'`);
    expect(p.cmds.filter((c) => c.startsWith('am start')).at(-1)).toBe(`am start -n sh.edm.s1kiosk/.MainActivity --es url 'http://ha.local:8123/panel'`);
    expect(p.cmds).toContain('rm -f /data/local/tmp/glassworks.apk');
  });

  it('a failed grant is fine (try), a failed HOME switch is not (run)', async () => {
    const p = new FakePanel();
    p.fail.add('pm grant');
    await provision(p, { kioskApk: new Uint8Array(1), debloat: false });
    const p2 = new FakePanel();
    p2.fail.add('cmd package set-home-activity');
    await expect(provision(p2, { kioskApk: new Uint8Array(1) })).rejects.toThrow(/set-home-activity/);
    expect(p2.cmds.some((c) => c.includes('disable-user'))).toBe(false); // never disables the launcher then
  });

  it('refuses shell metacharacters in time zone / locale; quotes the URL', async () => {
    await expect(provision(new FakePanel(), { kioskApk: new Uint8Array(1), timezone: 'x; reboot' })).rejects.toThrow(/time zone/);
    expect(q(`a'b`)).toBe(`'a'\\''b'`);
  });

  it('undo waits for the device admin to go, removes the kiosk, and checks HOME is Aqara again', async () => {
    const p = new UndoPanel();
    await unprovision(p, () => {}, async () => {});
    for (const pkg of DEBLOAT) expect(p.cmds).toContain(`pm enable ${pkg}`);
    const i = (c: string) => p.cmds.indexOf(c);
    // admin removal requested, and polled until gone, before anything tries to remove the app
    expect(p.cmds.filter((c) => c === 'dumpsys device_policy').length).toBe(3);
    expect(i('pm uninstall sh.edm.s1kiosk')).toBeGreaterThan(p.cmds.lastIndexOf('dumpsys device_policy'));
    expect(i('cmd package set-home-activity com.aqara.inhome.launcher/.MainActivity')).toBeGreaterThan(i('pm enable com.aqara.inhome.launcher'));
    expect(p.cmds).toContain('pm uninstall rkr.simplekeyboard.inputmethod');
    expect(p.cmds).toContain('setprop ctl.start ha_master');
    expect(p.cmds.at(-1)).toBe('am start -a android.intent.action.MAIN -c android.intent.category.HOME');
  });

  it('undo falls back to disabling the kiosk, and fails loudly if HOME is still the kiosk', async () => {
    const p = new UndoPanel();
    p.uninstallWorks = false;
    p.homeFollows = false;
    await expect(unprovision(p, () => {}, async () => {})).rejects.toThrow(/still sh\.edm\.s1kiosk/);
    expect(p.cmds).toContain('pm disable-user --user 0 sh.edm.s1kiosk');
  });

});

describe('Wi-Fi from the computer', () => {
  const dump = [
    'some header',
    'Latest scan results:',
    '    BSSID              Frequency      RSSI           Age(sec)     SSID                                 Flags',
    '  aa:bb:cc:dd:ee:01       2437        -61          3.456      Home Net                             [WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]',
    '  aa:bb:cc:dd:ee:02       5180        -48          1.002      Home Net                             [WPA2-PSK-CCMP][ESS]',
    '  aa:bb:cc:dd:ee:03       2412        -70          9.100      Cafe                                 [ESS]',
    '  aa:bb:cc:dd:ee:04       2462        -55         >1000.0                                           [WPA2-PSK-CCMP][ESS]',
    '',
    'Locked networks: ...',
  ].join('\n');

  it('parses the scan: one entry per SSID, strongest first, hidden skipped, security from flags', () => {
    expect(parseWifiScan(dump)).toEqual([
      { ssid: 'Home Net', rssi: -48, secure: true },
      { ssid: 'Cafe', rssi: -70, secure: false },
    ]);
    expect(parseWifiScan('no scan here')).toEqual([]);
  });

});
