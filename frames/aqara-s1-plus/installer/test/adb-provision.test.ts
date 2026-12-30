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

describe('Undo puts back the two Android settings the frame agent changed (glassworks_agent.sh)', () => {
  const NET = 'captive_portal_mode', KEYS = 'adb_allowed_connection_time';
  const BLOCK = 'persist.glassworks.aqara_block', STATUS = 'sys.glassworks.aqara.block';
  /** An S1 as the agent leaves it. The agent puts the network check's old value back a few seconds after the block goes off. */
  class AgentPanel extends UndoPanel {
    global = new Map([[NET, '0'], [KEYS, '0']]);
    /** what the agent saved before it turned the check off; undefined: unset */
    was?: string;
    props: Record<string, string> = { [STATUS]: 'on: 9 uids local only, names blocked' };
    /** reads of the status until the agent has done it; Infinity: never */
    takes = 3;
    private asked = false;
    override async run(cmd: string) {
      const [, op, key] = /^settings (get|delete) global (\S+)$/.exec(cmd) ?? [];
      if (op === 'get') { this.cmds.push(cmd); return { out: `${this.global.get(key!) ?? 'null'}\n`, code: 0 }; }
      if (op === 'delete') { this.cmds.push(cmd); this.global.delete(key!); return { out: 'Deleted 1 rows\n', code: 0 }; }
      if (cmd === `setprop ${BLOCK} off`) { this.cmds.push(cmd); this.asked = true; return { out: '', code: 0 }; }
      if (cmd.startsWith('getprop ')) {
        this.cmds.push(cmd);
        if (cmd === `getprop ${STATUS}` && this.asked && this.props[STATUS] !== 'off' && --this.takes <= 0) {
          this.props[STATUS] = 'off';
          if (this.was === undefined) this.global.delete(NET); else this.global.set(NET, this.was);
        }
        return { out: `${this.props[cmd.slice(8)] ?? ''}\n`, code: 0 };
      }
      return super.run(cmd);
    }
    at(cmd: string) { return this.cmds.findIndex((c) => c === cmd); }
  }
  const undo = (p: AgentPanel) => unprovision(p, () => {}, async () => {});

  it('both, the block off and confirmed before the app goes, and nothing is left to say', async () => {
    const p = new AgentPanel();
    const r = await undo(p);
    expect(r).toEqual({ app: 'removed', note: 'Glassworks is removed.' });
    expect([...p.global]).toEqual([]);
    expect(p.at(`setprop ${BLOCK} off`)).toBeGreaterThan(0);
    expect(p.at(`setprop ${BLOCK} off`)).toBeLessThan(p.at('pm uninstall sh.edm.s1kiosk'));
    expect(p.cmds.slice(0, p.at('pm uninstall sh.edm.s1kiosk')).filter((c) => c === `getprop ${STATUS}`).length).toBeGreaterThan(3);
  });

  it('the network check gets the value the agent saved', async () => {
    const p = new AgentPanel();
    p.was = '1';
    expect((await undo(p)).left).toBeUndefined();
    expect(p.global.get(NET)).toBe('1');
  });

  it.each(['1', '2'])('a value of the owner\'s own (%s) is left alone', async (value) => {
    const p = new AgentPanel();
    p.global.set(NET, value); p.global.set(KEYS, '3600000');
    expect((await undo(p)).left).toBeUndefined();
    expect([p.global.get(NET), p.global.get(KEYS)]).toEqual([value, '3600000']);
    expect(p.at(`setprop ${BLOCK} off`)).toBe(-1);
    expect(p.at(`settings delete global ${KEYS}`)).toBe(-1);
  });

  it.each(['', 'off'])('a network check that is off without the agent\'s block (status "%s") isn\'t ours', async (status) => {
    const p = new AgentPanel();
    p.props[STATUS] = status;
    expect((await undo(p)).left).toBeUndefined();
    expect(p.global.get(NET)).toBe('0');
    expect(p.at(`setprop ${BLOCK} off`)).toBe(-1);
  });

  it('an agent that never confirms: a time limit, Undo goes on, and the check is named', async () => {
    const p = new AgentPanel();
    p.takes = Infinity;
    let slept = 0;
    const r = await unprovision(p, () => {}, async (ms) => { slept += ms; });
    expect(r).toMatchObject({ app: 'removed', left: [{ what: 'network-check', why: 'unconfirmed' }] });
    expect(slept).toBeLessThan(60_000);
    expect(p.global.has(KEYS)).toBe(false);
  });

  it.each<[string, (cmd: string) => boolean]>([
    ['every settings command fails', (c) => c.startsWith('settings ')],
    ['the reads work and the changes fail', (c) => c.startsWith('settings delete') || c === `setprop ${BLOCK} off`],
  ])('an error there never stops Undo: %s', async (_, fails) => {
    for (const how of ['exit', 'throw'] as const) {
      const p = new AgentPanel();
      const run = p.run.bind(p);
      p.run = async (cmd) => {
        if (!fails(cmd)) return run(cmd);
        if (how === 'throw') throw new Error('read failed');
        return { out: 'SecurityException: denied\n', code: 255 };
      };
      const r = await undo(p);
      expect(r).toEqual({ app: 'removed', note: 'Glassworks is removed.', left: [{ what: 'network-check', why: 'unconfirmed' }, { what: 'adb-key-timeout', why: 'unconfirmed' }] });
    }
  });

  it('a change that answers fine but doesn\'t take is named', async () => {
    const p = new AgentPanel();
    const run = p.run.bind(p);
    p.run = async (cmd) => (cmd === `settings delete global ${KEYS}` ? { out: 'Deleted 0 rows\n', code: 0 } : run(cmd));
    expect((await undo(p)).left).toEqual([{ what: 'adb-key-timeout', why: 'unconfirmed' }]);
  });

  it('the app turned the block on again as it left: it goes off once more after the app is gone', async () => {
    const p = new AgentPanel();
    const run = p.run.bind(p);
    p.run = async (cmd) => {
      const r = await run(cmd);
      if (cmd === 'am force-stop sh.edm.s1kiosk') { p.props[STATUS] = 'on: 9 uids local only, names blocked'; p.global.set(NET, '0'); p.takes = 2; }
      return r;
    };
    expect((await undo(p)).left).toBeUndefined();
    expect(p.global.has(NET)).toBe(false);
  });
});
