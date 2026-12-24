// adbd replaces a symlink it is asked to write to, and /dev/block/by-name is all
// symlinks. Work on the device node itself, or a "verified" write could land in
// an ordinary file beside an untouched partition.
import { adbPath } from './device-policy.mjs';

type Shell = { run(command: string, signal?: AbortSignal): Promise<{ out: string; code: number }> };

export async function adbTarget(shell: Shell, path: string, signal?: AbortSignal, write = false): Promise<string> {
  if (!adbPath(path)) throw Error('Invalid path.');
  if (path.startsWith('/data/local/tmp/')) return path;
  const found = await shell.run('readlink -f ' + path, signal);
  const node = found.out.trim();
  if (!path.startsWith('/dev/')) {
    // An ordinary file that is really a link to a partition must be asked for by its /dev path.
    if (node.startsWith('/dev/')) throw Error(path + ' leads to a device. Use its /dev path instead.');
    return path;
  }
  if (found.code !== 0 || !node.startsWith('/dev/') || !adbPath(node))
    throw Error('Could not find the partition behind ' + path + '.');
  // Raw flash chips are character devices. They can be read this way, never written.
  const check = 'test ! -L ' + node + ' && ' + (write ? 'test -b ' + node : '{ test -b ' + node + ' || test -c ' + node + '; }');
  if ((await shell.run(check, signal)).code !== 0) throw Error(path + ' is not a storage partition on this panel.');
  return node;
}
