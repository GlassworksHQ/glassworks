// Private, read-only regression using just the two stock release artifacts. No USB or partition writes.
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { gunzipSync } from 'node:zlib';
import { backupFile, backupZip, checkRestorable } from '@glassworks/kiln-core';
import { expect, it } from 'vitest';
import { nspanel, verifyStockBackup } from '../src';

const dir = process.env.NSPANEL_STOCK_INPUTS;

it.runIf(dir)('opens the stock bench archive in Undo and keeps the original boot and loader bytes', async () => {
  const input = (part: string) => readFileSync(join(dir!, 'nspanel-pro-120-3.7.0-' + part));
  const uboot = gunzipSync(input('uboot-stock.img.gz'));
  const boot = input('boot-stock.img');
  const files = await Promise.all([backupFile('uboot', uboot), backupFile('boot', boot)]);
  const zip = backupZip({
    id: 'nspanel-pro-120-backup-20261211-000000', created: '2026-12-11T00:00:00Z', bootWasPatched: false,
    files: files.map(f => ({ part: f.part, size: f.data.length, sha256: f.sha256 })),
  }, files);
  await verifyStockBackup(zip);
  const plan = nspanel.backup;
  const back = await plan.readUndoBackup!(zip);
  await checkRestorable(plan, back.files);
  expect(boot.equals(back.files.get('boot')!)).toBe(true);
  expect(uboot.subarray(0, uboot.length / 2).equals(back.files.get('uboot_a')!)).toBe(true);
}, 30000);
