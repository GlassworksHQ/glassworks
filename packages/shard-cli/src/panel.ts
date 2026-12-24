// SPDX-License-Identifier: MIT
// Puts a built shard on a panel running a debug build of Glassworks, over adb (docs/shards-authoring.md, "Try it on a panel").
import { spawnSync } from 'node:child_process';
import { existsSync, readdirSync, statSync } from 'node:fs';
import { basename, join } from 'node:path';
import { adbPath } from './doctor.ts';

/** An error to print as it is. */
export const stop = (message: string) => Object.assign(new Error(message), { person: true });

/** The newest package the build made. */
export function newestPackage(root: string): string {
  const dir = join(root, 'build/outputs/shard');
  const all = existsSync(dir) ? readdirSync(dir).filter((f) => f.endsWith('.gwp')).map((f) => join(dir, f)) : [];
  const newest = all.sort((a, b) => statSync(b).mtimeMs - statSync(a).mtimeMs)[0];
  if (!newest) throw stop(`There's no package in ${dir}. Build it first: shard check`);
  return newest;
}

/** The serials `adb devices` lists as ready. */
export const ready = (said: string) => [...said.matchAll(/^(\S+)\tdevice$/gm)].map((m) => m[1] ?? '');

/** The Glassworks apps among `pm list packages`' lines: the Aqara S1 Plus's has an id from before the name. Not the builds without shards. */
export const glassworksApps = (said: string) =>
  [...said.matchAll(/^package:(sh\.edm\.s1kiosk|dev\.glassworks\.\S+)$/gm)].map((m) => m[1] ?? '').filter((id) => !/\.(legacy|play|test|probe)$/.test(id));

/** Whether a line of the panel's log is about shard [id]: "Shard doorbell started". */
export const about = (line: string, id: string) => line.split(/\W+/).some((word, n, words) => word.toLowerCase() === 'shard' && words[n + 1] === id);

const one = (found: string[], none: string, many: string) => {
  const [first, ...others] = found;
  if (!first) throw stop(none);
  if (others.length) throw stop(`${many}: ${found.join(', ')}`);
  return first;
};

/** What Core logs a shard's start and end under, and its crash guard's own. */
const LOG_TAGS = 'Glassworks.ESPHome Glassworks.Shards';

export function install(root: string, options: { panel?: string; app?: string }): void {
  const file = newestPackage(root);
  const name = basename(file);
  // As the build names it. It goes in a command on the panel.
  if (!/^[a-z][a-z0-9]*-[0-9.]+\.gwp$/.test(name)) throw stop(`${file} isn't named as the build names a package, <id>-<version>.gwp.`);
  const adb = (...args: string[]) => {
    const r = spawnSync(adbPath(), args, { encoding: 'utf8', timeout: 120_000 });
    if ((r.error as NodeJS.ErrnoException | undefined)?.code === 'ENOENT') throw stop("adb isn't here. It's in the Android SDK's platform-tools.");
    if (r.error) throw stop(`adb didn't finish: ${r.error.message}`);
    if (r.status) throw stop(`adb ${args.filter((a) => a !== options.panel).join(' ')}:\n${r.stderr || r.stdout}`);
    return r.stdout.replaceAll('\r', '');
  };
  const serial = options.panel ?? one(ready(adb('devices')), 'No panel over adb. Connect one, or adb connect to it.', 'More than one panel. Say which with --panel');
  const on = (...args: string[]) => adb('-s', serial, ...args);
  const app = options.app ?? one(glassworksApps(on('shell', 'pm', 'list', 'packages')), 'Glassworks isn’t on that panel.', 'More than one Glassworks app. Say which with --app');
  if (!/^[A-Za-z0-9_.]+$/.test(app)) throw stop(`${app} isn't an app's id.`);
  const temporary = `/data/local/tmp/${name}`;
  on('push', file, temporary);
  try {
    if (/not debuggable|unknown package/.test(on('shell', `run-as ${app} true 2>&1 || true`))) {
      throw stop(`${app} is a release build, which takes a shard only on its Manage page: upload ${file} there.`);
    }
    on('shell', `run-as ${app} sh -c 'mkdir -p files/shard-drop && cp ${temporary} files/shard-drop/'`);
  } finally {
    // Without a word when it can't: what went wrong before it is what matters.
    spawnSync(adbPath(), ['-s', serial, 'shell', 'rm', '-f', temporary], { timeout: 20_000 });
  }
  const tell = (op: string, key: string, value: string) => {
    const said = on('shell', 'am', 'broadcast', '-n', `${app}/dev.glassworks.shards.ShardDebugReceiver`, '-a', 'dev.glassworks.debug.SHARD', '--es', 'op', op, '--es', key, value);
    return /data="([^"]*)"/.exec(said)?.[1] ?? said.trim();
  };
  const took = tell('install', 'file', name);
  const id = /^installed (\S+) /.exec(took)?.[1];
  if (!id) throw stop(`The panel didn't take it: ${took}`);
  const enabled = tell('enable', 'id', id);
  if (!enabled.startsWith(`${id} on`)) throw stop(`${id} is installed, and didn't turn on: ${enabled}`);
  // A shard loads when the app starts: start it again.
  const home = on('shell', 'cmd', 'package', 'resolve-activity', '--brief', '-c', 'android.intent.category.LAUNCHER', app).trim().split('\n').at(-1)?.trim() ?? '';
  if (!home.includes('/')) throw stop(`${id} is installed and on, and starts when you next open Glassworks.`);
  const watch = `adb -s ${serial} logcat -s ${LOG_TAGS}`;
  const since = on('shell', 'date', "'+%m-%d %H:%M:%S.000'").trim();
  on('shell', 'am', 'force-stop', app);
  on('shell', 'am', 'start', '-n', home);
  for (let n = 0; n < 40; n++) {
    // adb quotes a logcat argument itself, unlike a shell one.
    const log = on('logcat', '-d', '-t', since).split('\n').filter((l) => about(l, id));
    if (log.some((l) => l.includes(`Shard ${id} started`))) {
      console.log(`${id} runs on ${serial}. Its log: ${watch}`);
      return;
    }
    const bad = log.find((l) => /refused|failed|didn't load|given up/.test(l));
    if (bad) throw stop(bad.trim());
    Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, 1000);
  }
  throw stop(`${id} is installed and on, and the panel hasn't said it started. Look with: ${watch}`);
}
