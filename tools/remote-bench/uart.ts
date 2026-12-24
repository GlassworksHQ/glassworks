import type { Range } from './device-policy.mjs';

export function serialState(tail: string, prompt = '') {
  // eslint-disable-next-line no-control-regex -- strips ANSI sequences before reading the console state
  const clean = tail.replace(/\x1b\[[\d;?]*[a-z]/gi, '').replace(/\r/g, '\n');
  for (const raw of clean.split('\n').reverse()) {
    const line = raw.trim();
    if (!line) continue;
    if (/[#$]$/.test(line) || /^(?:<\d>)?\[\s*\d+\.\d+\]|^Linux version /i.test(line)) return 'linux';
    if (line.endsWith('=>') || (prompt.trim() && line.endsWith(prompt.trim()))) return 'uboot';
    if (/Hit any key to stop autoboot/i.test(line)) return 'autoboot';
    if (/resetting|rebooting|restarting system|(?:^|=>\s*)reset\b|^U-Boot\b|starting kernel|^BootROM/i.test(line))
      return 'unknown';
  }
}

export function crc32(bytes: Uint8Array) {
  let crc = -1;
  for (const byte of bytes) {
    crc ^= byte;
    for (let i = 0; i < 8; i++) crc = (crc >>> 1) ^ (crc & 1 ? 0xedb88320 : 0);
  }
  return ~crc >>> 0;
}

const hex = (n: number) => n.toString(16);
const chunk = 1024;
type Send = (command: string, checkEcho?: boolean) => Promise<string>;
type Progress = (detail: string, fraction: number) => void;

function dump(text: string, base: number, size: number) {
  const bytes = new Uint8Array(size);
  let at = 0;
  for (const line of text.split(/[\r\n]+/)) {
    // eslint-disable-next-line security/detect-unsafe-regex -- fixed repeat counts between separators: linear
    const row = /^\s*([\da-f]+):\s+((?:[\da-f]{2} ){15}[\da-f]{2})(?:\s|$)/i.exec(line);
    const [, offset, hexBytes] = row ?? [];
    if (!offset || !hexBytes) continue;
    if (at >= size || parseInt(offset, 16) !== base + at) return;
    for (const b of hexBytes.split(' ')) bytes[at++] = parseInt(b, 16);
  }
  return at === size ? bytes : undefined;
}

async function checksum(send: Send, base: number, size: number) {
  const out = await send('crc32 ' + hex(base) + ' ' + hex(size));
  const [, from, to, sum] =
    /CRC32 (?:for|from) (?:0x)?([\da-f]+)\s*(?:\.\.\.|-)\s*(?:0x)?([\da-f]+)\s*(?:==>|=)\s*([\da-f]{8})\b/i.exec(out) ?? [];
  if (!from || !to || !sum || parseInt(from, 16) !== base || parseInt(to, 16) !== base + size - 1)
    throw Error('U-Boot did not confirm the RAM checksum.');
  return parseInt(sum, 16);
}

async function select(send: Send, device: string) {
  const [dev, part] = device.split('.');
  const reply = await send('mmc dev ' + dev + ' ' + part);
  // eslint-disable-next-line security/detect-unsafe-regex -- each repeat is separated by literal text: linear
  const current = /mmc\s*(\d+)(?:\s*\(part\s*(\d+)\))?\s+is current device/i.exec(reply);
  if (current?.[1] !== dev || (current.at(2) ?? reply.match(/switch to partitions #(\d+), OK/i)?.[1]) !== part)
    throw Error('U-Boot did not confirm the selected MMC device and partition.');
}

async function buffer(send: Send, length: number, address?: number) {
  if (!address) {
    const reply = await send('printenv loadaddr kernel_addr_r');
    for (const pattern of [/^loadaddr=(?:0x)?([a-f0-9]+)\s*$/im, /^kernel_addr_r=(?:0x)?([a-f0-9]+)\s*$/im]) {
      const value = pattern.exec(reply)?.[1];
      if (value) {
        address = parseInt(value, 16);
        break;
      }
    }
  }
  if (!address || address % 4 || address + length > 2 ** 32) throw Error('No usable U-Boot RAM address.');
  return address;
}

async function blocks(send: Send, kind: 'read' | 'write' | 'erase', range: Range, base?: number) {
  const cmd = ['mmc', kind, ...(base ? [hex(base)] : []), hex(range.start), hex(range.count)].join(' ');
  const out = await send(cmd, true);
  const ok = /(\d+) blocks (read|written|erased): OK\b/i.exec(out);
  if (Number(ok?.[1]) !== range.count || ok?.[2] !== { read: 'read', write: 'written', erase: 'erased' }[kind])
    throw Error('U-Boot did not confirm the full MMC ' + kind + '. Check the panel before continuing.');
}

// One independent pass. A corrupted dump never becomes input to the terminal,
// the redactor or the result. Retry only an incomplete or corrupt chunk.
export async function readMmc(send: Send, range: Range, progress: Progress) {
  await select(send, range.device);
  const length = range.count * 512;
  const base = await buffer(send, length, range.address);
  const data = new Uint8Array(length);
  for (let off = 0; off < length; off += chunk) {
    const size = Math.min(chunk, length - off);
    const addr = base + off;
    for (let attempt = 0; ; attempt++) {
      if (attempt === 3) throw Error('Serial data was incomplete or failed the checksum. No backup was made.');
      await blocks(send, 'read', { ...range, start: range.start + off / 512, count: size / 512 }, addr);
      const text = await send('md.b ' + hex(addr) + ' ' + hex(size));
      const bytes = dump(text, addr, size);
      if (!bytes || crc32(bytes) !== (await checksum(send, addr, size))) continue;
      data.set(bytes, off);
      break;
    }
    progress('Reading MMC', (off + size) / length);
  }
  return data;
}

export function originalBlocks(range: Range, backups: { range: Range; bytes: Uint8Array }[]) {
  const data = new Uint8Array(range.count * 512);
  for (let block = range.start; block < range.start + range.count; ) {
    const source = backups.find(
      b =>
        b.range.device === range.device &&
        b.range.start <= block &&
        block < b.range.start + b.range.count &&
        b.range.count * 512 === b.bytes.length,
    );
    if (!source) throw Error('Back up every block on this connection before writing.');
    const n = Math.min(range.start + range.count, source.range.start + source.range.count) - block;
    const start = (block - source.range.start) * 512;
    data.set(source.bytes.subarray(start, start + n * 512), (block - range.start) * 512);
    block += n;
  }
  return data;
}

export async function writeMmc(
  send: Send,
  range: Range,
  progress: Progress,
  original: Uint8Array,
  bytes?: Uint8Array,
  sources: Range[] = [],
) {
  await select(send, range.device);
  const length = range.count * 512;
  const scratch = await buffer(send, bytes ? length * 2 : length);
  const base = bytes ? scratch : range.address;
  const back = bytes || base === scratch ? scratch + length : scratch;
  if (
    back + length > 2 ** 32 ||
    (base && back < base + length && base < back + length) ||
    sources.some(r => r.address && r.address < back + length && back < r.address + r.count * 512)
  )
    throw Error('The read-back buffer overlaps the data to write.');
  // A UART adapter can stay attached across a panel swap. Check this
  // exact range again before loading or writing any replacement.
  await blocks(send, 'read', range, back);
  if (original.length !== length || (await checksum(send, back, length)) !== crc32(original))
    throw Error('These blocks changed after the backup. Check the panel and back it up again.');
  if (bytes) {
    if (bytes.length !== length) throw Error('Incorrect MMC image length.');
    const words = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    for (let off = 0; off < length; off += 4) {
      await send('mw.l ' + hex(scratch + off) + ' ' + hex(words.getUint32(off, true)), true);
      progress('Loading RAM', off / length);
    }
  }
  if (base) {
    const expected = await checksum(send, base, length);
    if (bytes && crc32(bytes) !== expected) throw Error('The RAM checksum did not match. Nothing was written.');
    await blocks(send, 'write', range, base);
    await blocks(send, 'read', range, back);
    if ((await checksum(send, back, length)) !== expected) throw Error('MMC read-back failed.');
    const compared = await send('cmp.b ' + hex(base) + ' ' + hex(back) + ' ' + hex(length));
    if (Number(compared.match(/Total of (\d+) byte\(s\) were the same/i)?.[1]) !== length)
      throw Error('MMC read-back comparison failed.');
  } else {
    // U-Boot may round an erase out to a full erase group.
    // eslint-disable-next-line security/detect-unsafe-regex -- one optional suffix with nothing repeated around it: linear
    const group = /Erase Group Size:\s*(\d+)(?:\.0+)? (KiB|MiB|Bytes)\b/i.exec(await send('mmc info'));
    const size = Number(group?.[1]) * (group?.[2] === 'KiB' ? 1024 : group?.[2] === 'MiB' ? 1048576 : 1);
    if (!size || length % size || (range.start * 512) % size)
      throw Error('Cannot confirm exact erase group boundaries.');
    await blocks(send, 'erase', range);
    await blocks(send, 'read', range, back);
    const actual = await checksum(send, back, length);
    const erased = new Uint8Array(length);
    if (actual !== crc32(erased) && actual !== crc32(erased.fill(255))) throw Error('MMC erase read-back failed.');
  }
}
