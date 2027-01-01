import { readFileSync } from 'node:fs';
import { describe, expect, it, vi } from 'vitest';
import { signedBy } from '@glassworks/app-adb/fakes';
import { provision, unprovision } from '../src';
import { NSPANEL_APP as app, STOCK_HOME } from '../src/app';
import { code } from '../src/kiln';
import { SimPanel } from './fakes';

const sleep = async () => {};
const install = (p: SimPanel) => provision(p, { apk: p.apk, sleep });
const undo = (p: SimPanel) => unprovision(p, () => {}, sleep);

it('verifies the APK before granting admin, resumes without reinstalling, and restores HOME before removal', async () => {
  const p = new SimPanel();
  await install(p);
  expect(p.home).toBe(app.home);
  expect(p.admin).toBe(true);
  const hold = '/data/local/tmp/glassworks-home-hold';
  expect(p.calls.indexOf(`touch ${hold}`)).toBeGreaterThanOrEqual(0);
  expect(p.calls.indexOf(`touch ${hold}`)).toBeLessThan(p.calls.findIndex(c => c.startsWith('pm install ')));
  expect(p.calls.indexOf(`rm -f ${hold}`)).toBeGreaterThan(p.calls.indexOf(`cmd package set-home-activity '${app.home}'`));
  expect(p.calls.findIndex(c => c.startsWith('sha256sum '))).toBeLessThan(p.calls.findIndex(c => c.startsWith('dpm ')));
  await install(p);
  expect(p.calls.filter(c => c.startsWith('pm install '))).toHaveLength(1);
  await undo(p);
  expect(p.calls.lastIndexOf(`touch ${hold}`)).toBeGreaterThan(p.calls.lastIndexOf(`cmd package set-home-activity '${app.home}'`));
  expect(p.calls.lastIndexOf(`touch ${hold}`)).toBeLessThan(p.calls.indexOf(`cmd package set-home-activity '${STOCK_HOME}'`));
  expect(p.calls.lastIndexOf(`rm -f ${hold}`)).toBeGreaterThan(p.calls.indexOf(`pm uninstall ${app.package}`));
  expect(p.home).toBe(STOCK_HOME);
  expect(p.visible).toBe(STOCK_HOME);
  expect(p.admin || p.installed).toBe(false);
  expect(p.calls.indexOf(`cmd package set-home-activity '${STOCK_HOME}'`)).toBeLessThan(p.calls.indexOf(`pm uninstall ${app.package}`));
  expect((await undo(p)).app).toBe('removed');
  expect(p.calls.join('\n')).not.toMatch(/set-device-owner|disable-user|reboot|vendor_storage|setprop/);
});

it('Undo restores Zigbee NCP firmware before handing HOME back to eWeLink when Thread or Router was active', async () => {
  const p = new SimPanel();
  await install(p);
  p.props['persist.glassworks.radio_mode'] = 'thread';
  p.props['sys.glassworks.radio.status'] = 'ok thread: REST :8081 (leader)';
  const res = await unprovision(p, () => {}, sleep, 5_000, 10);
  expect(res.app).toBe('removed');
  expect(p.props['persist.glassworks.radio_mode']).toBe('off');
  expect(p.props['sys.glassworks.radio.status']).toBe('ok off');
  const offIdx = p.calls.indexOf('setprop persist.glassworks.radio_mode off');
  const homeIdx = p.calls.indexOf(`cmd package set-home-activity '${STOCK_HOME}'`);
  expect(offIdx).toBeGreaterThanOrEqual(0);
  expect(homeIdx).toBeGreaterThan(offIdx);
});

