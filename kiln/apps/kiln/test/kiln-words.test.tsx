// @vitest-environment jsdom
// The picker's tags, the settings paths, the recovery drawing and the tab in the person's language. Their English comes
// from the frames' data (frame.json, recovery.json, each maker's steps), so these fail when that English changes.
import { KIND_TEXT, STAGE_TEXT, cardTags, testedText } from '@glassworks/frame-card';
import { FRAME_WORDS, frameWordsIn, overlay } from '@glassworks/frames/words';
import { translator, type Catalog } from '@glassworks/i18n';
import { checkRestorable, type BackupPlan, type RecoveryData, type UsbDebugSteps } from '@glassworks/kiln-core';
import { APOLOSIGN_STEPS } from '../../../../frames/apolosign-calendar/installer/src/index';
import { FIRE_DEBUG_STEPS } from '../../../../frames/amazon-fire-tablet/installer/src/index';
import { BRANDS, GENERIC_STEPS, identifyUsb } from '../../../../frames/generic-android/installer/src/devices';
import { cleanup, render, screen, waitFor } from '@testing-library/react';
import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { afterEach, describe, expect, it } from 'vitest';
import { FRAMES } from '../src/frames/catalog';
import { LANG_KEY } from '../src/i18n/available';
import en from '../src/i18n/catalogs/kiln/en.json';
import { I18nProvider, useText } from '../src/i18n/I18n';
import { loadFrameNames } from '../src/i18n/frameNames';
import { kilnText } from '../src/i18n/kiln';
import { KilnI18n } from '../src/i18n/KilnI18n';
import { brandWhy, knows, usbSteps } from '../src/device/usbMenu';
import { mount } from '../src/recovery/player';
import { PLAYER_WORDS } from '../src/recovery/labels';
import { backupError, backupReason } from '../src/wizard/backupReason';
import { useTabTitle } from '../src/wizard/stepTitles';

const LANGS = ['de', 'es', 'fr', 'it', 'nl', 'pl', 'pt-BR', 'sv'];
const catalog = (lang: string) => JSON.parse(readFileSync(join(process.cwd(), `src/i18n/catalogs/kiln/${lang}.json`), 'utf8')) as Catalog;
const inLang = (lang: string) => translator(lang, lang === 'en' ? en : catalog(lang), en).t;
const recoveryOf = (id: string) => {
  const file = join(process.cwd(), '../../../frames', id, 'design/recovery.json');
  return existsSync(file) ? JSON.parse(readFileSync(file, 'utf8')) as RecoveryData : undefined;
};

afterEach(() => { cleanup(); localStorage.clear(); document.title = ''; });

describe("the picker's tags", () => {
  it('say in English what the frame cards say', () => {
    const t = inLang('en');
    for (const [k, v] of Object.entries(STAGE_TEXT)) expect(t(`frame.stage.${k}`)).toBe(v);
    for (const [k, v] of Object.entries(KIND_TEXT)) { expect(t(`frame.kind.${k}`)).toBe(v); expect(t(`frame.kindIn.${k}`)).toBe(v.toLowerCase()); }
    for (const f of FRAMES) {
      for (const tag of cardTags(f.ratings)) if (!(tag.key === 'reversible' && f.ratings.reversible.label)) expect(t(`frame.tag.${tag.key}.${tag.value}`)).toBe(tag.text);
      if (f.tested) expect(t(`frame.tested.${f.tested.by}`, { os: f.tested.os === 'stock' ? t('frame.stock') : f.tested.os })).toBe(testedText(f.tested));
    }
  });
});

