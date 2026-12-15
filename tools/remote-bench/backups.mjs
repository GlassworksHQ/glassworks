// Backups come from a completed owner read. A control-side upload (including the new
// image to flash) is never evidence of what was on the device.
import { createHash } from 'node:crypto';

function pathTarget(path) {
  return path.match(/^\/dev\/block\/(?:[^/]+\/)*by-name\/([\w.-]+)$/)?.[1] ?? path;
}

export function readTarget(transport, command) {
  if (transport === 'fastboot') return command.match(/^read-blob\s+([\w.-]+)$/)?.[1];
  if (transport === 'adb') {
    const path = command.match(/^pull-blob\s+(\/\S+)(?:\s+\d+)?$/)?.[1];
    if (path) return pathTarget(path);
  }
  if (transport === 'rockusb') {
    const range = command.match(/^read-blob\s+(0x[\da-f]+|\d+)\s+(0x[\da-f]+|\d+)$/i);
    if (range) return 'sectors:' + Number(range[1]) + '+' + Number(range[2]);
  }
}

export function writeTargets(cmd) {
  const targets = new Set();
  for (const m of cmd.matchAll(/\b(?:flash-blob|fastboot\s+(?:flash|erase))\s+([\w.-]+)/gi)) targets.add(m[1]);
  for (const m of cmd.matchAll(/(?:\bof=|\bpush-blob\s+\S+\s+\S+\s+|>>?\s*|\btee\s+)["']?(\/[^\s;"'|&]+)/gi)) targets.add(pathTarget(m[1]));
  if (/\b(?:saveenv|env\s+(?:save|erase))\b/i.test(cmd)) targets.add('env');
  for (const m of cmd.matchAll(/\bmmc\s+(?:write\s+\S+|erase)\s+((?:0x)?[\da-f]+)\s+((?:0x)?[\da-f]+)\b/gi)) {
    targets.add('sectors:' + parseInt(m[1], 16) + '+' + parseInt(m[2], 16));
  }
  if (/\b(?:pm|cmd\s+package|setprop\s+persist\.|settings|dpm)\b/i.test(cmd)) targets.add('userdata');
  for (const m of cmd.matchAll(/\b(?:rm|mv|cp)\s+([^;|&"']+)/g)) {
    const args = m[1]
      .trim()
      .split(/\s+/)
      .filter(a => !a.startsWith('-'));
    for (const path of m[0].startsWith('cp ') ? args.slice(-1) : args) targets.add(pathTarget(path));
  }
  return [...targets];
}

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
