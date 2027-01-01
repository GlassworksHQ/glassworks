import { createHash } from 'node:crypto';
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import type { PanelShell } from '@glassworks/adb';
import { ManifestError, OtherKey, Steps, apiKeyFingerprint, apiKeySocketUp, apkCertificates, apkHome, apkInfo, apkPermissions, applySettings, axmlTree, compileInBackground, dropAdmin, grantPermissions, handOverApiKey, handOverDone, handOverSignIn, handoverCarries, isInstalled, kioskVersion, overlayAllowed, otherLaunchers, q, readApiKey, readSignIn, sameSigner, sendWifi, startApp, wifiSsid, zipEntry } from '../src';
import { FakeKeySocket, HOME_ACTIVITY, app, fakeApk, filter, signedBy, withNewer, appIsOn, zip, type FakeEl } from './fakes';

/** An app with the S1 app's ids, as the S1's provisioning passes it (its commands are pinned there too). */
const S1 = { package: 'sh.edm.s1kiosk', activity: 'sh.edm.s1kiosk/.MainActivity', admin: 'sh.edm.s1kiosk/.AdminReceiver' };

class Shell implements PanelShell {
  cmds: string[] = [];
  constructor(private readonly answer: (cmd: string) => { out: string; code: number } = () => ({ out: '', code: 0 })) {}
  async run(cmd: string) { this.cmds.push(cmd); return this.answer(cmd); }
  async push(path: string) { this.cmds.push(`push ${path}`); }
}

