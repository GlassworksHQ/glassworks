import type { PanelShell } from '@glassworks/adb';
import { apkHome, apkInfo, dropAdmin, kioskVersion, Steps } from '@glassworks/app-adb';
import { Refused, sha256Hex, type UsbFrame, type UsbGrant, type UsbIdentified, type UsbInstallOptions, type UsbPlan } from '@glassworks/kiln-core';
import design from '../../design/frame.json';
import { device } from '../../design/installer.json';
import { checkAndroid, NSPANEL_APP, STOCK_HOME } from './app';

const app = { ...NSPANEL_APP, name: device.app };
const pkg = app.package;
const stock = STOCK_HOME.split('/')[0]!;
const wait = (ms: number) => new Promise<void>((done) => setTimeout(done, ms));
const identify = (): UsbIdentified => ({
  brand: { name: design.brand, id: 'sonoff' }, model: { name: design.name, frame: design.id },
  tested: false, pick: false, steps: { unlock: { path: [], tap: '' }, debugging: [], sources: [] },
});

async function read(p: PanelShell, command: string) {
  const r = await p.run(command);
  if (r.code !== 0) throw new Error('Android could not confirm the panel state. Check the USB connection.');
  return r.out.trim();
}

async function inspect(p: PanelShell) {
  const state = await checkAndroid(p);
  if (await read(p, 'getprop sys.boot_completed') !== '1' || await read(p, 'am get-current-user') !== '0')
    throw new Refused('Wait for Android to finish booting as the primary user.');
  if (await read(p, 'getprop ro.adb.secure') !== '1' || await read(p, 'getprop ro.secure') !== '1' ||
      !/^(?:0|-1)?$/.test(await read(p, 'getprop service.adb.tcp.port')) ||
      !/^(?:0|-1)?$/.test(await read(p, 'getprop persist.adb.tcp.port')))
    throw new Refused('This test requires authenticated USB debugging with network debugging off.');
  if (state.deviceOwner !== 'none') throw new Refused('Android did not confirm that the panel has no device owner.');
  if (state.home === 'other' || (!state.installed && state.home !== 'stock'))
    throw new Refused('The current home screen is unexpected. Keep the existing launcher.');
  if (!(await read(p, `pm list packages -e ${stock}`)).split(/\r?\n/).includes(`package:${stock}`))
    throw new Refused('eWeLink must be enabled for Undo.');
  return state;
}

async function installedHash(p: PanelShell) {
  const path = await read(p, `pm path ${pkg}`);
  if (!/^package:\/data\/app\/[\w.+=~-]+\/base\.apk$/.test(path)) throw new Error('Could not verify the installed APK path.');
  return (await read(p, `sha256sum ${path.slice(8)}`)).split(/\s/)[0];
}

async function plan(p: PanelShell, apk: Uint8Array): Promise<UsbPlan> {
  const state = await inspect(p);
  const abis = (await read(p, 'getprop ro.product.cpu.abilist')).split(',');
  const info = await apkInfo(apk);
  const homes = await apkHome(apk);
  if (info.package !== pkg || typeof info.minSdk !== 'number' || info.minSdk > 27 ||
      !abis.includes(device.apk.abi) || !info.abis.includes(device.apk.abi) ||
      homes.on.length !== 1 || homes.on[0] !== design.app.home)
    throw new Refused('Choose the ARM64 NSPanel Pro 120 APK for Android 8.1.');
  const installed = state.installed ? await kioskVersion(p, undefined, app) : undefined;
  if (state.installed && (!installed || await installedHash(p) !== await sha256Hex(apk)))
    throw new Refused('Another build is installed. Resume with the same APK or use Undo first.');
  return { app, identified: identify(), abi: device.apk.abi, installed,
    device: { abis, sdk: 27, release: '8.1', manufacturer: design.brand, model: design.name } };
}

async function foreground(p: PanelShell, target: string, sleep: typeof wait) {
  for (let i = 0; i < 12; i++) {
    await sleep(500);
    const visible = (await read(p, 'dumpsys activity activities')).split(/\r?\n/).some((line) =>
      /\bmResumedActivity:/.test(line) && line.includes(` ${target}/`));
    if (visible) return;
  }
  throw new Error('Android could not confirm the launcher is running.');
}

