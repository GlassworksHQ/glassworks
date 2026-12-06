// The fake Home Assistant's log (fakeha.jsonl) as a test reads it while the fake runs (MIT). The fake writes its log on
// a thread of its own (fakeha.py LogWriter), each line a few milliseconds after it was logged, so a test that reads the
// file once right after something happened can miss that thing's line. readFakeLog reads again until `want(lines)`
// holds, for up to `ms`, and then returns what is there either way: the test's own assertions say what was missing.
// Only whole lines are parsed (one being written has no newline yet). Reads files only.
import { existsSync, readFileSync } from "node:fs";

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

export function fakeLogNow(path) {
  if (!existsSync(path)) return [];
  const whole = readFileSync(path, "utf8").split("\n").slice(0, -1);
  return whole.filter((l) => l.trim()).map((l) => JSON.parse(l));
}

export async function readFakeLog(path, want = () => true, ms = 5000) {
  for (const end = Date.now() + ms; ;) {
    const lines = fakeLogNow(path);
    if (want(lines) || Date.now() >= end) return lines;
    await sleep(25);
  }
}
