// Sentences the device flows share that name the device and, where the browser lists it under another name (`listed`),
// that name too: each a whole sentence per case, never "pick …" spliced into another (kiln-core's pickInList is the
// log's). Made outside React (i18n/made.ts), so a session's state can hold them as well as a screen.
import { fmtSize, type DeviceCheck, type DeviceFrame, type Installed } from '@glassworks/kiln-core';
import type { AppInstall } from '../wizard/state';
import { kilnText as t } from '../i18n/kiln';

type D = Pick<DeviceFrame, 'the' | 'listed'>;

/** "Pick the device in the browser's list…": while the browser's list is open. */
export const picking = (d: D) => (d.listed ? t('device.picking.listed', { the: d.the, listed: d.listed }) : t('device.picking', { the: d.the }));

/** "Click Connect and pick the device in the browser's list." */
export const connectAndPick = (d: D) => (d.listed ? t('device.connectAndPick.listed', { the: d.the, listed: d.listed }) : t('device.connectAndPick', { the: d.the }));

/** "Then click Connect and pick …": after a step the person does first. */
export const thenConnectAndPick = (d: D) => (d.listed ? t('device.thenConnectAndPick.listed', { the: d.the, listed: d.listed }) : t('device.thenConnectAndPick', { the: d.the }));

/** A connect the person closed without picking. */
export const pickedNothing = (d: D) => (d.listed ? t('device.nothingPicked.listed', { the: d.the, listed: d.listed }) : t('device.nothingPicked', { the: d.the }));

/** While adb's list is open, on a device that asks to allow this computer. */
export const pickingThenAllow = (d: D) => (d.listed ? t('device.pickingThenAllow.listed', { the: d.the, listed: d.listed }) : t('device.pickingThenAllow', { the: d.the }));

/** What Android opened for the home button, as a sentence names it. */
export const opened = (f?: string) => (!f ? t('app.opened.nothing') : /ResolverActivity|ChooserActivity/.test(f) ? t('app.opened.list') : f.split('/')[0] ?? f);

/** What set-up is told of an install of the app alone: with `homeLeft`, when the home button doesn't open Glassworks yet. */
export const appInstallOf = ({ home, heldHomes, homeCheck }: Installed): AppInstall => {
  if (home === 'set') return {};
  return { homeLeft: heldHomes.length ? { held: heldHomes.join(', ') } : { ...(homeCheck.focused && { opened: homeCheck.focused }) } };
};

/** A check's words. One the page has no name for stays as its frame says it. */
export function checkWords({ id, what, found, need, ok, bytes, least }: DeviceCheck): Pick<DeviceCheck, 'what' | 'found' | 'need'> {
  if (!id) return { what, found, need };
  // two sizes that round to the same are said in bytes, or the line would contradict itself
  const close = !ok && bytes !== undefined && least !== undefined && bytes !== least && fmtSize(bytes) === fmtSize(least);
  const size = (n: number) => (close ? `${n} B` : fmtSize(n));
  // large enough, and refused all the same: the frame's own words say why
  const small = least !== undefined && (bytes ?? 0) < least;
  return {
    what: t(`check.${id}`),
    found: bytes !== undefined ? size(bytes) : /^(?:unknown|not reported)$/.test(found) ? t('check.unread') : found,
    need: small ? t('check.atLeast', { size: size(least) }) : need,
  };
}
