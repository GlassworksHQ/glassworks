import type { PanelShell } from '@glassworks/adb';
// A tiny stand-in APK: a zip with only an AndroidManifest.xml in binary XML, naming `pkg`. Enough for
// apkPackage, the tests and Kiln's demos. Nothing in it would install.

/** An element under <manifest>, after <uses-sdk>; its attributes are android: ones. A boolean is
 * TYPE_INT_BOOLEAN, `{ ref }` a resource reference (@bool/…), a string TYPE_STRING. A key `#0x0101…`
 * is an attribute whose name string the build stripped: an empty name, only its resource id. */
export interface FakeEl { el: string; attrs?: Record<string, string | boolean | { ref: number }>; children?: FakeEl[] }

/** An intent filter with these actions and categories (short names: MAIN, HOME, DEFAULT, LAUNCHER). */
export function filter(actions: string[], categories: string[]): FakeEl {
  const full = (kind: string, n: string) => (n.includes('.') ? n : `android.intent.${kind}.${n}`);
  return { el: 'intent-filter', children: [
    ...actions.map((a) => ({ el: 'action', attrs: { name: full('action', a) } })),
    ...categories.map((c) => ({ el: 'category', attrs: { name: full('category', c) } })),
  ] };
}

/** <application> with one <activity>, `name`, its filters, and android:enabled when given. */
export function app(activity: FakeEl, appAttrs: FakeEl['attrs'] = {}): FakeEl[] {
  return [{ el: 'application', attrs: appAttrs, children: [activity] }];
}

/** A home screen Android 6 opens: MAIN, HOME and DEFAULT in one filter (am start's MATCH_DEFAULT_ONLY). */
export const HOME_ACTIVITY = (attrs: FakeEl['attrs'] = {}): FakeEl =>
  ({ el: 'activity', attrs: { name: '.MainActivity', ...attrs }, children: [filter(['MAIN'], ['HOME', 'DEFAULT'])] });

/** `shadow`: an unqualified minSdkVersion before the real one; `minSdkKind`: its value type (0x10, int, by default). */
interface AxmlOptions {
  minSdk?: number; versionCode?: number; stripNames?: boolean; shadow?: number; minSdkKind?: number; minSdkRaw?: '23';
  /**
   * The rest of the manifest: on (the default), an activity with MAIN, HOME and DEFAULT; off, the same
   * with android:enabled="false"; none, no <application>; or the elements themselves.
   */
  home?: 'on' | 'off' | 'none' | FakeEl[];
}

