import { Sha256, hex } from '@glassworks/ext4';
import { FASTBOOT_BUF, type Fastboot } from '@glassworks/fastboot';
import type { BulkTransport } from '@glassworks/fel/transport';

type Source = (offset: number) => AsyncIterable<Uint8Array>;
type Destination = Pick<FileSystemWritableFileStream, 'write' | 'close' | 'abort'>;
export const memoryLimit = 64 * 1024 * 1024;

export function backupName(frame: string | undefined, target: string, digest = '') {
  const safe = (s: string) => s.replace(/[^\w.-]+/g, '-').slice(-72);
  return (
    [safe(frame || 'panel'), safe(target), new Date().toISOString().replace(/[:.]/g, '-'), digest.slice(0, 12)]
      .filter(Boolean)
      .join('-') + '.bin'
  );
}

export function downloadCopy(name: string, bytes: Uint8Array) {
  const link = document.createElement('a');
  link.href = URL.createObjectURL(new Blob([bytes as BlobPart]));
  link.download = name;
  link.click();
  setTimeout(() => {
    URL.revokeObjectURL(link.href);
  }, 30000);
}

export async function chooseDestination(name: string): Promise<Destination | undefined> {
  const picker = (
    window as Window & { showSaveFilePicker?: (o: { suggestedName: string }) => Promise<FileSystemFileHandle> }
  ).showSaveFilePicker;
  if (!picker) return;
  const file = await picker.call(window, { suggestedName: name });
  return file.createWritable();
}

// No unverified data is committed. A failed read resumes at the first byte
// not yet hashed. Errors from the disk, consent or connection checks are fatal.
export async function saveTwice(
  source: Source,
  disk: Destination | undefined,
  name: string,
  check: () => void,
  progress: (detail: string, fraction?: number) => void,
  size?: number,
  limit?: number,
) {
  const parts: Uint8Array[] = [];
  let digest = '';
  for (let round = 1; round <= 2; round++) {
    const hash = new Sha256();
    const started = Date.now();
    let done = 0,
      retries = 0;
    let complete = false;
    while (!complete) {
      check();
      const reader = source(done)[Symbol.asyncIterator]();
      try {
        for (;;) {
          check();
          let next;
          try {
            next = await reader.next();
          } catch {
            check();
            if (++retries > 3) throw Error('Could not resume the backup. Check the USB connection.');
            progress('Resuming read ' + round);
            await new Promise(resolve => setTimeout(resolve, 250));
            break;
          }
          check();
          if (next.done) {
            if (!done || (size !== undefined && done !== size)) throw Error('Incomplete backup.');
            complete = true;
            break;
          }
          const bytes = next.value;
          done += bytes.length;
          if (!disk && done > memoryLimit)
            throw Error('For backups over 64 MiB use desktop Chrome or Edge with file saving enabled.');
          if (done > (size ?? Infinity) || done > (limit ?? Infinity))
            throw Error('The read exceeded the expected size.');
          hash.update(bytes);
          if (round === 1) {
            if (disk) await disk.write(bytes as FileSystemWriteChunkType);
            else parts.push(bytes.slice());
          }
          const rate = (done * 1000) / Math.max(1, Date.now() - started);
          const remaining = size && (3 - round) * size - done;
          progress(
            'Read ' +
              round +
              ' of 2 · ' +
              (rate / 1048576).toFixed(1) +
              ' MiB/s · ' +
              (remaining === undefined ? 'Estimating time' : Math.ceil(remaining / rate) + ' s left'),
            size ? (round - 1 + done / size) / 2 : undefined,
          );
        }
      } finally {
        await reader.return?.();
      }
    }
    const sha = hex(hash.digest());
    if (round === 2 && digest !== sha) throw Error('The two reads did not match. The backup was not saved.');
    digest = sha;
    size = done;
  }
  check();
  if (size === undefined) throw Error('Incomplete backup.');
  if (disk) await disk.close();
  else {
    const bytes = new Uint8Array(size);
    let at = 0;
    for (const part of parts) {
      bytes.set(part, at);
      at += part.length;
    }
    downloadCopy(name, bytes);
  }
  return { size, sha256: digest };
}

// The A133 U-Boot upload extension shares Fastboot's existing bulk interface.
// Offset each bounded RAM read from the named partition, never from a caller's LBA.
export async function* fastbootChunks(fb: Fastboot, bulk: BulkTransport, part: string, size: number, offset: number) {
  if (!/^[a-z0-9_]+$/.test(part) || !size || size % 512 || size / 512 > 2 ** 32) throw Error('Invalid partition.');
  const packet = async () => {
    for (;;) {
      const text = new TextDecoder().decode(await bulk.inPacket(256));
      if (!/^(INFO|TEXT)/.test(text)) return text;
    }
  };
  await fb.oemRun('mmc dev 1');
  for (let at = offset; at < size; at += 4 * 1048576) {
    const n = Math.min(4 * 1048576, size - at);
    await fb.oemRun('part start mmc 1 ' + part + ' s');
    await fb.oemRun('setexpr s $s + ' + (at / 512).toString(16));
    await fb.oemRun('mmc read ' + FASTBOOT_BUF.toString(16) + ' $s ' + (n / 512).toString(16));
    await fb.oemRun('setenv fastboot_upload_size ' + n.toString(16));
    await bulk.out(new TextEncoder().encode('upload'));
    const response = await packet();
    if (!/^DATA[\da-f]{8}$/i.test(response) || parseInt(response.slice(4), 16) !== n)
      throw Error('Unexpected Fastboot size.');
    const data = await bulk.in(n, 120000);
    if (data.length !== n || !(await packet()).startsWith('OKAY')) throw Error('Incomplete Fastboot upload.');
    yield data;
  }
}
