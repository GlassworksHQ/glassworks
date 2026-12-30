// The icons of the panel's own web pages (core's PageIcon.kt), into core/src/main/assets/manage. Run after the brand's
// favicon or app icon changes (site/scripts/brand/generate.mjs); PageIconTest fails until then.
//
//   npm ci && node tools/branding/page-icons.mjs
//
// favicon.svg is glassworks.dev's, as it is. The other two are drawn from the brand's files: favicon.ico for browsers that
// take no SVG (a 32 px PNG in an ICO; its outline is a gray that shows on a light and a dark tab, as a PNG can't follow
// the theme), and apple-touch-icon.png for a home screen (180 px, 64 colors).
import { copyFileSync, readFileSync, writeFileSync } from "node:fs";
import { createRequire } from "node:module";
import { fileURLToPath } from "node:url";

const repo = fileURLToPath(new URL("../../", import.meta.url));
const sharp = createRequire(`${repo}site/package.json`)("sharp");
process.chdir(repo); // the paths below are the repo's, from wherever this is run

copyFileSync("site/public/brand/favicon.svg", "core/src/main/assets/manage/favicon.svg");

const style = /(?<=<style>).*?(?=<\/style>)/;
const source = readFileSync("site/public/brand/favicon.svg", "utf8");
if (!style.test(source)) throw new Error("favicon.svg has no <style> to set the outline's gray in");
const png = await sharp(Buffer.from(source.replace(style, ".i{stroke:#7d808b}")), { density: 288 })
  .resize(32, 32).png({ compressionLevel: 9 }).toBuffer();
// ICONDIR, one ICONDIRENTRY, then the PNG
const head = Buffer.alloc(22);
head.writeUInt16LE(1, 2);
head.writeUInt16LE(1, 4);
head[6] = 32;
head[7] = 32;
head.writeUInt16LE(1, 10);
head.writeUInt16LE(32, 12);
head.writeUInt32LE(png.length, 14);
head.writeUInt32LE(head.length, 18);
writeFileSync("core/src/main/assets/manage/favicon.ico", Buffer.concat([head, png]));

await sharp("site/src/app/apple-icon.png").png({ palette: true, colours: 64, compressionLevel: 9, effort: 10 }).toFile("core/src/main/assets/manage/apple-touch-icon.png");