function axml(pkg: string, utf8: boolean, o: AxmlOptions = {}): Uint8Array {
  const { minSdk, stripNames = false } = o;
  // strings: 0 manifest, 1 package, 2 pkg, 3 uses-sdk, 4 minSdkVersion (left empty, as some builds do, with
  // stripNames), 5 the android namespace, 6 a second, unqualified "minSdkVersion" (no resource id), 7 "23" (a
  // raw string for minSdkRaw, which can disagree with the typed value); then the tree's own strings
  const strs = ['manifest', 'package', pkg, 'uses-sdk', stripNames ? '' : 'minSdkVersion', 'http://schemas.android.com/apk/res/android', 'minSdkVersion', '23'];
  const idx = (str: string) => { const i = strs.indexOf(str, 8); if (i >= 0) return i; strs.push(str); return strs.length - 1; };
  // resource ids by string index: minSdkVersion's, then a stripped attribute's (its own empty string each)
  const ids = new Map<number, number>([[4, 0x0101020c]]);
  const stripped = new Map<string, number>();
  const attrIdx = (k: string) => {
    if (!k.startsWith('#')) return idx(k);
    if (!stripped.has(k)) { strs.push(''); stripped.set(k, strs.length - 1); ids.set(strs.length - 1, Number(k.slice(1))); }
    return stripped.get(k)!;
  };
  const home = o.home ?? 'on';
  const tree: FakeEl[] = home === 'none' ? [] : home === 'on' ? app(HOME_ACTIVITY()) : home === 'off' ? app(HOME_ACTIVITY({ enabled: false })) : home;
  const intern = (e: FakeEl) => { idx(e.el); for (const [k, val] of Object.entries(e.attrs ?? {})) { attrIdx(k); if (typeof val === 'string') idx(val); } e.children?.forEach(intern); };
  tree.forEach(intern);
  const version = o.versionCode === undefined ? [] : [{ ns: 5, attr: attrIdx('#0x0101021b'), kind: 0x10, data: o.versionCode }];

  const enc = new TextEncoder();
  const bodies = strs.map((str) => {
    if (utf8) { const b = enc.encode(str); return Uint8Array.of(str.length, b.length, ...b, 0); }
    const out = new Uint8Array(2 + str.length * 2 + 2);
    const dv = new DataView(out.buffer);
    dv.setUint16(0, str.length, true);
    for (let i = 0; i < str.length; i++) dv.setUint16(2 + i * 2, str.charCodeAt(i), true);
    return out;
  });
  const data = new Uint8Array(Math.ceil(bodies.reduce((n, b) => n + b.length, 0) / 4) * 4);
  const offsets: number[] = [];
  bodies.reduce((at, b) => { offsets.push(at); data.set(b, at); return at + b.length; }, 0);
  const poolHdr = 28, poolSize = poolHdr + strs.length * 4 + data.length;
  const chunks: Uint8Array[] = [];
  const chunk = (size: number, fill: (v: DataView, x: Uint8Array) => void) => { const x = new Uint8Array(size); fill(new DataView(x.buffer), x); chunks.push(x); };
  chunk(poolSize, (v, x) => {
    v.setUint16(0, 0x0001, true); v.setUint16(2, poolHdr, true); v.setUint32(4, poolSize, true);
    v.setUint32(8, strs.length, true); v.setUint32(12, 0, true); v.setUint32(16, utf8 ? 0x100 : 0, true);
    v.setUint32(20, poolHdr + strs.length * 4, true); v.setUint32(24, 0, true);
    offsets.forEach((off, i) => v.setUint32(poolHdr + i * 4, off, true));
    x.set(data, poolHdr + strs.length * 4);
  });
  // the resource map: one id per string up to the last one with an id (0 for the others)
  const mapSize = 8 + (Math.max(...ids.keys()) + 1) * 4;
  chunk(mapSize, (v) => { v.setUint16(0, 0x0180, true); v.setUint16(2, 8, true); v.setUint32(4, mapSize, true); for (const [i, id] of ids) v.setUint32(8 + i * 4, id, true); });
  const NONE = 0xffffffff;
  type Attr = { ns: number; attr: number; kind: number; data: number; raw?: number };
  const element = (name: number, attrs: Attr[]) => chunk(36 + 20 * attrs.length, (v, x) => {
    v.setUint16(0, 0x0102, true); v.setUint16(2, 16, true); v.setUint32(4, 36 + 20 * attrs.length, true);
    v.setUint32(8, 1, true); v.setUint32(12, NONE, true);
    v.setUint32(16, NONE, true); v.setUint32(20, name, true); v.setUint16(24, 20, true); v.setUint16(26, 20, true); v.setUint16(28, attrs.length, true);
    attrs.forEach(({ ns, attr, kind, data: d, raw }, i) => {
      const a = 36 + i * 20;
      v.setUint32(a, ns, true); v.setUint32(a + 4, attr, true); v.setUint32(a + 8, raw ?? (kind === 0x03 ? d : NONE), true);
      v.setUint16(a + 12, 8, true); x[a + 15] = kind; v.setUint32(a + 16, d, true);
    });
  });
  const end = (name: number) => chunk(24, (v) => {
    v.setUint16(0, 0x0103, true); v.setUint16(2, 16, true); v.setUint32(4, 24, true);
    v.setUint32(8, 1, true); v.setUint32(12, NONE, true); v.setUint32(16, NONE, true); v.setUint32(20, name, true);
  });
  const write = (e: FakeEl) => {
    element(idx(e.el), Object.entries(e.attrs ?? {}).map(([k, val]): Attr => {
      if (typeof val === 'string') return { ns: 5, attr: attrIdx(k), kind: 0x03, data: idx(val) };
      if (typeof val === 'boolean') return { ns: 5, attr: attrIdx(k), kind: 0x12, data: val ? NONE : 0 };
      return { ns: 5, attr: attrIdx(k), kind: 0x01, data: val.ref };
    }));
    e.children?.forEach(write);
    end(idx(e.el));
  };
  element(0, [...version, { ns: NONE, attr: 1, kind: 0x03, data: 2 }]);
  if (minSdk !== undefined) {
    element(3, [
      ...(o.shadow !== undefined ? [{ ns: NONE, attr: 6, kind: 0x10, data: o.shadow }] : []),
      { ns: 5, attr: 4, kind: o.minSdkKind ?? 0x10, data: minSdk, ...(o.minSdkRaw ? { raw: 7 } : {}) },
    ]);
    end(3);
  }
  tree.forEach(write);

  const total = 8 + chunks.reduce((n, c) => n + c.length, 0);
  const x = new Uint8Array(total);
  const v = new DataView(x.buffer);
  v.setUint16(0, 0x0003, true); v.setUint16(2, 8, true); v.setUint32(4, total, true);
  chunks.reduce((at, c) => { x.set(c, at); return at + c.length; }, 8);
  return x;
}

