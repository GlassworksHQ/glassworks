// What the panel answers while a browser pairs with it, in the browser's language (src/lan/panelSaid.ts). The panel
// answers in English, so each answer here is checked against the app's own source: reword it there, and this fails.
import { translator } from '@glassworks/i18n';
import { State, errorMessage, stateMessage } from '@glassworks/improv-serial';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import en from '../src/i18n/catalogs/setup/en.json';
import { madeFrom } from '../src/i18n/made';
import { panelSaid } from '../src/lan/panelSaid';

const kotlin = readFileSync(join(process.cwd(), '../../../core/src/main/java/dev/glassworks/setup/LanSetup.kt'), 'utf8');
const channel = readFileSync(join(process.cwd(), '../../../core/src/main/java/dev/glassworks/setup/SetupChannel.kt'), 'utf8');
const german = JSON.parse(readFileSync(join(process.cwd(), 'src/i18n/catalogs/setup/de.json'), 'utf8')) as Record<string, string>;
const { t } = translator('de', german, en);
const inGerman = (answer: string) => {
  const made = madeFrom(panelSaid(answer));
  return made && t(made.key, made.args);
};

describe('what the panel answers when it refuses a network or an address', () => {
  it.each([
    ['A network name is 1 to 32 bytes long (an accented letter takes 2).', 'lan.said.networkName'],
    ['A Wi-Fi password is at most 63 bytes long (an accented letter takes 2), or a 64-digit hex key.', 'lan.said.password'],
    ["The panel's Wi-Fi is turned off, and it can't turn it on itself. Turn on Wi-Fi on the panel first.", 'lan.said.wifiOff'],
    ["The panel is on a network already. Change its Wi-Fi on the panel's screen.", 'lan.said.online'],
    ["That doesn't look like a web address (http://… or https://…).", 'ha.error.notAnAddress'],
  ])('%s', (answer, key) => {
    expect(channel).toContain(answer);
    expect(panelSaid(answer)).toBe(answer);
    expect(inGerman(answer)).toBe(german[key]);
  });
});

describe("the radio step's plain choices", () => {
  it("match the panel's setup question and translate every card and mode detail", () => {
    const catalog = (path: string, lang: string) => JSON.parse(readFileSync(join(process.cwd(), path, `${lang}.json`), 'utf8')) as Record<string, string>;
    // The catalogs write French's spaces before signs, and apostrophes, each their own way.
    const plain = (text: string | undefined) => text?.replace(/[\u00a0\u202f]/g, ' ').replace(/’/g, "'");
    const languages = ['en', 'de', 'es', 'fr', 'it', 'nl', 'pl', 'pt-BR', 'sv'];
    const shared: [setupKey: string, panelKey: string][] = [
      ['radio.title', 'radio.setup.title'],
      ['radio.lede', 'radio.setup.body'],
      ['radio.choice.join', 'radio.setup.join'],
      ['radio.choice.join.about', 'radio.setup.join.detail'],
      ['radio.choice.new', 'radio.setup.new'],
      ['radio.choice.new.about', 'radio.setup.new.detail'],
      ['radio.choice.off', 'radio.setup.off'],
      ['radio.choice.off.about', 'radio.setup.off.detail'],
      ['radio.protocol.label', 'radio.setup.protocol'],
      ['radio.protocol.zigbee', 'radio.setup.zigbee'],
      ['radio.protocol.thread', 'radio.setup.thread'],
      ['radio.pickProtocol', 'radio.setup.pick'],
      ['radio.only', 'radio.setup.only'],
      ['radio.turnOff', 'radio.turnOff'],
      ['radio.detail.zigbee_router', 'radio.setup.means.zigbee_router'],
      ['radio.detail.thread_router', 'radio.setup.means.thread_router'],
      ['radio.detail.zigbee_tcp', 'radio.setup.means.zigbee_tcp'],
      ['radio.detail.thread', 'radio.setup.means.thread'],
    ];
    for (const lang of languages) {
      const page = catalog('src/i18n/catalogs/setup', lang);
      const panel = catalog('../../../panes/zigbee-thread/src/main/resources/dev/glassworks/i18n/radio', lang);
      for (const [setupKey, panelKey] of shared) {
        expect(page[setupKey], `${lang} ${setupKey}`).toBeTruthy();
        expect(plain(panel[panelKey]), `${lang} ${panelKey}`).toBe(plain(page[setupKey]));
      }
    }
    for (const mode of ['zigbee_router', 'thread_router', 'zigbee_tcp', 'thread']) {
      const k = `radio.detail.${mode}`;
      expect((en as Record<string, string>)[k], k).toBeTruthy();
      expect(german[k], k).toBeTruthy();
    }
  });
});