it('Undo aborts before handing HOME back or uninstalling if Zigbee NCP rollback fails or agent is stopped', async () => {
  const p = new SimPanel();
  await install(p);
  p.props['persist.glassworks.radio_mode'] = 'zigbee_router';
  p.props['sys.glassworks.radio.status'] = 'ok zigbee_router: not joined';
  p.radioRestorePolls = 1;
  p.radioRestoreError = 'error off: recovery failed';
  await expect(unprovision(p, () => {}, sleep, 5_000, 10)).rejects.toThrow('Radio firmware did not return to stock');
  expect(p.installed).toBe(true);
  expect(p.home).toBe(app.home);

  const q = new SimPanel();
  await install(q);
  q.props['persist.glassworks.radio_mode'] = 'thread';
  q.props['init.svc.glassworks_agent'] = 'stopped';
  await expect(unprovision(q, () => {}, sleep, 5_000, 10)).rejects.toThrow('frame agent is not running');
  expect(q.installed).toBe(true);
});

it('grants location and turns Location on for the Bluetooth proxy and hotspot, and Undo turns off only what it turned on', async () => {
  const p = new SimPanel();
  await install(p);
  expect(p.calls).toContain(`pm grant ${app.package} android.permission.ACCESS_FINE_LOCATION`);
  expect(p.calls).toContain(`pm grant ${app.package} android.permission.ACCESS_COARSE_LOCATION`);
  expect(p.providers).toBe('network,gps');
  // the note is written before Location changes, so an interrupted run still leaves Undo what to turn off
  expect(p.calls.findIndex(c => c.startsWith('echo network,gps > '))).toBeLessThan(p.calls.findIndex(c => c.endsWith('+network')));
  // a resumed install finds Location on and keeps the first run's note
  await install(p);
  expect(p.calls.filter(c => c.startsWith('echo '))).toHaveLength(1);
  expect(Object.values(p.files)).toEqual(['network,gps\n']);
  expect((await undo(p)).note).toMatch(/Location is off again/);
  expect(p.providers).toBe('');
  expect(p.files).toEqual({});
});

it('leaves Location alone when the panel already had it on, through install and Undo', async () => {
  const p = new SimPanel();
  p.providers = 'network';
  await install(p);
  expect(p.calls.filter(c => c.startsWith('settings put secure location_providers_allowed'))).toEqual([]);
  expect(p.files).toEqual({});
  expect((await undo(p)).note).not.toMatch(/Location/);
  expect(p.providers).toBe('network');
});

it('Undo turns Location back off even when the app never got installed', async () => {
  const p = new SimPanel();
  p.files['/data/local/tmp/glassworks-location'] = 'network,gps\n';
  p.providers = 'network,gps';
  const r = await undo(p);
  expect(r.app).toBe('removed');
  expect(r.note).toMatch(/Location is off again/);
  expect(p.providers).toBe('');
});

it.each([['ro.glassworks.frame.id', 'other'], ['init.svc.glassworks_agent', 'stopped'],
  ['sys.glassworks.agent.version', '0'], ['sys.glassworks.agent.version', ''], ['ro.adb.secure', '0'], ['service.adb.tcp.port', '5555'], ['persist.adb.tcp.port', '1234'],
  ['sys.boot_completed', '0'], ['ro.product.cpu.abilist', 'armeabi-v7a'], ['ro.product.version', 'NSPanel86P_3.7.0']])(
  'rejects unsafe or incompatible %s before writing', async (key, value) => {
    const p = new SimPanel();
    p.props[key!] = value!;
    const push = vi.spyOn(p, 'push');
    await expect(install(p)).rejects.toThrow();
    expect(push).not.toHaveBeenCalled();
  });

it('accepts contract v2 agent (e.g. when a signed frame bundle is already loaded)', async () => {
  const p = new SimPanel();
  p.props['sys.glassworks.agent.version'] = '2';
  await install(p);
  expect(p.installed).toBe(true);
});

