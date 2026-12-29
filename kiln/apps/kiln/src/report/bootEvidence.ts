// Diagnostic reads use a copy captured by this exact attempt. There is no USB fallback, file picker,
// arbitrary path or authority to write. A temporary copy can only answer a local question.
import { BackupStore, toHex, verifyStoredFile, type BackupFile, type BackupMeta } from '@glassworks/kiln-core';
import { digest, maxBoot, type FollowUp } from '../../../../../gather/worker/public/kiln-report.mjs';

export interface BootRef {
  id: string;
  frame: string;
  size: number;
  sha256: string;
}
export interface BootEvidence {
  kind: 'temporary' | 'verified';
  ref?: BootRef;
  read: () => Promise<Uint8Array | undefined>;
}

const magic = (bytes: Uint8Array, start: number, tag: string) =>
  start >= 0 &&
  start + tag.length <= bytes.length &&
  new TextDecoder().decode(bytes.subarray(start, start + tag.length)) === tag;

export function originalRef(frame: string, meta: BackupMeta): BootRef | undefined {
  const files = meta.files.filter((f) => f.part === 'boot');
  const boot = files[0];
  if (
    meta.checkpoint ||
    meta.bootWasPatched !== false ||
    files.length !== 1 ||
    !boot ||
    !digest(boot.sha256) ||
    boot.size < 1660 ||
    boot.size > maxBoot
  )
    return;
  return { frame, id: meta.id, size: boot.size, sha256: boot.sha256 };
}

export function evidence(
  kind: BootEvidence['kind'],
  ref: BootRef,
  load: () => Promise<BackupFile | undefined>,
  current: () => boolean,
): BootEvidence {
  return {
    kind,
    ...(kind === 'verified' ? { ref } : {}),
    async read() {
      if (!current()) return;
      const file = await verifyStoredFile({ part: 'boot', size: ref.size, sha256: ref.sha256 }, await load(), ref.id);
      if (!current() || !magic(file.data, 0, 'ANDROID!')) return;
      return file.data;
    },
  };
}

/** A receipt reopened in the same browser can use only its recorded original. No lookup of the newest backup. */
export function reopenOriginal(ref: BootRef): BootEvidence {
  return evidence(
    'verified',
    ref,
    async () => {
      const { KILN } = await import('@glassworks/frames/kiln');
      if (!Object.hasOwn(KILN, ref.frame)) return;
      const load = KILN[ref.frame];
      if (!load) return;
      const entry = await load();
      if (entry.kind !== 'wizard' || !entry.frame.recipe.backup.restore.includes('boot')) return;
      const store = new BackupStore(entry.frame.recipe.backup.db);
      const meta = (await store.list()).find((m) => m.id === ref.id);
      const original = meta && originalRef(ref.frame, meta);
      if (!meta || original?.sha256 !== ref.sha256 || original.size !== ref.size) return;
      return store.file(meta, 'boot');
    },
    () => true,
  );
}

export const sha256 = async (data: Uint8Array) =>
  toHex(await crypto.subtle.digest('SHA-256', data as Uint8Array<ArrayBuffer>));

// Read the declared blocks independently of the trailing-data refusal. Never call the repacker,
// relax its checks or treat this diagnostic interpretation as eligibility to install.
function blocks(data: Uint8Array) {
  if (data.length < 1660 || data.length > maxBoot || !magic(data, 0, 'ANDROID!')) return;
  const view = new DataView(data.buffer, data.byteOffset, data.length);
  const number = (at: number) => view.getUint32(at, true);
  const page = number(36),
    version = number(40);
  if (version > 2 || ![2048, 4096, 8192, 16384].includes(page)) return;
  let end = page;
  const parts: Uint8Array[] = [];
  for (const at of [8, 16, 24, 1632, 1648].slice(0, version + 3)) {
    const size = number(at);
    if (end + size > data.length) return;
    if (at === 1632 && size && view.getBigUint64(1636, true) !== BigInt(end)) return;
    parts.push(data.subarray(end, end + size));
    end += Math.ceil(size / page) * page;
  }
  let limit = data.length;
  const footer = limit - 64;
  if (view.getUint32(footer) === 0x41564266) {
    // AVBf
    limit = Number(view.getBigUint64(footer + 20, false));
    const length = Number(view.getBigUint64(footer + 28, false));
    if (limit + length > footer || !magic(data, limit, 'AVB0')) return;
  }
  const second = parts.at(2);
  if (end > limit || !second) return;
  return { second, dtb: parts.at(4), page, end, limit };
}

async function probe(data: Uint8Array, kind: 'blocks' | 'logo') {
  const layout = blocks(data);
  if (!layout) return 'unknown';
  if (kind === 'logo') {
    try {
      const { parseRsce } = await import('@glassworks/bootpatch');
      const resources = parseRsce(layout.second);
      return resources.entries.some((entry) => entry.path === 'logo_kernel.bmp') ? 'present' : 'absent';
    } catch {
      return 'unknown';
    }
  }
  const { dtb, page, end, limit } = layout;
  if (!dtb || dtb.length < 40 || !dtb.some((b) => b !== 0)) return 'unknown';
  // A bounded scan of page-aligned candidates. Pathological input yields unknown, never a guess.
  let budget = 2 * data.length;
  for (let at = end; at + dtb.length <= limit; at += page) {
    if (data[at] !== dtb[0]) continue;
    if ((budget -= dtb.length) < 0) return 'unknown';
    if (dtb.every((b, i) => data[at + i] === b)) return 'present';
  }
  return 'absent';
}

export async function inspectEvidence(source: BootEvidence | undefined, ask: FollowUp) {
  if (!source || (source.kind !== 'verified' && ask.kind !== 'blocks' && ask.kind !== 'logo')) return;
  const data = await source.read();
  if (!data) return;
  if (ask.kind === 'blocks' || ask.kind === 'logo') return { value: await probe(data, ask.kind) };
  const sha = await sha256(data);
  if (ask.kind === 'compare')
    return digest(ask.reference) ? { value: sha === ask.reference ? 'same' : 'different' } : undefined;
  if (ask.kind === 'checksum') return { value: sha };
  if (data.length <= maxBoot) return { value: sha, size: data.length };
}
