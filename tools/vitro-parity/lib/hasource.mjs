// SPDX-License-Identifier: MIT
// The pinned Home Assistant frontend's source, for the oracles that run HA's own code (fuse-oracle.mjs,
// target-picker-oracle.mjs): its sparse checkout, a file or module of it, its `FuseWeightedKey[]` constants, and the
// fixture each oracle writes. Every path is one of the scripts' own, joined under its root and checked to stay there
// ([under]); none comes from an argument.
//
// Touches: reads ~/.cache/glassworks-perf/src (GW_PERF_CACHE; branches.mjs fetch makes it) and adds folders to its
// sparse checkout; reads and writes the named fixture under engines/engine-vitro. No Home Assistant.
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { execFileSync } from "node:child_process";
import { fileURLToPath, pathToFileURL } from "node:url";
import { parseKeys } from "./fusekeys.mjs";

const HERE = path.dirname(fileURLToPath(import.meta.url));
export const REPO = path.resolve(HERE, "..", "..", "..");
/** The frontend build the harness pins (frontend_pin.py). */
export const PIN = execFileSync("python3", [path.join(HERE, "..", "frontend_pin.py"), "--version"], { encoding: "utf8" }).trim();
const CACHE = path.join(process.env.GW_PERF_CACHE || path.join(os.homedir(), ".cache", "glassworks-perf"), "src");
/** The pinned build's git checkout. */
export const SRC = path.join(CACHE, `home-assistant__frontend-${PIN}`);

/** [root] joined with [rel], which must stay under it. */
export function under(root, rel) {
  const resolved = path.resolve(root, rel);
  if (!resolved.startsWith(path.resolve(root) + path.sep)) throw new Error(`${rel} isn't under ${root}`);
  return resolved;
}

// eslint-disable-next-line security/detect-non-literal-fs-filename -- under() keeps the path in its root
const exists = (root, rel) => fs.existsSync(under(root, rel)); // nosemgrep

/**
 * The pinned build, fetched, with [paths] (folders ending in "/", or files, whose folder is added) in its sparse
 * checkout. Exits 2 when branches.mjs hasn't fetched it.
 */
export function haReady(paths) {
  if (!exists(SRC, ".glassworks-complete")) {
    console.error(`HA's frontend ${PIN} isn't fetched: node tools/vitro-parity/branches.mjs fetch`);
    process.exit(2);
  }
  for (const p of paths) {
    if (!exists(SRC, p)) execFileSync("git", ["-C", SRC, "sparse-checkout", "add", p.endsWith("/") ? p : path.posix.dirname(p) + "/"], { stdio: "inherit" });
  }
}

/** A file of the pinned build, from its git checkout (the sparse checkout needn't hold it). */
export const haShow = (file) => execFileSync("git", ["-C", SRC, "show", `HEAD:${file}`], { encoding: "utf8" });

/** A module of the pinned build ([rel], under its checkout), loaded through the loader the script registered. */
export function haImport(rel) {
  // eslint-disable-next-line no-unsanitized/method -- one of the scripts' own module paths, kept under the checkout by under()
  return import(pathToFileURL(under(SRC, rel)).href); // nosemgrep
}

/** The `FuseWeightedKey[]` constant [name] of the pinned build's [file], read as data (parseKeys). */
export function haKeys(file, name) {
  try {
    return parseKeys(haShow(file), name);
  } catch (e) {
    throw new Error(`${file}: ${e.message}`);
  }
}

/**
 * Writes [text] to the fixture [rel] (under engines/engine-vitro's test resources), or with --check exits 1 when the
 * committed one differs. [what] names it in the messages.
 */
export function writeFixture(rel, text, what) {
  const file = under(path.join(REPO, "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro"), rel);
  if (process.argv.includes("--check")) {
    // eslint-disable-next-line security/detect-non-literal-fs-filename -- under() keeps the path in the test resources
    if (fs.readFileSync(file, "utf8") !== text) { // nosemgrep
      console.error(`${rel} differs from what ${what} gives: rerun without --check`);
      process.exit(1);
    }
    console.log(`${rel} matches ${what}`);
    return false;
  }
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- under() keeps the path in the test resources
  fs.writeFileSync(file, text); // nosemgrep
  return true;
}

/** The fixture [rel]'s committed JSON (its inputs). */
export function readFixture(rel) {
  const file = under(path.join(REPO, "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro"), rel);
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- under() keeps the path in the test resources
  return JSON.parse(fs.readFileSync(file, "utf8")); // nosemgrep
}