/** A zip of stored (uncompressed) files. */
export function zip(files: [string, Uint8Array][]): Uint8Array {
  const te = new TextEncoder();
  const locals: Uint8Array[] = [], centrals: Uint8Array[] = [];
  let off = 0;
  for (const [name, body] of files) {
    const n = te.encode(name);
    const local = new Uint8Array(30 + n.length + body.length), central = new Uint8Array(46 + n.length);
    const lv = new DataView(local.buffer), cv = new DataView(central.buffer);
    lv.setUint32(0, 0x04034b50, true); lv.setUint16(4, 20, true); lv.setUint32(18, body.length, true); lv.setUint32(22, body.length, true); lv.setUint16(26, n.length, true);
    local.set(n, 30); local.set(body, 30 + n.length);
    cv.setUint32(0, 0x02014b50, true); cv.setUint16(4, 20, true); cv.setUint16(6, 20, true); cv.setUint32(20, body.length, true); cv.setUint32(24, body.length, true);
    cv.setUint16(28, n.length, true); cv.setUint32(42, off, true);
    central.set(n, 46);
    locals.push(local); centrals.push(central);
    off += local.length;
  }
  const cdSize = centrals.reduce((x, c) => x + c.length, 0);
  const end = new Uint8Array(22);
  const ev = new DataView(end.buffer);
  ev.setUint32(0, 0x06054b50, true); ev.setUint16(8, files.length, true); ev.setUint16(10, files.length, true);
  ev.setUint32(12, cdSize, true); ev.setUint32(16, off, true);
  const out = new Uint8Array(off + cdSize + 22);
  let p = 0;
  for (const x of [...locals, ...centrals, end]) { out.set(x, p); p += x.length; }
  return out;
}

/** `libs`: native libraries by ABI, e.g. { 'arm64-v8a': { 'libxul.so': bytes } }. */
/**
 * `minSdk`: a <uses-sdk android:minSdkVersion>; `stripNames`: its attribute named only by resource id;
 * `shadow`: an unqualified minSdkVersion before it (Android ignores it); `minSdkKind`: its value type.
 */
export function fakeApk(pkg = 'sh.edm.s1kiosk', o: { utf8?: boolean; libs?: Record<string, Record<string, Uint8Array>>; extraEntries?: [string, Uint8Array][] } & AxmlOptions = {}): Uint8Array {
  const libs = Object.entries(o.libs ?? {}).flatMap(([abi, fs]) => Object.entries(fs).map(([n, b]): [string, Uint8Array] => [`lib/${abi}/${n}`, b]));
  // extraEntries goes in verbatim, so a test can repeat a name (a zip may list the same path twice)
  return zip([['AndroidManifest.xml', axml(pkg, !!o.utf8, o)], ['classes.dex', new TextEncoder().encode('dex\n035\0')], ...libs, ...(o.extraEntries ?? [])]);
}

