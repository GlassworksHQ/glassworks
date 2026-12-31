// What the panel answers while a browser pairs with it (LanSetup.kt, POST /setup/pair). It answers in English, because it
// doesn't know the browser's language. Each answer has a key here, so the page shows it in that language (made.ts). An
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
];

export function panelSaid(answer: string): string {
  for (const [said, text] of ANSWERS) {
    const m = said.exec(answer);
    if (m) return text(Number(m[1]));
  }
  return answer;
}
