// SPDX-License-Identifier: MIT
// What a computer needs to build a shard, each with how to get it.
import { spawnSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { join } from 'node:path';

const PLATFORM = 'android-37.2';

const run = (command: string, ...args: string[]) => {
  const r = spawnSync(command, args, { encoding: 'utf8', timeout: 20_000 });
  return r.error ? undefined : `${r.stdout}${r.stderr}`;
};

/** The Android SDK's folder, from where the tools look: the environment, then each system's usual place. */
export function androidSdk(env: NodeJS.ProcessEnv = process.env): string | undefined {
  const usual = { win32: join(env.LOCALAPPDATA ?? homedir(), 'Android/Sdk'), darwin: join(homedir(), 'Library/Android/sdk') }[process.platform as 'win32' | 'darwin'];
  return [env.ANDROID_HOME, env.ANDROID_SDK_ROOT, usual ?? join(homedir(), 'Android/Sdk')].find((p) => p && existsSync(p));
}

/** adb, from the SDK or the PATH. */
export function adbPath(): string {
  const sdk = androidSdk();
  const own = sdk && join(sdk, 'platform-tools', process.platform === 'win32' ? 'adb.exe' : 'adb');
  return own && existsSync(own) ? own : 'adb';
}

/** The JDK's major version, from `java -version`'s words. */
export const javaVersion = (said: string) => Number(/version "(?:1\.)?(\d+)/.exec(said)?.[1] ?? 0);

/** Prints each thing, and says whether nothing's missing. */
export function doctor(): boolean {
  let good = true;
  const say = (ok: boolean | 'maybe', what: string, fix = '') => {
    if (ok === false) good = false;
    console.log(`${ok === true ? '✓' : ok ? '~' : '✗'} ${what}${ok === true || !fix ? '' : `\n    ${fix}`}`);
  };
  const home = process.env.JAVA_HOME;
  const java = javaVersion(run(home ? join(home, 'bin/java') : 'java', '-version') ?? '');
  say(java >= 17, java ? `Java ${java}` : 'Java', 'Install JDK 17 or later (https://adoptium.net) and set JAVA_HOME to it.');
  const sdk = androidSdk();
  say(!!sdk, sdk ? `Android SDK at ${sdk}` : 'Android SDK', 'Install Android Studio, or its command-line tools, and set ANDROID_HOME.');
  if (sdk) say(existsSync(join(sdk, 'platforms', PLATFORM)) || 'maybe', `Android platform ${PLATFORM}`, `The first build installs it if you've accepted the SDK's licenses. Or: sdkmanager "platforms;${PLATFORM}"`);
  const devices = run(adbPath(), 'devices');
  say(devices ? true : 'maybe', 'adb', "You only need it to try a shard on a real panel. It's in the SDK's platform-tools.");
  const key = join(process.env.GRADLE_USER_HOME ?? join(homedir(), '.gradle'), 'glassworks/shard-signing.key');
  const real = existsSync(key) && readFileSync(key, 'utf8').startsWith('GLASSWORKS-SHARD-KEY');
  say(real || 'maybe', real ? `Your signing key, at ${key}. Is it backed up? Updates need this one` : 'No signing key yet', 'The first build makes it. Then back it up: panels accept an update only from the same key.');
  return good;
}
