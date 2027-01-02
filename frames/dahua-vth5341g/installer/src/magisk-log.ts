// What Magisk wrote down of the last two starts with our boot image (#5751): /cache/magisk.log, and the start before it in
// magisk.log.bak (Magisk v31.1, native/src/core/logging.rs). A report says which of its own milestones are in there and after
// how many seconds, and when its last line was. Nothing syncs the file, so a missing or an empty one doesn't mean Magisk didn't run.
import type { Ext4 } from '@glassworks/ext4';

export const LOGS = ['magisk.log', 'magisk.log.bak'] as const;
const MOST_BYTES = 512 * 1024;
const LINE = /^(\d\d)-(\d\d) (\d\d):(\d\d):(\d\d)\.(\d{3})\s+\d+\s+\d+ [VDIWEF] : (.*)$/;
/** In a start's own order (core/bootstages.rs, core/daemon.rs). */
const MILESTONES: readonly [string, string][] = [
  ['daemon started', 'started'], ['post-fs-data mode running', 'post-fs-data'], ['Initializing Magisk environment', 'environment'], ['is not present, abort', 'ABORT, no /data/adb'],
  ['Magisk environment incomplete, abort', 'ABORT, environment incomplete'], ['Safe mode triggered', 'SAFE MODE'], ['Running post-fs-data.d scripts', 'post-fs-data.d'], ['glassworks_dahua_debloat: loading module files', 'our module'], ['late_start service mode running', 'late_start'], ['boot-complete triggered', 'boot-complete'],
];

export function logLines(text: string): string {
  const all = text.split('\n').map((l) => LINE.exec(l)).filter((m) => m !== null);
  const [first] = all, last = all.at(-1);
  if (!first || !last) return 'no line of Magisk\'s';
  const at = ([, mo, d, h, m, s, ms]: RegExpExecArray) => Date.UTC(2000, Number(mo) - 1, Number(d), Number(h), Number(m), Number(s), Number(ms));
  const since = (m: RegExpExecArray) => { const t = (at(m) - at(first)) / 1000; return t < 0 || t > 3600 ? 'clock changed' : t.toFixed(1); };
  const told = MILESTONES.flatMap(([says, name]) => { const m = all.find((l) => l[7]!.includes(says)); return m ? [`${name} ${since(m)}`] : []; });
  // any other line can name an app or a file of its owner's, so only its time is told
  if (MILESTONES.some(([says]) => last[7]!.includes(says))) return `${told.join(', ')}, and nothing after it`;
  return `${told.join(', ') || 'no milestone'}; last ${since(last)} another line`;
}

export async function readLog(fs: Ext4, name: string): Promise<string> {
  if (!await fs.exists(`/${name}`)) return 'missing';
  const inode = await fs.inode(await fs.resolve(`/${name}`));
  const { size, isFile } = await fs.stat(`/${name}`);
  const time = `${new Date(inode.dv.getUint32(16, true) * 1000).toISOString().slice(0, 16).replace('T', ' ')} UTC`;
  if (!isFile) return 'no file';
  if (!size) return `empty, ${time}`;
  return `${size} bytes, ${time}: ${size > MOST_BYTES ? 'too long to look into' : logLines(new TextDecoder().decode(await fs.readFile(`/${name}`)))}`;
}
