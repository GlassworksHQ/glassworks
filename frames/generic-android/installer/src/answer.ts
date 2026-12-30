// What an Android command answered, for every tablet installer that reads one: without the linker's warnings.

/** Android's linker writes these into any command's output, before or after the answer. They say nothing about it. */
const LINKER_NOISE = /^WARNING: linker: /;

/** The answer's lines, trimmed, without empty ones and the linker's warnings. */
export function answerLines(out: string): string[] {
  return out.split(/\r?\n/).map((l) => l.trim()).filter((l) => l && !LINKER_NOISE.test(l));
}

/** The whole answer: one value for `getprop` and `settings get`. Anything else in it stays, so it never passes for the value. */
export const answer = (out: string): string => answerLines(out).join('\n');

/** The first line, to say why a command failed. */
export const firstLine = (out: string): string => answerLines(out).at(0) ?? '';