it('passes wizard preferences to Android and reports setup steps', async () => {
  const p = new SimPanel();
  const step = vi.fn();
  const phase = vi.fn();
  const options = code.appOptions({ locale: 'en-GB', timezone: 'Europe/London', clock24: false, keyboard: false }, () => true, phase);
  await code.recipe.setUp(p, { ...options, sleep }, { asset: async () => p.apk, hasAsset: async () => true, step });
  expect(p.calls).toContain('date +%s');
  expect(p.calls).toContain("service call alarm 3 s16 'Europe/London'");
  expect(p.calls).toContain("setprop persist.glassworks.timezone 'Europe/London'");
  expect(p.calls).toContain("settings put system system_locales 'en-GB'");
  expect(p.calls).toContain('settings put system time_12_24 12');
  expect(p.calls.some(c => c.endsWith("--es set_locale 'en-GB'"))).toBe(true);
  expect(step.mock.calls.map(([s]) => s)).toContain('Home screen');
  expect(phase.mock.calls.map(([p]) => p.step).slice(-2)).toEqual(['prefs', 'start']);
  // the copy says how far it got, once per percent, before Android's install starts
  const copy = phase.mock.calls.map(([p]) => p).filter((p) => p.step === 'apk');
  const pcts = copy.filter((p) => p.stage === 'copy' && p.pct !== undefined).map((p) => p.pct as number);
  expect(pcts).toHaveLength(4);
  expect(pcts.every((n, i) => i === 0 || n > pcts[i - 1]!)).toBe(true);
  expect(pcts.at(-1)).toBe(100);
  expect(copy.map((p) => p.stage)).toEqual(['copy', 'copy', 'copy', 'copy', 'copy', 'install']);
});

it('keeps eWeLink as HOME and allows Undo if the agent stops during app setup', async () => {
  const p = new SimPanel();
  await expect(provision(p, { apk: p.apk, sleep, onPhase: phase => {
    if (phase.step === 'prefs') p.props['init.svc.glassworks_agent'] = 'stopped';
  } })).rejects.toThrow(/frame agent/);
  expect(p.home).toBe(STOCK_HOME);
  await undo(p);
  expect(p.installed).toBe(false);
});

it('waits for Settings\' FallbackHome to hand over to eWeLink after boot, then installs', async () => {
  const p = new SimPanel();
  p.home = 'com.android.settings/.FallbackHome';
  let naps = 0;
  await provision(p, { apk: p.apk, sleep: async () => { if (++naps === 3) p.home = STOCK_HOME; } });
  expect(naps).toBeGreaterThanOrEqual(3);
  expect(p.home).toBe(app.home);
});

it('retries while Android\'s package service is still starting, then installs; another device fails at once', async () => {
  const p = new SimPanel();
  const run = p.run.bind(p);
  let failures = 2;
  p.run = async (cmd: string) => (cmd.startsWith('pm list packages') && failures-- > 0 ? { out: '', code: 1 } : run(cmd));
  let naps = 0;
  await provision(p, { apk: p.apk, sleep: async () => { naps++; } });
  expect(naps).toBeGreaterThanOrEqual(2);
  expect(p.home).toBe(app.home);
  const other = new SimPanel();
  other.props['ro.product.version'] = 'NSPanel86P_3.7.0';
  let otherNaps = 0;
  await expect(provision(other, { apk: other.apk, sleep: async () => { otherNaps++; } })).rejects.toThrow(/NSPanel Pro 120/);
  expect(otherNaps).toBe(0);
});

it('refuses when Android never finishes starting, without changing anything', async () => {
  const p = new SimPanel();
  p.home = 'com.android.settings/.FallbackHome';
  await expect(install(p)).rejects.toThrow(/finish booting/);
  p.home = STOCK_HOME;
  p.props['sys.boot_completed'] = '0';
  await expect(undo(p)).rejects.toThrow(/finish booting/);
  expect(p.calls.join('\n')).not.toMatch(/pm install|set-home-activity|dpm /);
});

