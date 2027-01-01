// What the panel answers while a browser pairs with it (LanSetup.kt, POST /setup/pair), and when it refuses a network or an
// address (SetupChannel.kt), over the network or USB. It answers in English, because it doesn't know the browser's language. Each answer has a key here, so the page shows it in that language (made.ts). An
// answer this page doesn't know is shown as the panel gave it.
import { setupText as t } from '../i18n/setup';

const ANSWERS: readonly (readonly [RegExp, (count: number) => string])[] = [
  [/^That's not the code\. (\d+) (?:try|tries) left\.$/, (count) => t('lan.said.wrong', { count })],
  [/^That's not the code, and that was the last try\. Show a new one\.$/, () => t('lan.said.last')],
  [/^That code has run out\. Show a new one\.$/, () => t('lan.said.ranOut')],
  [/^Too many wrong codes\. Try again in (\d+) minutes?\.$/, (count) => t('lan.said.locked', { count })],
  [/^The panel is showing another code\. Try again in (\d+) seconds?\.$/, (count) => t('lan.said.showing', { count })],
  [/^The panel has shown too many codes lately\. Try again in (\d+) minutes?\.$/, (count) => t('lan.said.tooMany', { count })],
  [/^The panel can't show a code right now\.$/, () => t('lan.said.unavailable')],
  [/^Setup over the network was closed on the panel just now\./, () => t('lan.said.closed')],
  [/^Pairing is off: Home Assistant has added this panel\./, () => t('lan.said.off')],
  [/^A network name is 1 to 32 bytes long /, () => t('lan.said.networkName')],
  [/^A Wi-Fi password is at most 63 bytes long /, () => t('lan.said.password')],
  [/^The panel's Wi-Fi is turned off, and it can't turn it on itself\./, () => t('lan.said.wifiOff')],
  [/^The panel is on a network already\./, () => t('lan.said.online')],
  // Improv's (@glassworks/improv-serial, errorMessage and stateMessage), for a network sent over USB
  [/^The panel could not join that network\./, () => t('lan.said.notJoined')],
  [/^The panel isn't ready to set up Wi-Fi right now\.$/, () => t('lan.said.notReady')],
  [/^Something went wrong on the panel\.$/, () => t('lan.said.failed')],
  [/^That doesn't look like a web address /, () => t('ha.error.notAnAddress')],
];

export function panelSaid(answer: string): string {
  for (const [said, text] of ANSWERS) {
    const m = said.exec(answer);
    if (m) return text(Number(m[1]));
  }
  return answer;
}