/** [apk] with an APK signature block that names [cert] (v2, or v3), or several signers: only what Kiln reads of it, no signature. */
export function signedBy(apk: Uint8Array, cert: Uint8Array | Uint8Array[], id = 0x7109871a): Uint8Array {
  const lp = (...parts: Uint8Array[]) => {
    const n = parts.reduce((x, p) => x + p.length, 0);
    const out = new Uint8Array(4 + n);
    new DataView(out.buffer).setUint32(0, n, true);
    let at = 4;
    for (const p of parts) { out.set(p, at); at += p.length; }
    return out;
  };
  const value = lp(...(Array.isArray(cert) ? cert : [cert]).map((c) => lp(lp(lp(), lp(lp(c))))));
  const size = 12 + value.length + 24;
  const block = new Uint8Array(size + 8);
  const v = new DataView(block.buffer);
  v.setBigUint64(0, BigInt(size), true);
  v.setBigUint64(8, BigInt(4 + value.length), true);
  v.setUint32(16, id, true);
  block.set(value, 20);
  v.setBigUint64(size - 16, BigInt(size), true);
  block.set(new TextEncoder().encode('APK Sig Block 42'), size - 8);
  const end = apk.length - 22;
  const cd = new DataView(apk.buffer, apk.byteOffset).getUint32(end + 16, true);
  const out = new Uint8Array(apk.length + block.length);
  out.set(apk.subarray(0, cd));
  out.set(block, cd);
  out.set(apk.subarray(cd), cd + block.length);
  new DataView(out.buffer).setUint32(end + block.length + 16, cd + block.length, true);
  return out;
}

/**
 * The app's secret hand-over socket (core SecretHandover, `@glassworks_api_key`), simulated for a PanelShell fake:
 * answer `run` with `shell(cmd)` first and `openStream` with `open`. `key` and `signIn` (base64) are what the app
 * holds; `verbs` records the requests' first words only, never a secret.
 */
export class FakeKeySocket {
  verbs: string[] = [];
  /** the next `drop` requests get no reply (a lost answer), though a `set` still stores its value */
  drop = 0;
  /** what a `get` answers for a value it holds: `unreadable` for a key store that is down */
  unreadable = false;
  /** the held key was sealed with a key the app no longer has (its data copied across a switch): a set replaces it */
  keyLost = false;
  /** the same for the held sign-in */
  signInLost = false;
  /** both lost: the app's data copied across a switch */
  set lost(v: boolean) { this.keyLost = v; this.signInLost = v; }
  /** the next `passing` sets get a refusal that may pass (the key store down for a moment) */
  passing = 0;
  /** the app has a sign-in (Home Assistant address and client id) to carry a token into */
  signInHere = true;
  /** an app from #574 (2026-11-18), before #584: it knows only `get` and `set` */
  keyOnly = false;
  signIn?: string;
  constructor(public key?: string, public listening = true) {}
  shell(cmd: string): { out: string; code: number } | undefined {
    return cmd === `grep -c ' @glassworks_api_key$' /proc/net/unix` ? { out: `${this.listening ? 1 : 0}\n`, code: this.listening ? 0 : 1 } : undefined;
  }
  #get(v: string | undefined, lost: boolean, word: string): string {
    return v ? (this.unreadable || lost ? 'unreadable' : `${word} ${v}`) : 'none';
  }
  #set(held: string | undefined, lost: boolean, arg: string | undefined, what: string, put: (v: string) => void): string {
    if (!arg) return 'refused not base64';
    if (this.passing > 0) { this.passing--; return 'refused the key store isn\'t available right now'; }
    if (!held || held === arg || lost) { put(arg); return 'ok'; }
    return `refused a different ${what} is set already`;
  }
  async open(service: string) {
    if (service !== 'localabstract:glassworks_api_key' || !this.listening) throw new Error('connection refused');
    let cb: (b: Uint8Array) => void = () => {};
    return {
      write: async (d: Uint8Array) => {
        const [verb, arg] = new TextDecoder().decode(d).trim().split(' ');
        this.verbs.push(verb!);
        const known = this.keyOnly ? ['get', 'set'] : ['carries', 'get', 'set', 'get-signin', 'set-signin', 'done'];
        const reply = !known.includes(verb!) ? 'refused unknown request'
          : verb === 'carries' ? 'carries api_key signin'
          : verb === 'done' ? 'ok'
          : verb === 'get' ? this.#get(this.key, this.keyLost, 'key')
          : verb === 'set' ? this.#set(this.key, this.keyLost, arg, 'key', (v) => { this.key = v; this.keyLost = false; })
          : verb === 'get-signin' ? this.#get(this.signIn, this.signInLost, 'signin')
          : !this.signInHere ? 'refused no sign-in here to carry it into'
          : this.#set(this.signIn, this.signInLost, arg, 'sign-in', (v) => { this.signIn = v; this.signInLost = false; });
        if (this.drop > 0) { this.drop--; return; }
        queueMicrotask(() => cb(new TextEncoder().encode(`${reply}\n`)));
      },
      onData: (f: (b: Uint8Array) => void) => { cb = f; },
      close: async () => {},
    };
  }
}

