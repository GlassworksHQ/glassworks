// Whether updates install with nobody at an Android device, as the install read it back (issue 422): a word and a line for
// Done, the same for every frame over USB debugging. Made outside React (i18n/made.ts), so a screen shows them in its language.
import type { SilentWords, UsbFrame, UsbSilentUpdates } from '@glassworks/kiln-core';
import { kilnText as t } from '../i18n/kiln';

/** Null where this build doesn't ask. Without `u`, Kiln didn't read it. */
export function usbUpdates({ the, silentLines }: Pick<UsbFrame, 'the' | 'silentLines'>, u: UsbSilentUpdates | undefined, release: string): SilentWords | null {
  const unconfirmed: SilentWords = { word: t('usb.updates.unconfirmed'), tone: 'n', line: t('usb.updates.line.unknown', { the }) };
  switch (u?.state) {
    case undefined: return unconfirmed;
    case 'allowed': return { word: t('usb.grant.on'), tone: 'y', line: t('usb.updates.line.allowed', { the }) };
    case 'old-android': return { word: t('usb.updates.tap'), tone: 'n', line: t('usb.updates.line.old', { the, release }) };
    case 'declined': return { word: t('usb.updates.tap'), tone: 'n', line: t('usb.updates.line.declined', { the }) };
    case 'refused':
      if (u.line === silentLines.off) return { word: t('usb.grant.refused'), tone: 'w', line: t('usb.updates.line.off', { the }) };
      if (u.line === silentLines.allowed) return { word: t('usb.updates.stillOn'), tone: 'w', line: t('usb.updates.line.stillOn', { the }) };
      return unconfirmed;
    case 'not-asked': return null;
  }
}