it('Undo\'s give-back restarts into the Loader once Glassworks is gone, and not while it is still on', async () => {
  const p = new SimPanel();
  await install(p);
  const order: string[] = [];
  const reboot = vi.fn(async () => { order.push('reboot'); });
  const panel = Object.assign(p, { rebootToBootloader: reboot });
  const r = await code.giveBack(panel, (step) => order.push(step));
  expect(r).toMatchObject({ app: 'removed', inRecovery: true });
  expect(reboot).toHaveBeenCalledTimes(1);
  expect(order.at(-2)).toBe('Restart into recovery mode');
  expect(order.at(-1)).toBe('reboot');
  expect(p.calls.indexOf(`pm uninstall ${app.package}`)).toBeGreaterThan(-1);

  // a transport that can't restart it: the give-back still works, and the person uses the pad
  const q = new SimPanel();
  await install(q);
  expect(await code.giveBack(q, () => {})).not.toHaveProperty('inRecovery');

  // Android refuses: no restart, nothing past the refusal
  const other = Object.assign(new SimPanel(), { rebootToBootloader: reboot });
  other.home = 'other.app/.Home';
  await expect(code.giveBack(other, () => {})).rejects.toThrow(/unexpected/);
  expect(reboot).toHaveBeenCalledTimes(1);
});

it('refuses another HOME on install and undo', async () => {
  const p = new SimPanel();
  p.home = 'other.app/.Home';
  await expect(install(p)).rejects.toThrow(/unexpected \(Android chose other.app\/.Home\)/);
  await expect(undo(p)).rejects.toThrow(/unexpected/);
  expect(p.home).toBe('other.app/.Home');
});

it('stops before granting admin when installed bytes differ', async () => {
  const p = new SimPanel();
  p.push = async () => { p.apk = new Uint8Array([0]); };
  const first = await install(p).catch((e: Error) => e.message);
  expect(first).toMatch(/^Try again\..*read-back.*run Undo first/s);
  expect(first).not.toMatch(/settings/); // a first install has none to lose
  expect(p.admin).toBe(false);
  expect(p.home).toBe(STOCK_HOME);

  const q = await withOther('0.0.9', 0);
  const apk = q.apk;
  q.push = async () => { q.apk = new Uint8Array([0]); };
  await expect(provision(q, { apk, sleep })).rejects.toThrow(/^Try again\..*read-back.*Undo removes the app and your settings/s);
});

it('puts stock back after a failed HOME switch and leaves Undo available', async () => {
  const p = new SimPanel();
  const run = p.run.bind(p);
  p.run = async (cmd) => cmd === `cmd package set-home-activity '${app.home}'` ? { out: '', code: 0 } : run(cmd);
  await expect(install(p)).rejects.toThrow(/eWeLink is back/);
  expect(p.visible).toBe(STOCK_HOME);
  expect(p.files['/data/local/tmp/glassworks-home-hold']).toBeDefined();
  await undo(p);
  expect(p.files['/data/local/tmp/glassworks-home-hold']).toBeUndefined();
  expect(p.installed).toBe(false);
});

it('never removes the app when eWeLink cannot resume', async () => {
  const p = new SimPanel();
  await install(p);
  const run = p.run.bind(p);
  p.run = async (cmd) => cmd === 'dumpsys activity activities' ? { out: '', code: 0 } : run(cmd);
  await expect(undo(p)).rejects.toThrow(/launcher/);
  expect(p.installed).toBe(true);
});

