// Backups come from a completed owner read. A control-side upload (including the new
// image to flash) is never evidence of what was on the device.
import { createHash } from 'node:crypto';

import { readTarget, writeTargets } from './targets.mjs';
export { readTarget, writeTargets };

export function verifyBackups(store, proposal, tab) {
  const targets = new Set(proposal.commands.flatMap(writeTargets));
  if (!targets.size) throw Error('Cannot identify the write target. Use a named partition or an explicit file destination.');
  if (!Array.isArray(proposal.backups) || !proposal.backups.length) throw Error('A verified backup is required for each write target.');
  const verified = [];
  for (const ref of proposal.backups) {
    const meta = store.info(ref?.id);
    const read = store.proposals.get(meta?.source?.proposal);
    const result = read?.results?.[meta?.source?.index];
    const target = result && readTarget(read.transport, result.cmd);
    if (
      !target ||
      read.status !== 'completed' ||
      read.impact !== 'read-only' ||
      result.blob?.id !== ref.id ||
      !meta.size ||
      meta.sha256 !== ref.sha256 ||
      (tab !== undefined && meta.source.tab !== tab)
    ) {
      throw Error('Backup must be a completed read from this owner tab with the matching SHA-256.');
    }
    if (!targets.delete(target)) throw Error('Backup does not match the write target.');
    const data = store.get(ref.id).data;
    if (data.length !== meta.size || createHash('sha256').update(data).digest('hex') !== meta.sha256) {
      throw Error('Backup integrity check failed.');
    }
    verified.push({ target, id: ref.id, sha256: meta.sha256, size: meta.size });
  }
  if (targets.size) throw Error('Missing matching backup for a write target.');
  return verified;
}
