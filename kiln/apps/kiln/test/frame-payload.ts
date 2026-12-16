// Boot image vs signed frame bundle: the two ways a frame's runtime files reach a panel. Kiln writes them into the
// boot image's ramdisk (each frame's installer/src/overlay.ts); the frame release signs them into a bundle
// (release.frame.script, a frame-bundle.sh). Each list is written by hand, so a file added to one and not the other
// reaches only half the panels: the NSPanel's radio helper and serial bridge were in the bundle and missing from
// Kiln's boot image (#2443, #2446). These pure checks compare the two lists; frame-updates-contract.test.ts feeds them
// the overlay a recipe really assembles and the bundle script release.yml really runs.
import { dirname, posix, relative, resolve } from 'node:path';
import { FRAME_AGENT_OVERLAY } from '@glassworks/bootpatch';

export interface PayloadFile {
  path: string;
  data: Uint8Array;
}

/** One `--file DEST=SRC[:MODE]` or `--dir DEST=SRC` of a frame-bundle.sh's make-bundle.py call. */
export interface BundleEntry {
  /** Path inside the bundle; a `--dir` ends in `/`. */
  dest: string;
  /** Repo-relative source when the script names a committed path, else undefined (a build output: $OV, $BRIDGE, ...). */
  src?: string;
}

/** Boot image files that are never in a bundle: they load, check or authorize bundles, or set up Magisk. */
export const BOOT_ONLY = new Set<string>([
  FRAME_AGENT_OVERLAY.rc,
  FRAME_AGENT_OVERLAY.loaderSh,
  FRAME_AGENT_OVERLAY.verify,
  FRAME_AGENT_OVERLAY.bundlePub,
  FRAME_AGENT_OVERLAY.bundleKeys,
  FRAME_AGENT_OVERLAY.adbKeys,
  FRAME_AGENT_OVERLAY.magiskBusybox,
]);

/**
 * Bundle files a frame's boot image leaves out on purpose, each with its reason. A frame listed here keeps a boot
 * stamp below its newest release, so the app offers that bundle to every fresh install.
 */
export const BUNDLE_ONLY: Record<string, Record<string, string>> = {
  'aqara-s1-plus': {
    'hotspot-name.apk': 'the setup hotspot name ships in the frame bundle only (tools/radio/glassworks_agent.sh, #197)',
    'sisdk/': "Silicon Labs' zigbeed 8.2.2 runtime: release-built, never in the boot image",
    'bootwriter/': 'boot writer files that give 0.4.3 boot images the frame loader over the air (#139)',
  },
  'sonoff-nspanel-pro-120': {
    'services/modes.sh': 'radio roles (#2661): ships with the release-built radio images until Kiln stages them too',
    'radio/rcp.gbl': 'OpenThread RCP image: release-built (tools/radio/build.sh), not in the boot image yet',
    'radio/router.gbl': 'Zigbee router image: release-built (tools/radio/build.sh), not in the boot image yet',
    'bin/radio-tool': 'radio flasher: release-built (tools/radio/build.sh), not in the boot image yet',
    'bin/otbr-agent': 'OpenThread border router: release-built (tools/radio/build.sh), not in the boot image yet',
    'bin/ot-ctl': 'OpenThread CLI: release-built (tools/radio/build.sh), not in the boot image yet',
  },
};

const SBIN = `${FRAME_AGENT_OVERLAY.sbin}/`;

/** Bundle files whose consumers open them under bin/ (glassworks_radio.sh: $RBUNDLE/bin/glassworks_serial_bridge). */
const IN_BIN = new Set(['glassworks_serial_bridge']);

/**
 * Where a boot image file lives in a bundle, at the path its consumer opens: the loader's services/<slot>.sh,
 * bootanimation.zip, bin/ for the IN_BIN binaries, else the same name at the bundle root.
 */
export function bundlePathsFor(bootPath: string): string[] {
  if (!bootPath.startsWith(SBIN)) return [];
  const name = bootPath.slice(SBIN.length);
  const slot = /^glassworks_([A-Za-z0-9_-]+)\.sh$/.exec(name);
  if (slot) return [`services/${slot[1]}.sh`];
  if (bootPath === FRAME_AGENT_OVERLAY.bootAnimation) return ['bootanimation.zip'];
  return [IN_BIN.has(name) ? `bin/${name}` : name];
}