it('supports stock 4.5.3 HOME activity through install, rollback, and undo (#2410)', async () => {
  const stock453 = 'com.eWeLinkControlPanel/com.coolkit.nspanelpro.ui.activity.MainActivity';
  const p = new SimPanel();
  p.props['ro.product.version'] = 'NSPanel120P_4.5.3';
  p.props['sys.glassworks.agent.version'] = '2';
  p.stockHome = stock453;
  p.home = stock453;
  p.visible = stock453;
  await install(p);
  expect(p.home).toBe(app.home);
  await undo(p);
  expect(p.home).toBe(stock453);
  expect(p.visible).toBe(stock453);
  expect(p.installed).toBe(false);
  expect(p.calls).toContain(`cmd package set-home-activity '${stock453}'`);
  expect(p.calls.indexOf(`cmd package set-home-activity '${stock453}'`)).toBeLessThan(p.calls.indexOf(`pm uninstall ${app.package}`));

  // Rollback on a failed HOME switch restores the 4.5.3 stock activity too.
  const q = new SimPanel();
  q.props['ro.product.version'] = 'NSPanel120P_4.5.3';
  q.stockHome = stock453;
  q.home = stock453;
  q.visible = stock453;
  const run = q.run.bind(q);
  q.run = async (cmd) => cmd === `cmd package set-home-activity '${app.home}'` ? { out: '', code: 0 } : run(cmd);
  await expect(install(q)).rejects.toThrow(/eWeLink is back/);
  expect(q.home).toBe(stock453);
  expect(q.visible).toBe(stock453);

  // Quotes the resolved component so `$` inner-class names cannot expand in the shell during Undo.
  const dollarHome = 'com.eWeLinkControlPanel/com.coolkit.Main$Inner';
  const d = new SimPanel();
  d.stockHome = dollarHome;
  d.home = dollarHome;
  d.visible = dollarHome;
  await install(d);
  await undo(d);
  expect(d.calls).toContain(`cmd package set-home-activity '${dollarHome}'`);
  expect(d.home).toBe(dollarHome);
});

it('refuses before writing if eWeLink HOME activity cannot be resolved for Undo', async () => {
  const p = new SimPanel();
  p.stockHome = 'No activity found';
  const push = vi.spyOn(p, 'push');
  await expect(install(p)).rejects.toThrow(/Could not resolve eWeLink home activity/);
  expect(push).not.toHaveBeenCalled();
});

it.runIf(process.env.NSPANEL_APK)('uses the real local APK in a complete simulated install and undo', async () => {
  const p = new SimPanel();
  p.apk = new Uint8Array(readFileSync(process.env.NSPANEL_APK!));
  await install(p);
  expect(p.home).toBe(app.home);
  await undo(p);
  expect(p.visible).toBe(STOCK_HOME);
}, 30000);

// #5418: Kiln run again on a panel that already has another build of Glassworks.
const hold = '/data/local/tmp/glassworks-home-hold';
async function withOther(name: string, code: number, home = app.home) {
  const p = new SimPanel();
  await install(p);
  Object.assign(p, { home, visible: home, other: { apk: new Uint8Array([1, 2, 3]), name, code } });
  p.props['persist.glassworks.radio_mode'] = 'thread';
  p.props['sys.glassworks.radio.status'] = 'ok thread: REST :8081 (leader)';
  p.calls = [];
  return p;
}
const settingsKept = (p: SimPanel) => {
  expect(p.installed && p.admin).toBe(true);
  expect(p.calls.join('\n')).not.toMatch(/pm uninstall|pm clear|install [^\n]*-d|remove_admin/);
};

it('updates another build in place, then checks grants, admin, agent and home as a first install does', async () => {
  const p = await withOther('0.0.9', 0);
  const phase = vi.fn();
  const first = new SimPanel();
  await install(first);
  expect(await provision(p, { apk: p.apk, sleep, onPhase: phase })).toEqual({});
  expect(p.calls.filter(c => c.startsWith('pm install '))).toEqual(['pm install -r /data/local/tmp/glassworks-nspanel120.apk']);
  settingsKept(p);
  expect(p.other).toBeUndefined();
  expect(p.home).toBe(app.home);
  expect(p.files[hold]).toBeUndefined();
  expect(phase.mock.calls.map(([x]) => x.step)).toContain('apk');
  // Everything a first install runs after `pm install`, apart from what is already on: the admin and Location.
  const after = (q: SimPanel) => q.calls.slice(q.calls.findIndex(c => c.startsWith('pm install ')));
  const already = /^(dpm set-active-admin|cat |echo |settings put secure location|settings get secure location)/;
  expect(after(p).filter(c => !already.test(c))).toEqual(after(first).filter(c => !already.test(c)));
  // the radio keeps its role: neither the app nor Kiln tells it anything new
  expect(p.props['persist.glassworks.radio_mode']).toBe('thread');
  // and once more with the same APK: nothing to install
  p.calls = [];
  await install(p);
  expect(p.calls.some(c => c.startsWith('pm install '))).toBe(false);
  expect(p.home).toBe(app.home);
});

