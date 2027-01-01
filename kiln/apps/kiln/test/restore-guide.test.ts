// Keeps the manual RockUSB restore guide (docs/restore-rockusb.md), each frame's `words.help.undo` /
// `words.help.undoCli`, and each frame's installer recipe + layout in sync. A wrong LBA or partition name
// in the guide could brick a panel, so any drift fails here. The same for the Mirror 1.1's guide (docs/restore-mirror-1.1.md).
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { copyAName, type RockUsbDirectLayout, type RockUsbLayout } from '@glassworks/kiln-core';
import { VTH_LAYOUT, dahuaVth5341g } from '@glassworks/dahua-vth5341g-installer';
import { X1I_LAYOUT, shellyX1i } from '@glassworks/shelly-wall-display-x1i-installer';
import { X2I_LAYOUT, shellyX2i } from '@glassworks/shelly-wall-display-x2i-installer';
import { XL_LAYOUT, shellyXl } from '@glassworks/shelly-wall-display-xl-installer';
import { LAYOUT as NS120_LAYOUT, nspanel } from '@glassworks/sonoff-nspanel-pro-120-installer';
import { GEN2_LAYOUT, sonoffGen2 } from '@glassworks/sonoff-nspanel-pro-gen2-installer';
import {
  BOOT_A_LBA, BOOT_B_LBA, GLASSWORKS_ENV_MARKER, MIRROR11_GPT_NAMES, MIRROR11_PARTS, MISC_BCB_LBA, UBOOT_ENV_LBA, UBOOT_ENV_OFFSET, UBOOT_ENV_SIZE, VBMETA_A_LBA, mirror11,
} from '@glassworks/lululemon-mirror-1.1-installer';
import { REPO } from './contract/harness';

const BLOB_PREFIX = 'https://github.com/GlassworksHQ/glassworks/blob/main/';
const GUIDE_REL = 'docs/restore-rockusb.md';
const GUIDE_PATH = join(REPO, GUIDE_REL);
const SECTOR_BYTES = 512;

interface RockUsbEntry {
  id: string;
  layout: RockUsbLayout | RockUsbDirectLayout;
  restore: readonly string[];
  idPrefix: string;
}

const ROCKUSB_FRAMES: readonly RockUsbEntry[] = [
  { id: 'shelly-wall-display-xl', layout: XL_LAYOUT, restore: shellyXl.backup.restore, idPrefix: shellyXl.backup.idPrefix },
  { id: 'shelly-wall-display-x1i', layout: X1I_LAYOUT, restore: shellyX1i.backup.restore, idPrefix: shellyX1i.backup.idPrefix },
  { id: 'shelly-wall-display-x2i', layout: X2I_LAYOUT, restore: shellyX2i.backup.restore, idPrefix: shellyX2i.backup.idPrefix },
  { id: 'sonoff-nspanel-pro-120', layout: NS120_LAYOUT, restore: nspanel.backup.restore, idPrefix: nspanel.backup.idPrefix },
  { id: 'sonoff-nspanel-pro-gen2', layout: GEN2_LAYOUT, restore: sonoffGen2.backup.restore, idPrefix: sonoffGen2.backup.idPrefix },
  { id: 'dahua-vth5341g', layout: VTH_LAYOUT, restore: dahuaVth5341g.backup.restore, idPrefix: dahuaVth5341g.backup.idPrefix },
];

interface InstallerJson {
  flows?: Record<string, { steps?: { transport?: string }[] }>;
  words?: { help?: { undo?: string; undoCli?: string } };
}

function readInstaller(id: string): InstallerJson | undefined {
  const p = join(REPO, 'frames', id, 'design', 'installer.json');
  return existsSync(p) ? JSON.parse(readFileSync(p, 'utf8')) as InstallerJson : undefined;
}

