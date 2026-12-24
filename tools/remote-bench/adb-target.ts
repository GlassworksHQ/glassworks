// adbd replaces a symlink it is asked to write to, and /dev/block/by-name is all
// symlinks. Work on the block device itself, or a "verified" write could land in
// an ordinary file beside an untouched partition.
type Shell = { run(command: string, signal?: AbortSignal): Promise<{ out: string; code: number }> };
const plain = /^\/dev\/[\w./-]+$/;

export async function adbTarget(shell: Shell, path: string, signal?: AbortSignal): Promise<string> {
  if (!path.startsWith('/dev/')) return path;
  if (!plain.test(path) || path.includes('..')) throw Error('Invalid device path.');
  const found = await shell.run('readlink -f ' + path, signal);
  const node = found.out.trim();
  if (found.code !== 0 || !plain.test(node)) throw Error('Could not find the partition behind ' + path + '.');
  const kind = await shell.run('test -b ' + node + ' && test ! -L ' + node, signal);
  if (kind.code !== 0) throw Error(path + ' is not a storage partition on this panel.');
  return node;
}