it('keeps a newer build, says which, and goes on with it', async () => {
  const p = await withOther('1.4.0', 10400);
  p.installRefusal = 'INSTALL_FAILED_VERSION_DOWNGRADE: Downgrade detected';
  const step = vi.fn();
  expect(await provision(p, { apk: p.apk, sleep, onStep: step })).toEqual({ keptNewer: '1.4.0' });
  expect(step.mock.calls.map(([, d]) => d).join('\n')).toMatch(/1\.4\.0/);
  settingsKept(p);
  expect(p.other).toMatchObject({ code: 10400 });
  expect(p.calls).toContain(`am start -W -n ${app.home}`);
  expect(p.home).toBe(app.home);
  expect(p.files[hold]).toBeUndefined();
});

const otherKey = /^Install the build Glassworks 1\.0\.0 came from, or run Undo first.*signed with another key.*settings are still there; Undo removes them/s;
it('stops at a build signed with another key and leaves the panel as it was', async () => {
  const p = await withOther('1.0.0', 10000);
  p.installRefusal = 'INSTALL_FAILED_UPDATE_INCOMPATIBLE: Package dev.glassworks.nspanel_pro_120 signatures do not match the previously installed version; ignoring!';
  await expect(install(p)).rejects.toThrow(otherKey);
  settingsKept(p);
  expect(p.other).toMatchObject({ code: 10000 });
  expect(p.home).toBe(app.home);
  expect(p.calls.join('\n')).not.toMatch(/pm grant|set-home-activity|dpm |touch /);
});

it('stops at a newer build with another key too: Android 8.1 names the version first', async () => {
  const p = await withOther('1.0.0', 10000);
  p.apk = signedBy(p.apk, new Uint8Array([1, 2, 3])); // hashes to 7861
  p.installRefusal = 'INSTALL_FAILED_VERSION_DOWNGRADE';
  p.signature = 'b4addb29';
  await expect(install(p)).rejects.toThrow(otherKey);
  settingsKept(p);
  p.signature = '7861';
  expect(await provision(p, { apk: p.apk, sleep })).toEqual({ keptNewer: '1.0.0' });
});

it('updates a build with the same version and other contents', async () => {
  const p = await withOther('0.1.0', 1);
  await install(p);
  expect(p.other).toBeUndefined();
  expect(p.calls.filter(c => c.startsWith('pm install '))).toHaveLength(1);
});