/** GitHub heading slug (matches tools/check-doc-links.py). */
function slug(text: string): string {
  return text
    .replace(/<[^>]+>/g, '')
    .replace(/!?\[([^\]]*)\]\([^)]*\)/g, '$1')
    .replace(/`/g, '')
    .trim()
    .toLowerCase()
    .replace(/[^\w\- ]/g, '')
    .replace(/ /g, '-');
}

/** Every heading slug and explicit <a id/name="..."> anchor outside fenced code blocks. */
function markdownAnchors(path: string): Set<string> {
  const seen = new Map<string, number>();
  const out = new Set<string>();
  let fenced = false;
  for (const line of readFileSync(path, 'utf8').split(/\r?\n/)) {
    if (/^\s*(?:```|~~~)/.test(line)) { fenced = !fenced; continue; }
    if (fenced) continue;
    for (const m of line.matchAll(/<a\s+(?:name|id)="([^"]+)"/g)) out.add(m[1]!.toLowerCase());
    const h = line.match(/^#{1,6}\s+(.*?)\s*#*\s*$/);
    if (h) {
      const s = slug(h[1]!);
      const n = seen.get(s) ?? 0;
      seen.set(s, n + 1);
      out.add(n === 0 ? s : `${s}-${n}`);
    }
  }
  return out;
}

/** Expected LBA, sector count, and exact byte size for one partition in `backup.restore`. */
function expectedPart(layout: RockUsbLayout | RockUsbDirectLayout, part: string): { part: string; file: string; startLba: number; sectors: number; bytes: number } {
  if ('loader' in layout && part === copyAName(layout)) {
    const loader = layout.parts[layout.loader.part];
    if (!loader) throw new Error(`missing loader partition ${layout.loader.part}`);
    const sectors = layout.loader.copyBytes / SECTOR_BYTES;
    return { part, file: `${part}.img`, startLba: loader.startLba, sectors, bytes: layout.loader.copyBytes };
  }
  const p = layout.parts[part];
  if (!p) throw new Error(`missing partition ${part}`);
  return { part, file: `${part}.img`, startLba: p.startLba, sectors: p.sectors, bytes: p.sectors * SECTOR_BYTES };
}

