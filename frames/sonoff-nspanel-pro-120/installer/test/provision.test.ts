import { readFileSync } from 'node:fs';
import { expect, it, vi } from 'vitest';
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
  expect(p.calls.findIndex(c => c.startsWith('sha256sum '))).toBeLessThan(p.calls.findIndex(c => c.startsWith('dpm ')));
  await install(p);
  expect(p.calls.filter(c => c.startsWith('pm install '))).toHaveLength(1);
  await undo(p);
  expect(p.home).toBe(STOCK_HOME);
  expect(p.visible).toBe(STOCK_HOME);
  expect(p.admin || p.installed).toBe(false);
  expect(p.calls.indexOf(`cmd package set-home-activity ${STOCK_HOME}`)).toBeLessThan(p.calls.indexOf(`pm uninstall ${app.package}`));
  expect((await undo(p)).app).toBe('removed');
  expect(p.calls.join('\n')).not.toMatch(/set-device-owner|disable-user|reboot|vendor_storage|setprop/);
});

it.each([['ro.glassworks.frame.id', 'other'], ['init.svc.glassworks_agent', 'stopped'],
  ['sys.glassworks.agent.version', '2'], ['ro.adb.secure', '0'], ['service.adb.tcp.port', '5555'], ['persist.adb.tcp.port', '1234'],
  ['sys.boot_completed', '0'], ['ro.product.cpu.abilist', 'armeabi-v7a'], ['ro.product.version', 'NSPanel86P_3.7.0']])(
  'rejects unsafe or incompatible %s before writing', async (key, value) => {
    const p = new SimPanel();
    p.props[key!] = value!;
    const push = vi.spyOn(p, 'push');
    await expect(install(p)).rejects.toThrow();
    expect(push).not.toHaveBeenCalled();
  });

it('passes wizard preferences to Android and reports setup steps', async () => {
  const p = new SimPanel();
  const step = vi.fn();
  const phase = vi.fn();
  const options = code.appOptions({ locale: 'en-GB', timezone: 'Europe/London', clock24: false, keyboard: false }, () => true, phase);
  await code.recipe.setUp(p, { ...options, sleep }, { asset: async () => p.apk, hasAsset: async () => true, step });
  expect(p.calls).toContain('date +%s');
  expect(p.calls).toContain("service call alarm 3 s16 'Europe/London'");
  expect(p.calls).toContain("settings put system system_locales 'en-GB'");
  expect(p.calls).toContain('settings put system time_12_24 12');
  expect(p.calls.some(c => c.endsWith("--es set_locale 'en-GB'"))).toBe(true);
  expect(step.mock.calls.map(([s]) => s)).toContain('Home screen');
  expect(phase.mock.calls.map(([p]) => p.step).slice(-2)).toEqual(['prefs', 'start']);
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

it('refuses another HOME on install and undo', async () => {
  const p = new SimPanel();
  p.home = 'other.app/.Home';
  await expect(install(p)).rejects.toThrow(/unexpected/);
  await expect(undo(p)).rejects.toThrow(/unexpected/);
  expect(p.home).toBe('other.app/.Home');
});

it('stops before granting admin when installed bytes differ', async () => {
  const p = new SimPanel();
  p.push = async () => { p.apk = new Uint8Array([0]); };
  await expect(install(p)).rejects.toThrow(/read-back/);
  expect(p.admin).toBe(false);
  expect(p.home).toBe(STOCK_HOME);
});

it('puts stock back after a failed HOME switch and leaves Undo available', async () => {
  const p = new SimPanel();
  const run = p.run.bind(p);
  p.run = async (cmd) => cmd === `cmd package set-home-activity ${app.home}` ? { out: '', code: 0 } : run(cmd);
  await expect(install(p)).rejects.toThrow(/eWeLink is back/);
  expect(p.visible).toBe(STOCK_HOME);
  await undo(p);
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

it.runIf(process.env.NSPANEL_APK)('uses the real local APK in a complete simulated install and undo', async () => {
  const p = new SimPanel();
  p.apk = new Uint8Array(readFileSync(process.env.NSPANEL_APK!));
  await install(p);
  expect(p.home).toBe(app.home);
  await undo(p);
  expect(p.visible).toBe(STOCK_HOME);
}, 30000);