// The agent doesn't repair the home screen while the hold is there (glassworks_agent.sh va_ensure_home).
describe('Glassworks is the home screen already, and the update stops', () => {
  const lost = new Error('the device was disconnected');
  /** From the first command that matches on, nothing gets through. */
  const cut = (p: SimPanel, at: RegExp) => {
    const run = p.run.bind(p);
    let gone = false;
    p.run = async (cmd) => { gone ||= at.test(cmd); if (gone) throw lost; return run(cmd); };
  };
  it.each([
    ['during the copy', (p: SimPanel) => { p.push = async () => { cut(p, /./); throw lost; }; }],
    ['during pm install', (p: SimPanel) => { cut(p, /^pm install /); }],
    ['at the read-back', (p: SimPanel) => { let n = 0; const run = p.run.bind(p); p.run = async (cmd) => { if (cmd.startsWith('sha256sum ') && ++n === 2) throw lost; return run(cmd); }; }],
  ])('%s: no hold is left, and the error is the real one', async (_, stop) => {
    const p = await withOther('0.0.9', 0);
    stop(p);
    await expect(install(p)).rejects.toThrow(lost.message);
    expect(p.files[hold]).toBeUndefined();
    expect(p.calls).not.toContain(`touch ${hold}`);
    expect(p.home).toBe(app.home);
  });

  it('at the admin or the agent: no hold either', async () => {
    const p = await withOther('0.0.9', 0);
    p.admin = false;
    const run = p.run.bind(p);
    p.run = async (cmd) => cmd.startsWith('dpm ') ? { out: '', code: 1 } : run(cmd);
    await expect(install(p)).rejects.toThrow(/^Try again\..*Undo removes the app and your settings/s);
    expect(p.files[hold]).toBeUndefined();

    const q = await withOther('0.0.9', 0);
    await expect(provision(q, { apk: q.apk, sleep, onPhase: phase => { if (phase.step === 'prefs') q.props['init.svc.glassworks_agent'] = 'stopped'; } }))
      .rejects.toThrow(/^Restart the panel, then try again\..*frame agent(?!.*Nothing was changed)/s);
    expect(q.files[hold]).toBeUndefined();
  });

  it.each([['Android keeps Glassworks', false], ['eWeLink has the screen', true]])('the cable goes right after the rollback\'s hold, and the shell with it: %s', async (_, taken) => {
    const p = await withOther('0.0.9', 0);
    const run = p.run.bind(p);
    p.run = async (cmd) => (cmd === 'am start -W -a android.intent.action.MAIN -c android.intent.category.HOME' ? { out: '', code: 1 } : run(cmd)); // starting it fails
    p.cableGoesAtHold = true;
    p.keepsHome = taken ? 0 : 1;
    await expect(install(p)).rejects.toThrow(/^Leave the panel on and plugged in, then try again/);
    expect(p.home).toBe(taken ? STOCK_HOME : app.home);
    expect(hold in p.files).toBe(taken); // never left behind with Glassworks as the home screen
  });

  it.each([[1, STOCK_HOME], [2, undefined]])('a rollback the agent undoes %s times sets the hold again for the next try, and leaves none with Glassworks', async (times, end) => {
    const p = await withOther('0.0.9', 0);
    const run = p.run.bind(p);
    let failed = false;
    p.run = async (cmd) => { if (cmd.startsWith('am start -W -a ') && !failed) { failed = true; return { out: '', code: 1 }; } return run(cmd); };
    p.keepsHome = times;
    await expect(install(p)).rejects.toThrow(end ? /eWeLink is back/ : /^Leave the panel on and plugged in, then try again/);
    expect(p.home).toBe(end ?? app.home);
    expect(hold in p.files).toBe(!!end);
  });

  it('a rollback that ends on Android\'s chooser leaves no hold: the agent may repair the home screen', async () => {
    const p = await withOther('0.0.9', 0);
    const run = p.run.bind(p);
    let failed = false;
    p.run = async (cmd) => { if (cmd.startsWith('am start -W -a ') && !failed) { failed = true; return { out: '', code: 1 }; } return run(cmd); };
    p.chooser = true;
    await expect(install(p)).rejects.toThrow(/^Leave the panel on and plugged in, then try again/);
    expect(p.files[hold]).toBeUndefined();
  });

  it('a hold left by an earlier run goes at once, and a rollback to eWeLink sets it first', async () => {
    const p = await withOther('0.0.9', 0);
    p.files[hold] = '';
    const run = p.run.bind(p);
    p.run = async (cmd) => cmd === `cmd package set-home-activity '${app.home}'` ? (p.home = 'other.app/.Home', run('true').then(() => ({ out: '', code: 0 }))) : run(cmd);
    await expect(install(p)).rejects.toThrow(/^Try again\..*eWeLink is back.*Undo removes the app and your settings/s);
    const at = (c: string) => p.calls.indexOf(c);
    expect(at(`rm -f ${hold}`)).toBeLessThan(p.calls.findIndex(c => c.startsWith('pm install ')));
    expect(at(`touch ${hold}`)).toBeGreaterThan(p.calls.findIndex(c => c.startsWith('pm install ')));
    expect(at(`touch ${hold}`)).toBeLessThan(at(`cmd package set-home-activity '${STOCK_HOME}'`));
    expect(p.files[hold]).toBeDefined();
    expect(p.home).toBe(STOCK_HOME);
  });
});

