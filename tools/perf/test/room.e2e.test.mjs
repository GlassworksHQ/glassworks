// node --test tools/perf/test/room.e2e.test.mjs
//
// The harness's scroll room (harness.js roomToFlick) must win over the kiosk's own CSS for HA's view.
// The GeckoView kiosk's content script sets `#view { min-height: 100vh !important }` in hui-root's
// shadow root, under a selector that keeps subviews' toolbars (#1567): that selector outranks a plain
// `#view`, and the room never took hold, so a short view (light) could scroll only one screen and
// every swipe hit its end (S1 web, 2026-12-06). This test puts both rules into a shadow root as the
// page has them, in headless Chrome, and reads the view's min-height.
//
// Needs Chrome (CHROME= picks one); without it it skips, except with GW_PERF_E2E=1 (CI), where it
// fails. Touches no device.
import { test } from "node:test";
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, dirname } from "node:path";
import { fileURLToPath } from "node:url";

const HERE = dirname(fileURLToPath(import.meta.url));
const REPO = join(HERE, "..", "..", "..");
const MUST = process.env.GW_PERF_E2E === "1";

function chrome() {
  const paths = [process.env.CHROME, "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
    "/usr/bin/google-chrome", "/usr/bin/google-chrome-stable", "/opt/google/chrome/chrome"];
  return paths.find((p) => p && existsSync(p)) || null;
}

// The kiosk's HUI_CSS, as its content script injects it into hui-root.
function kioskCss(path) {
  const src = readFileSync(join(REPO, path), "utf8");
  const m = src.match(/const HUI_CSS = `([^`]*)`/);
  assert.ok(m, `no HUI_CSS in ${path}`);
  return m[1];
}

// The harness's room rule for a given height in CSS px.
function roomCss(px) {
  const src = readFileSync(join(HERE, "..", "page", "harness.js"), "utf8");
  const m = src.match(/const roomCss = \(px\) => `([^`]*)`/);
  assert.ok(m, "no roomCss in harness.js");
  return m[1].replace("${px}", String(px));
}

function minHeight(bin, kiosk, room) {
  const dir = mkdtempSync(join(tmpdir(), "gw-room-"));
  try {
    const page = join(dir, "room.html");
    writeFileSync(page, `<!doctype html><title>-</title><hui-root></hui-root><script>
      const r = document.querySelector("hui-root").attachShadow({ mode: "open" });
      r.innerHTML = '<div><div class="header"><ha-menu-button></ha-menu-button></div><div id="view"></div></div>';
      for (const css of ${JSON.stringify([kiosk, room])}) {
        const s = document.createElement("style"); s.textContent = css; r.appendChild(s);
      }
      document.title = getComputedStyle(r.getElementById("view")).minHeight;
    </script>`);
    const out = spawnSync(bin, ["--headless=new", "--disable-gpu", "--no-first-run", `--user-data-dir=${join(dir, "p")}`,
      "--window-size=960,480", "--dump-dom", `file://${page}`], { encoding: "utf8", timeout: 60000 });
    const t = (out.stdout || "").match(/<title>([^<]*)<\/title>/);
    assert.ok(t, `Chrome gave no page: ${out.stderr}`);
    return t[1];
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}

const KIOSKS = ["engines/engine-gecko/src/main/assets/extension/content.js"];

for (const path of KIOSKS) {
  test(`the scroll room outranks the kiosk's view height (${path.split("/")[1]})`, (t) => {
    if (!existsSync(join(REPO, path))) return t.skip(`no ${path}`);
    const bin = chrome();
    if (!bin) {
      if (MUST) assert.fail("no Chrome (CHROME=)");
      return t.skip("no Chrome");
    }
    assert.equal(minHeight(bin, kioskCss(path), roomCss(1920)), "1920px");
  });
}
