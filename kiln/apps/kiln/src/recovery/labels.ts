// The recovery steps' default labels, where a frame gives none of its own (RecoveryData `labels`). Made texts
// (i18n/made.ts): the chips under the drawing show them in the person's language.
import { kilnText as t } from '../i18n/kiln';

export const LABELS: Record<string, string> = {
  screws: t('recovery.step.screws'), cover: t('recovery.step.cover'), uart: t('recovery.step.uart'), hold: t('recovery.step.hold'),
  plug: t('recovery.step.plug'), cord: t('recovery.step.cord'), power: t('recovery.step.power'),
};

/** The drawing's own words (player.ts `mount`): English here; the screen passes its language's. */
export interface PlayerWords {
  hold: string;
  wiring: string;
  vcc: string;
  uartTitle(label: string, voltage: number): string;
}

export const PLAYER_WORDS: PlayerWords = {
  hold: t('recovery.hold'),
  wiring: t('recovery.uart.wiring'), vcc: t('recovery.uart.vcc'),
  uartTitle: (label, voltage) => t('recovery.uart.title', { label, voltage }),
};
