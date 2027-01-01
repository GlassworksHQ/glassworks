#!/usr/bin/env node
// SPDX-License-Identifier: MIT
// `npx @glassworks/shard <command>`. Starting a project and submitting it are this program's own work; everything between
// is the project's Gradle build, which works the same without it.
import { spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs';
import { basename, dirname, join, resolve } from 'node:path';
import { createInterface } from 'node:readline/promises';
import { parseArgs } from 'node:util';
import { doctor } from './doctor.ts';
import { install } from './panel.ts';
import { isPackage, project, TEMPLATES, type Options, type Template } from './project.ts';
import { submit } from './submit.ts';

const HELP = `Glassworks shards: add-ons for a Home Assistant wall panel.

  shard new [folder]    Start a shard. Asks for what you leave out:
                          --name "Door bell"  --publisher "Your name"  --id doorbell
                          --package com.example.doorbell  --template ${Object.keys(TEMPLATES).join(' | ')}
  shard dev             Run it on a simulated panel in your browser, reloading when you save
  shard test            Run its tests
  shard check           Check it as a panel and the marketplace do
  shard install         Put it on a panel's debug build over adb   --panel <serial>  --app <package>
  shard submit          Write its marketplace entry, and open the pull request   --dry-run
  shard doctor          See whether this computer has what it takes

  --local               Use the shard libraries from Maven local, built from a Glassworks checkout
  Anything after -- goes to Gradle.

Docs: https://www.glassworks.dev/docs/shards`;

/** Something a person did or has to do, said without a stack trace. */
class Stop extends Error {}

const { values, positionals } = (() => {
  try {
    return parseArgs({
      allowPositionals: true,
      options: {
        name: { type: 'string' }, publisher: { type: 'string' }, id: { type: 'string' }, package: { type: 'string' }, template: { type: 'string' },
        panel: { type: 'string' }, app: { type: 'string' }, local: { type: 'boolean', default: false }, 'dry-run': { type: 'boolean', default: false },
        help: { type: 'boolean', short: 'h', default: false }, version: { type: 'boolean', short: 'v', default: false },
      },
    });
  } catch (e) {
    console.error(`${(e as Error).message}\n\n${HELP}`);
    process.exit(2);
  }
})();
const [command, ...rest] = positionals;

/** Runs the project's own Gradle, its output straight to the terminal. */
function gradle(...tasks: string[]): void {
  const root = process.cwd();
  const windows = process.platform === 'win32';
  if (!existsSync(join(root, 'build.gradle.kts')) || !existsSync(join(root, windows ? 'gradlew.bat' : 'gradlew'))) throw new Stop("There's no shard in this folder. Run this from a shard's own folder, or start one with: shard new");
  const args = [...tasks, ...(values.local ? ['-Pglassworks.mavenLocal'] : []), ...rest];
  // cmd.exe runs a .bat file. By its name here: with a path that has a space, and an argument that has one, cmd.exe reads the quotes wrong.
  const r = windows
    ? spawnSync('cmd.exe', ['/d', '/c', '.\\gradlew.bat', ...args], { stdio: 'inherit' })
    : spawnSync('sh', ['./gradlew', ...args], { stdio: 'inherit' });
  if (r.error) throw r.error;
  // Null when something ended it: what an earlier build left isn't this one's.
  if (r.status !== 0) process.exit(r.status ?? 1);
}

async function create(): Promise<void> {
  const ask = process.stdin.isTTY ? createInterface({ input: process.stdin, output: process.stdout }) : undefined;
  const get = async (given: string | undefined, question: string, fallback?: string) => {
    if (given !== undefined) return given;
    if (!ask) { if (fallback !== undefined) return fallback; throw new Stop(`${question}? Say it with a flag: shard --help`); }
    return (await ask.question(`${question}${fallback ? ` (${fallback})` : ''}: `)).trim() || (fallback ?? '');
  };
  try {
    const name = await get(values.name, 'Name', rest[0] && basename(resolve(rest[0])));
    const id = await get(values.id, 'Id, which can never change', name.toLowerCase().normalize('NFD').replace(/[^a-z0-9]/g, '').replace(/^\d+/, '').slice(0, 32));
    const publisher = await get(values.publisher, 'Publisher, as owners will see it');
    const owner = publisher.toLowerCase().normalize('NFD').replace(/[^a-z0-9]/g, '').replace(/^\d+/, '') || 'example';
    const pkg = await get(values.package, 'Kotlin package', isPackage(`com.${owner}.${id}`) ? `com.${owner}.${id}` : `com.example.shard${id}`);
    if (ask && !values.template) for (const [t, what] of Object.entries(TEMPLATES)) console.log(`  ${t.padEnd(12)} ${what}`);
    const template = (await get(values.template, 'Template', 'card')) as Template;
    const options: Options = { id, name, publisher, pkg, template };
    let files: Map<string, Uint8Array>;
    try { files = project(options); } catch (e) { throw new Stop((e as Error).message); }
    const dir = resolve(rest[0] ?? id);
    if (existsSync(dir) && !statSync(dir).isDirectory()) throw new Stop(`${dir} is a file. Choose another folder.`);
    if (existsSync(dir) && readdirSync(dir).length) throw new Stop(`${dir} isn't empty. Choose another folder.`);
    for (const [path, body] of files) {
      const to = join(dir, path);
      mkdirSync(dirname(to), { recursive: true });
      writeFileSync(to, body, path === 'gradlew' ? { mode: 0o755 } : {});
    }
    console.log(`\n${name} is in ${dir}\n\n  cd ${rest[0] ?? id}\n  npx @glassworks/shard dev${values.local ? ' --local' : ''}\n`);
  } finally {
    ask?.close();
  }
}

async function run(name: string): Promise<void> {
  switch (name) {
    case 'new': await create(); break;
    case 'dev': gradle('shardStudio', '--console=plain', '-q'); break;
    case 'test': gradle('testDebugUnitTest'); break;
    case 'check': gradle('checkShard', '-q'); break;
    case 'install': gradle('packageShard', '-q'); install(process.cwd(), values); break;
    case 'submit': gradle('checkShard', '-q'); await submit(process.cwd(), values['dry-run']); break;
    case 'doctor': process.exitCode = doctor() ? 0 : 1; break;
    default: throw new Stop(`There's no "${name}".\n\n${HELP}`);
  }
}

async function main(): Promise<void> {
  if (values.version) console.log((JSON.parse(readFileSync(new URL('../package.json', import.meta.url), 'utf8')) as { version: string }).version);
  else if (values.help || !command) console.log(HELP);
  else await run(command);
}

main().catch((e: unknown) => {
  // What a person can act on is a sentence. Anything else is a bug here, with its stack.
  console.error(e instanceof Stop || (e as { person?: boolean }).person ? (e as Error).message : e);
  process.exit(1);
});
