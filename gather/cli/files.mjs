import { createHash } from 'node:crypto';
import { constants } from 'node:fs';
import { open, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { script, label, fromFragment, profiles } from '../checks/new-device.mjs';
import { readScript } from '../checks/evidence.mjs';
import { checks } from '../checks/recipes.mjs';
import { frameIdPattern, scriptLinks } from '../checks/frames.mjs';

// Owner-selected files only. Reject special files, symlinks, unexpectedly large inputs and changing backups.
async function local(path, fn) {
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- explicit CLI filename or a validated local frame, never a path from a script
  const file = await open(path, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
  try {
    const start = await file.stat({ bigint: true });
    if (!start.isFile()) throw Error();
    const result = await fn(file, start);
    const end = await file.stat({ bigint: true });
    if (start.size !== end.size || start.mtimeNs !== end.mtimeNs || start.ctimeNs !== end.ctimeNs) throw Error();
    return result;
  } finally {
    await file.close();
  }
}

export async function readText(path, limit = 32768) {
  if (path === '-') {
    const chunks = [];
    let length = 0;
    for await (const chunk of process.stdin) {
      length += chunk.length;
      if (length > limit) throw Error();
      chunks.push(chunk);
    }
    return Buffer.concat(chunks).toString('utf8');
  }
  return local(path, async (file, stat) => {
    if (stat.size > limit) throw Error();
    const data = Buffer.alloc(Number(stat.size));
    const { bytesRead } = await file.read(data);
    if (bytesRead !== data.length) throw Error();
    return data.toString('utf8');
  });
}

export async function output(file, text) {
  if (!file || file === '-') return process.stdout.write(text + '\n');
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- the operator's --out, exclusively create a private file
  await writeFile(file, text + '\n', { encoding: 'utf8', mode: 0o600, flag: 'wx' });
}

async function hashFile(file, stat) {
  if (!stat.size) throw Error();
  const hash = createHash('sha256');
  for await (const data of file.createReadStream({ autoClose: false })) hash.update(data);
  return hash.digest('hex');
}

export async function compareCopies([first, second]) {
  return local(first, (a, sa) =>
    local(second, async (b, sb) => {
      if (!sa.size || !sb.size || (sa.dev === sb.dev && sa.ino === sb.ino)) throw Error();
      if (sa.size !== sb.size) return 'Differ';
      return (await hashFile(a, sa)) === (await hashFile(b, sb)) ? 'Match' : 'Differ';
    }),
  );
}

export async function loadCheck(input, { device, frame, steps, 'mode-switch': modeSwitch }) {
  if (input && steps) throw Error();
  if (frame) {
    if (device || !frameIdPattern.test(frame)) throw Error();
    const cwdPath = join(process.cwd(), 'frames', frame, 'design', 'frame.json');
    const pkgPath = new URL('../../frames/' + frame + '/design/frame.json', import.meta.url);
    const raw = await readText(cwdPath, 256 * 1024).catch(() => readText(pkgPath, 256 * 1024));
    const data = JSON.parse(raw);
    if (data.id !== frame || typeof data.name !== 'string') throw Error();
    const saved = scriptLinks(frame, data.name, data.gather);
    const choice = input ? saved.find((item) => item.title === input) : steps || modeSwitch ? undefined : saved[0];
    if (choice && modeSwitch) throw Error();
    if (choice) return fromFragment(choice.id);
    device = label.test(data.name) ? data.name : frame;
    if (input && input !== 'day0' && !Object.hasOwn(profiles, input)) throw Error();
  }
  if (steps) return script({ device, steps: steps.split(','), modeSwitch });
  if (!input || input === 'day0') return script({ device, modeSwitch });
  if (Object.hasOwn(profiles, input)) return script({ device, profile: input, modeSwitch });
  if (device !== undefined || modeSwitch !== undefined) throw Error();
  if (input.includes('://')) {
    const url = new URL(input);
    if (
      !['https:', 'http:'].includes(url.protocol) ||
      url.username ||
      url.password ||
      url.pathname !== '/check' ||
      url.search ||
      !url.hash
    )
      throw Error();
    input = url.hash;
  }
  if (input.startsWith('#') || input.startsWith('new-device-v1/') || checks.some((c) => c.id === input)) {
    const id = input.replace(/^#/, '');
    return checks.find((c) => c.id === id) ?? fromFragment(id);
  }
  return readScript(JSON.parse(await readText(input)));
}
