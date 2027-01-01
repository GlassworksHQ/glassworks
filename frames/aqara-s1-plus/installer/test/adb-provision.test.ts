import { describe, expect, it, vi } from 'vitest';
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

  it('a cable pulled once the app is on, as its start is prepared, leaves the install a success', async () => {
    const p = new FakePanel();
    const run = p.run.bind(p);
    let gone = false;
    p.run = async (cmd: string) => {
      gone ||= cmd.startsWith('nohup');
      if (gone) throw new Error('the device was disconnected');
      return run(cmd);
    };
    expect(await provision(p, { kioskApk: new Uint8Array(1) })).toEqual({});
    expect(gone).toBe(true);
  });

  it('runs install.sh steps in order and skips already-disabled packages', async () => {
    const p = new FakePanel();
    const steps: string[] = [];
    const res = await provision(p, {
      kioskApk: new Uint8Array([1, 2, 3]), haUrl: 'http://ha.local:8123/panel', timezone: 'America/Los_Angeles',
      keyboardApk: new Uint8Array([4]),
    }, (s) => { if (s) steps.push(s); });
    const { fastStart, ...rest } = res;
    expect(rest).toEqual({});
    expect(fastStart).toMatchObject({ app: { package: 'sh.edm.s1kiosk' }, sdk: 29 }); // for Done, which looks at what came of the job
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
  const ON = 'on: 9 uids local only, names blocked';
  /**
   * An S1 whose agent runs its own loop every 3 s of the time Undo waits, as aq_apply does: it reads the property, and
   * only then changes the network check and its status. The property, the status and the value are three things.
   */
  class AgentPanel extends UndoPanel {
    global = new Map([[NET, '0'], [KEYS, '0']]);
    /** what the agent saved before it turned the check off: `-` for unset; undefined when it holds nothing */
    was: string | undefined = '-';
    /** the app writes its switch at every start: `on` unless the owner turned the block off */
    props: Record<string, string> = { [BLOCK]: 'on', [STATUS]: ON };
    state: 'on' | 'off' = 'on';
    /** false: no agent answers any more. `busyUntil`: its loop is stuck that long (ms). */
    alive = true;
    busyUntil = 0;
    /** `settings put` fails or times out in the agent, which says off all the same */
    restoreFails = false;
    now = 0;
    private next = 3000;
    tick = async (ms: number) => {
      for (const end = this.now + ms; ; this.next += 3000) {
        if (this.next > end) { this.now = end; return; }
        this.now = this.next;
        if (this.alive && this.now >= this.busyUntil) this.loop();
      }
    };
    private loop() {
      if (this.props[BLOCK] === 'off') {
        if (this.state !== 'off' && this.was !== undefined && !this.restoreFails) {
          if (this.was === '-') this.global.delete(NET); else this.global.set(NET, this.was);
          this.was = undefined;
        }
        this.state = 'off'; this.props[STATUS] = 'off';
        return;
      }
      if (this.was === undefined) { this.was = this.global.get(NET) ?? '-'; this.global.set(NET, '0'); }
      this.state = 'on'; this.props[STATUS] = ON;
    }
    override async run(cmd: string) {
      const [, op, key] = /^settings (get|delete) global (\S+)$/.exec(cmd) ?? [];
      const set = /^setprop (persist\.\S+) (\S+)$/.exec(cmd);
      if (op || set || cmd.startsWith('getprop ')) this.cmds.push(cmd);
      if (op === 'get') return { out: `${this.global.get(key!) ?? 'null'}\n`, code: 0 };
      if (op === 'delete') { this.global.delete(key!); return { out: 'Deleted 1 rows\n', code: 0 }; }
      if (set) { this.props[set[1]!] = set[2]!; return { out: '', code: 0 }; }
      if (cmd === 'getprop sys.boot_completed') return { out: '1\n', code: 0 };
      if (cmd.startsWith('getprop ')) return { out: `${this.props[cmd.slice(8)] ?? ''}\n`, code: 0 };
      return super.run(cmd);
    }
    /** Runs `then` right after a command, as the app or the connection would in between. */
    after(match: string, then: () => void) {
      const run = this.run.bind(this);
      this.run = async (cmd) => { const r = await run(cmd); if (cmd === match) then(); return r; };
      return this;
    }
    at(cmd: string) { return this.cmds.findIndex((c) => c === cmd); }
  }
  const undo = async (p: AgentPanel) => {
    const r = await unprovision(p, () => {}, p.tick);
    // only the agent knows the old value: Undo itself never writes it
    expect(p.cmds.filter((c) => /^settings (put|delete) global captive_portal_mode/.test(c))).toEqual([]);
    return r;
  };
  const NET_LEFT = [{ what: 'network-check', why: 'unconfirmed' }];
  const KEY_LEFT = [{ what: 'adb-key-timeout', why: 'unconfirmed' }];

  it('both, the block off and confirmed before the app goes, and nothing is left to say', async () => {
    const p = new AgentPanel();
    expect(await undo(p)).toEqual({ app: 'removed', note: 'Glassworks is removed.' });
    expect([...p.global]).toEqual([]);
    expect(p.at(`setprop ${BLOCK} off`)).toBeGreaterThan(0);
    expect(p.at(`setprop ${BLOCK} off`)).toBeLessThan(p.at('pm uninstall sh.edm.s1kiosk'));
  });

  it('the network check gets the value the agent saved', async () => {
    const p = new AgentPanel();
    p.was = '1';
    expect((await undo(p)).left).toBeUndefined();
    expect(p.global.get(NET)).toBe('1');
  });

  it.each(['1', '2'])('a value of the owner\'s own (%s) is left alone', async (value) => {
    const p = new AgentPanel();
    p.props = { [BLOCK]: 'off', [STATUS]: 'off' }; p.state = 'off'; p.was = undefined;
    p.global.set(NET, value); p.global.set(KEYS, '3600000');
    expect((await undo(p)).left).toBeUndefined();
    expect([p.global.get(NET), p.global.get(KEYS)]).toEqual([value, '3600000']);
    expect(p.at(`setprop ${BLOCK} off`)).toBe(-1);
    expect(p.at(`settings delete global ${KEYS}`)).toBe(-1);
  });

  it.each([['', 'the agent is gone'], ['off', 'the agent says off']])('a check that is still 0 with the status "%s" is named: %s', async (status) => {
    const p = new AgentPanel();
    p.alive = false; p.props[STATUS] = status; p.props[BLOCK] = 'off';
    expect((await undo(p)).left).toEqual(NET_LEFT);
    expect(p.global.get(NET)).toBe('0'); // it could be the owner's own, so Undo doesn't write it
  });

  it('an agent that says off although its restore failed: the value decides, and the check is named', async () => {
    const p = new AgentPanel();
    p.restoreFails = true;
    expect((await undo(p)).left).toEqual(NET_LEFT);
    expect(p.props[STATUS]).toBe('off');
  });

  it('an agent that never confirms: a time limit, Undo goes on, and the check is named', async () => {
    const p = new AgentPanel();
    p.alive = false;
    expect(await undo(p)).toMatchObject({ app: 'removed', left: NET_LEFT });
    expect(p.now).toBeLessThan(60_000);
    expect(p.global.has(KEYS)).toBe(false);
  });

  it('an agent that was busy during the whole first look gets a few more tries', async () => {
    const p = new AgentPanel();
    p.after(`setprop ${BLOCK} off`, () => { p.busyUntil ||= p.now + 21_500; });
    expect((await undo(p)).left).toBeUndefined();
    expect(p.global.has(NET)).toBe(false);
  });

  it.each(['am force-stop sh.edm.s1kiosk', 'pm uninstall sh.edm.s1kiosk'])('the app writes the block on again just before it is stopped (%s), and the agent has not seen it yet', async (moment) => {
    const p = new AgentPanel().after(moment, () => { p.props[BLOCK] = 'on'; });
    expect((await undo(p)).left).toBeUndefined();
    await p.tick(30_000); // whatever the agent does later, the check stays on
    expect([p.props[BLOCK], p.global.get(NET)]).toEqual(['off', undefined]);
  });

  it.each(['am force-stop sh.edm.s1kiosk', 'pm uninstall sh.edm.s1kiosk'])('the same for somebody who had the block off (%s)', async (moment) => {
    const p = new AgentPanel().after(moment, () => { p.props[BLOCK] = 'on'; });
    p.props = { [BLOCK]: 'off', [STATUS]: 'off' }; p.state = 'off'; p.was = undefined; p.global.set(NET, '1');
    expect((await undo(p)).left).toBeUndefined();
    await p.tick(30_000);
    expect([p.props[BLOCK], p.global.get(NET)]).toEqual(['off', '1']);
  });

  it.each(['am force-stop sh.edm.s1kiosk', 'pm uninstall sh.edm.s1kiosk'])('the agent has already acted on the app\'s last write before the second look (%s)', async (moment) => {
    const p = new AgentPanel();
    p.after(moment, () => { p.props[BLOCK] = 'on'; void p.tick(4000); });
    expect((await undo(p)).left).toBeUndefined();
    await p.tick(30_000);
    expect([p.props[BLOCK], p.global.get(NET)]).toEqual(['off', undefined]);
  });

  it.each(['1', undefined])('the app wrote the block on just before Undo looks at all, and the agent still says off (value %s)', async (value) => {
    const p = new AgentPanel();
    p.props = { [BLOCK]: 'on', [STATUS]: 'off' }; p.state = 'off'; p.was = undefined;
    if (value) p.global.set(NET, value); else p.global.delete(NET);
    expect((await undo(p)).left).toBeUndefined();
    await p.tick(30_000);
    expect([p.props[BLOCK], p.global.get(NET)]).toEqual(['off', value]);
  });

  it('the switch can\'t be turned off in the second look: named, although the value is fine now', async () => {
    const p = new AgentPanel().after('am force-stop sh.edm.s1kiosk', () => { p.props[BLOCK] = 'on'; gone = true; });
    let gone = false;
    const run = p.run.bind(p);
    p.run = async (cmd) => (gone && cmd === `setprop ${BLOCK} off` ? { out: 'failed\n', code: 1 } : run(cmd));
    expect((await undo(p)).left).toEqual(NET_LEFT);
  });

  it('one look never takes longer than half a minute, however slow each answer is', async () => {
    vi.useFakeTimers();
    try {
      const p = new AgentPanel();
      p.alive = false;
      const run = p.run.bind(p);
      p.run = async (cmd) => { if (/^(getprop|settings)/.test(cmd)) await new Promise((r) => { setTimeout(r, 9000); }); return run(cmd); };
      let result: unknown;
      void unprovision(p, () => {}, (ms) => new Promise((r) => { setTimeout(r, ms); })).then((r) => { result = r; });
      await vi.advanceTimersByTimeAsync(2 * 41_000 + 40_000 + 60_000); // two looks, the key limit, the rest of Undo
      expect(result).toMatchObject({ left: NET_LEFT });
    } finally { vi.useRealTimers(); }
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
      expect(await undo(p)).toEqual({ app: 'removed', note: 'Glassworks is removed.', left: [...NET_LEFT, ...KEY_LEFT] });
    }
  });

  it.each<[string, (cmd: string) => boolean, unknown[]]>([
    ['reading a setting', (c) => c.startsWith('settings get global'), [...NET_LEFT, ...KEY_LEFT]],
    ['reading the agent\'s word', (c) => c === `getprop ${STATUS}`, NET_LEFT],
    ['turning the block off', (c) => c === `setprop ${BLOCK} off`, NET_LEFT],
    ['putting the key limit back', (c) => c === `settings delete global ${KEYS}`, KEY_LEFT],
  ])('a command that never answers doesn\'t stop Undo either: %s', async (_, hangs, left) => {
    vi.useFakeTimers();
    try {
      const p = new AgentPanel();
      const run = p.run.bind(p);
      p.run = (cmd) => (hangs(cmd) ? new Promise(() => {}) : run(cmd));
      let result: unknown;
      void undo(p).then((r) => { result = r; });
      await vi.advanceTimersByTimeAsync(60_000);
      expect(result).toMatchObject({ app: 'removed', left });
    } finally { vi.useRealTimers(); }
  });

  it('a change that answers fine but doesn\'t take is named', async () => {
    const p = new AgentPanel();
    const run = p.run.bind(p);
    p.run = async (cmd) => (cmd === `settings delete global ${KEYS}` ? { out: 'Deleted 0 rows\n', code: 0 } : run(cmd));
    expect((await undo(p)).left).toEqual(KEY_LEFT);
  });
});
