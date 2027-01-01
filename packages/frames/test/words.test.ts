// A frame's words in another language: every file is reachable, and they lay over the English without breaking a frame.
import { readdirSync, existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { FRAME_WORDS, frameWordsIn, nounOf, overlay, panelNoun } from '../src/words';
import { INSTALLERS } from '../src/catalog';

const repo = join(import.meta.dirname, '../../..');

describe("a frame's words", () => {
  it('loads every words file there is, and only those', async () => {
    for (const id of readdirSync(join(repo, 'frames'))) {
      const dir = join(repo, 'frames', id, 'design/words');
      if (!existsSync(dir)) continue;
      for (const file of readdirSync(dir).filter((name) => name.endsWith('.json'))) {
        const lang = file.slice(0, -5);
        expect(FRAME_WORDS[id]?.[lang], `Unregistered ${id}/design/words/${file}`).toBeTypeOf('function');
        expect(await frameWordsIn(id, lang)).toEqual(JSON.parse(readFileSync(join(dir, file), 'utf8')));
      }
    }
  });

  it('has none for English, an unknown frame or language, or a name every object inherits', async () => {
    expect(await frameWordsIn('aqara-s1-plus', 'en')).toBeUndefined();
    expect(await frameWordsIn('nope', 'de')).toBeUndefined();
    expect(await frameWordsIn('aqara-s1-plus', 'toString')).toBeUndefined();
    expect(await frameWordsIn('constructor', 'de')).toBeUndefined();
  });

  it('names the S1 in German, each case its own', async () => {
    const de = await frameWordsIn('aqara-s1-plus', 'de');
    const the = nounOf('the panel', de?.words);
    expect(the).toEqual({ text: 'das Panel', forms: { acc: 'das Panel', dat: 'dem Panel', gen: 'des Panels' }, en: 'the panel' });
    expect(nounOf('the Mirror', (await frameWordsIn('lululemon-mirror', 'de'))?.device).forms?.acc).toBe('den Mirror');
    expect(nounOf('the panel')).toEqual({ text: 'the panel', forms: {}, en: 'the panel' });
  });

  it('agrees on every form when frames share an English noun, including the panel on /setup', async () => {
    const languages = new Set(Object.values(FRAME_WORDS).flatMap(Object.keys));
    for (const lang of languages) {
      const panel = await panelNoun(lang);
      const nouns = new Map([[panel.en, panel]]);
      for (const [id, installer] of Object.entries(INSTALLERS)) {
        const en = installer.words ?? installer.device!;
        const patch = await frameWordsIn(id, lang);
        const noun = nounOf(en.the, patch?.words ?? patch?.device);
        if (nouns.has(en.the)) expect(noun, `${id} ${lang}`).toEqual(nouns.get(en.the));
        nouns.set(en.the, noun);
      }
    }
  });

  // check.py says which of a frame's strings are text and lets only those into a words file. So whatever is in one has
  // to come out on the page: a key only one of the two calls data is a translation nobody ever sees.
  it('shows every text tools/i18n/check.py lets into a words file', async () => {
    const hidden: string[] = [];
    const look = (at: string, patch: unknown, shown: unknown) => {
      if (typeof patch === 'string') { if (shown !== patch) hidden.push(at); return; }
      if (patch === null || typeof patch !== 'object') return;
      // a noun's forms sit beside it for nounOf, and have no English to lie over
      for (const [k, v] of Object.entries(patch)) if (k !== 'theForms') look(`${at}.${k}`, v, (shown as Record<string, unknown> | undefined)?.[k]);
    };
    for (const [id, langs] of Object.entries(FRAME_WORDS)) {
      for (const lang of Object.keys(langs)) {
        // `frame` is the picker's (useDesigns), which takes its two texts as they are
        const { frame: _frame, recovery, ...words } = (await frameWordsIn(id, lang))!;
        if (recovery) look(`${id} ${lang} recovery`, recovery, overlay(JSON.parse(readFileSync(join(repo, 'frames', id, 'design/recovery.json'), 'utf8')) as unknown, recovery));
        look(`${id} ${lang}`, words, overlay(INSTALLERS[id] as unknown, words));
      }
    }
    expect(hidden).toEqual([]);
  });

  it('lets a line through only where it is a sentence: under silent and in screenLock', () => {
    const english = { silent: { on: { word: 'On', line: 'Updates install on their own.' } }, screenLock: { line: 'It has a PIN.', help: 'https://example.org/lock' }, apk: { line: 'generic-android' }, line: 'release line' };
    expect(overlay(english, { silent: { on: { word: 'An', line: 'Updates kommen von selbst.' } }, screenLock: { line: 'Es hat eine PIN.', help: 'x' }, apk: { line: 'x' }, line: 'x' }))
      .toEqual({ ...english, silent: { on: { word: 'An', line: 'Updates kommen von selbst.' } }, screenLock: { ...english.screenLock, line: 'Es hat eine PIN.' } });
  });

  // The site translates frame.json by its English (site/src/i18n/data). Kiln's picker shows the same lines.
  it("says a frame's one-line summary as glassworks.dev does", async () => {
    for (const [id, langs] of Object.entries(FRAME_WORDS)) {
      const frame = JSON.parse(readFileSync(join(repo, 'frames', id, 'design/frame.json'), 'utf8')) as Record<string, string>;
      for (const lang of Object.keys(langs)) {
        const site = JSON.parse(readFileSync(join(repo, 'site/src/i18n/data', `${lang}.json`), 'utf8')) as Record<string, string>;
        for (const [k, own] of Object.entries((await frameWordsIn(id, lang))?.frame ?? {})) expect(own, `${id} ${lang} ${k}`).toBe(site[frame[k]!]);
      }
    }
  });

  it('allows step titles but keeps routes and link targets from the installer', () => {
    const step = { title: 'Install', route: 'install', transport: 'adb' };
    const patch = { title: 'Installieren', route: 'other', transport: 'other' };
    const frame = { flows: { install: { steps: [step] } }, onDevice: step, link: 'https://example.org' };
    const result = overlay(frame, { flows: { install: { steps: [patch] } }, onDevice: patch, link: 'other' });
    expect(result.onDevice).toEqual({ ...step, title: 'Installieren' });
    expect(result.flows.install.steps[0]).toEqual(result.onDevice);
    expect(result.link).toBe(frame.link);
  });

  it('lays text over text and leaves the rest of a frame alone', () => {
    const run = () => 'ran';
    const english = {
      the: 'the panel', run, n: 3,
      asks: { connect: { title: 'Connect to your panel', pick: 'USB' } },
      steps: ['one', 'two'], other: ['a', 'b'],
    };
    const out = overlay(english, {
      the: 'das Panel', run: 'not code', n: 'drei', extra: 'x',
      asks: { connect: { title: 'Mit deinem Panel verbinden' }, toString: 'x' },
      steps: ['eins', 'zwei'], other: ['nur einer'],
    });
    expect(out).toEqual({
      the: 'das Panel', run, n: 3,
      asks: { connect: { title: 'Mit deinem Panel verbinden', pick: 'USB' } },
      steps: ['eins', 'zwei'], other: ['a', 'b'],
    });
    expect(english.the).toBe('the panel');
    expect(overlay(english, undefined)).toBe(english);
    expect(overlay({ title: 'Undo' }, { title: '  ' })).toEqual({ title: 'Undo' });
  });

  it("lays each frame's file over its own data without losing a field", async () => {
    for (const [id, langs] of Object.entries(FRAME_WORDS)) {
      for (const lang of Object.keys(langs)) {
        const words = (await frameWordsIn(id, lang))!;
        const design = (name: string) => JSON.parse(readFileSync(join(repo, 'frames', id, 'design', name), 'utf8')) as Record<string, unknown>;
        const installer = INSTALLERS[id] as unknown as Record<string, unknown>;
        for (const [section, patch] of Object.entries(words)) {
          const english = section === 'frame' ? design('frame.json') : section === 'recovery' ? design('recovery.json') : installer[section];
          expect(english, `${id} ${lang} ${section}`).toBeTruthy();
          expect(Object.keys(overlay(english, patch) as object).sort()).toEqual(Object.keys(english as object).sort());
        }
      }
    }
  });
});
