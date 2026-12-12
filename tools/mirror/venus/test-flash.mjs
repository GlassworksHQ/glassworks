// Run from test-transplant.py with disposable images. No WebUSB or physical device is used.
import assert from 'node:assert/strict';
import { readFileSync, openSync, closeSync, writeSync } from 'node:fs';
import { join } from 'node:path';
import { runInNewContext } from 'node:vm';

const dir = process.argv[2];
const html = readFileSync(new URL('flash.html', import.meta.url), 'utf8');
const script = html.split('<script>')[1].split('</script>')[0];
const elements = new Map();
const element = () => ({
  style: {}, dataset: {}, append() {}, addEventListener(event, handler) { this[event] = handler; },
});
for (const [, id] of html.matchAll(/id="([^"]+)"/g)) elements.set(id, element());
const $ = id => elements.get(id);
const document = { getElementById: $, createElement: element };
const values = { product: 'MSM8916', serialno: 'simulation', 'max-download-size': '0x10000000', 'partition-size:system': '0x4cccd000' };
let pending = [], received = [], remaining = 0, writes = 0, short = false;
const usb = {
  opened: false, async open() { this.opened = true; }, async close() { this.opened = false; },
  async claimInterface() {}, configuration: { interfaces: [{
    interfaceNumber: 0, alternate: { alternateSetting: 0 },
    alternates: [{ interfaceClass: 255, interfaceSubclass: 66, interfaceProtocol: 3, alternateSetting: 0,
      endpoints: [{ type: 'bulk', direction: 'in', endpointNumber: 1 }, { type: 'bulk', direction: 'out', endpointNumber: 2 }] }],
  }] },
  async transferOut(ep, bytes) {
    assert.equal(ep, 2);
    if (remaining) {
      if (short) return { status: 'ok', bytesWritten: bytes.length - 1 };
      received.push(bytes);
      remaining -= bytes.length;
      if (!remaining) pending.push('OKAY');
    } else {
      const cmd = new TextDecoder().decode(bytes);
      if (cmd.startsWith('getvar:')) pending.push('OKAY' + values[cmd.slice(7)]);
      else if (cmd.startsWith('download:')) {
        remaining = parseInt(cmd.slice(9), 16);
        received = [];
        pending.push('DATA' + cmd.slice(9));
      } else {
        assert.equal(cmd, 'flash:system');
        writes++;
        pending.push('INFOwriting', 'OKAY');
      }
    }
    return { status: 'ok', bytesWritten: bytes.length };
  },
  async transferIn(ep) {
    assert.equal(ep, 1);
    assert(pending.length);
    return { status: 'ok', data: new DataView(new TextEncoder().encode(pending.shift()).buffer) };
  },
};
const navigator = { usb: { requestDevice: async () => usb, addEventListener() {} } };
function load() {
  runInNewContext(script, { document, navigator, crypto, TextEncoder, TextDecoder, setTimeout, clearTimeout });
}
const input = name => readFileSync(join(dir, name));
const files = ['venus-manifest.json', 'venus-patch.sparse', 'venus-restore.sparse'].map(name => new File([input(name)], name));
async function choose(list, action = 'patch') {
  $('action').value = action;
  $('file').files = list;
  await $('file').change();
  $('confirm').value = action === 'patch' ? 'FLASH' : 'RESTORE';
  $('confirm').input();
}
function replay(bytes) {
  const fd = openSync(join(dir, 'simulation.raw'), 'r+');
  let pos = 0, off = 28;
  while (off < bytes.length) {
    const kind = bytes.readUInt16LE(off), size = bytes.readUInt32LE(off + 8);
    const len = bytes.readUInt32LE(off + 4) * 4096;
    if (kind === 0xcac1) assert.equal(writeSync(fd, bytes, off + 12, len, pos), len);
    else assert.equal(kind, 0xcac3);
    pos += len;
    off += size;
  }
  assert.equal(pos, 0x4cccd000);
  closeSync(fd);
}
load();
values.product = 'unrelated';
await $('btn-connect').click();
assert.equal(usb.opened, false);
values.product = 'MSM8916';
values.serialno = 'other';
await $('btn-connect').click();
await choose(files);
assert($('btn-flash').disabled);
values.serialno = 'simulation';
load();
await $('btn-connect').click();
await choose(files.slice(0, 2));
assert($('btn-flash').disabled);
const damaged = input(files[1].name);
damaged[120] ^= 1;
await choose([files[0], new File([damaged], files[1].name), files[2]]);
assert($('btn-flash').disabled);
const offline = JSON.parse(await files[0].text());
delete offline.deviceTag;
await choose([new File([JSON.stringify(offline)], files[0].name), ...files.slice(1)]);
assert($('btn-flash').disabled);
assert.equal(writes, 0);
for (const action of ['patch', 'restore']) {
  load();
  await $('btn-connect').click();
  await choose(files, action);
  assert.equal($('btn-flash').disabled, false, $('log').textContent);
  await $('btn-flash').click();
  assert.equal($('btn-reboot').disabled, false, $('log').textContent);
  const bytes = Buffer.concat(received);
  assert(bytes.equals(input('venus-' + action + '.sparse')));
  if (action === process.argv[3]) replay(bytes);
}
assert.equal(writes, 2);
load();
await $('btn-connect').click();
await choose(files);
short = true;
await $('btn-flash').click();
assert.equal(writes, 2);
assert.match($('progress-text').textContent, /Incomplete USB download/);
console.log('Simulated fastboot passed, including refusal cases. Replayed ' + process.argv[3] + '.');
