// Why a backup can't undo the install, as kiln-core's checkRestorable or readBackupZip/readNamedBackupZip says it.
// The checks speak English and stay as they are; their sentences have keys here, so the screen shows them in the
// person's language (made.ts). A reason this doesn't know shows as the check gave it. `backupReason` has its first
// letter a capital and no full stop so it fits into a longer sentence (`undo.backup.pickRefusedKept`, `undo.check.body`);
// `backupError` wraps recognized reasons as a standalone sentence with a full stop and leaves unknown messages as given.
import { kilnText as t } from '../i18n/kiln';
import { madeFrom } from '../i18n/made';

const parts = ([one = '', ...more]: readonly string[]): string =>
  more.reduce((first, last) => t('undo.reason.and', { first, last }, ['first']), one);

export function backupReason(message: string): string {
  const reason = message && `${message.charAt(0).toUpperCase()}${message.slice(1).replace(/\.$/, '')}`;
  const wrongModel = /^This backup is for (.+)\. Choose the one Kiln saved for this device\. Its name starts with ([\w.-]+), unless you renamed it$/.exec(reason);
  if (wrongModel) {
    const [, device = '', prefix = ''] = wrongModel;
    return t('undo.reason.wrongModel', { device, prefix });
  }
  const notKiln = /^This ZIP isn't a Kiln backup\. Choose the one Kiln saved for this device\. Its name starts with ([\w.-]+), unless you renamed it$/.exec(reason)?.[1];
  if (notKiln) return t('undo.reason.notKiln', { prefix: notKiln });
  const wrongPrefix = /^Choose the ZIP Kiln saved for this device\. Its name starts with ([\w.-]+), unless you renamed it$/.exec(reason)?.[1];
  if (wrongPrefix) return t('undo.reason.wrongPrefix', { prefix: wrongPrefix });
  const missing = /^This backup is missing (.+)$/.exec(reason)?.[1]?.split(' and ') ?? [];
  if (missing.length && missing.every((name) => /^[\w-]+$/.test(name))) return t('undo.reason.missing', { parts: parts(missing) }, ['parts']);
  if (reason === t('undo.reason.later')) return t('undo.reason.later');
  const changed = /^This backup's (.+) is already modified, so please choose the backup made before Glassworks was installed on your panel's current firmware$/.exec(reason)?.[1];
  return changed ? t('undo.reason.changed', { part: changed }) : reason;
}

export function backupError(message: string): string {
  const reason = backupReason(message);
  return madeFrom(reason) ? t('undo.reason.sentence', { reason }, ['reason']) : message;
}
