import { createInterface } from 'node:readline/promises';
import { questionName } from '../checks/evidence.mjs';
import { questions, label } from '../checks/new-device.mjs';

export async function askMissing(ids, answers, question) {
  for (const id of ids) {
    if (answers.has(id)) continue;
    const [, options, title, detail] = questions[id];
    const lines = [title ?? questionName(id)];
    if (detail) lines.push(detail);
    if (options) lines.push(...options.map((choice, i) => '  ' + (i + 1) + ') ' + choice));
    lines.push(options ? 'Choose a number or press Enter to skip. ' : 'Public product name only, or Enter to skip. ');
    const reply = (await question(lines.join('\n'))).trim();
    if (!reply) continue;
    if (options) {
      if (!/^[1-9]\d?$/.test(reply) || Number(reply) > options.length) throw Error();
      answers.set(id, options[Number(reply) - 1]);
    } else {
      if (!label.test(reply)) throw Error();
      answers.set(id, reply);
    }
  }
}

export async function promptOwner(ids, answers) {
  const ui = createInterface({ input: process.stdin, output: process.stderr, terminal: true });
  try {
    await askMissing(ids, answers, (text) => ui.question(text));
  } finally {
    ui.close();
  }
}
