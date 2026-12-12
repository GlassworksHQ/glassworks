// macOS, read-only on an already exposed, unmounted USB disk. No USB mode or device changes.
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { open, type FileHandle } from 'node:fs/promises';
import { basename } from 'node:path';
import { pathToFileURL } from 'node:url';
import { checkHeader, chunkSize, layout, MiB, Problem, type Range } from './images.ts';

type Disk = {
  Whole: boolean; Internal: boolean; BusProtocol: string; DeviceBlockSize: number;
  TotalSize: number; DeviceNode: string; MountPoint?: string;
};
function plist(args: string[]) {
  const input = execFileSync('/usr/sbin/diskutil', args, { stdio: ['ignore', 'pipe', 'ignore'] });
  return JSON.parse(execFileSync('/usr/bin/plutil', ['-convert', 'json', '-o', '-', '-'], { input, encoding: 'utf8' }));
}
export function checkDisk(path: string, d: Disk) {
  if (!/^\/dev\/disk[0-9]+$/.test(path) || d.DeviceNode !== path || d.Whole !== true ||
      d.Internal !== false || d.BusProtocol !== 'USB' || d.DeviceBlockSize !== 512 || d.MountPoint ||
      !Number.isSafeInteger(d.TotalSize) || d.TotalSize < 13 * 1024 * MiB || d.TotalSize > 17 * 1024 * MiB) {
    throw new Problem('Expected an unmounted external USB whole disk matching Mirror 1.1 capacity.');
  }
}
function diskSize(path: string) {
  if (process.platform !== 'darwin' || !/^\/dev\/disk[0-9]+$/.test(path)) {
    throw new Problem('Select a macOS whole disk such as /dev/diskN. No partition or internal disk is accepted.');
  }
  const info: Disk = plist(['info', '-plist', path]);
  checkDisk(path, info);
  const list = plist(['list', '-plist', path]);
  if (!Array.isArray(list.AllDisks) || !list.AllDisks.includes(path.slice(5))) throw new Problem('Cannot confirm disk layout.');
  for (const id of list.AllDisks) {
    if (plist(['info', '-plist', '/dev/' + id]).MountPoint) {
      throw new Problem('A volume is mounted. Stop and check the source. Never initialize or repair it.');
    }
  }
  return info.TotalSize;
}

async function read(file: FileHandle, start: number, size: number) {
  const data = Buffer.allocUnsafe(size);
  let n = 0;
  while (n < size) {
    const { bytesRead } = await file.read(data, n, size - n, start + n);
    if (!bytesRead) throw new Problem('Unexpected end of source. Discard any incomplete copy.');
    n += bytesRead;
  }
  return data;
}

async function digest(file: FileHandle, range: Range, label: string, output?: FileHandle) {
  const sha = createHash('sha256');
  for (let n = 0; n < range.size; n += chunkSize) {
    const data = await read(file, range.start + n, Math.min(chunkSize, range.size - n));
    sha.update(data);
    if (output) await output.writeFile(data);
    if (process.stderr.isTTY) process.stderr.write('\r' + label + ' ' + Math.floor(100 * (n + data.length) / range.size) + '%   ');
  }
  if (process.stderr.isTTY) process.stderr.write('\n');
  return sha.digest('hex');
}

export async function copyDisk(src: FileHandle, size: number, dest: string, whole: boolean) {
  const ranges = layout(new Uint8Array(await read(src, 0, 32768)), size);
  for (const part of ['boot_a', 'super'] as const) checkHeader(part, await read(src, ranges[part].start, 16384));
  const range = whole ? { start: 0, size } : ranges.super;
  const output = await open(dest, 'wx+', 0o600);
  try {
    const expected = await digest(src, range, 'Copying', output);
    await output.sync();
    if ((await output.stat()).size !== range.size ||
        await digest(output, { start: 0, size: range.size }, 'Checking file') !== expected ||
        await digest(src, range, 'Re-reading USB') !== expected) {
      throw new Problem('Verification failed. Discard the output file.');
    }
    return expected;
  } finally {
    await output.close();
  }
}

async function main() {
  const [device, dest, option] = process.argv.slice(2);
  const whole = option === '--whole';
  if (!device || !dest || process.argv.length !== (whole ? 5 : 4) ||
      basename(dest) !== (whole ? 'mirror-user-area.img' : 'super.img')) {
    throw new Problem('Usage: node backup.ts /dev/diskN /private/folder/super.img\nOr: node backup.ts /dev/diskN /private/folder/mirror-user-area.img --whole');
  }
  const size = diskSize(device);
  const src = await open(device, 'r');
  try {
    if (!(await src.stat()).isBlockDevice() || diskSize(device) !== size) throw new Problem('Disk changed. Stop.');
    const checksum = await copyDisk(src, size, dest, whole);
    console.log('Verified against a second source read. Keep this file and checksum private.\nSHA-256 ' + checksum);
  } finally {
    await src.close();
  }
}
if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main().catch(e => {
    console.error(e instanceof Problem ? e.message : e.code === 'EEXIST' ? 'Destination already exists. Choose an empty folder.'
      : 'Copy failed. Check disk access and free space. Treat any incomplete file as unverified.');
    process.exitCode = 1;
  });
}