/**
 * [p] with a newer app on it: Android refuses the APK that comes, as a downgrade. `signature`: the installed app's key as
 * `dumpsys package` prints it (nothing: it doesn't say). `state`: it is turned off, or not installed for the main user;
 * `stuck`: and stays that way, whatever is asked. `installs`: Android takes the APK after all, and `state` stays as it is. `cmds`: everything that was asked.
 */
export function withNewer<T extends PanelShell>(p: T, pkg: string, o: { signature?: string; version?: string; state?: 'off' | 'missing'; stuck?: boolean; installs?: boolean } = {}): T & { cmds: string[] } {
  const run = p.run.bind(p), cmds: string[] = [];
  let { state } = o;
  return Object.assign(p, {
    cmds,
    run: async (cmd: string, signal?: AbortSignal) => {
      cmds.push(cmd);
      if (cmd.startsWith('pm install ') && !cmd.includes('keyboard') && !o.installs) return { out: 'Failure [INSTALL_FAILED_VERSION_DOWNGRADE: Downgrade detected]\n', code: 1 };
      if (cmd === `pm list packages -e --user 0 ${pkg}`) return { out: state ? '' : `package:${pkg}\n`, code: 0 };
      // a filter matches any package that contains it
      if (cmd === `pm list packages --user 0 ${pkg}`) return { out: state === 'missing' ? `package:${pkg}.other\n` : `package:${pkg}.other\npackage:${pkg}\n`, code: 0 };
      if (cmd === `pm enable --user 0 ${pkg}`) {
        if (state === 'missing' || o.stuck) return { out: 'Exception occurred while executing \'enable\':\n', code: 255 };
        state = undefined;
        return { out: `Package ${pkg} new state: enabled\n`, code: 0 };
      }
      if (cmd === `pm install-existing --user 0 ${pkg}`) {
        if (o.stuck) return { out: 'Failure\n', code: 1 };
        state = undefined;
        return { out: `Package ${pkg} installed for user: 0\n`, code: 0 };
      }
      if (state && (cmd.startsWith('cmd package set-home-activity ') || cmd.startsWith('dpm set-')) && cmd.includes(`${pkg}/`)) return { out: 'Error: Component is disabled or unknown\n', code: 1 };
      if (cmd === `dumpsys package ${pkg}`) {
        const was = (await run(cmd, signal)).out.trimEnd().replaceAll(/^\s*(?:versionName|versionCode|signatures)=.*\n?/gm, '');
        return { out: `${was.includes(`Package [${pkg}]`) ? was : `Packages:\n  Package [${pkg}] (5a1b2c):`}\n    versionCode=99900 minSdk=23 targetSdk=33\n    versionName=${o.version ?? '9.9.9'}\n    signatures=PackageSignatures{8f2a1c0 [${o.signature ?? ''}]}\n`, code: 0 };
      }
      return run(cmd, signal);
    },
  });
}

/** What `pm list packages` says of an app that is installed and turned on for the main user; undefined for any other command. */
export const appIsOn = (cmd: string, pkg: string): { out: string; code: number } | undefined =>
  (cmd === `pm list packages -e --user 0 ${pkg}` ? { out: `package:${pkg}\n`, code: 0 } : undefined);