describe('where USB debugging is', () => {
  const steps: [string, UsbDebugSteps][] = [['generic', GENERIC_STEPS], ...BRANDS.map((b): [string, UsbDebugSteps] => [b.id, b.steps]), ['fire', FIRE_DEBUG_STEPS], ['calendar', APOLOSIGN_STEPS]];

  it.each(steps)('has every sentence of %s in the catalog, and says when names stay English', (_, s) => {
    for (const p of [s.unlock, ...s.debugging]) if (p.note) expect(knows.note(p.note), p.note).toBe(true);
    for (const p of s.debugging) if (p.when) expect(knows.when(p.when), p.when).toBe(true);
    const all = [[...s.unlock.path, s.unlock.tap], ...s.debugging.map((p) => p.path)].every((path) => path.every(knows.menu));
    expect(usbSteps(s, inLang('de')).english).toBe(!all);
  });

  it("uses Android's own names on Android's own menus", () => {
    const de = usbSteps(GENERIC_STEPS, inLang('de'));
    expect(de.unlock).toMatchObject({ path: ['Einstellungen', 'Über das Tablet'], tap: 'Build-Nummer' });
    expect(de.debugging.map((p) => p.path)).toEqual([['Einstellungen', 'System', 'Erweitert', 'Entwickleroptionen'], ['Einstellungen', 'System', 'Entwickleroptionen'], ['Einstellungen', 'Entwickleroptionen']]);
    expect(de.turnOn).toBe('USB-Debugging');
  });

  it("keeps a maker's own names, the switch with them", () => {
    const de = usbSteps(FIRE_DEBUG_STEPS, inLang('de'));
    expect(de.unlock).toMatchObject({ path: ['Settings', 'Device Options', 'About Fire Tablet'], tap: 'Serial Number' });
    expect(de.turnOn).toBe('USB debugging');
  });

  it.each([
    [{ vendorId: 0x1f3a, productName: '' }, 'Es meldet Allwinner, den Hersteller seines Chips, nicht seine Marke.'],
    [{ vendorId: 1, productName: 'MTP' }, 'Es sagt nicht, was es ist.'],
    [{ vendorId: 1, productName: 'Tab {9}' }, 'Kiln kennt „Tab {9}“ nicht.'],
  ])('says why it could not tell the brand of %o', (device, german) => {
    const why = identifyUsb(device).why!;
    expect(brandWhy(inLang('en'), why)).toBe(why);
    expect(brandWhy(inLang('de'), why)).toBe(german);
  });

  it('is the data itself in English', () => {
    for (const [, s] of steps) expect(usbSteps(s, inLang('en')).unlock.path).toEqual(s.unlock.path);
  });
});

