// Sentences the device flows share that name the device and, where the browser lists it under another name (`listed`),
// that name too: each a whole sentence per case, never "pick …" spliced into another (kiln-core's pickInList is the
// log's). Made outside React (i18n/made.ts), so a session's state can hold them as well as a screen.
import type { DeviceFrame } from '@glassworks/kiln-core';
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
