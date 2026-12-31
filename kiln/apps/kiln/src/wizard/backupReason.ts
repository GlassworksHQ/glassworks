// Why a backup can't undo the install, as kiln-core's checkRestorable says it. The check speaks English and stays as it
// is; its sentences have keys here, so the screen shows them in the person's language (made.ts). A reason this doesn't
// know shows as the check gave it. Its first letter a capital and no full stop: it goes into a longer sentence.
import { kilnText as t } from '../i18n/kiln';

const parts = (names: readonly string[]): string =>
  names.length < 2 ? names[0] ?? '' : t('undo.reason.and', { first: parts(names.slice(0, -1)), last: names.at(-1)! }, ['first']);

export function backupReason(message: string): string {
  const reason = message && `${message.charAt(0).toUpperCase()}${message.slice(1).replace(/\.$/, '')}`;
  const missing = /^This backup is missing ([\w-]+(?: and [\w-]+)*)$/.exec(reason)?.[1];
  if (missing) return t('undo.reason.missing', { parts: parts(missing.split(' and ')) }, ['parts']);
  if (reason === t('undo.reason.later')) return t('undo.reason.later');
  const changed = /^This backup's (.+) is already modified, so please choose the backup made before Glassworks was installed on your panel's current firmware$/.exec(reason)?.[1];
  return changed ? t('undo.reason.changed', { part: changed }) : reason;
}