it.each([
  ['Android', (p: SimPanel) => { p.installRefusal = 'INSTALL_FAILED_INSUFFICIENT_STORAGE'; }],
  ['the copy', (p: SimPanel) => { p.push = async () => { throw new Error('write failed: No space left on device'); }; }],
])('out of space, says %s: free some up first', async (_, full) => {
  const p = await withOther('0.0.9', 0);
  full(p);
  await expect(install(p)).rejects.toThrow(/^Free up space on the panel, then try again\..*0\.0\.9.*still there/s);
  settingsKept(p);
  const q = new SimPanel();
  full(q);
  await expect(install(q)).rejects.toThrow(/^Free up space on the panel, then try again\.(?!.*settings)/s);
});

it('an update Android refuses for another reason leaves the old build, and can be run again', async () => {
  const p = await withOther('0.0.9', 0);
  p.installRefusal = 'INSTALL_FAILED_INTERNAL_ERROR';
  await expect(install(p)).rejects.toThrow(/^Try again\..*INTERNAL_ERROR.*still there/s);
  settingsKept(p);
  p.installRefusal = undefined;
  await install(p);
  expect(p.other).toBeUndefined();

  // eWeLink has the screen, after an earlier run that stopped: the agent leaves it there until Glassworks is ready
  const q = await withOther('0.0.9', 0, STOCK_HOME);
  q.installRefusal = 'INSTALL_FAILED_INTERNAL_ERROR';
  await expect(install(q)).rejects.toThrow();
  expect(q.files[hold]).toBeDefined();
});

it('refuses before writing when Glassworks is there but its version can\'t be read', async () => {
  const p = await withOther('0.0.9', 0);
  const run = p.run.bind(p);
  p.run = async (cmd) => cmd === `dumpsys package ${app.package}` ? { out: '', code: 0 } : run(cmd);
  const push = vi.spyOn(p, 'push');
  await expect(install(p)).rejects.toThrow(/^Leave the panel on and plugged in, then try again in a few minutes\..*which Glassworks/s);
  expect(push).not.toHaveBeenCalled();
  expect(p.files).not.toHaveProperty(hold);
});

describe('the install and a frame agent that is not ready (RadioStop\'s rule)', () => {
  const late = async (at: number, ready: () => Record<string, string>, first: Record<string, string>) => {
    const p = new SimPanel();
    Object.assign(p.props, first);
    let ms = 0;
    const wait = async (d: number) => { ms += d; if (ms >= at) Object.assign(p.props, ready()); };
    return { p, ms: () => ms, run: provision(p, { apk: p.apk, sleep: wait }).then(() => undefined, (e: Error) => e.message) };
  };

  it('an agent that starts after Android is waited for', async () => {
    const { p, run, ms } = await late(30_000, () => ({ 'init.svc.glassworks_agent': 'running', 'sys.glassworks.agent.version': '3' }), { 'init.svc.glassworks_agent': '', 'sys.glassworks.agent.version': '' });
    expect(await run).toBeUndefined();
    expect(p.home).toBe(app.home);
    expect(ms()).toBeGreaterThanOrEqual(30_000);
  });

  it.each([['restarting', ''], ['running', '']])('an agent that is %s and never ready may be writing: leave the panel on', async (state, version) => {
    const message = await (await late(Infinity, () => ({}), { 'init.svc.glassworks_agent': state, 'sys.glassworks.agent.version': version })).run;
    expect(message).toMatch(/^Leave the panel on and plugged in, then try again in a few minutes\./);
    expect(message).not.toMatch(/[Rr]estart the|cable|[Rr]econnect|[Uu]nplug/);
  });

  it.each(['stopped', ''])('an agent that does not run 90 s later writes nothing: a restart may bring it back (init says "%s")', async (state) => {
    const { run, ms } = await late(Infinity, () => ({}), { 'init.svc.glassworks_agent': state, 'sys.glassworks.agent.version': '' });
    expect(await run).toMatch(/^Restart the panel, then try again\./);
    expect(ms()).toBeGreaterThanOrEqual(90_000);
  });
});
