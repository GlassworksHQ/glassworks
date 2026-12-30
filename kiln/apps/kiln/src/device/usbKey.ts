// This browser's adb key, or why Kiln can't have one. Without the reason, a browser that blocks site data looks like a
// USB port this computer refuses: both are a SecurityError that says "access denied".
import { KeyStorageError, type AdbKey } from '@glassworks/adb';
import { kilnText as t } from '../i18n/kiln';

/** This browser wouldn't read or save the key: site data is blocked, or its storage is full. `cause` has its words. */
export class KeyBlocked extends Error {
  override name = 'KeyBlocked';
}

/** Anything else that goes wrong, a damaged key or one that can't be made, stays the error it is. */
export async function usbKey(load: () => Promise<AdbKey>): Promise<AdbKey> {
  try { return await load(); } catch (e) {
    console.error(e);
    if (!(e instanceof KeyStorageError)) throw e;
    throw new KeyBlocked(t('explain.keyBlocked.message', { title: t('explain.keyBlocked.title'), fix: t('explain.keyBlocked.fix') }, ['title', 'fix']), { cause: e });
  }
}
