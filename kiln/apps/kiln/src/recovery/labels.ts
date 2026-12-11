// The recovery steps' default labels, where a frame gives none of its own (RecoveryData `labels`). Made texts
// (i18n/made.ts): the chips under the drawing show them in the person's language.
import { kilnText as t } from '../i18n/kiln';

export const LABELS: Record<string, string> = {
  screws: t('recovery.step.screws'), cover: t('recovery.step.cover'), hold: t('recovery.step.hold'),
  plug: t('recovery.step.plug'), cord: t('recovery.step.cord'), power: t('recovery.step.power'),
};