describe('isInstalled', () => {
  const NOISE = 'WARNING: linker: libexample.so has text relocations. This is wasting memory and prevents security hardening. Please fix.\n';
  const PATH = 'package:/data/app/sh.edm.s1kiosk-1/base.apk\n';
  it.each<[string, { out: string; code: number }, boolean | RegExp]>([
    ['the app\'s path', { out: PATH, code: 0 }, true],
    ['its path among linker warnings', { out: NOISE + PATH + NOISE, code: 0 }, true],
    ['nothing, exit 1: how Android answers for an unknown package', { out: '', code: 1 }, false],
    ['nothing, exit 0', { out: '\r\n', code: 0 }, false],
    ['only a linker warning, exit 1', { out: NOISE, code: 1 }, false],
    ['nothing and no exit code: adb was cut off', { out: '', code: -1 }, /the connection ended/],
    ['half an answer and no exit code', { out: PATH, code: -1 }, /the connection ended/],
    ['nothing, with a code Android doesn\'t use here', { out: '', code: 255 }, /exit 255/],
    ['an error with exit 1', { out: `${NOISE}Error: Could not access the Package Manager.  Is the system running?\n`, code: 1 }, /\(Error: Could not access the Package Manager/],
    ['something else with exit 0', { out: 'Killed\n', code: 0 }, /\(Killed\)/],
  ])('%s', async (_, answer, want) => {
    const s = new Shell(() => answer);
    if (want instanceof RegExp) await expect(isInstalled(s, S1.package)).rejects.toThrow(want);
    else expect(await isInstalled(s, S1.package)).toBe(want);
    expect(s.cmds).toEqual(['pm path sh.edm.s1kiosk']);
  });

  it('a connection that throws stays that error', async () => {
    await expect(isInstalled(new Shell(() => { throw new Error('USB disconnected'); }), S1.package)).rejects.toThrow('USB disconnected');
  });
});

describe('Glassworks over adb', () => {
  it('starts the app with the URL and language quoted, or with neither', async () => {
    const s = new Shell();
    await startApp(new Steps(s), { haUrl: `http://ha.local:8123/it's`, locale: 'en-GB' }, S1);
    await startApp(new Steps(s), {}, S1);
    expect(s.cmds).toEqual([
      `am start -n sh.edm.s1kiosk/.MainActivity --es url 'http://ha.local:8123/it'\\''s' --es set_locale 'en-GB'`,
      'am start -n sh.edm.s1kiosk/.MainActivity',
    ]);
    expect(q(`a'b`)).toBe(`'a'\\''b'`);
  });

  it('grants what it can, logs a refused pm grant, and carries on past a refusal', async () => {
    const s = new Shell((c) => (c.includes('CAMERA') ? { out: 'Security exception', code: 255 } : { out: c.startsWith('appops get') ? 'SYSTEM_ALERT_WINDOW: allow; time=+2s ago\n' : '', code: 0 }));
    const details: string[] = [];
    await grantPermissions(new Steps(s, (_step, detail) => { if (detail) details.push(detail); }), S1);
    expect(s.cmds.at(-1)).toBe('dpm set-active-admin sh.edm.s1kiosk/.AdminReceiver');
    expect(s.cmds).toHaveLength(7);
    expect(details).toEqual(['CAMERA: not granted (Security exception)']);
  });

  it('says so when Android didn\'t allow drawing over other apps, whatever the command answered', async () => {
    const said = async (set: { out: string; code: number }, get: string) => {
      const s = new Shell((c) => (c.startsWith('appops set') ? set : { out: c.startsWith('appops get') ? get : '', code: 0 }));
      const details: string[] = [];
      await grantPermissions(new Steps(s, (_step, detail) => { if (detail) details.push(detail); }), S1);
      expect(s.cmds.at(-1), 'and the rest still runs').toBe('dpm set-active-admin sh.edm.s1kiosk/.AdminReceiver');
      return details;
    };
    expect(await said({ out: '', code: 0 }, 'No operations.\n')).toEqual(['SYSTEM_ALERT_WINDOW: not allowed (Android says it is still off)']);
    expect(await said({ out: '', code: 0 }, 'SYSTEM_ALERT_WINDOW: ignore\n')).toHaveLength(1);
    expect(await said({ out: 'Error: no such package\nmore\n', code: 1 }, '')).toEqual(['SYSTEM_ALERT_WINDOW: not allowed (Error: no such package)']);
    expect(await said({ out: '', code: 0 }, 'SYSTEM_ALERT_WINDOW: allow\n')).toEqual([]);
  });

  it('reads the overlay as Android decides it: a uid mode overrides the package\'s own', () => {
    expect(overlayAllowed('SYSTEM_ALERT_WINDOW: allow; time=+1h2m3s4ms ago\n')).toBe(true);
    expect(overlayAllowed('Uid mode: SYSTEM_ALERT_WINDOW: ignore\nSYSTEM_ALERT_WINDOW: allow\n')).toBe(false);
    expect(overlayAllowed('Uid mode: SYSTEM_ALERT_WINDOW: allow\r\nSYSTEM_ALERT_WINDOW: ignore\r\n')).toBe(true);
    expect(overlayAllowed('SYSTEM_ALERT_WINDOW: ignore\n')).toBe(false);
    // What an S1 Plus printed before and after it was allowed (2026-12-25).
    expect(overlayAllowed('SYSTEM_ALERT_WINDOW: default; time=+9d19h39m25s325ms ago; rejectTime=+11m8s415ms ago; duration=+4ms\n')).toBe(false);
    expect(overlayAllowed('SYSTEM_ALERT_WINDOW: allow; time=+10s824ms ago; rejectTime=+676ms ago; duration=+4ms\n')).toBe(true);
    expect(overlayAllowed('No operations.\nDefault mode: default\n')).toBe(false);
    expect(overlayAllowed('')).toBe(false);
  });

  it('a run that fails throws with the command; an install pushes, installs and cleans up', async () => {
    const s = new Shell((c) => (c.startsWith('pm install') ? { out: 'Success\n', code: 0 } : c === 'false' ? { out: 'no', code: 1 } : { out: '', code: 0 }));
    await expect(new Steps(s).run('false')).rejects.toThrow(/failed \(1\): false/);
    await new Steps(s).install('x', new Uint8Array(1), true);
    expect(s.cmds.slice(1)).toEqual(['push /data/local/tmp/x.apk', 'pm install -r -g /data/local/tmp/x.apk', 'rm -f /data/local/tmp/x.apk']);
  });

  it('asks the app to drop its device admin and waits until Android no longer lists it', async () => {
    let polls = 0;
    const s = new Shell((c) => (c === 'dumpsys device_policy' ? { out: ++polls < 3 ? 'sh.edm.s1kiosk/.AdminReceiver' : '', code: 0 } : { out: '', code: 0 }));
    expect(await dropAdmin(s, async () => {}, S1)).toBe(true);
    expect(s.cmds[0]).toBe('am start -n sh.edm.s1kiosk/.MainActivity --ez remove_admin true');
    expect(polls).toBe(3);
    const stuck = new Shell((c) => ({ out: c === 'dumpsys device_policy' ? 'sh.edm.s1kiosk/.AdminReceiver' : '', code: 0 }));
    expect(await dropAdmin(stuck, async () => {}, S1)).toBe(false);
  });

  it('asks an app that its first request only started again, every 4 s for 30 s', async () => {
    let asked = 0, ms = 0;
    const s = new Shell((c) => { if (c.startsWith('am start')) asked++; return { out: c === 'dumpsys device_policy' && asked < 2 ? 'sh.edm.s1kiosk/.AdminReceiver' : '', code: 0 }; });
    expect(await dropAdmin(s, async (n) => { ms += n; }, S1)).toBe(true);
    expect([asked, ms]).toEqual([2, 4000]);
    const never = new Shell((c) => ({ out: c === 'dumpsys device_policy' ? 'sh.edm.s1kiosk/.AdminReceiver' : '', code: 0 }));
    ms = 0;
    expect(await dropAdmin(never, async (n) => { ms += n; }, S1)).toBe(false);
    expect([never.cmds.filter((c) => c.startsWith('am start')).length, ms]).toEqual([8, 30_000]);
  });

  it('doesn\'t wait on another app\'s admin whose package starts with this one\'s', async () => {
    const app = { package: 'dev.glassworks.generic_android', activity: 'dev.glassworks.generic_android/dev.glassworks.MainActivity' };
    const s = new Shell((c) => ({ out: c === 'dumpsys device_policy' ? '    dev.glassworks.generic_android.legacy/dev.glassworks.AdminReceiver:\n' : '', code: 0 }));
    expect(await dropAdmin(s, async () => {}, app)).toBe(true);
    expect(s.cmds.filter((c) => c === 'dumpsys device_policy')).toHaveLength(1);
  });

  it('reads the installed version, or none', async () => {
    expect(await kioskVersion(new Shell(() => ({ out: '    versionCode=600 minSdk=23\n    versionName=0.5.0-legacy\n', code: 0 })), undefined, S1)).toEqual({ name: '0.5.0-legacy', code: 600 });
    expect(await kioskVersion(new Shell(), undefined, S1)).toBeUndefined(); // Android 6 prints nothing for a missing package
  });
});

describe('the APK\'s package, read before anything is installed', () => {
  it('reads it from binary XML with UTF-16 or UTF-8 strings', async () => {
    const { fakeApk } = await import('./fakes');
    const { apkPackage } = await import('../src');
    expect(await apkPackage(fakeApk('sh.edm.s1kiosk'))).toBe('sh.edm.s1kiosk');
    expect(await apkPackage(fakeApk('com.example.other', { utf8: true }))).toBe('com.example.other');
  });

  it('a deflated manifest, as aapt2 writes it', async () => {
    const { deflateRawSync } = await import('node:zlib');
    const { fakeApk } = await import('./fakes');
    const { apkPackage, zipEntry } = await import('../src');
    const stored = fakeApk('sh.edm.s1kiosk');
    const xml = (await zipEntry(stored, 'AndroidManifest.xml'))!;
    const z = new Uint8Array(deflateRawSync(xml));
    // rebuild the zip with method 8
    const local = Buffer.alloc(30 + 19); local.writeUInt32LE(0x04034b50, 0); local.writeUInt16LE(8, 8); local.writeUInt32LE(z.length, 18); local.writeUInt32LE(xml.length, 22); local.writeUInt16LE(19, 26); local.write('AndroidManifest.xml', 30);
    const central = Buffer.alloc(46 + 19); central.writeUInt32LE(0x02014b50, 0); central.writeUInt16LE(8, 10); central.writeUInt32LE(z.length, 20); central.writeUInt32LE(xml.length, 24); central.writeUInt16LE(19, 28); central.write('AndroidManifest.xml', 46);
    const end = Buffer.alloc(22); end.writeUInt32LE(0x06054b50, 0); end.writeUInt16LE(1, 8); end.writeUInt16LE(1, 10); end.writeUInt32LE(central.length, 12); end.writeUInt32LE(local.length + z.length, 16);
    expect(await apkPackage(new Uint8Array(Buffer.concat([local, z, central, end])))).toBe('sh.edm.s1kiosk');
  });

  it('reads minSdkVersion (by name, or by resource id when the name is stripped) and the ABIs', async () => {
    const { fakeApk } = await import('./fakes');
    const { apkInfo } = await import('../src');
    expect(await apkInfo(fakeApk('sh.edm.s1kiosk', { minSdk: 23, libs: { 'arm64-v8a': { 'libxul.so': new Uint8Array(1) } } }))).toEqual({ package: 'sh.edm.s1kiosk', minSdk: 23, abis: ['arm64-v8a'] });
    expect(await apkInfo(fakeApk('sh.edm.s1kiosk', { minSdk: 26, stripNames: true, utf8: true }))).toEqual({ package: 'sh.edm.s1kiosk', minSdk: 26, abis: [] });
    expect((await apkInfo(fakeApk('sh.edm.s1kiosk'))).minSdk).toBeUndefined();
    // an unqualified minSdkVersion first isn't the one Android checks: the framework attribute is (#354 review)
    expect((await apkInfo(fakeApk('sh.edm.s1kiosk', { minSdk: 26, shadow: 23 }))).minSdk).toBe(26);
    expect((await apkInfo(fakeApk('sh.edm.s1kiosk', { minSdk: 26, shadow: 23, utf8: true }))).minSdk).toBe(26);
    // a raw string that disagrees with the typed value: Android reads the typed one (#354 review)
    expect((await apkInfo(fakeApk('sh.edm.s1kiosk', { minSdk: 26, minSdkRaw: '23' }))).minSdk).toBe(26);
  });

  it('refuses a minSdkVersion it can\'t read (a reference) rather than reading it as absent', async () => {
    const { fakeApk } = await import('./fakes');
    const { apkInfo } = await import('../src');
    await expect(apkInfo(fakeApk('sh.edm.s1kiosk', { minSdk: 0x7f0a0001, minSdkKind: 0x01 }))).rejects.toThrow(/uses-sdk minSdkVersion is a value Kiln can't read \(type 0x1\)/);
  });

  it('reads only the un-namespaced package attribute', async () => {
    const { fakeApk } = await import('./fakes');
    const { zipEntry, axmlAttribute } = await import('../src');
    const xml = (await zipEntry(fakeApk('sh.edm.s1kiosk'), 'AndroidManifest.xml'))!.slice();
    // the fake's first attribute is <manifest package>: give it a namespace, as a crafted APK could
    const dv = new DataView(xml.buffer);
    let at = 8; at += dv.getUint32(at + 4, true); at += dv.getUint32(at + 4, true); // string pool, resource map
    dv.setUint32(at + 16 + 20, 1, true);
    expect(axmlAttribute(xml, 'manifest', 'package')).toBeUndefined();
  });

  it('refuses a file that isn\'t an APK', async () => {
    const { apkPackage } = await import('../src');
    await expect(apkPackage(new TextEncoder().encode('not a real APK'))).rejects.toThrow(/isn't an APK/);
  });
});

describe('the permissions an APK asks for, on one Android API', () => {
  const perm = (el: string, name: string, attrs: FakeEl['attrs'] = {}): FakeEl => ({ el, attrs: { name: `android.permission.${name}`, ...attrs } });
  const apk = fakeApk('dev.example', { home: [
    perm('uses-permission', 'INTERNET'),
    perm('uses-permission', 'BLUETOOTH', { maxSdkVersion: '30' }),
    perm('uses-permission', 'REBOOT', { maxSdkVersion: '22' }),
    perm('uses-permission-sdk-23', 'WRITE_SECURE_SETTINGS'),
  ] });
  it('drops one whose maxSdkVersion is below the API, and reads <uses-permission-sdk-23> from API 23 (#411 review)', async () => {
    expect(await apkPermissions(apk, 23)).toEqual(['android.permission.INTERNET', 'android.permission.BLUETOOTH', 'android.permission.WRITE_SECURE_SETTINGS']);
    expect(await apkPermissions(apk, 22)).toEqual(['android.permission.INTERNET', 'android.permission.BLUETOOTH', 'android.permission.REBOOT']);
    expect(await apkPermissions(apk, 31)).toEqual(['android.permission.INTERNET', 'android.permission.WRITE_SECURE_SETTINGS']);
  });
});

describe('the APK\'s home screen (the Mirror\'s first flash had none, 2026-11-16)', () => {
  const P = 'sh.edm.s1kiosk';
  const home = async (h: FakeEl[]) => apkHome(fakeApk(P, { home: h }));
  const act = (name: string, filters: FakeEl[], attrs: FakeEl['attrs'] = {}): FakeEl => ({ el: 'activity', attrs: { name, ...attrs }, children: filters });
  const alias = (name: string, target: string, attrs: FakeEl['attrs'] = {}): FakeEl =>
    ({ el: 'activity-alias', attrs: { name, targetActivity: target, ...attrs }, children: [filter(['MAIN'], ['HOME', 'DEFAULT'])] });

  it.each([[false], [true]])('finds an activity with MAIN, HOME and DEFAULT, and whether it is on (utf8 %s)', async (utf8) => {
    expect(await apkHome(fakeApk(P, { utf8 }))).toEqual({ on: [`${P}.MainActivity`], off: [], unclear: [] });
    expect(await apkHome(fakeApk(P, { utf8, home: 'off' }))).toEqual({ on: [], off: [`${P}.MainActivity`], unclear: [] });
    expect(await apkHome(fakeApk(P, { utf8, home: 'none' }))).toEqual({ on: [], off: [], unclear: [] });
  });

  // Android 6's am start -a MAIN -c HOME, and its chooser, resolve with MATCH_DEFAULT_ONLY: DEFAULT must be in the same filter
  it.each([
    ['MAIN without HOME (a launcher icon)', [filter(['MAIN'], ['LAUNCHER', 'DEFAULT'])]],
    ['HOME without DEFAULT', [filter(['MAIN'], ['HOME'])]],
    ['MAIN+HOME and MAIN+DEFAULT in separate filters', [filter(['MAIN'], ['HOME']), filter(['MAIN'], ['DEFAULT'])]],
    ['HOME and DEFAULT without MAIN', [filter(['VIEW'], ['HOME', 'DEFAULT'])]],
  ])('an enabled activity with %s is no home screen', async (_, filters) => {
    expect(await home(app(act('.MainActivity', filters)))).toEqual({ on: [], off: [], unclear: [] });
  });

  it.each([
    ['a <data> scheme', { el: 'data', attrs: { scheme: 'example' } }],
    ['a <data> MIME type', { el: 'data', attrs: { mimeType: 'text/plain' } }],
    // a build that strips attribute names keeps their resource ids, which Android reads
    ['a <data> scheme by resource id only', { el: 'data', attrs: { '#0x01010027': 'example' } }],
    ['a <data> MIME type by resource id only', { el: 'data', attrs: { '#0x01010026': 'text/plain' } }],
  ])('MAIN, HOME and DEFAULT with %s is no home screen: the HOME intent carries no data', async (_, data) => {
    const f = filter(['MAIN'], ['HOME', 'DEFAULT']);
    expect(await home(app(act('.MainActivity', [{ ...f, children: [...f.children!, data as FakeEl] }])))).toEqual({ on: [], off: [], unclear: [] });
  });

  it('enabled from a resource is unclear; an application turned off turns its activities off', async () => {
    expect(await home(app(HOME_ACTIVITY({ enabled: { ref: 0x7f040001 } })))).toEqual({ on: [], off: [], unclear: [`${P}.MainActivity`] });
    expect(await home(app(HOME_ACTIVITY(), { enabled: false }))).toEqual({ on: [], off: [`${P}.MainActivity`], unclear: [] });
    expect(await home(app(HOME_ACTIVITY({ enabled: true }), { enabled: true }))).toEqual({ on: [`${P}.MainActivity`], off: [], unclear: [] });
  });

  it('reads name and enabled by resource id when the build stripped their names', async () => {
    const stripped = (attrs: FakeEl['attrs']): FakeEl => ({ el: 'activity', attrs, children: [filter(['MAIN'], ['HOME', 'DEFAULT'])] });
    expect(await home(app(stripped({ '#0x01010003': '.Home' })))).toEqual({ on: [`${P}.Home`], off: [], unclear: [] });
    expect(await home(app(stripped({ '#0x01010003': '.Home', '#0x0101000e': false })))).toEqual({ on: [], off: [`${P}.Home`], unclear: [] });
  });

  it('an activity-alias counts by its own enabled bit, over an enabled or a disabled target', async () => {
    const tree = (target: FakeEl['attrs'], aliasAttrs: FakeEl['attrs'] = {}): FakeEl[] =>
      [{ el: 'application', children: [act('.MainActivity', [], target), alias('.Home', '.MainActivity', aliasAttrs)] }];
    expect(await home(tree({}))).toEqual({ on: [`${P}.Home`], off: [], unclear: [] });
    // decided (#385 verifier): PackageParser gives the alias its own enabled bit, and ActivityThread starts the target class by name
    expect(await home(tree({ enabled: false }))).toEqual({ on: [`${P}.Home`], off: [], unclear: [] });
    expect(await home(tree({}, { enabled: false }))).toEqual({ on: [], off: [`${P}.Home`], unclear: [] });
  });

  it('a manifest that runs off its own data is a ManifestError, not a RangeError', async () => {
    const apk = fakeApk(P);
    const at = new TextDecoder('latin1').decode(apk).indexOf('AndroidManifest.xml') + 'AndroidManifest.xml'.length; // the stored manifest
    new DataView(apk.buffer, apk.byteOffset).setUint32(at + 8 + 8, 0x00ffffff, true); // its string pool claims 16M strings
    await expect(apkHome(apk)).rejects.toBeInstanceOf(ManifestError);
    await expect(apkInfo(apk)).rejects.toThrow(/^this APK's AndroidManifest\.xml can't be read$/);
  });

  it('a manifest cut short (its last end element missing 8 bytes) is a ManifestError, not the tree read from what is left', async () => {
    const manifest = (await zipEntry(fakeApk(P), 'AndroidManifest.xml'))!;
    const cut = manifest.slice(0, manifest.length - 8);
    expect(() => axmlTree(cut)).toThrow(ManifestError);
    const apk = zip([['AndroidManifest.xml', cut]]);
    await expect(apkHome(apk)).rejects.toBeInstanceOf(ManifestError);
    await expect(apkInfo(apk)).rejects.toBeInstanceOf(ManifestError);
    expect(axmlTree(manifest)[0]!.name).toBe('manifest'); // the whole one reads
    // the document's size made to agree with the cut: its last chunk still claims 8 bytes more than are left
    const agreed = cut.slice();
    new DataView(agreed.buffer).setUint32(4, agreed.length, true);
    expect(() => axmlTree(agreed)).toThrow(ManifestError);
  });

  it('reads the tree with the package and minSdkVersion around it unchanged', async () => {
    const apk = fakeApk(P, { minSdk: 23 });
    expect(await apkInfo(apk)).toMatchObject({ package: P, minSdk: 23 });
    const tree = axmlTree((await zipEntry(apk, 'AndroidManifest.xml'))!);
    expect(tree.map((e) => e.name)).toEqual(['manifest']);
    expect(tree[0]!.children.map((e) => e.name)).toEqual(['uses-sdk', 'application']);
  });
});

describe('the ESPHome API key across a reflash (#574)', () => {
  // made up: base64 of 32 bytes 1..32, never a real key
  const KEY = btoa(String.fromCharCode(...Array.from({ length: 32 }, (_, i) => i + 1)));
  const shell = (s: FakeKeySocket, ran: string[] = []): PanelShell => ({
    async run(cmd) { ran.push(cmd); return s.shell(cmd) ?? { out: '', code: 0 }; },
    async push() {},
    openStream: (svc) => s.open(svc),
  });

  it('reads the key from the running app, and hands it to the fresh one', async () => {
    const before = new FakeKeySocket(KEY), ran: string[] = [];
    const key = await readApiKey(shell(before, ran));
    expect(key).toBe(KEY);
    const after = new FakeKeySocket();
    expect(await handOverApiKey(shell(after, ran), key!, async () => {})).toBe(true);
    expect(after.key).toBe(KEY);
    // only through the socket: never on a command line
    expect(ran.join('\n')).not.toContain(KEY);
  });

  it('has nothing to carry from an app with no key or one too old to hand it over', async () => {
    expect(await readApiKey(shell(new FakeKeySocket()))).toBeUndefined();
    const old = new FakeKeySocket(KEY, false);
    expect(await readApiKey(shell(old))).toBeUndefined();
    expect(old.verbs).toEqual([]);
  });

  it('gives up when the fresh app never listens, and says no when it refuses', async () => {
    const down = new FakeKeySocket(undefined, false);
    expect(await handOverApiKey(shell(down), KEY, async () => {}, 0)).toBe(false);
    expect(down.verbs).toEqual([]);
    expect(await handOverApiKey(shell(new FakeKeySocket(btoa('x'.repeat(32)))), KEY, async () => {})).toBe(false);
  });

  it('tries again when an answer is lost, and gets ok for the key the app already stored (#575 review)', async () => {
    const s = new FakeKeySocket();
    s.drop = 1;
    expect(await handOverApiKey(shell(s), KEY, async () => {}, 60_000, 5)).toBe(true);
    expect(s.key).toBe(KEY);
    expect(s.verbs).toEqual(['set', 'set']);
  });

  it('returns false, never throws, when the app never answers (#575 review)', async () => {
    const s = new FakeKeySocket();
    s.drop = 1_000;
    let slept = 0;
    expect(await handOverApiKey(shell(s), KEY, async () => { slept++; }, 0, 5)).toBe(false);
    expect(slept).toBeLessThanOrEqual(1);
  });

  it('throws when the app has a key it can\'t hand over now, so a flash doesn\'t lose it (#575 review)', async () => {
    const down = new FakeKeySocket(KEY);
    down.unreadable = true;
    await expect(readApiKey(shell(down))).rejects.toThrow(/can't read it right now/);
    const mute = new FakeKeySocket(KEY);
    mute.drop = 1;
    await expect(readApiKey(shell(mute), 5)).rejects.toThrow(/didn't answer/);
  });

  it('stops, rather than carry nothing, when a socket the caller saw listen is gone (PR 603 review)', async () => {
    const gone = new FakeKeySocket(KEY, false);
    await expect(readApiKey(shell(gone), 5, { socket: 'required' })).rejects.toThrow(/socket closed/);
    expect(await readApiKey(shell(gone), 5)).toBeUndefined();
  });

  it('tells an app that listens on the key socket from one older than #574 (Kiln\'s keep step, #580)', async () => {
    expect(await apiKeySocketUp(shell(new FakeKeySocket()))).toBe(true);
    expect(await apiKeySocketUp(shell(new FakeKeySocket(KEY, false)))).toBe(false);
  });

  it('fingerprints a key as the app logs it', async () => {
    // NoiseKeys.fingerprint: SHA-256's first two bytes, in hex
    expect(await apiKeyFingerprint(KEY)).toMatch(/^[0-9a-f]{4}$/);
    expect(await apiKeyFingerprint(KEY)).not.toBe(await apiKeyFingerprint(btoa('x'.repeat(32))));
  });
});

describe('the Home Assistant sign-in across a signing-key switch (#584)', () => {
  // made up: never a real key or token
  const KEY = btoa(String.fromCharCode(...Array.from({ length: 32 }, (_, i) => i + 1)));
  const TOKEN = btoa('made-up-refresh-token-0123456789abcdef');
  const shell = (s: FakeKeySocket, ran: string[] = []): PanelShell => ({
    async run(cmd) { ran.push(cmd); return s.shell(cmd) ?? { out: '', code: 0 }; },
    async push() {},
    openStream: (svc) => s.open(svc),
  });

  it('asks what the app carries, without a secret in the answer', async () => {
    expect(await handoverCarries(shell(new FakeKeySocket(KEY)))).toEqual({ apiKey: true, signIn: true });
    const keyOnly = new FakeKeySocket(KEY);
    keyOnly.keyOnly = true;
    expect(await handoverCarries(shell(keyOnly))).toEqual({ apiKey: true, signIn: false });
    expect(await handoverCarries(shell(new FakeKeySocket(KEY, false)))).toEqual({ apiKey: false, signIn: false });
    const mute = new FakeKeySocket(KEY);
    mute.drop = 1;
    expect(await handoverCarries(shell(mute), 5)).toEqual({ apiKey: false, signIn: false });
  });

  it('reads the sign-in and the key from the old app, and hands both to the switched one', async () => {
    const before = new FakeKeySocket(KEY), ran: string[] = [];
    before.signIn = TOKEN;
    const signIn = await readSignIn(shell(before, ran));
    const key = await readApiKey(shell(before, ran));
    expect(signIn).toBe(TOKEN);
    // the switched app: its copied data holds both, sealed with the key Android deleted
    const after = new FakeKeySocket(btoa('o'.repeat(32)));
    after.signIn = btoa('made-up-old-token');
    after.lost = true;
    expect(await handOverApiKey(shell(after, ran), key!, async () => {})).toBe(true);
    expect(await handOverSignIn(shell(after, ran), signIn!, async () => {})).toBe(true);
    expect(after.key).toBe(KEY);
    expect(after.signIn).toBe(TOKEN);
    // only through the socket: never on a command line
    expect(ran.join('\n')).not.toContain(TOKEN);
    expect(ran.join('\n')).not.toContain(KEY);
  });

  it('has no sign-in to carry from an app that isn\'t signed in, and says so for one that can\'t read it', async () => {
    expect(await readSignIn(shell(new FakeKeySocket(KEY)))).toBeUndefined();
    const down = new FakeKeySocket(KEY);
    down.signIn = TOKEN;
    down.unreadable = true;
    await expect(readSignIn(shell(down))).rejects.toThrow(/has a sign-in but can't read it right now/);
    const keyOnly = new FakeKeySocket(KEY);
    keyOnly.keyOnly = true;
    await expect(readSignIn(shell(keyOnly))).rejects.toThrow(/unexpected answer \(refused\)/);
  });

  it('takes no for an answer when the switched app has no sign-in to carry it into', async () => {
    const fresh = new FakeKeySocket();
    fresh.signInHere = false;
    expect(await handOverSignIn(shell(fresh), TOKEN, async () => {})).toBe(false);
    expect(fresh.verbs).toEqual(['set-signin']);
    expect(fresh.signIn).toBeUndefined();
  });

  it('tries again while the app\'s key store is down for a moment, and stops at a final refusal (#608 review)', async () => {
    const s = new FakeKeySocket();
    s.passing = 2;
    expect(await handOverSignIn(shell(s), TOKEN, async () => {}, 60_000, 5)).toBe(true);
    expect(s.verbs).toEqual(['set-signin', 'set-signin', 'set-signin']);
    const inUse = new FakeKeySocket();
    inUse.signIn = btoa('made-up-other');
    expect(await handOverSignIn(shell(inUse), TOKEN, async () => {}, 60_000, 5)).toBe(false);
    expect(inUse.verbs).toEqual(['set-signin']);
    // the key store never comes back: false once the wait is over, never thrown
    const down = new FakeKeySocket();
    down.passing = 1_000;
    expect(await handOverApiKey(shell(down), KEY, async () => {}, 0, 5)).toBe(false);
  });

  it('says the hand-over is done, once, and never throws (#608 panel run)', async () => {
    const s = new FakeKeySocket();
    expect(await handOverDone(shell(s))).toBe(true);
    expect(s.verbs).toEqual(['done']);
    const keyOnly = new FakeKeySocket();
    keyOnly.keyOnly = true;
    expect(await handOverDone(shell(keyOnly))).toBe(false);
    expect(await handOverDone(shell(new FakeKeySocket(undefined, false)))).toBe(false);
    const mute = new FakeKeySocket();
    mute.drop = 1;
    expect(await handOverDone(shell(mute), 5)).toBe(false);
  });

  it('fingerprints a sign-in as the app logs it', async () => {
    expect(await apiKeyFingerprint(TOKEN)).toMatch(/^[0-9a-f]{4}$/);
  });
});

describe('Wi-Fi over the app\'s Improv socket', () => {
  it('says not joined, never throws, when the socket refuses the connection', async () => {
    const p: PanelShell = {
      async run() { return { out: '1\n', code: 0 }; },
      async push() {},
      openStream: async () => { throw new Error('connection refused'); },
    };
    expect(await sendWifi(p, 'Home Net', 'not-a-real-password', async () => {}, 0)).toBe(false);
  });
});

describe('applySettings', () => {
  /** A device that records what runs, answering nothing. */
  const device = () => {
    const cmds: string[] = [];
    return { cmds, p: { run: async (cmd: string) => { cmds.push(cmd); return { out: '', code: 0 }; }, push: async () => {} } as PanelShell };
  };
  const APP = { package: 'dev.example.app', activity: 'dev.example.app/.Main' };

  it('sets the time zone, language and clock, then starts the app with the language: nothing installed', async () => {
    const { cmds, p } = device();
    await applySettings(new Steps(p), { locale: 'en-GB', timezone: 'Europe/London', clock24: true }, APP);
    expect(cmds).toEqual([
      'settings put global auto_time_zone 0', 'service call alarm 3 s16 \'Europe/London\'', 'getprop persist.sys.timezone',
      'settings put system system_locales \'en-GB\'', 'settings put system time_12_24 24', 'am start -n dev.example.app/.Main --es set_locale \'en-GB\'',
    ]);
  });

  it('sets the clock from this computer\'s only when the device\'s is more than a minute off', async () => {
    const at = (secs: string) => {
      const cmds: string[] = [];
      return { cmds, p: { run: async (cmd: string) => { cmds.push(cmd); return { out: cmd === 'date +%s' ? secs : '', code: 0 }; }, push: async () => {} } as PanelShell };
    };
    const now = 1_795_000_000_000;
    const off = at('8000\n'); // 1970: never reached a time server
    await applySettings(new Steps(off.p), { now }, APP);
    expect(off.cmds.slice(0, 3)).toEqual(['date +%s', `service call alarm 2 i64 ${now}`, 'date']);
    const near = at(`${now / 1000 + 20}\n`);
    await applySettings(new Steps(near.p), { now }, APP);
    expect(near.cmds).toEqual(['date +%s', 'am start -n dev.example.app/.Main']);
    await expect(applySettings(new Steps(at('').p), { now: 1.5 }, APP)).rejects.toThrow(/bad time/);
  });

  it.each(['refused', 'rejected'])('reports a %s time zone request and applies the remaining preferences', async mode => {
    const panel = new Shell(cmd => {
      if (!cmd.startsWith('setprop ')) return { code: 0, out: '' };
      if (mode === 'rejected') throw new Error('command rejected');
      return { code: 1, out: 'permission denied' };
    });
    const details: string[] = [];
    const steps = new Steps(panel, (_, detail) => { if (detail) details.push(detail); });
    await applySettings(steps, { timezone: 'Europe/London', useTimeZoneAgent: true, clock24: false, locale: 'en-GB' }, APP);
    expect(details.some(d => d.includes('Could not save the time zone'))).toBe(true);
    expect(panel.cmds).toContain('settings put system time_12_24 12');
    expect(panel.cmds.at(-1)).toBe("am start -n dev.example.app/.Main --es set_locale 'en-GB'");
  });

  it('leaves what wasn\'t picked as it is, and refuses a value that isn\'t a time zone or a language before running anything', async () => {
    const { cmds, p } = device();
    await applySettings(new Steps(p), { clock24: false }, APP);
    expect(cmds).toEqual(['settings put system time_12_24 12', 'am start -n dev.example.app/.Main']);
    const bad = device();
    await expect(applySettings(new Steps(bad.p), { timezone: 'x; reboot', clock24: true }, APP)).rejects.toThrow(/bad time zone/);
    await expect(applySettings(new Steps(bad.p), { locale: 'en_GB; reboot', clock24: true }, APP)).rejects.toThrow(/bad locale/);
    const prop = device();
    await applySettings(new Steps(prop.p), { timezone: 'America/Los_Angeles', useTimeZoneAgent: true }, APP);
    expect(prop.cmds).toContain("setprop persist.glassworks.timezone 'America/Los_Angeles'");
    expect(bad.cmds).toEqual([]);
  });
});

describe('otherLaunchers', () => {
  // as Android 11 prints them (read on a Wall Display XL): details lines around `pkg/.Cls`
  const item = (c: string, i: number) => `  Activity #${i}:\n    priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=true\n    ${c}`;
  const list = (...c: string[]) => `${c.length} activities found:\n${c.map(item).join('\n')}\n`;
  const device = (over: Record<string, string> = {}) => new Shell((c) => {
    const key = c.startsWith('pm list') ? 'own' : c.includes('query-activities') ? 'homes' : c.includes('query-receivers') ? 'boots' : 'overlays';
    return { code: 0, out: { own: 'package:sh.edm.s1kiosk\n', homes: list('sh.edm.s1kiosk/.Launcher', 'com.android.settings/.FallbackHome'), boots: list('sh.edm.s1kiosk/.BootReceiver'), overlays: 'sh.edm.s1kiosk\n', ...over }[key]! };
  });

  it('finds none on a panel with only our app and the system\'s', async () => {
    const s = device();
    expect(await otherLaunchers(new Steps(s), S1)).toEqual([]);
    expect(s.cmds.every((c) => /^(pm list packages|cmd package query-|cmd appops query-op) ?/.test(c))).toBe(true);
  });

  it('names an installed home screen, and an app that starts at boot and draws over others, and changes neither', async () => {
    const s = device({
      own: ['sh.edm.s1kiosk', 'com.example.home', 'com.example.kiosk', 'com.example.alarm', 'com.example.bubble', 'com.vendor.launcher'].map((p) => `package:${p}`).join('\r\n'),
      homes: list('com.example.home/.Home', 'com.vendor.launcher/com.vendor.launcher.Main$Home', 'com.android.settings/.FallbackHome'),
      boots: list('com.example.kiosk/.Boot', 'com.example.alarm/.Boot', 'android/com.android.server.BootReceiver'),
      overlays: 'com.example.kiosk\r\ncom.example.bubble\r\n',
    });
    const details: string[] = [];
    expect(await otherLaunchers(new Steps(s, (_, d) => { if (d) details.push(d); }), S1, ['com.vendor.launcher'])).toEqual(['com.example.home', 'com.example.kiosk']);
    expect(details).toEqual(['home screen: com.example.home (left as it is)', 'starts at boot: com.example.kiosk (left as it is)']);
    expect(s.cmds.some((c) => /disable|uninstall|force-stop/.test(c))).toBe(false);
  });

  it('says nothing when Android doesn\'t know a command', async () => {
    expect(await otherLaunchers(new Steps(new Shell(() => ({ out: 'Unknown command: query-op', code: 255 }))), S1)).toEqual([]);
  });
});

describe('wifiSsid', () => {
  const on = (out: string) => ({ run: async () => ({ out, code: 0 }), push: async () => {} });
  it('reads the network from mWifiInfo, quoted (Android 10+) or not (Android 6), and nothing when there is none', async () => {
    expect(await wifiSsid(on('mWifiInfo SSID: "Home Net", BSSID: 02:00:00:00:00:01, MAC: …'))).toEqual({ ssid: 'Home Net' });
    expect(await wifiSsid(on('mWifiInfo SSID: Home Net, BSSID: 02:00:00:00:00:01, Supplicant state: COMPLETED'))).toEqual({ ssid: 'Home Net' });
    expect(await wifiSsid(on('mWifiInfo SSID: <unknown ssid>, BSSID: <none>, Supplicant state: DISCONNECTED'))).toEqual({});
    expect(await wifiSsid(on('Wi-Fi is disabled'))).toEqual({});
    // as printed: spaces at its ends, and a comma in an unquoted name
    expect(await wifiSsid(on('mWifiInfo SSID: " Home Net ", BSSID: 02:00:00:00:00:01'))).toEqual({ ssid: ' Home Net ' });
    expect(await wifiSsid(on('mWifiInfo SSID: Home, Net, BSSID: 02:00:00:00:00:01, Supplicant state: COMPLETED'))).toEqual({ ssid: 'Home, Net' });
  });
});

describe('compileInBackground', () => {
  const APK = new Uint8Array([1, 2, 3]);
  const on = (sdk: string, code = 0) => new Shell((c) => (c.startsWith('getprop') ? { out: `${sdk}\n`, code: 0 } : { out: '', code }));

  it('starts one detached job that writes the baseline profile, then compiles from it', async () => {
    const s = on('29');
    await compileInBackground(new Steps(s), S1, APK);
    expect(s.cmds).toHaveLength(2);
    const job = s.cmds[1]!;
    expect(job).toMatch(/^nohup sh -c '.*' <\/dev\/null >\/dev\/null 2>&1 & echo "\$! \$\(cat \/proc\/uptime\)"$/); // the shell returns at once, and nothing holds adb's stream
    const at = (x: string) => { expect(job).toContain(x); return job.indexOf(x); };
    expect(at('INSTALL_PROFILE -n sh.edm.s1kiosk/')).toBeLessThan(at('cmd package compile -m speed-profile -f sh.edm.s1kiosk'));
    expect(at('MemAvailable')).toBeLessThan(at('INSTALL_PROFILE'));
  });

  it('names what the APK is built for, and a job started again keeps it', async () => {
    const first = await compileInBackground(new Steps(on('29')), S1, fakeApk('sh.edm.s1kiosk', { libs: { 'armeabi-v7a': { 'libx.so': APK } } }));
    expect(first).toMatchObject({ sdk: 29, isa: 'arm' });
    const again = await compileInBackground(new Steps(on('29')), S1, first!);
    expect(again).toMatchObject({ sdk: 29, isa: 'arm' });
    expect(again!.want).toBe(first!.want);
    expect(await compileInBackground(new Steps(on('29')), S1, APK)).not.toHaveProperty('isa');
  });

  it('leaves Android 6, which compiles at install, and a device that names no version alone', async () => {
    for (const sdk of ['23', '']) {
      const s = on(sdk);
      await compileInBackground(new Steps(s), S1, APK);
      expect(s.cmds).toEqual(['getprop ro.build.version.sdk']);
    }
  });

  it('never fails an install', async () => {
    const details: string[] = [];
    await compileInBackground(new Steps(on('30', 127), (_s, d) => { if (d) details.push(d); }), S1, APK);
    expect(details).toEqual(['not started (exit 127)']);
  });

  it('nor when the cable goes, or the device stops answering, at either command', async () => {
    for (const at of ['getprop', 'nohup']) for (const how of ['gone', 'silent']) {
      const p = { push: async () => {}, run: async (cmd: string, signal?: AbortSignal) => {
        if (!cmd.startsWith(at)) return { out: '30\n', code: 0 };
        if (how === 'gone') throw new Error('the device was disconnected');
        return new Promise<never>((_, no) => { signal?.addEventListener('abort', () => { no(signal.reason as Error); }); });
      } };
      const started = compileInBackground(new Steps(p), S1, APK, () => AbortSignal.timeout(20));
      expect(await Promise.race([started, new Promise((r) => { setTimeout(r, 1000, 'still waiting'); })]), `${how} at ${at}`).toBeUndefined();
    }
  });
});

/** Every frame whose install puts the app on an Android that compiles nothing at install. */
describe('a new install', () => {
  const frames = fileURLToPath(new URL('../../../../frames/', import.meta.url));
  const ATONCE = ['lululemon-mirror']; // Android 6
  const installers = readdirSync(frames).flatMap((id) => ['provision.ts', 'recipe.ts']
    .map((f) => join(frames, id, 'installer/src', f)).filter((f) => existsSync(f))
    .map((f) => ({ id, src: readFileSync(f, 'utf8') })))
    .filter(({ src }) => /\.(?:tryInstall|install|installOrKeep)\('(?:glassworks|mirror-app)/.test(src));

  it('compiles the app in the background on every frame but Android 6\'s', () => {
    expect(installers.length).toBeGreaterThanOrEqual(8);
    expect(installers.filter(({ src }) => !src.includes('await compileInBackground(')).map((i) => i.id)).toEqual(ATONCE);
    // and tells Done of it, which looks at what came of the job (issue 4769)
    expect(installers.filter(({ src }) => !/const fastStart = await compileInBackground\(\w+, [\w.]+, \w+\.\w+\);/.test(src) || !src.includes('...(fastStart ? { fastStart } : {})')).map((i) => i.id)).toEqual(ATONCE);
  });
});

describe('the key an installed app was signed with', () => {
  const APP = { package: 'dev.example.app', activity: 'dev.example.app/.Main' };
  const cert = new Uint8Array([1, 2, 3]);
  // java.util.Arrays.hashCode of {1, 2, 3}: ((31 + 1) * 31 + 2) * 31 + 3 = 30817
  const mine = (30817).toString(16);
  const dump = (line: string) => `Packages:\n  Package [dev.example.app] (5a1b2c):\n    versionCode=5\n    ${line}\n\nHidden system packages:\n  Package [dev.example.app] (77):\n    signatures=PackageSignatures{9 [dead]}\n`;
  const ask = (line: string, apk = signedBy(fakeApk(APP.package), cert)) => sameSigner({ run: async () => ({ out: dump(line), code: 0 }), push: async () => {} }, APP, apk);

  it('is compared as Android 8.1 prints it: the hash of the certificate', async () => {
    expect(await ask(`signatures=PackageSignatures{8f2a1c0 [${mine}]}`)).toBe(true);
    expect(await ask('signatures=PackageSignatures{8f2a1c0 [b4addb29]}')).toBe(false);
  });
  it('and as Android 9 and later print it, with an APK that names its key in a v3 block', async () => {
    const v3 = signedBy(fakeApk(APP.package), cert, 0xf05368c0);
    expect(await ask(`signatures=PackageSignatures{8f2a1c0 version:3, signatures:[${mine}], past signatures:[]}`, v3)).toBe(true);
    expect(await ask('signatures=PackageSignatures{8f2a1c0 version:3, signatures:[b4addb29], past signatures:[]}', v3)).toBe(false);
  });
  it('has a negative hash as Java prints it', async () => {
    // bytes of -1, as Java has them
    let h = 1;
    for (let i = 0; i < 8; i++) h = (Math.imul(31, h) - 1) | 0;
    expect(h).toBeLessThan(0);
    expect(await ask(`signatures=PackageSignatures{1 [${(h >>> 0).toString(16)}]}`, signedBy(fakeApk(APP.package), new Uint8Array(8).fill(255)))).toBe(true);
  });
  it('is unknown when either side doesn\'t say, or names several', async () => {
    const two = signedBy(fakeApk(APP.package), [cert, new Uint8Array([4, 5])]);
    expect(apkCertificates(two)).toHaveLength(2);
    expect(await ask(`signatures=PackageSignatures{1 [${mine}]}`, two)).toBeUndefined();
    expect(await ask(`signatures=PackageSignatures{1 [${mine}]}`, signedBy(fakeApk(APP.package), [cert, cert]))).toBe(true); // the same one twice
    expect(await ask('')).toBeUndefined();
    expect(await ask('signatures=PackageSignatures{1 []}')).toBeUndefined();
    expect(await ask(`signatures=PackageSignatures{1 [${mine}`)).toBeUndefined(); // cut off: the end of the hash may be missing
    expect(await ask(`signatures=PackageSignatures{1 [${mine}, dead]}`)).toBeUndefined();
    expect(await ask(`signatures=PackageSignatures{1 [${mine}]}`, fakeApk(APP.package))).toBeUndefined();
  });
  it('is read from a real signed APK as apksigner reads it', async () => {
    const apk = new Uint8Array(readFileSync(new URL('../../../../tools/mirror/stock-probe-app/prebuilt/stock-probe.apk', import.meta.url)));
    const [only, ...more] = apkCertificates(apk);
    expect(more).toEqual([]);
    expect(createHash('sha256').update(only!).digest('hex')).toBe('2f9f08368a2188f7e54ddd45a0ef8c486993ab0816c3e45b8a54ea13710a1f17');
  });
});

describe('installing over the app that is there', () => {
  const APP = { package: 'dev.example.app', activity: 'dev.example.app/.Main' };
  const cert = new Uint8Array([1, 2, 3]);
  const apk = signedBy(fakeApk(APP.package), cert);
  const put = (p: PanelShell, log: string[] = []) => new Steps(p, (_, d) => { if (d) log.push(d); }).installOrKeep('glassworks', apk, true, APP, { the: 'the tablet' });
  const shell = (answer: string, there = true): PanelShell => ({
    push: async () => {},
    run: async (cmd) => appIsOn(cmd, APP.package) ?? ({ out: cmd.startsWith('pm install') ? answer : cmd.startsWith('dumpsys') && there ? 'Packages:\n  Package [dev.example.app] (1):\n    versionCode=5\n    versionName=1.2.3\n' : '', code: 0 }),
  });

  it.each([['off', ['pm enable']], ['missing', ['pm install-existing']]] as const)('an app that is %s for the main user is turned on, whether it was kept or installed', async (state, writes) => {
    for (const installs of [false, true]) {
      const p = withNewer(shell('Success\n'), APP.package, { state, installs });
      expect(await put(p)).toBe(installs ? undefined : '9.9.9');
      expect(p.cmds.filter((c) => /^pm (?!list|install -r)/.test(c))).toEqual(writes.map((w) => `${w} --user 0 ${APP.package}`));
      expect(p.cmds.at(-1)).toBe(`pm list packages -e --user 0 ${APP.package}`); // read back
    }
  });
  it.each(['off', 'missing'] as const)('an app that stays %s: it stops, and says what to do first', async (state) => {
    await expect(put(withNewer(shell(''), APP.package, { state, stuck: true }))).rejects.toThrow(/^Restart the tablet, then try again\. Android keeps Glassworks turned off .*before changing any of the tablet's own apps/);
  });
  it.each([['no exit code', { out: '', code: -1 }], ['an error', { out: 'Error: closed\n', code: 1 }]])('never takes %s for a yes, before turning it on or after', async (_, answer) => {
    for (const n of [1, 3]) {
      const p = withNewer(shell(''), APP.package, { state: 'off' }), run = p.run;
      let reads = 0;
      p.run = async (cmd) => (cmd.startsWith('pm list packages') && ++reads >= n ? answer : run(cmd));
      await expect(put(p)).rejects.toThrow(/^Check the cable, then try again\. Kiln couldn't tell whether Glassworks is turned on/);
    }
  });

  it('keeps a newer one with the same key, and only reads after the refusal', async () => {
    const p = withNewer(shell(''), APP.package, { signature: '7861' }), log: string[] = [];
    expect(await put(p, log)).toBe('9.9.9');
    expect(log).toEqual(['Glassworks 9.9.9 is already there, newer than this one: kept']);
    expect(p.cmds.slice(1).filter((c) => !/^(rm -f \/data\/local\/tmp\/glassworks\.apk|dumpsys package \S+|pm list packages -e --user 0 \S+)$/.test(c))).toEqual([]);
  });
  it('keeps one whose key it can\'t compare, and the log says so', async () => {
    const log: string[] = [];
    expect(await put(withNewer(shell(''), APP.package), log)).toBe('9.9.9');
    expect(log.join()).toMatch(/could not be compared/);
  });
  it('stops at a newer one with another key: kept, it could never be updated', async () => {
    await expect(put(withNewer(shell(''), APP.package, { signature: 'b4addb29' }))).rejects.toBeInstanceOf(OtherKey);
  });
  it('stops when the connection ends before it knows the key: that isn\'t a key that can\'t be compared', async () => {
    const p = withNewer(shell(''), APP.package, { signature: 'b4addb29' }), run = p.run;
    let dumps = 0;
    p.run = async (cmd) => (cmd.startsWith('dumpsys') && ++dumps === 2 ? { out: '', code: -1 } : run(cmd));
    await expect(put(p)).rejects.toThrow(/^Check the cable, then try again\. The connection ended before Kiln could tell whether the newer Glassworks can stay/);
  });
  it('stops when it can\'t read which one is there', async () => {
    await expect(put(shell('Failure [INSTALL_FAILED_VERSION_DOWNGRADE]', false))).rejects.toThrow(/^Reconnect the device/);
  });
  it.each([
    ['Failure [INSTALL_FAILED_INSUFFICIENT_STORAGE]', true, /^Free up space on the tablet.*Glassworks 1\.2\.3 and its settings are still there/],
    ['Failure [INSTALL_FAILED_INSUFFICIENT_STORAGE]', false, /^Free up space on the tablet[^]*INSUFFICIENT_STORAGE\]\)\.$/],
    ['Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]', true, /^Install the build Glassworks 1\.2\.3 came from/],
    ['Failure [INSTALL_FAILED_DEXOPT]', true, /^Try again\. Android couldn't update Glassworks .*still there/],
    ['Failure [INSTALL_FAILED_DEXOPT]', false, /^Try again\. Android couldn't install Glassworks \(Failure \[INSTALL_FAILED_DEXOPT\]\)\.$/],
  ])('%s, an app there: %s', async (out, there, text) => { await expect(put(shell(out, there))).rejects.toThrow(text); });
  it('says to free up space when the copy already fails for it', async () => {
    await expect(put({ ...shell(''), push: async () => { throw new Error('write: No space left on device'); } })).rejects.toThrow(/^Free up space/);
  });
  it('a connection that ends during the install is no refusal: nobody knows whether the app is on', async () => {
    const asked: string[] = [];
    const ends = (out: string): PanelShell => ({ push: async () => {}, run: async (cmd) => { asked.push(cmd); return cmd.startsWith('pm install') ? { out, code: -1 } : out && appIsOn(cmd, APP.package) || { out: '', code: -1 }; } });
    await expect(put(ends(''))).rejects.toThrow(/^Check the cable, then try again\. The connection ended during the install, so Kiln couldn't tell whether the app is on the device\.$/);
    expect(asked.map((c) => c.split(' ')[0])).toEqual(['pm', 'rm']);
    expect(await put(ends('Success\n'))).toBeUndefined(); // Android had said it by then
  });
  it('a clean install answers nothing', async () => { expect(await put(shell('Success\n'))).toBeUndefined(); });
});

describe('an APK copy that fails', () => {
  it('says why, not that the clean-up failed too, and leaves no half copy behind', async () => {
    const calls: string[] = [];
    const p = { push: async () => { throw new Error('No space left on device'); }, run: async (c: string) => { calls.push(c); return { out: '', code: 0 }; } };
    await expect(new Steps(p).tryInstall('x', new Uint8Array(1), false)).rejects.toThrow(/No space left/);
    expect(calls).toEqual(['rm -f /data/local/tmp/x.apk']);
    const gone = { push: async () => { throw new Error('the cable came out'); }, run: async () => { throw new Error('closed'); } };
    await expect(new Steps(gone).tryInstall('x', new Uint8Array(1), false)).rejects.toThrow('the cable came out');
  });
});
