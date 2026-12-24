import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { build } from 'vite';
import { connectionHelp } from './connection.ts';
import { serialState, crc32 } from './uart.ts';

test('serial evidence follows the most recent prompt or reset', () => {
  for (const [tail, state] of [
    ['Hit any key to stop autoboot: 3', 'autoboot'],
    ['Hit any key to stop autoboot\r\n=>=> ', 'uboot'],
    ['board> ', 'uboot'],
    ['=>\r\n[    0.0000] Booting', 'linux'],
    ['root@board:/ # ', 'linux'],
    ['android:/ $ ', 'linux'],
    ['=>\r\nresetting ...', 'unknown'],
    ['#\nU-Boot 2024', 'unknown'],
  ])
    assert.equal(serialState(tail, 'board>'), state);
  assert.equal(crc32(new TextEncoder().encode('123456789')), 0xcbf43926);
});

test('connection guidance never forwards OS errors or device descriptors', t => {
  const descriptor = Object.getOwnPropertyDescriptor(globalThis, 'navigator');
  t.after(() => {
    if (descriptor) Object.defineProperty(globalThis, 'navigator', descriptor);
    else delete globalThis.navigator;
  });
  for (const [transport, error, os, visible, code] of [
    ['serial', 'NetworkError', 'Windows', undefined, 'busy'],
    ['adb', 'adb kill-server', 'Linux', undefined, 'claimed'],
    ['rockusb', 'Access denied', 'Windows', undefined, 'driver'],
    ['fastboot', 'SecurityError', 'Linux', undefined, 'udev'],
    ['adb', 'NotFoundError', 'Windows', 'loader', 'visible-loader'],
    ['fastboot', 'NotFoundError', 'Linux', undefined, 'picker'],
    ['fel', 'Unable to claim interface', 'Windows', undefined, 'claimed'],
    ['serial', 'No port', '', undefined, 'unsupported'],
    ['adb', 'No USB', '', undefined, 'unsupported'],
  ]) {
    Object.defineProperty(globalThis, 'navigator', {
      configurable: true,
      value: { userAgent: os, ...(os && { serial: {}, usb: {} }) },
    });
    const result = connectionHelp(transport, Error(error + ' private'), visible);
    assert.equal(result.trouble.code, code);
    assert.doesNotMatch(JSON.stringify(result), /private/);
  }
});

// Bundle the same workspace dependencies used by the browser. Node's strip-only
// TypeScript loader cannot parse the parameter properties in Kiln's packages.
const bundle = await build({
  configFile: false,
  logLevel: 'silent',
  build: {
    write: false,
    lib: { entry: new URL('local-save.ts', import.meta.url).pathname, formats: ['es'] },
  },
});
// eslint-disable-next-line no-unsanitized/method -- imports the bundle this test just built from local-save.ts
const { saveTwice, fastbootChunks } = await import(
  'data:text/javascript;base64,' +
    Buffer.from((Array.isArray(bundle) ? bundle[0] : bundle).output[0].code).toString('base64')
);

test('disk saves hash two passes, resume a transient error at the next byte and never duplicate disk writes', async () => {
  const offsets = [],
    writes = [],
    progress = [];
  let closed = false;
  const disk = {
    write: async bytes => writes.push(...bytes),
    close: async () => {
      closed = true;
    },
  };
  async function* read(offset) {
    offsets.push(offset);
    if (!offset) yield Uint8Array.of(1, 2);
    if (offsets.length === 1) throw Error('USB stall');
    yield Uint8Array.of(3, 4);
  }
  const done = await saveTwice(
    read,
    disk,
    '',
    () => {},
    msg => progress.push(msg),
    4,
  );
  assert.equal(
    done.sha256,
    createHash('sha256')
      .update(Buffer.from([1, 2, 3, 4]))
      .digest('hex'),
  );
  assert.ok(closed);
  assert.deepEqual(writes, [1, 2, 3, 4]);
  assert.deepEqual(offsets, [0, 2, 0]);
  assert.ok(progress.some(msg => /MiB\/s.*s left/.test(msg)));
});

