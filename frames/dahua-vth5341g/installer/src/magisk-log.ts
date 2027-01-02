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
  const all = text.split('\n').flatMap((l) => {
    const m = LINE.exec(l);
    if (!m) return [];
    const [, mo, d, h, min, sec, ms, says = ''] = m;
    return [{ at: Date.UTC(2000, Number(mo) - 1, Number(d), Number(h), Number(min), Number(sec), Number(ms)), says }];
  });
  const first = all.at(0), last = all.at(-1);
  if (!first || !last) return 'no line of Magisk\'s';
  const since = ({ at }: { at: number }) => { const t = (at - first.at) / 1000; return t < 0 || t > 3600 ? 'clock changed' : t.toFixed(1); };
  const told = MILESTONES.flatMap(([says, name]) => { const m = all.find((l) => l.says.includes(says)); return m ? [`${name} ${since(m)}`] : []; });
  // any other line can name an app or a file of its owner's, so only its time is told
  if (MILESTONES.some(([says]) => last.says.includes(says))) return `${told.join(', ')}, and nothing after it`;
  return `${told.join(', ') || 'no milestone'}; last ${since(last)} another line`;
}

/** Whether it is in the partition's root. Throws when that can't be read: `exists` would say that it isn't there. */
export const inRoot = async (fs: Ext4, name: string) => (await fs.readdir('/')).some((e) => e.name === name);
export async function readLog(fs: Ext4, name: string): Promise<string> {
  if (!await inRoot(fs, name)) return 'missing';
  const inode = await fs.inode(await fs.resolve(`/${name}`));
  const { size, isFile } = await fs.stat(`/${name}`);
  const time = `${new Date(inode.dv.getUint32(16, true) * 1000).toISOString().slice(0, 16).replace('T', ' ')} UTC`;
  if (!isFile) return 'no file';
  if (!size) return `empty, ${time}`;
  return `${size} bytes, ${time}: ${size > MOST_BYTES ? 'too long to look into' : logLines(new TextDecoder().decode(await fs.readFile(`/${name}`)))}`;
}