/** The `--file`/`--dir` entries of a frame-bundle.sh, sources resolved against the script's own simple assignments. */
export function bundleEntries(scriptPath: string, scriptText: string, repo: string): BundleEntry[] {
  const vars = new Map<string, string>([
    ['HERE', dirname(scriptPath)],
    ['REPO', repo],
  ]);
  // NAME="..." whose value is only text and $VAR/${VAR}: no command substitution, no defaults.
  for (const m of scriptText.matchAll(/^([A-Z_][A-Z0-9_]*)="([^"$`]*(?:\$\{?[A-Z_][A-Z0-9_]*\}?[^"$`]*)*)"$/gm)) {
    if (vars.has(m[1]!)) continue;
    const value = expand(m[2]!, vars);
    if (value !== undefined) vars.set(m[1]!, resolve(value));
  }
  // Only the arguments make-bundle.py gets: its call, line by line while each ends in a backslash (a comment line ends
  // the command, as in the shell), plus the arrays the call expands with ${NAME[@]}.
  const lines = scriptText.split('\n');
  const start = lines.findIndex((l) => l.includes('make-bundle.py') && !/^\s*#/.test(l));
  const call: string[] = [];
  for (let k = start; start >= 0 && k < lines.length; k++) {
    const line = lines[k]!;
    if (k > start && /^\s*#/.test(line)) break;
    call.push(line.replace(/(^|\s)#.*$/, '$1'));
    if (!/\\\s*$/.test(line)) break;
  }
  let live = call.join('\n');
  const expanded = new Set([...live.matchAll(/\$\{([A-Za-z_][A-Za-z0-9_]*)\[@\]/g)].map((m) => m[1]!));
  // NAME=(...) and NAME+=(...), any case, plus one-line `for x in a b; do NAME+=(... $x ...); done` appends.
  for (const a of scriptText.matchAll(/^\s*([A-Za-z_][A-Za-z0-9_]*)\+?=\((.*)\)\s*$/gm)) {
    if (expanded.has(a[1]!)) live += `\n${a[2]}`;
  }
  for (const f of scriptText.matchAll(/^\s*for ([A-Za-z_][A-Za-z0-9_]*) in ([^;]+); do ([A-Za-z_][A-Za-z0-9_]*)\+=\((.*)\); done\s*$/gm)) {
    if (!expanded.has(f[3]!)) continue;
    for (const word of f[2]!.trim().split(/\s+/)) {
      live += `\n${f[4]!.replace(/\$\{?([A-Za-z_][A-Za-z0-9_]*)\}?/g, (ref, name: string) => (name === f[1] ? word : ref))}`;
    }
  }
  const out: BundleEntry[] = [];
  for (const m of live.matchAll(/--(file|dir)\s+"([^"=]+)=([^"]+)"/g)) {
    const dir = m[1] === 'dir';
    const raw = dir ? m[3]! : m[3]!.replace(/:0[0-7]{3}$/, '');
    const abs = expand(raw, vars);
    const rel = abs === undefined ? undefined : relative(repo, resolve(abs));
    out.push({ dest: dir ? `${m[2]}/` : m[2]!, src: rel && !rel.startsWith('..') ? rel.split('\\').join(posix.sep) : undefined });
  }
  return out;
}

function expand(text: string, vars: Map<string, string>): string | undefined {
  let unknown = false;
  const out = text.replace(/\$\{?([A-Z_][A-Z0-9_]*)\}?/g, (_, name: string) => {
    const v = vars.get(name);
    if (v === undefined) unknown = true;
    return v ?? '';
  });
  return unknown ? undefined : out;
}

export interface ParityInput {
  id: string;
  /** What Kiln writes into the ramdisk, branding on and every optional asset present. */
  boot: PayloadFile[];
  /** What the frame release signs. */
  bundle: BundleEntry[];
  /** Repo-relative file reader, for comparing a bundle source with the boot image's copy. */
  read: (rel: string) => Uint8Array | undefined;
  /** BOOT_FRAME_VERSION from tools/root/glassworks_frame.sh. */
  bootStamp?: string;
  /** The newest released version in release.frame.changelog (FRAME-CHANGELOG.md), if any. */
  released?: string;
  bundleOnly?: Record<string, string>;
}

const equal = (a: Uint8Array, b: Uint8Array) => a.length === b.length && a.every((x, i) => x === b[i]);

/** Every way the boot image and the bundle disagree; empty when they carry the same runtime files. */
export function payloadParityProblems(i: ParityInput): string[] {
  const out: string[] = [];
  const bundleOnly = i.bundleOnly ?? {};
  const byDest = new Map(i.bundle.map((e) => [e.dest, e]));
  const matched = new Set<string>();
  const runtime: string[] = [];

  for (const f of i.boot) {
    if (BOOT_ONLY.has(f.path) || !f.path.startsWith(SBIN)) continue;
    const dest = bundlePathsFor(f.path).find((d) => byDest.has(d));
    if (!dest) {
      out.push(`${i.id}: the boot image carries ${f.path}, which the frame bundle doesn't (want ${bundlePathsFor(f.path).join(' or ')} in its frame-bundle.sh)`);
      continue;
    }
    matched.add(dest);
    runtime.push(f.path);
    const src = byDest.get(dest)!.src;
    const want = src === undefined ? undefined : i.read(src);
    if (want && !equal(want, f.data)) {
      out.push(`${i.id}: the boot image's ${f.path} is not the bundle's ${dest} (${src}): Kiln stages another file`);
    }
  }
  for (const e of i.bundle) {
    if (matched.has(e.dest)) continue;
    if (bundleOnly[e.dest] !== undefined) continue;
    out.push(`${i.id}: the frame bundle carries ${e.dest}, which Kiln's boot image doesn't: a fresh install runs without it until a frame update. Add it to the recipe's overlay, or to BUNDLE_ONLY with the reason`);
  }
  for (const dest of Object.keys(bundleOnly)) {
    if (!byDest.has(dest)) out.push(`${i.id}: BUNDLE_ONLY names ${dest}, which the frame bundle no longer carries`);
  }

  // Frames whose services run from a copy in /dev/glassworks_boot (Magisk mounts a fresh /sbin, NSPanel): every file
  // the boot image carries must be copied there at post-fs-data under its own name, keys and verifier included,
  // except Magisk's busybox (copied to /data/adb/magisk) and the boot animation. The rc is the one Kiln writes.
  const rcFile = i.boot.find((f) => f.path === FRAME_AGENT_OVERLAY.rc);
  if (!rcFile) out.push(`${i.id}: the boot image has no ${FRAME_AGENT_OVERLAY.rc}`);
  const rcText = rcFile ? new TextDecoder().decode(rcFile.data) : '';
  const copies = [...rcText.matchAll(/^\s*copy\s+\$\{MAGISKTMP\}\/(\S+)\s+\/dev\/glassworks_boot\/(\S+)\s*$/gm)];
  if (rcText.includes('/dev/glassworks_boot/')) {
    const copied = new Set(copies.map((m) => m[2]!));
    const inBoot = new Set(i.boot.map((f) => f.path));
    for (const m of copies) {
      if (m[1] !== m[2]) out.push(`${i.id}: glassworks.rc copies ${m[1]} to /dev/glassworks_boot/${m[2]}: a copy keeps its name`);
      if (!inBoot.has(`${SBIN}${m[1]}`)) out.push(`${i.id}: glassworks.rc copies ${m[1]}, which the boot image doesn't carry`);
    }
    const notCopied = new Set<string>([FRAME_AGENT_OVERLAY.magiskBusybox, FRAME_AGENT_OVERLAY.bootAnimation]);
    const used = new Set(i.boot.filter((f) => f.path.startsWith(SBIN) && !notCopied.has(f.path)).map((f) => f.path.slice(SBIN.length)));
    for (const m of rcText.matchAll(/\/dev\/glassworks_boot\/(\S+)/g)) used.add(m[1]!);
    for (const name of used) {
      if (!copied.has(name)) out.push(`${i.id}: services run from /dev/glassworks_boot, but glassworks.rc never copies ${name} there`);
    }
  }

  // The boot stamp is the frame version a fresh install reports, and the app offers any newer released bundle. When
  // the boot image carries everything the bundle does, the stamp is the newest release: lower offers an older bundle
  // over newer files, higher hides releases up to it. When the bundle carries more, it must still be offered.
  if (i.bootStamp && i.released) {
    const cmp = compareSemver(i.bootStamp, i.released);
    if (Object.keys(bundleOnly).length) {
      if (cmp >= 0) out.push(`${i.id}: BOOT_FRAME_VERSION ${i.bootStamp} is not below the newest frame release ${i.released}, so fresh installs are never offered the bundle-only files (${Object.keys(bundleOnly).join(', ')})`);
    } else if (cmp < 0) {
      out.push(`${i.id}: BOOT_FRAME_VERSION ${i.bootStamp} is below the newest frame release ${i.released}: fresh installs get that release offered as an update though Kiln's boot image is at least as new. Set it to ${i.released} (a frame release PR bumps it with the changelog)`);
    } else if (cmp > 0) {
      out.push(`${i.id}: BOOT_FRAME_VERSION ${i.bootStamp} is above the newest frame release ${i.released}: fresh installs would never be offered the releases up to it. Set it to ${i.released}`);
    }
  }
  return out;
}

export function compareSemver(a: string, b: string): number {
  const pa = a.split('.').map(Number);
  const pb = b.split('.').map(Number);
  for (let k = 0; k < 3; k++) if (pa[k] !== pb[k]) return (pa[k] ?? 0) - (pb[k] ?? 0);
  return 0;
}

/** The newest `## [x.y.z]` in a Keep a Changelog file. */
export function newestRelease(changelog: string): string | undefined {
  const versions = [...changelog.matchAll(/^## \[(\d+\.\d+\.\d+)\]/gm)].map((m) => m[1]!);
  return versions.sort(compareSemver).at(-1);
}