describe('what the panel answers over Improv', () => {
  it.each([
    [errorMessage(0x03, 'panel'), 'lan.said.notJoined'], [errorMessage(0xff, 'panel'), 'lan.said.failed'],
    [stateMessage(State.Stopped, 'panel'), 'lan.said.notReady'],
  ])('%s', (answer, key) => {
    expect(panelSaid(answer)).toBe(answer);
    expect(inGerman(answer)).toBe(german[key]);
  });
});

describe('what the panel answers while pairing', () => {
  it.each([
    ["That's not the code. 4 tries left.", "That's not the code. $", 'Falscher Code. Du hast noch 4 Versuche.'],
    ["That's not the code. 1 try left.", 'if (c.triesLeft == 1) "try" else "tries"} left.', 'Falscher Code. Du hast noch einen Versuch.'],
    ["That's not the code, and that was the last try. Show a new one.", undefined, 'Das war der falsche Code und dein letzter Versuch. Lass dir einen neuen Code anzeigen.'],
    ['That code has run out. Show a new one.', undefined, 'Dieser Code ist abgelaufen. Lass dir einen neuen anzeigen.'],
    ['Too many wrong codes. Try again in 15 minutes.', 'Too many wrong codes. Try again in $', 'Zu viele falsche Codes. Versuch es in 15 Minuten noch mal.'],
    ['The panel is showing another code. Try again in 40 seconds.', 'The panel is showing another code. Try again in $', 'Auf dem Panel steht schon ein anderer Code. Versuch es in 40 Sekunden noch mal.'],
    ['The panel has shown too many codes lately. Try again in 9 minutes.', 'The panel has shown too many codes lately. Try again in $', 'Das Panel hat zuletzt zu viele Codes angezeigt. Versuch es in 9 Minuten noch mal.'],
    ["The panel can't show a code right now.", undefined, 'Das Panel kann gerade keinen Code anzeigen.'],
    ['Setup over the network was closed on the panel just now. Show a new code to pair again.', undefined, german['lan.said.closed']],
    ["Pairing is off: Home Assistant has added this panel. Turn it on with Allow setup over the network: in Home Assistant, in the panel's settings, or over USB with Kiln.",
      'Pairing is off: Home Assistant has added this panel. Turn it on with Allow setup over the network: ', german['lan.said.off']],
  ])('%s', (answer, inSource, translated) => {
    expect(kotlin).toContain(inSource ?? answer);
    expect(panelSaid(answer)).toBe(answer);
    expect(inGerman(answer)).toBe(translated);
  });

  // The panel said "1 minutes" and "1 seconds" until 1.3.0; Kiln meets those panels too.
  it.each([
    ['Too many wrong codes. Try again in 1 minute', 'Zu viele falsche Codes. Versuch es in einer Minute noch mal.'],
    ['The panel has shown too many codes lately. Try again in 1 minute', 'Das Panel hat zuletzt zu viele Codes angezeigt. Versuch es in einer Minute noch mal.'],
    ['The panel is showing another code. Try again in 1 second', 'Auf dem Panel steht schon ein anderer Code. Versuch es in einer Sekunde noch mal.'],
  ])('%s, said the old way or the new', (one, translated) => {
    for (const answer of [`${one}.`, `${one}s.`]) {
      expect(panelSaid(answer)).toBe(`${one}.`);
      expect(inGerman(answer)).toBe(translated);
    }
  });

  it('knows every answer the panel gives while pairing', () => {
    const pair = kotlin.slice(kotlin.indexOf('private fun pair('), kotlin.indexOf('/** [CHANNEL]'));
    expect(pair.match(/problem\(/g)).toHaveLength(9);
  });

  it('leaves an answer it does not know as the panel gave it', () => {
    expect(panelSaid('Something new.')).toBe('Something new.');
    expect(madeFrom(panelSaid('Something new.'))).toBeUndefined();
  });
});
