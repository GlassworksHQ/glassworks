import { expect, it, vi } from 'vitest';
import { checkAndroid, NSPANEL_APP } from '../src';

function shell(...responses: string[]) {
  return { run: vi.fn(async (_command: string) => {
    const out = responses.shift();
    return { code: out == null ? 1 : 0, out: out ?? '' };
  }) };
}

const stock = ['NSPanel120P_3.7.0\r\n', 'px30_evb', 'rk3326', '27'];
const policy = 'Current Device Policy Manager state:\n  Enabled Device Admins (User 0):';

it('checks the 120 before reading Glassworks and HOME, with no package changes', async () => {
  const panel = shell(...stock, `package:${NSPANEL_APP.package}`, `priority=0\r\n${NSPANEL_APP.home}\r\n`, policy);
  expect(await checkAndroid(panel)).toEqual({ installed: true, home: 'glassworks', deviceOwner: 'none' });
  expect(panel.run.mock.calls.map(([cmd]) => cmd)).toEqual([
    'getprop ro.product.version', 'getprop ro.product.device', 'getprop ro.board.platform', 'getprop ro.build.version.sdk',
    'pm list packages dev.glassworks.nspanel_pro_120',
    'cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME', 'dumpsys device_policy',
  ]);
  expect(NSPANEL_APP.home).toBe('dev.glassworks.nspanel_pro_120/dev.glassworks.nspanel120.Launcher');
});

it('recognizes the 120 on another firmware revision with the same board and Android API', async () => {
  const panel = shell('NSPanel120P_4.0.0', ...stock.slice(1), '', 'example.app/.Home', policy);
  expect((await checkAndroid(panel)).deviceOwner).toBe('none');
});

it('keeps a similar package and another launcher distinct', async () => {
  const panel = shell(...stock, `package:${NSPANEL_APP.package}.test`, 'example.app/.Home', 'Permission Denial');
  expect(await checkAndroid(panel)).toEqual({ installed: false, home: 'other', deviceOwner: 'unknown' });
});

it.each([
  ['NSPanel86P_3.7.0'], ['NSPanel120P_4.0'], ['NSPanel120P_3.7.0-extra'], ['NSPanel120P_'], [stock[0]!, 'other'], [...stock.slice(0, 2), 'rk3566'], [...stock.slice(0, 3), '28'],
])('stops on unsupported firmware or hardware (%s)', async (...props) => {
  const panel = shell(...props);
  await expect(checkAndroid(panel)).rejects.toThrow(/Expected NSPanel/);
  expect(panel.run).toHaveBeenCalledTimes(props.length);
});

it('fails closed when a shell check fails', async () => {
  await expect(checkAndroid(shell(...stock))).rejects.toThrow(/verify/);
});

it.each([
  '.MainActivity',
  'com.eWeLinkControlPanel.MainActivity',
  'com.coolkit.nspanelpro.ui.activity.MainActivity',
])('recognizes stock HOME (%s) and a foreign owner', async (activity) => {
  const panel = shell(...stock, '', `com.eWeLinkControlPanel/${activity}`,
    `${policy}\r\n  Device Owner:\r\n    admin=ComponentInfo{example.app/.Admin}`);
  expect(await checkAndroid(panel)).toEqual({ installed: false, home: 'stock', deviceOwner: 'other' });
});

it.each(['', '..', '.Main;id', 'a/b'])('rejects malformed stock HOME component (%s)', async (activity) => {
  const panel = shell(...stock, '', `com.eWeLinkControlPanel/${activity}`, policy);
  expect((await checkAndroid(panel)).home).toBe('other');
});

it('distinguishes an active admin from device owner and refuses to infer an unknown owner', async () => {
  const check = (detail: string) => checkAndroid(shell(...stock, `package:${NSPANEL_APP.package}`, NSPANEL_APP.home, `${policy}\n${detail}`));
  expect((await check(`  ${NSPANEL_APP.admin}:`)).deviceOwner).toBe('none');
  expect((await check(`  Device Owner:\n    admin=ComponentInfo{${NSPANEL_APP.admin}}`)).deviceOwner).toBe('glassworks');
  expect((await check('  Device Owner: (unrecognized)')).deviceOwner).toBe('unknown');
});

// Android 8.1's DevicePolicyManagerService prints the owners before any user's admins, and the user header carries
// provisioningState: a dump that reached that header has already shown a device owner, if there is one.
it('reads an Android 8.1 policy dump', async () => {
  const dump = (owner: string) => checkAndroid(shell(...stock, `package:${NSPANEL_APP.package}`, NSPANEL_APP.home,
    `Current Device Policy Manager state:\n${owner}  Enabled Device Admins (User 0, provisioningState: 0):\n\n  Encryption Status: unsupported`));
  expect((await dump('')).deviceOwner).toBe('none');
  expect((await dump('  Device Owner: \n    admin=ComponentInfo{example.app/.Admin}\n    name=\n    package=example.app\n')).deviceOwner).toBe('other');
});

it('treats a truncated policy dump as unknown', async () => {
  const panel = shell(...stock, '', '', 'Current Device Policy Manager state:');
  expect((await checkAndroid(panel)).deviceOwner).toBe('unknown');
});
