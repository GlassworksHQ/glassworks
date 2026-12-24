// node --test tools/perf/test/fakelog.test.mjs: readFakeLog waits for a line the fake writes a little later.
import { test } from "node:test";
import assert from "node:assert/strict";
import { appendFileSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { readFakeLog } from "./fakelog.mjs";

test("a line written after the read starts is still found", async (t) => {
  const dir = mkdtempSync(join(tmpdir(), "gw-fakelog-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const path = join(dir, "fakeha.jsonl");
  writeFileSync(path, JSON.stringify({ open: { view: "typical" } }) + "\n" + '{"half": ');   // a line still being written
  setTimeout(() => appendFileSync(path, '1}\n' + JSON.stringify({ webrtc_ice: "completed" }) + "\n"), 150);
  const log = await readFakeLog(path, (l) => l.some((e) => e.webrtc_ice === "completed"), 3000);
  assert.ok(log.some((e) => e.webrtc_ice === "completed"));
  assert.deepEqual(log.map((e) => Object.keys(e)[0]), ["open", "half", "webrtc_ice"]);
});

test("without the line it gives up after its time and returns what is there", async (t) => {
  const dir = mkdtempSync(join(tmpdir(), "gw-fakelog-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const path = join(dir, "fakeha.jsonl");
  writeFileSync(path, JSON.stringify({ open: { view: "typical" } }) + "\n");
  const t0 = Date.now();
  const log = await readFakeLog(path, (l) => l.some((e) => e.never), 200);
  assert.ok(Date.now() - t0 >= 200);
  assert.deepEqual(log, [{ open: { view: "typical" } }]);
});
