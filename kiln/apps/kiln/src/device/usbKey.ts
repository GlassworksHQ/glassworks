// This browser's adb key, or why Kiln can't have one. Without the reason, a browser that blocks site data looks like a
// USB port this computer refuses: both are a SecurityError that says "access denied".
import { KeyStorageError, type AdbKey } from '@glassworks/adb';
import { kilnText as t } from '../i18n/kiln';

/** This browser wouldn't read or save the key: site data is blocked, or its storage is full. `cause` has its words. */
export class KeyBlocked extends Error {
  override name = 'KeyBlocked';
}

/** Reading or making the key takes well under a second. */
const KEY_MS = 20_000;

/** Anything else that goes wrong, a damaged key or one that can't be made, stays the error it is. */
export async function usbKey(load: () => Promise<AdbKey>): Promise<AdbKey> {
  let timer: ReturnType<typeof setTimeout> | undefined;
  // a browser whose storage never answers: the same way out as one that refuses it
  const late = new Promise<never>((_, reject) => { timer = setTimeout(() => {
    const e: Error = new KeyStorageError('The saved ADB key could not be read in time.');
    reject(e);
  }, KEY_MS); });
  try { return await Promise.race([load(), late]); } catch (e) {
    console.error(e);
    if (!(e instanceof KeyStorageError)) throw e;
    throw new KeyBlocked(t('explain.keyBlocked.message', { title: t('explain.keyBlocked.title'), fix: t('explain.keyBlocked.fix') }, ['title', 'fix']), { cause: e });
  } finally { clearTimeout(timer); }
}