/** Extracts one panel's section from docs/restore-rockusb.md (between its `<a id="<id>"></a>` / `## ` heading and the next `## ` heading). */
function panelSection(guide: string, id: string): string {
  const lines = guide.split(/\r?\n/);
  const start = lines.findIndex((l) => l.includes(`id="${id}"`) || (/^##\s+/.test(l) && slug(l.replace(/^##\s+/, '')) === id));
  if (start < 0) throw new Error(`${GUIDE_REL} has no section for ${id}`);
  let end = lines.length;
  for (let i = start + 1; i < lines.length; i++) {
    if (/^##\s+/.test(lines[i]!) && i > start + 1) { end = i; break; }
  }
  return lines.slice(start, end).join('\n');
}

/** Parses `rkdeveloptool wl <lba> <file>` calls from a block of text (supports decimal or 0x hex LBA), with match index. */
function parseWriteCommands(text: string): { lba: number; file: string; index: number }[] {
  return [...text.matchAll(/\brkdeveloptool\s+wl\s+(0x[0-9a-f]+|\d+)\s+([A-Za-z0-9._-]+\.img)\b/gi)].map((m) => ({
    lba: Number.parseInt(m[1]!, m[1]!.toLowerCase().startsWith('0x') ? 16 : 10),
    file: m[2]!,
    index: m.index ?? -1,
  }));
}

/** Parses `rkdeveloptool rl <lba> <sectors> <file>` calls from a block of text (supports decimal or 0x hex), with match index. */
function parseReadCommands(text: string): { lba: number; sectors: number; file: string; index: number }[] {
  const num = (s: string) => Number.parseInt(s, s.toLowerCase().startsWith('0x') ? 16 : 10);
  return [...text.matchAll(/\brkdeveloptool\s+rl\s+(0x[0-9a-f]+|\d+)\s+(0x[0-9a-f]+|\d+)\s+([A-Za-z0-9._-]+)\b/gi)].map((m) => ({
    lba: num(m[1]!),
    sectors: num(m[2]!),
    file: m[3]!,
    index: m.index ?? -1,
  }));
}

/** Parses `rkdeveloptool rd[ <args>]` calls from a block of text, with trailing argument text and match index. */
function parseResetCommands(text: string): { args: string; index: number }[] {
  return [...text.matchAll(/\brkdeveloptool\s+rd([^\r\n`]*)/gi)].map((m) => ({
    args: m[1]!.trim(),
    index: m.index ?? -1,
  }));
}

/** Extracts a `## <Heading>` section by its slug. */
function headingSection(guide: string, headingSlug: string): string {
  const lines = guide.split(/\r?\n/);
  const start = lines.findIndex((l) => /^##\s+/.test(l) && slug(l.replace(/^##\s+/, '')) === headingSlug);
  if (start < 0) throw new Error(`${GUIDE_REL} has no ## section with slug "${headingSlug}"`);
  let end = lines.length;
  for (let i = start + 1; i < lines.length; i++) {
    if (/^##\s+/.test(lines[i]!)) { end = i; break; }
  }
  return lines.slice(start, end).join('\n');
}

/** Parses rows of the first Markdown table in a panel section: Part | File | Start LBA | Sectors | Size. */
function parseRestoreTable(section: string): { part: string; file: string; lbaDec: number; lbaHex: number; sectors: number; bytes: number }[] {
  const lines = section.split(/\r?\n/);
  const rows: { part: string; file: string; lbaDec: number; lbaHex: number; sectors: number; bytes: number }[] = [];
  let inTable = false;
  for (const line of lines) {
    if (line.trim().startsWith('|')) {
      const cells = line.trim().slice(1, -1).split('|').map((c) => c.trim());
      if (!inTable) { inTable = true; continue; } // header row
      if (cells.every((c) => /^:?-{3,}:?$/.test(c))) continue; // separator row
      const part = cells[0]!.replace(/`/g, '').trim();
      const file = cells[1]!.replace(/`/g, '').trim();
      const decMatch = cells[2]!.match(/\b(\d+)\b/);
      const hexMatch = cells[2]!.match(/\b(0x[0-9a-f]+)\b/i);
      const secMatch = cells[3]!.replace(/[,`]/g, '').match(/\b(\d+)\b/);
      const bytesMatch = cells[4]!.replace(/[,`]/g, '').match(/\b(\d+)\s*bytes\b/i);
      rows.push({
        part,
        file,
        lbaDec: decMatch ? Number.parseInt(decMatch[1]!, 10) : Number.NaN,
        lbaHex: hexMatch ? Number.parseInt(hexMatch[1]!, 16) : Number.NaN,
        sectors: secMatch ? Number.parseInt(secMatch[1]!, 10) : Number.NaN,
        bytes: bytesMatch ? Number.parseInt(bytesMatch[1]!, 10) : Number.NaN,
      });
    } else if (inTable) {
      break;
    }
  }
  return rows;
}

describe('manual restore guide and installer.json undo links', () => {
  const allFrames = readdirSync(join(REPO, 'frames'), { withFileTypes: true })
    .filter((d) => d.isDirectory())
    .map((d) => d.name)
    .sort();

  it('every frame words.help.undo link into this repo resolves to an existing file and anchor', () => {
    const checked: string[] = [];
    for (const id of allFrames) {
      const undo = readInstaller(id)?.words?.help?.undo;
      if (!undo || !undo.startsWith(BLOB_PREFIX)) continue;
      checked.push(id);
      const relWithAnchor = undo.slice(BLOB_PREFIX.length);
      const [rel, anchor] = relWithAnchor.split('#');
      const target = join(REPO, rel!);
      expect(existsSync(target), `${id}: words.help.undo target ${rel} does not exist`).toBe(true);
      if (anchor) {
        expect(markdownAnchors(target).has(anchor.toLowerCase()), `${id}: words.help.undo anchor #${anchor} missing in ${rel}`).toBe(true);
      }
    }
    expect(checked.length).toBeGreaterThanOrEqual(ROCKUSB_FRAMES.length);
  });

  it('covers every RockUSB frame declared in frames/*/design/installer.json', () => {
    const declared = allFrames.filter((id) => {
      const steps = readInstaller(id)?.flows?.install?.steps ?? [];
      return steps.some((s) => s.transport === 'rockusb');
    });
    expect(declared).toEqual(ROCKUSB_FRAMES.map((f) => f.id).sort());
  });

  it.each(ROCKUSB_FRAMES)('$id: words.help.undo points to its section in docs/restore-rockusb.md', ({ id }) => {
    const undo = readInstaller(id)?.words?.help?.undo;
    expect(undo).toBe(`${BLOB_PREFIX}${GUIDE_REL}#${id}`);
  });

  it.each(ROCKUSB_FRAMES)('$id: guide table, write commands, backup prefix, and undoCli match the recipe and layout', ({ id, layout, restore, idPrefix }) => {
    expect(existsSync(GUIDE_PATH), `${GUIDE_REL} does not exist`).toBe(true);
    const guide = readFileSync(GUIDE_PATH, 'utf8');
    const section = panelSection(guide, id);
    const expected = restore.map((p) => expectedPart(layout, p));

    // Backup folder prefix matches recipe.backup.idPrefix
    expect(section, `${id}: backup prefix ${idPrefix}`).toContain(`\`${idPrefix}-\``);

    // Table rows match recipe.backup.restore in exact order, LBA (dec + hex), sectors, and exact bytes
    const rows = parseRestoreTable(section);
    expect(rows.map((r) => r.part), `${id}: restore parts order`).toEqual(expected.map((e) => e.part));
    for (let i = 0; i < expected.length; i++) {
      const want = expected[i]!;
      const got = rows[i]!;
      expect(got.file, `${id} ${want.part} file`).toBe(want.file);
      expect(got.lbaDec, `${id} ${want.part} decimal LBA`).toBe(want.startLba);
      expect(got.lbaHex, `${id} ${want.part} hex LBA`).toBe(want.startLba);
      expect(got.sectors, `${id} ${want.part} sectors`).toBe(want.sectors);
      expect(got.bytes, `${id} ${want.part} bytes`).toBe(want.bytes);
    }

    // Write commands in the panel section match exact restore order, LBAs, and filenames
    const guideWrites = parseWriteCommands(section);
    expect(guideWrites.map(({ lba, file }) => ({ lba, file })), `${id}: guide rkdeveloptool wl commands`).toEqual(
      expected.map((e) => ({ lba: e.startLba, file: e.file })),
    );

    // ppt 8-digit hex LBA strings match layout (boot + next partition proving boot's size)
    const boot = expected.find((e) => e.part === 'boot')!;
    const pptHex = (n: number) => n.toString(16).padStart(8, '0');
    const nextAfterBoot = Object.entries(layout.parts).find(([, p]) => p.startLba === boot.startLba + boot.sectors);
    expect(nextAfterBoot, `${id}: layout has a partition immediately after boot`).toBeDefined();
    const [nextName, nextPart] = nextAfterBoot!;
    expect(section, `${id}: ppt 8-hex-digit boot LBA`).toContain(`\`${pptHex(boot.startLba)}\``);
    expect(section, `${id}: ppt 8-hex-digit next-partition (${nextName}) LBA`).toContain(`\`${pptHex(nextPart.startLba)}\` (\`${nextName}\`)`);

    // Read-back commands match the layout's LBAs, sector counts, and pre-write / post-write ordering
    const guideReads = parseReadCommands(section);
    const readTriples = guideReads.map(({ lba, sectors, file }) => ({ lba, sectors, file }));
    const fullBootRead = guideReads.find((r) => r.lba === boot.startLba && r.sectors === boot.sectors && r.file === 'check_boot.img');
    expect(fullBootRead, `${id}: full boot read-back`).toBeDefined();
    if ('loader' in layout) {
      const uboot = expected.find((e) => e.part === copyAName(layout))!;
      expect(section, `${id}: ppt 8-hex-digit uboot LBA`).toContain(`\`${pptHex(uboot.startLba)}\``);
      const copyBLba = uboot.startLba + uboot.sectors;
      const preCopyB = guideReads.find((r) => r.lba === copyBLba && r.sectors === uboot.sectors && r.file === 'check_uboot_b_before.img');
      expect(preCopyB, `${id}: pre-write Copy B check (rl ${copyBLba} ${uboot.sectors} check_uboot_b_before.img)`).toBeDefined();
      expect(preCopyB!.index, `${id}: pre-write Copy B check must come before the first wl`).toBeLessThan(guideWrites[0]!.index);
      expect(readTriples, `${id}: 32 MiB read-wall probe`).toContainEqual({
        lba: layout.readWall.lba,
        sectors: layout.readWall.sectors,
        file: 'probe_over32m.bin',
      });
      // Full check_boot.img stands under "NOT all `0xCC`"; check_boot_head.img stands under "WAS all `0xCC`"
      const notAllCc = section.indexOf('NOT all `0xCC`');
      const wasAllCc = section.indexOf('WAS all `0xCC`');
      expect(notAllCc, `${id}: "NOT all \`0xCC\`" heading`).toBeGreaterThan(-1);
      expect(wasAllCc, `${id}: "WAS all \`0xCC\`" heading`).toBeGreaterThan(notAllCc);
      expect(fullBootRead!.index, `${id}: check_boot.img under NOT all 0xCC`).toBeGreaterThan(notAllCc);
      expect(fullBootRead!.index, `${id}: check_boot.img before WAS all 0xCC`).toBeLessThan(wasAllCc);
      if (boot.startLba < layout.readWall.lba) {
        const headBootRead = guideReads.find(
          (r) => r.lba === boot.startLba && r.sectors === layout.readWall.lba - boot.startLba && r.file === 'check_boot_head.img',
        );
        expect(headBootRead, `${id}: boot head read-back below 32 MiB wall`).toBeDefined();
        expect(headBootRead!.index, `${id}: check_boot_head.img under WAS all 0xCC`).toBeGreaterThan(wasAllCc);
      }
      const ubootWrite = guideWrites.find((w) => w.file === uboot.file)!;
      // Copy A is read before it is written: a panel that already has the stock copy gets no needless flash write
      const preCopyA = guideReads.find((r) => r.lba === uboot.startLba && r.sectors === uboot.sectors && r.file === 'check_uboot_a_before.img');
      expect(preCopyA, `${id}: pre-write Copy A check (rl ${uboot.startLba} ${uboot.sectors} check_uboot_a_before.img)`).toBeDefined();
      expect(preCopyA!.index, `${id}: pre-write Copy A check must come after reading boot back`).toBeGreaterThan(fullBootRead!.index);
      expect(preCopyA!.index, `${id}: pre-write Copy A check must come before writing ${uboot.file}`).toBeLessThan(ubootWrite.index);
      expect(section.slice(preCopyA!.index, ubootWrite.index), `${id}: says to skip the write when Copy A matches`).toContain('If they match');
      const postCopyA = guideReads.find((r) => r.lba === uboot.startLba && r.sectors === uboot.sectors && r.file === 'check_uboot_a.img');
      const postCopyB = guideReads.find((r) => r.lba === copyBLba && r.sectors === uboot.sectors && r.file === 'check_uboot_b.img');
      expect(postCopyA, `${id}: post-write Copy A read-back`).toBeDefined();
      expect(postCopyB, `${id}: post-write Copy B read-back`).toBeDefined();
      expect(postCopyA!.index, `${id}: Copy A read-back must come after writing ${uboot.file}`).toBeGreaterThan(ubootWrite.index);
      expect(postCopyB!.index, `${id}: Copy B read-back must come after writing ${uboot.file}`).toBeGreaterThan(ubootWrite.index);
    } else {
      // Direct RockUSB (Dahua): probe boot start before first wl to prove stock U-Boot Loader (not RAM usbplug)
      const preProbe = guideReads.find(
        (r) => r.lba === layout.readWall.lba && r.sectors === layout.readWall.sectors && r.file === 'probe_boot.bin',
      );
      expect(preProbe, `${id}: pre-write boot read-wall probe (rl 0x${layout.readWall.lba.toString(16)} ${layout.readWall.sectors} probe_boot.bin)`).toBeDefined();
      expect(preProbe!.index, `${id}: pre-write boot probe must come before the first wl`).toBeLessThan(guideWrites[0]!.index);
    }

    // Exactly one plain `rkdeveloptool rd` (no argument), after the last write
    const resets = parseResetCommands(section);
    expect(resets, `${id}: exactly one rkdeveloptool rd`).toHaveLength(1);
    expect(resets[0]!.args, `${id}: rkdeveloptool rd must take no argument`).toBe('');
    expect(resets[0]!.index, `${id}: rkdeveloptool rd must come after the last wl`).toBeGreaterThan(guideWrites.at(-1)!.index);

    // installer.json words.help.undoCli matches the exact same write commands
    const undoCli = readInstaller(id)?.words?.help?.undoCli ?? '';
    expect(parseWriteCommands(undoCli).map(({ lba, file }) => ({ lba, file })), `${id}: words.help.undoCli`).toEqual(
      expected.map((e) => ({ lba: e.startLba, file: e.file })),
    );
  });

  it('Comparing read-back files byte count matches (readWall.lba - boot.startLba) * 512 in all three OS commands', () => {
    const guide = readFileSync(GUIDE_PATH, 'utf8');
    const compare = headingSection(guide, 'comparing-read-back-files');
    const headPanels = ROCKUSB_FRAMES.filter(({ layout }) => 'loader' in layout && layout.parts.boot!.startLba < layout.readWall.lba);
    expect(headPanels.length).toBeGreaterThan(0);
    const expectedBytes = [...new Set(headPanels.map(({ layout }) => (layout.readWall.lba - layout.parts.boot!.startLba) * SECTOR_BYTES))];
    expect(expectedBytes, 'all panels with a partial boot read share one below-wall byte count').toHaveLength(1);
    const n = expectedBytes[0]!;
    const macHead = [...compare.matchAll(/head\s+-c\s+(\d+)\s+boot\.img\s*\|\s*shasum\s+-a\s+256/g)].map((m) => Number(m[1]));
    const linuxHead = [...compare.matchAll(/head\s+-c\s+(\d+)\s+boot\.img\s*\|\s*sha256sum/g)].map((m) => Number(m[1]));
    const winHead = [...compare.matchAll(/ReadBytes\((\d+)\)/g)].map((m) => Number(m[1]));
    expect(macHead, 'macOS head -c byte count').toEqual([n]);
    expect(linuxHead, 'Linux head -c byte count').toEqual([n]);
    expect(winHead, 'Windows PowerShell ReadBytes byte count').toEqual([n]);
  });
});

describe('manual restore guide for the Mirror 1.1', () => {
  const ID = 'lululemon-mirror-1.1';
  const REL = 'docs/restore-mirror-1.1.md';
  const MiB = 1024 * 1024;
  const guide = readFileSync(join(REPO, REL), 'utf8');
  /** `sdX<n>`, as Linux numbers the partitions of the table `mmc part` shows. */
  const dev = (name: (typeof MIRROR11_GPT_NAMES)[number]) => `sdX${MIRROR11_GPT_NAMES.indexOf(name) + 1}`;
  const commands = [...guide.matchAll(/^ *```sh\n([\s\S]*?)^ *```$/gm)].flatMap((m) => m[1]!.split('\n').map((l) => l.trim()).filter(Boolean));
  /** What a `dd` reads or writes, in bytes from the start of `of`/`if`. */
  const dd = (line: string) => {
    const arg = (k: string) => new RegExp(`\\bdd\\b[^|]*\\s${k}=(\\S+)`).exec(line)?.[1];
    const bs = { '1M': MiB, '4096': 4096 }[arg('bs') ?? ''];
    if (!bs) throw new Error(`unknown block size: ${line}`);
    const n = (k: string) => (arg(k) === undefined ? undefined : Number(arg(k)) * bs);
    return { from: arg('if'), to: arg('of'), at: n('seek') ?? 0, skip: n('skip') ?? 0, bytes: n('count'), line };
  };

  it('words.help.undo points to it, and no command is offered in Kiln while nobody has tried it', () => {
    const help = readInstaller(ID)?.words?.help;
    expect(help?.undo).toBe(`${BLOB_PREFIX}${REL}`);
    expect(help?.undoCli).toBeUndefined();
  });

  it('the table has the layout\'s partition numbers, starts and sizes', () => {
    const rows = headingSection(guide, 'step-4-find-the-mirrors-disk').split('\n').filter((l) => l.startsWith('|')).slice(2)
      .map((l) => l.slice(1, -1).split('|').map((c) => c.trim().replace(/`/g, '')));
    const start = (lba: number) => `${lba} (0x${lba.toString(16)})`;
    expect(rows.map((r) => r.slice(0, 4))).toEqual([
      [dev('boot_a'), 'boot_a', start(BOOT_A_LBA), String(MIRROR11_PARTS.boot)],
      [dev('boot_b'), 'boot_b', start(BOOT_B_LBA), String(MIRROR11_PARTS.boot_b)],
      [dev('misc'), 'misc', start(MISC_BCB_LBA), String(MIRROR11_PARTS.misc)],
      [dev('userdata'), 'userdata', 'not recorded', 'differs'],
      [dev('vbmeta_a'), 'vbmeta_a', start(VBMETA_A_LBA), String(MIRROR11_PARTS.vbmeta_a)],
      ['none', 'U-Boot environment', start(UBOOT_ENV_LBA), String(MIRROR11_PARTS.uboot_env)],
    ]);
    expect(guide).toContain(`${MIRROR11_GPT_NAMES.length} partitions`);
    expect(guide).toContain(`\`0x${UBOOT_ENV_OFFSET.toString(16)}\``);
  });

  it('writes what Undo writes, where and in the order Undo does, and nothing else', () => {
    expect(mirror11.backup.erasesStorage).toBe(true);
    const parts = { uboot_env: { to: '/dev/sdX', at: UBOOT_ENV_OFFSET, bytes: UBOOT_ENV_SIZE }, boot_b: { to: `/dev/${dev('boot_b')}`, at: 0, bytes: undefined } };
    const writes = commands.filter((l) => /\bof=\/dev\//.test(l)).map(dd);
    expect(writes.map(({ from, to, at, bytes }) => ({ from, to, at, bytes }))).toEqual([
      { from: '/dev/zero', to: `/dev/${dev('userdata')}`, at: 0, bytes: 4096 },
      { from: '/dev/zero', to: `/dev/${dev('userdata')}`, at: 0, bytes: 4 * MiB },
      ...mirror11.backup.restore.map((p) => ({ from: `${p}.img`, ...parts[p as keyof typeof parts] })),
    ]);
    // never an ordinary file in /dev when the disk is gone: the read-back would then compare that file and pass
    for (const w of writes) {
      expect(w.line.startsWith(`test -b ${w.to} && sudo dd `), w.line).toBe(true);
      expect(w.line.endsWith(' conv=fsync,nocreat'), w.line).toBe(true);
    }
    // no other way to write a disk, on the computer or at the U-Boot prompt
    for (const l of commands) expect(l).toMatch(/^((test -b \/dev\/sdX\d* && )?sudo dd |sudo cmp |sha256sum -c |stat -c |grep -a -c |lsblk |grep \. \/sys\/class\/block\/sdX\*\/start$)/);
    expect(commands.filter((l) => />|\btee\b/.test(l))).toEqual([]);
    const uboot = [...guide.matchAll(/^ *```text\n([\s\S]*?)^ *```$/gm)].flatMap((m) => m[1]!.split('\n').map((l) => l.trim()).filter(Boolean));
    expect(uboot).toEqual(['mmc dev 2', 'mmc part', 'ums 0 mmc 2']);
  });

  it('reads every restored part back from the Mirror, not from the computer\'s memory, before the next write', () => {
    const step = headingSection(guide, 'step-5-save-erase-and-restore').split('\n').map((l) => l.trim());
    const reads = [
      `sudo dd if=/dev/${dev('userdata')} bs=1M count=4 iflag=direct status=none | cmp -n ${4 * MiB} - /dev/zero`,
      `sudo dd if=/dev/sdX bs=4096 skip=${UBOOT_ENV_OFFSET / 4096} count=1 iflag=direct status=none | cmp - uboot_env.img`,
      `sudo dd if=/dev/${dev('boot_b')} bs=1M iflag=direct status=none | cmp - boot_b.img`,
    ];
    const writes = step.filter((l) => /\bof=\/dev\//.test(l)).slice(1);
    expect(reads.map((r) => step[step.indexOf(r) - 1])).toEqual(writes);
    // and what was there is kept, and the firmware compared, before the first write
    const first = commands.findIndex((l) => /\bof=\/dev\//.test(l));
    expect(commands.slice(0, first)).toEqual(expect.arrayContaining([
      `sudo cmp vbmeta_a.img /dev/${dev('vbmeta_a')}`,
      `sudo dd if=/dev/${dev('userdata')} of=before-userdata-start.img bs=1M count=4 conv=excl`,
      `sudo dd if=/dev/sdX of=before-uboot_env.img bs=4096 skip=${UBOOT_ENV_OFFSET / 4096} count=1 conv=excl`,
      `sudo dd if=/dev/${dev('boot_b')} of=before-boot_b.img bs=1M conv=excl`,
    ]));
    // a second run, after a power cut, must not replace what was there with what the first run left
    for (const l of commands.filter((c) => c.includes(' of=before-'))) expect(l).toMatch(/ conv=excl$/);
    expect(guide).toContain(`\`${4 * MiB}\`, \`${UBOOT_ENV_SIZE}\`, and \`${MIRROR11_PARTS.boot_b}\``);
  });

  it('after the USB disk went away: all of Step 4 again before a write, and the saved files stay', () => {
    const partway = headingSection(guide, 'if-it-stops-partway');
    expect(partway).toMatch(/USB disk disappeared.*`ums 0 mmc 2`.*repeat all of Step 4 before any write/s);
    expect(partway).toMatch(/lost power.*keep the three `before-` files/);
  });

  it('has the backup\'s name and marker, and says of every command whether anyone ran it', () => {
    expect(guide).toContain(`\`${mirror11.backup.idPrefix}-\``);
    expect(guide).toContain(`grep -a -c '${GLASSWORKS_ENV_MARKER.split('=')[0]}=' uboot_env.img`);
    const steps = guide.split(/^## /m).filter((s) => /^Step \d/.test(s));
    expect(steps).toHaveLength(6);
    for (const s of steps) expect(s, s.split('\n')[0]).toMatch(/`(verified|untested)`/);
  });
});