test('mismatched and short local reads, disk errors and a changed connection never commit the file', async () => {
  for (const mode of ['mismatch', 'short', 'disk', 'disconnect']) {
    let calls = 0,
      closed = false;
    const disk = {
      async write() {
        if (mode === 'disk') throw Error('full');
      },
      async close() {
        closed = true;
      },
    };
    const read = async function* () {
      calls++;
      yield Uint8Array.of(mode === 'mismatch' ? calls : 1);
    };
    await assert.rejects(
      saveTwice(
        read,
        disk,
        '',
        () => {
          if (mode === 'disconnect' && calls) throw Error('disconnected');
        },
        () => {},
        mode === 'short' ? 2 : 1,
      ),
    );
    assert.equal(closed, false);
  }
});

test('Fastboot can resume a multi-GiB local partition read without allocating the whole file', async () => {
  const sent = [],
    packets = ['DATA00000200', 'OKAY'];
  const fb = { oemRun: async cmd => sent.push(cmd) };
  const wire = {
    out: async data => sent.push(new TextDecoder().decode(data)),
    inPacket: async () => new TextEncoder().encode(packets.shift()),
    in: async size => new Uint8Array(size),
  };
  const offset = 7 * 1024 ** 3;
  const parts = [];
  for await (const part of fastbootChunks(fb, wire, 'super', offset + 512, offset)) parts.push(part.length);
  assert.deepEqual(parts, [512]);
  assert.ok(sent.includes('setexpr s $s + e00000'));
  assert.equal(sent.at(-1), 'upload');
});

test('an ADB write goes to the block device behind a by-name link, or nowhere', async () => {
  const { adbTarget } = await import('./adb-target.ts');
  const links = {
    '/dev/block/by-name/boot': '/dev/block/mmcblk0p5',
    '/dev/block/by-name/gone': '/dev/block/none',
    '/vendor/sneaky.img': '/dev/block/mmcblk0p5',
  };
  const blocks = new Set(['/dev/block/mmcblk0p5']),
    chars = new Set(['/dev/mtd/mtd0ro']);
  const ran = [];
  const shell = {
    run: async command => {
      ran.push(command);
      const link = /^readlink -f (\S+)$/.exec(command);
      if (link) return { out: (links[link[1]] ?? link[1]) + '\n', code: 0 };
      const node = /^test ! -L (\S+) && /.exec(command)[1];
      const ok = blocks.has(node) || (command.includes('test -c') && chars.has(node));
      return { out: '', code: ok ? 0 : 1 };
    },
  };
  const target = (path, write = true) => adbTarget(shell, path, undefined, write);
  assert.equal(await target('/dev/block/by-name/boot'), '/dev/block/mmcblk0p5');
  assert.equal(await target('/dev/block/mmcblk0p5'), '/dev/block/mmcblk0p5');
  // Raw flash can be read as a character device, never written this way.
  assert.equal(await target('/dev/mtd/mtd0ro', false), '/dev/mtd/mtd0ro');
  await assert.rejects(target('/dev/mtd/mtd0ro'));
  for (const path of [
    '/dev/block/by-name/gone',
    '/dev/left-behind',
    '/vendor/sneaky.img',
    '//dev/block/by-name/boot',
    '/./dev/block/by-name/boot',
    '/proc/self/root/dev/block/by-name/boot',
    '/dev/a/../../system/x',
    '/dev/x;reboot',
    '/dev/$(id)',
  ])
    await assert.rejects(target(path), path);
  assert.ok(ran.every(c => !/reboot|\$\(/.test(c)));
  assert.equal(await target('/data/local/tmp/app.apk'), '/data/local/tmp/app.apk');
  assert.equal(await target('/system/build.prop', false), '/system/build.prop');
  // A shell that answers with something else can't redirect the write.
  await assert.rejects(adbTarget({ run: async () => ({ out: '/data/x\n', code: 0 }) }, '/dev/block/by-name/boot'));
});
