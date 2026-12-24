// SPDX-License-Identifier: MIT
// A new shard's files, from the templates beside this package (template/). Pure: it reads the templates and returns what
// to write, so the tests see every project the CLI can make.
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));

/** What a shard can start from: `template/<id>`, over `template/base`. */
export const TEMPLATES = {
  card: 'A button in Home Assistant that shows a card on the panel',
  action: 'A Home Assistant action that asks a question on the panel and sends back the answer',
  screensaver: 'A full-screen screensaver',
} as const;
export type Template = keyof typeof TEMPLATES;

export interface Options {
  /** 2 to 32 lowercase letters and digits, starting with a letter. It can never change. */
  id: string;
  name: string;
  publisher: string;
  /** The Kotlin package, `com.example.doorbell`. */
  pkg: string;
  template: Template;
}

const LETTERS = /^[a-z][a-z0-9]{1,31}$/;
/** Words Kotlin and Java keep, which a package name can't use. */
const KEPT = new Set(('abstract as assert boolean break byte case catch char class const continue default do double else enum extends false final finally float for fun goto if '
  + 'implements import in instanceof int interface is long native new null object package private protected public return short static strictfp super switch synchronized this throw '
  + 'throws transient true try typealias typeof val var void volatile when while').split(' '));
export const isPackage = (s: string) => s.includes('.') && s.split('.').every((part) => /^[a-z][a-z0-9_]*$/.test(part) && !KEPT.has(part));

/** Why these options can't make a shard, in words for a person, or nothing. The panel's own limits (shard-format). */
export function problem(o: Options): string | undefined {
  if (!LETTERS.test(o.id)) return `"${o.id}" can't be an id: use 2 to 32 lowercase letters and digits, starting with a letter.`;
  if (!text(o.name, 40)) return 'The name is one line of 1 to 40 characters.';
  if (!text(o.publisher, 60)) return 'The publisher is one line of 1 to 60 characters.';
  if (/glassworks/i.test(o.publisher)) return 'Panels keep the name Glassworks for shards signed with its key. Publish under your own name.';
  if (!isPackage(o.pkg)) return `"${o.pkg}" can't be a Kotlin package: use something like com.example.${o.id}.`;
  if (/^(dev\.glassworks|android|java|javax|kotlin)\./.test(`${o.pkg}.`)) return `${o.pkg} belongs to the panel or to Android. Use a package of your own.`;
  if (!Object.hasOwn(TEMPLATES, o.template)) return `There's no "${o.template}" template: it's one of ${Object.keys(TEMPLATES).join(', ')}.`;
  return undefined;
}
const text = (s: string, max: number) => s.trim() === s && s.length > 0 && [...s].length <= max && !/[\p{Cc}\u2028\u2029]/u.test(s);

const capital = (s: string) => s.charAt(0).toUpperCase() + s.slice(1);

/** A class name from a shard's name: "Door bell 2" → DoorBell2Shard. */
export const className = (o: Pick<Options, 'id' | 'name'>) => {
  const words = o.name.normalize('NFD').replace(/\p{M}/gu, '').split(/[^A-Za-z0-9]+/).filter(Boolean);
  const joined = words.map(capital).join('').replace(/^\d+/, '');
  return `${joined || capital(o.id)}Shard`.replace(/ShardShard$/, 'Shard');
};

/** Files that can't have their own names here (npm drops a .gitignore, and this repo has rules for its own CLAUDE.md), by the name they have. */
const RENAMED: Partial<Record<string, string>> = { gitignore: '.gitignore', github: '.github', 'claude-md': 'CLAUDE.md' };

/** The first of [places] that's there: in the npm package, or in a Glassworks checkout. */
const find = (...places: string[]) => places.map((p) => join(HERE, p)).find((p) => existsSync(p));
const files = (dir: string): string[] =>
  readdirSync(dir, { recursive: true, withFileTypes: true }).filter((e) => e.isFile()).map((e) => join(e.parentPath, e.name).slice(dir.length + 1).replaceAll('\\', '/'));

/** Every file of the new project, by its path. Throws an Error a person can read when [o] can't make one. */
export function project(o: Options): Map<string, Uint8Array> {
  const why = problem(o);
  if (why) throw new Error(why);
  const templates = find('../template');
  const skill = find('../skill', '../../../skills/glassworks-shard');
  const wrapper = find('../wrapper', '../../../gradle/wrapper');
  const scripts = find('../wrapper', '../../..');
  if (!templates || !skill || !wrapper || !scripts) throw new Error('This copy of the CLI is missing files. Install it again.');
  const kotlin = (s: string) => s.replace(/[\\"$]/g, (c) => `\\${c}`);
  const values: Partial<Record<string, (path: string) => string>> = {
    ID: () => o.id,
    // Quoted for the file it lands in.
    NAME: (path) => (path.endsWith('.kts') ? kotlin(o.name) : path.endsWith('.json') ? JSON.stringify(o.name).slice(1, -1) : o.name),
    PUBLISHER: (path) => (path.endsWith('.kts') ? kotlin(o.publisher) : o.publisher),
    PACKAGE: () => o.pkg,
    CLASS: () => className(o),
  };
  const out = new Map<string, Uint8Array>();
  for (const layer of ['base', o.template]) {
    const dir = join(templates, layer);
    for (const file of files(dir)) {
      const path = file.split('/').map((p) => RENAMED[p] ?? p).join('/')
        .replace('__package__', o.pkg.replaceAll('.', '/')).replaceAll('__Class__', className(o));
      const body = readFileSync(join(dir, file), 'utf8').replace(/@@([A-Z]+)@@/g, (whole, key: string) => values[key]?.(path) ?? whole);
      out.set(path, Buffer.from(body));
    }
  }
  for (const file of files(skill)) out.set(`.claude/skills/glassworks-shard/${file}`, readFileSync(join(skill, file)));
  for (const f of ['gradle-wrapper.jar', 'gradle-wrapper.properties']) out.set(`gradle/wrapper/${f}`, readFileSync(join(wrapper, f)));
  for (const f of ['gradlew', 'gradlew.bat']) out.set(f, readFileSync(join(scripts, f)));
  return out;
}