async function home(p: PanelShell, to: 'stock' | 'glassworks', sleep: typeof wait) {
  const component = to === 'stock' ? STOCK_HOME : app.home;
  await read(p, `cmd package set-home-activity ${component}`);
  if ((await checkAndroid(p)).home !== to) throw new Error('Android did not keep the selected home screen.');
  await read(p, 'am start -W -a android.intent.action.MAIN -c android.intent.category.HOME');
  await foreground(p, to === 'stock' ? stock : pkg, sleep);
}

async function install(p: PanelShell, o: UsbInstallOptions) {
  const phase = o.onPhase ?? (() => {});
  phase({ step: 'read' });
  const checked = await plan(p, o.apk);
  const sleep = o.sleep ?? wait;
  const steps = new Steps(p, o.onStep);
  if (!checked.installed) {
    phase({ step: 'apk', stage: 'copy' });
    await steps.install('glassworks-nspanel120', o.apk, false, () => phase({ step: 'apk', stage: 'install' }));
    if (await installedHash(p) !== await sha256Hex(o.apk)) throw new Error('APK read-back failed. Use Undo before continuing.');
  }
  phase({ step: 'grant' });
  await p.run(`pm grant ${pkg} android.permission.RECORD_AUDIO`);
  const mic = /android\.permission\.RECORD_AUDIO: granted=true/.test(await read(p, `dumpsys package ${pkg}`));
  if (!(await read(p, 'dumpsys device_policy')).includes(app.admin)) await p.run(`dpm set-active-admin ${app.admin}`);
  const admin = (await read(p, 'dumpsys device_policy')).includes(app.admin);
  if (!admin) throw new Error('Screen lock admin was not confirmed. Use Undo to remove the test app.');
  const grants: UsbGrant[] = [
    { what: 'microphone', result: mic ? 'granted' : 'refused' },
    { what: 'device-admin', result: 'granted' },
  ];
  const silentUpdates = { state: 'not-asked' as const, line: 'Development build. Updates are manual.' };
  phase({ step: 'granted', grants, silentUpdates });
  phase({ step: 'start' });
  await read(p, `am start -W -n ${app.home}`);
  await foreground(p, pkg, sleep);
  phase({ step: 'home', how: 'set-home-activity' });
  try {
    await home(p, 'glassworks', sleep);
  } catch {
    try { await home(p, 'stock', sleep); }
    catch { throw new Error('Could not verify either launcher. Reconnect and run Undo before restarting.'); }
    throw new Error('Glassworks did not stay HOME. eWeLink is back. Use Undo to remove the app.');
  }
  phase({ step: 'handoff' });
  return { plan: checked, grants, silentUpdates, home: { how: 'set-home-activity' as const, state: 'set' as const }, handoff: {} };
}

const undo: UsbFrame['undo'] = async (p, { onStep, sleep = wait }) => {
  if (!(await inspect(p)).installed) return { removed: [] };
  onStep?.('Restore eWeLink');
  await home(p, 'stock', sleep);
  if ((await read(p, 'dumpsys device_policy')).includes(app.admin) && !await dropAdmin(p, sleep, app))
    throw new Error('Android has not released screen lock admin. Keep the app and retry Undo.');
  // Releasing admin can bring Glassworks to the front.
  await home(p, 'stock', sleep);
  const before = await checkAndroid(p);
  if (before.deviceOwner !== 'none' || before.home !== 'stock' || (await read(p, 'dumpsys device_policy')).includes(app.admin))
    throw new Error('Could not verify eWeLink and admin removal. The app was left installed.');
  onStep?.('Remove Glassworks');
  if (await read(p, `pm uninstall ${pkg}`) !== 'Success') throw new Error('Android did not remove the app.');
  const after = await checkAndroid(p);
  if (after.installed || after.home !== 'stock') throw new Error('Could not confirm Undo. Check the panel before restarting.');
  return { removed: [app] };
};

export const kilnFrame: UsbFrame = {
  ...device, id: design.id, kind: 'usb', apps: [app], brands: [], androidName: () => '8.1',
  silent: () => ({ word: 'Manual', tone: 'n', line: 'This is a development APK.' }),
  identifyPicked: identify, identifyUsb: identify, plan, install, undo,
};