describe('the recovery drawing', () => {
  const drawn = Object.keys(FRAME_WORDS).flatMap((id) => { const r = recoveryOf(id); return r ? [[id, r] as const] : []; });

  it.each(drawn)('keeps both of its notes inside the drawing, for %s in every language', async (id, english) => {
    for (const lang of LANGS) {
      const data = overlay(english, (await frameWordsIn(id, lang))?.recovery);
      const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
      mount(svg, data, undefined, { ...PLAYER_WORDS, hold: inLang(lang)('recovery.hold') }).stop();
      for (const note of ['hold', 'ready']) {
        const width = Number(svg.querySelector(`#kr-${note} rect`)!.getAttribute('width'));
        expect(width, `${id} ${lang} ${note}: ${svg.querySelector(`#kr-${note} text`)!.textContent}`).toBeLessThanOrEqual(624);
      }
      expect(svg.querySelector('#kr-hold text')!.textContent).toBe(inLang(lang)('recovery.hold'));
    }
  });
});

describe("a frame's own words, handed on by a session in English", () => {
  const Says = ({ s }: { s: string }) => <p>{useText()(s)}</p>;
  const say = async (s: string) => {
    const names = await loadFrameNames('de');
    render(<I18nProvider loaders={{}} initial={{ lang: 'de', catalogs: { kiln: catalog('de'), names } }}><Says s={s} /></I18nProvider>);
  };

  it('says what Undo did', async () => {
    await say("Glassworks is removed and Shelly's launcher is back on");
    expect(screen.getByText('Glassworks ist entfernt und der Launcher von Shelly ist wieder aktiv')).toBeTruthy();
  });

  it('names the model with the noun of its frame', async () => {
    await say(kilnText('done.manage', { the: 'the Wall Display X1i' }));
    expect(screen.getByText(/mit einem 6-stelligen Code, den das Panel anzeigt/)).toBeTruthy();
  });

  it("leaves one word, and anybody else's text, alone", async () => {
    await say('On');
    expect(screen.getByText('On')).toBeTruthy();
  });
});

// The check itself says why, so its real sentences are what's translated here.
describe("why a backup can't undo the install", () => {
  const later = 'Dieses Backup stammt aus der Zeit nach einer früheren Installation. Wähle das Backup, das vor der Installation von Glassworks auf der aktuellen Firmware deines Panels erstellt wurde';
  const plan = (over: object) => ({ parts: ['boot', 'vbmeta', 'splash'], restore: ['boot', 'vbmeta', 'splash'], isPatched: () => Promise.resolve(false), ...over }) as unknown as BackupPlan;
  const files = (...parts: string[]) => new Map(parts.map((p) => [p, new Uint8Array(16)]));
  const Reason = ({ s }: { s: string }) => <p data-testid="why">{useText()(kilnText('undo.check.body', { reason: backupReason(s) }, ['reason']))}</p>;

  it.each([
    ['one part', plan({}), files('boot', 'vbmeta'), 'Dieses Backup enthält splash nicht'],
    ['two parts', plan({}), files('boot'), 'Dieses Backup enthält vbmeta und splash nicht'],
    ['three parts', plan({}), files(), 'Dieses Backup enthält boot und vbmeta und splash nicht'],
    ['a patched boot', plan({ isPatched: () => Promise.resolve(true) }), files('boot', 'vbmeta', 'splash'), later],
    ['a splash of ours', plan({ ours: { splash: { what: 'splash', is: () => Promise.resolve(true) } } }), files('boot', 'vbmeta', 'splash'), 'In diesem Backup ist „splash“ schon verändert. Wähle das Backup, das vor der Installation von Glassworks auf der aktuellen Firmware deines Panels erstellt wurde'],
  ])('%s', async (_, p, f, german) => {
    const why = await checkRestorable(p, f).then(() => '', (e: Error) => e.message);
    expect(backupReason(why)).toBe(why.charAt(0).toUpperCase() + why.slice(1));
    render(<I18nProvider loaders={{}} initial={{ lang: 'de', catalogs: { kiln: catalog('de') } }}><Reason s={why} /></I18nProvider>);
    expect(screen.getByTestId('why').textContent).toBe(`${german}. Auf deinem Panel wurde nichts geändert.`);
  });

  it('keeps a reason it does not know', () => {
    expect(backupReason('something else.')).toBe('Something else');
    expect(backupReason('')).toBe('');
    expect(backupError('something else.')).toBe('something else.');
  });

  it.each([
    [
      'This backup is for Shelly Wall Display XL. Choose the one Kiln saved for this device. Its name starts with s1-backup, unless you renamed it.',
      'Dieses Backup gehört zu Shelly Wall Display XL. Wähle das Backup, das Kiln für dieses Gerät gespeichert hat. Sein Name beginnt mit **s1-backup**, sofern du es nicht umbenannt hast.',
      'Dieses Backup gehört zu Shelly Wall Display XL. Wähle das Backup, das Kiln für dieses Gerät gespeichert hat. Sein Name beginnt mit **s1-backup**, sofern du es nicht umbenannt hast. Kiln hat dein vorheriges Backup beibehalten.',
    ],
    [
      "This ZIP isn't a Kiln backup. Choose the one Kiln saved for this device. Its name starts with s1-backup, unless you renamed it.",
      'Diese .zip-Datei ist kein Kiln-Backup. Wähle das Backup, das Kiln für dieses Gerät gespeichert hat. Sein Name beginnt mit **s1-backup**, sofern du es nicht umbenannt hast.',
      'Diese .zip-Datei ist kein Kiln-Backup. Wähle das Backup, das Kiln für dieses Gerät gespeichert hat. Sein Name beginnt mit **s1-backup**, sofern du es nicht umbenannt hast. Kiln hat dein vorheriges Backup beibehalten.',
    ],
    [
      'Choose the ZIP Kiln saved for this device. Its name starts with s1-backup, unless you renamed it.',
      'Wähle die .zip-Datei, die Kiln für dieses Gerät gespeichert hat. Ihr Name beginnt mit **s1-backup**, sofern du sie nicht umbenannt hast.',
      'Wähle die .zip-Datei, die Kiln für dieses Gerät gespeichert hat. Ihr Name beginnt mit **s1-backup**, sofern du sie nicht umbenannt hast. Kiln hat dein vorheriges Backup beibehalten.',
    ],
  ])('translates wrong-backup reason alone and inside pickRefusedKept: %s', (raw, aloneDe, keptDe) => {
    const Show = () => {
      const tx = useText();
      return (
        <>
          <p data-testid="alone">{tx(backupError(raw))}</p>
          <p data-testid="kept">{tx(kilnText('undo.backup.pickRefusedKept', { reason: backupReason(raw) }, ['reason']))}</p>
        </>
      );
    };
    render(<I18nProvider loaders={{}} initial={{ lang: 'de', catalogs: { kiln: catalog('de') } }}><Show /></I18nProvider>);
    expect(screen.getByTestId('alone').textContent).toBe(aloneDe);
    expect(screen.getByTestId('kept').textContent).toBe(keptDe);
  });
});

describe("the tab's title", () => {
  const Tab = () => { useTabTitle('aqara-s1-plus'); return <p>here</p>; };

  it('puts a step in the language again each time Next writes it in English', async () => {
    localStorage.setItem(LANG_KEY, 'de');
    document.title = 'Set up · Aqara S1 Plus';
    render(<KilnI18n><Tab /></KilnI18n>);
    await waitFor(() => { expect(document.title).toBe('Einrichten · Aqara S1 Plus'); });
    document.title = 'Undo: restore · Aqara S1 Plus';
    await waitFor(() => { expect(document.title).toBe('Rückgängig machen: wiederherstellen · Aqara S1 Plus'); });
    document.title = 'Du bist dran · Aqara S1 Plus · Kiln';
    await new Promise((r) => setTimeout(r, 20));
    expect(document.title).toBe('Du bist dran · Aqara S1 Plus · Kiln');
  });

  it('leaves English alone', async () => {
    document.title = 'Set up · Aqara S1 Plus';
    render(<KilnI18n><Tab /></KilnI18n>);
    expect(await screen.findByText('here')).toBeTruthy();
    expect(document.title).toBe('Set up · Aqara S1 Plus');
  });
});
