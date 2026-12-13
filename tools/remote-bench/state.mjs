import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { redact } from './policy.mjs';

// Explicit opt-in. Never persist a session credential, live device handle or read grant.
export function openState(dir, token) {
  const root = dir && join(dir, createHash('sha256').update(token).digest('hex'));
  if (root) mkdirSync(root, { recursive: true, mode: 0o700 });
  const file = root && join(root, 'session.json');
  const saved = file && existsSync(file) ? JSON.parse(readFileSync(file, 'utf8')) : {};
  const proposals = new Map(saved.proposals);
  const entries = saved.entries ?? [];
  const blobs = new Map(saved.blobs);
  for (const p of proposals.values()) {
    if (p.status === 'running') {
      delete p.tab;
      p.status = 'error';
      p.error = 'Relay restarted during execution. Check the device before retrying.';
      p.finishedAt = new Date().toISOString();
      entries.push({ at: p.finishedAt, kind: 'error', title: redact(p.title), error: p.error });
    }
  }
  function save() {
    if (!file) return;
    writeFileSync(file + '.tmp', JSON.stringify({ proposals: [...proposals], entries, blobs: [...blobs] }), { mode: 0o600 });
    renameSync(file + '.tmp', file);
  }
  return {
    proposals,
    entries,
    save,
    put(id, data, sha256) {
      if (root) writeFileSync(join(root, id), data, { mode: 0o600, flag: 'wx' });
      blobs.set(id, { size: data.length, sha256, data: root ? undefined : data });
      save();
    },
    info: id => blobs.get(id),
    get(id) {
      const b = blobs.get(id);
      return b && { ...b, data: b.data ?? readFileSync(join(root, id)) };
    },
    delete(id) {
      if (!blobs.delete(id)) return false;
      save();
      if (root) rmSync(join(root, id), { force: true });
      return true;
    },
  };
}
