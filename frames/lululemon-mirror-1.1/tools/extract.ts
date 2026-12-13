import type { Panel } from '@glassworks/adb';
import { hex, Sha256 } from '@glassworks/ext4';
import { checkHeader, chunkSize, layout, parts, Problem, validSize, type Part } from './images.ts';

export type Source = {
  part: Part;
  size: number;
  read: (signal: AbortSignal) => AsyncIterable<Uint8Array>;
};
export type Inspection = { sources: Source[]; report: string };

export async function* chunks(file: Blob, signal: AbortSignal) {
  for (let i = 0; i < file.size; i += chunkSize) {
    signal.throwIfAborted();
    yield new Uint8Array(await file.slice(i, i + chunkSize).arrayBuffer());
  }
}

export async function inspectBackup(file: Blob): Promise<Inspection> {
  const ranges = layout(new Uint8Array(await file.slice(0, 32768).arrayBuffer()), file.size);
  const sources = parts.map(part => {
    const { start, size } = ranges[part];
    const image = file.slice(start, start + size);
    return { part, size, read: (signal: AbortSignal) => chunks(image, signal) };
  });
  return { sources, report: 'Local image · Mirror-compatible layout\nPrimary GPT checksums passed. The layout alone cannot identify the hardware.' };
}

const apps = {
  Settings: ['com.android.settings'],
  'Package installer': ['com.android.packageinstaller', 'com.google.android.packageinstaller'],
  'Permission controller': ['com.android.permissioncontroller', 'com.google.android.permissioncontroller'],
  'Managed provisioning': ['com.android.managedprovisioning'],
  'Android Provision': ['com.android.provision'],
  'Setup wizard': ['com.google.android.setupwizard', 'com.android.setupwizard'],
  'Mirror launcher': ['com.mirror.launcher'],
};

type Reader = Pick<Panel, 'run' | 'pullChunks'>;

export async function inspectAndroid(panel: Reader, signal: AbortSignal): Promise<Inspection> {
  async function query(command: string) {
    const r = await panel.run(command, AbortSignal.any([signal, AbortSignal.timeout(10000)]));
    if (r.code < 0) throw new Problem('The USB session ended before Android replied. Reconnect the Mirror.');
    return r.code === 0 ? r.out.trim() : '';
  }
  if (await query('getprop ro.product.device') !== 'mirror_v1_1' ||
      await query('getprop ro.build.version.sdk') !== '29') {
    throw new Problem('Expected mirror_v1_1 on Android 10. No partition was opened.');
  }
  const report = ['Mirror 1.1 · Android 10 · ADB approved'];
  const packages = await query('pm list packages -s');
  const names = new Set(packages.split(/\r?\n/).filter(x => x.startsWith('package:')));
  if (names.size) {
    for (const [label, ids] of Object.entries(apps)) {
      report.push(label + (ids.some(id => names.has('package:' + id)) ? ' · name found' : ' · no standard name found'));
    }
  } else report.push('System app list unavailable');
  const sources: Source[] = [];
  for (const part of parts) {
    // Both the label and the base path are fixed here. Never interpolate text from USB.
    const path = '/dev/block/by-name/' + part;
    const bytes = await query('test -b ' + path + ' && test -r ' + path + ' && blockdev --getsize64 ' + path);
    const size = Number(bytes);
    if (!validSize(part, size)) {
      report.push(part + ' · read access or expected size unavailable');
      continue;
    }
    report.push(part + ' · ' + size + ' bytes');
    sources.push({ part, size, read: signal => panel.pullChunks(path, signal) });
  }
  return { sources, report: report.join('\n') };
}

type Progress = (stage: 'Saving' | 'Verifying', bytes: number) => void;
type Destination = Pick<FileSystemFileHandle, 'getFile' | 'createWritable'>;

/** The browser stages writes until close. Never commit a short or unrecognized image. */
export async function saveImage(source: Source, dest: Destination, signal: AbortSignal, progress: Progress) {
  if ((await dest.getFile()).size) throw new Problem('Choose a new file. Existing files are protected.');
  signal.throwIfAborted();
  const sink = await dest.createWritable();
  const hash = new Sha256();
  let n = 0;
  const header = new Uint8Array(16384);
  try {
    for await (const data of source.read(signal)) {
      signal.throwIfAborted();
      if (n + data.length > source.size) throw new Problem('Source exceeded the expected partition size.');
      if (n < header.length) {
        header.set(data.subarray(0, header.length - n), n);
        if (n + data.length >= header.length) checkHeader(source.part, header);
      }
      hash.update(data);
      await sink.write(data as Uint8Array<ArrayBuffer>);
      n += data.length;
      progress('Saving', n);
    }
    signal.throwIfAborted();
    if (n !== source.size || n < header.length) throw new Problem('Incomplete image. The copy was discarded.');
    await sink.close();
  } catch (e) {
    await sink.abort().catch(() => {});
    throw e;
  }
  const digest = hex(hash.digest());
  const saved = await dest.getFile();
  const verify = new Sha256();
  let checked = 0;
  progress('Verifying', 0);
  if (saved.size !== n) throw new Problem('Saved file size changed. Discard this copy.');
  for await (const data of chunks(saved, signal)) {
    verify.update(data);
    checked += data.length;
    progress('Verifying', checked);
  }
  signal.throwIfAborted();
  if (checked !== n || hex(verify.digest()) !== digest) throw new Problem('SHA-256 mismatch. Discard this copy.');
  return digest;
}
