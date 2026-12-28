/**
 * Shard README banners: the generic banner-shard-on-{dark,light}.svg, and one per official shard in
 * shards/catalog.json (banner-shard-<id>-on-{dark,light}.svg).
 *
 * The drawing matches PaneLift on /shards/<id>: the panel's plate with an open socket, dashed sky
 * drop lines, and a lifted lit glass shard hovering above it. Each official shard's banner places
 * its own 24 × 24 icon.svg upright on the lifted face.
 *
 * generate.mjs writes every banner into public/brand/, and src/lib/shardBanners.ts checks at build
 * time that the committed files match shards/catalog.json, each shard's icon.svg, and
 * src/lib/shard-banners.json.
 */
import { BH, BW, CELL, TX, cellGuides, partBanner } from "./banner.mjs";
import { C, S, backCorner, guide, plateHeight, project } from "./draw.mjs";
import { measure } from "./text.mjs";

const RIGHT = BW - 24;
const NS = 'vector-effect="non-scaling-stroke"';

/**
 * Strip the outer <svg> wrapper from a shard's 24 × 24 stroke icon, rejecting unsafe elements
 * (same guard as DeviceBits.tsx's safeIcon).
 */
const UNSAFE = /<script|<foreignobject|<image|<style|\bon\w+\s*=|href|url\(|style=/i;
function iconInner(id, svg) {
  if (!/^<svg\b[^>]*\bviewBox="0 0 24 24"/.test(svg) || UNSAFE.test(svg)) {
    throw new Error(`${id}: its icon.svg isn't a plain 24 × 24 stroke icon`);
  }
  return svg.replace(/^<svg[^>]*>/, "").replace(/<\/svg>\s*$/, "").trim();
}

/** Throws unless the shard's name, path, and tagline fit the banner. */
function checkFit(id, name, code, desc) {
  if (measure(name, { font: "semibold", size: 20, ls: -0.6 }) > RIGHT - TX) {
    throw new Error(`${id}: the name "${name}" doesn't fit the banner even at 20 px`);
  }
  for (const [what, w] of [
    ["tagline", measure(desc, { size: 11.5 })],
    ["shards/<id> line", measure(code, { font: "mono", size: 12 })],
  ]) {
    if (TX + 1 + w > RIGHT) {
      throw new Error(`${id}: the ${what} runs ${(TX + 1 + w - RIGHT).toFixed(1)} px past the banner's edge; shorten it`);
    }
  }
}

/**
 * The isometric shard drawing: the panel's top plate with a centered open socket, dashed drop lines,
 * and a thick lit glass shard lifted out of it (optional 24 × 24 icon centered on the lifted face).
 */
function shardDrawing(t, icon) {
  const s = 0.56;
  const ox = 56 + backCorner(s);
  const oy = 68;
  const lift = 56;
  const sx = 46;
  const sy = 22;
  const sw = 108;
  const sh = 76;
  const sky = t.name === "dark" ? "#7dd3fc" : "#0369a1";
  const p = project(ox, oy, s);
  const at = (z) => `matrix(${(C * s).toFixed(6)} ${(S * s).toFixed(6)} ${(-C * s).toFixed(6)} ${(S * s).toFixed(6)} ${ox.toFixed(2)} ${(oy - z * s).toFixed(2)})`;
  const plateRect = (z, x, y, w, h, rx, attrs) =>
    `<g transform="${at(z)}"><rect x="${x}" y="${y}" width="${w}" height="${h}" rx="${rx}" ${attrs} ${NS}/></g>`;
  const top = p(sx, sy, lift)[1];
  const [cx, cy] = p(sx + sw / 2, sy + sh / 2, lift);
  const [gx, gy] = p(100, 60, lift - 10);

  // Dashed vertical drop lines from the socket's four corners up to the lifted shard's bottom edge
  const dropPath = [
    [sx, sy],
    [sx + sw, sy],
    [sx + sw, sy + sh],
    [sx, sy + sh],
  ]
    .map(([a, b]) => {
      const [x0, y0] = p(a, b, 0);
      const [x1, y1] = p(a, b, lift - 14);
      return `M${x0.toFixed(2)} ${y0.toFixed(2)}L${x1.toFixed(2)} ${y1.toFixed(2)}`;
    })
    .join("");

  // Base plate with slab thickness and an empty dashed socket in the center
  const basePlate =
    plateRect(-18, 0, 0, 200, 120, 9, `fill="${t.fg}" fill-opacity=".1" stroke="${t.fg}" stroke-opacity=".25" stroke-width=".5"`) +
    plateRect(0, 0, 0, 200, 120, 9, `fill="${t.bg}" stroke="${t.fg}" stroke-opacity=".6" stroke-width=".7"`) +
    plateRect(0.5, sx, sy, sw, sh, 8, `fill="${sky}" fill-opacity=".07" stroke="${sky}" stroke-opacity=".85" stroke-width=".85" stroke-dasharray="3.2 2.4"`);

  // Soft lit glow behind the raised shard
  const glow = `<ellipse cx="${gx.toFixed(2)}" cy="${gy.toFixed(2)}" rx="74" ry="32" fill="#a78bfa" opacity="${t.name === "light" ? 0.22 : 0.3}" filter="url(#softL)"/>`;

  // Stacked edge slices + lit face of the lifted shard
  const edgeColor = t.name === "light" ? "#6d28d9" : "#a78bfa";
  const shardBlock =
    plateRect(lift - 14, sx, sy, sw, sh, 8, `fill="${edgeColor}" fill-opacity="${t.name === "light" ? 0.42 : 0.48}"`) +
    plateRect(lift - 7, sx, sy, sw, sh, 8, `fill="${edgeColor}" fill-opacity="${t.name === "light" ? 0.58 : 0.62}"`) +
    plateRect(lift, sx, sy, sw, sh, 8, `fill="url(#lit)"`) +
    plateRect(lift, sx + 1, sy + 1, sw - 2, sh - 2, 7.5, `fill="none" stroke="#ffffff" stroke-opacity=".35" stroke-width=".7"`);

  // For a specific shard: its 24 × 24 stroke icon centered upright on the lifted face (like PaneLift)
  let glyph = "";
  if (icon) {
    const size = 27;
    const scale = size / 24;
    const ix = cx - size / 2;
    const iy = cy - size / 2;
    glyph = `<g transform="translate(${ix.toFixed(2)} ${iy.toFixed(2)}) scale(${scale.toFixed(4)})" fill="none" stroke="#0a0b0f" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">${icon}</g>`;
  } else {
    // Generic shard: a subtle inner glass facet on the lit face
    glyph = plateRect(lift, sx + 22, sy + 16, sw - 44, sh - 32, 5, `fill="#ffffff" fill-opacity=".2" stroke="#ffffff" stroke-opacity=".55" stroke-width=".8"`);
  }

  return (
    `<clipPath id="shardCell"><rect x="1" y="1" width="${CELL - 1}" height="${BH - 2}"/></clipPath>` +
    `<g clip-path="url(#shardCell)">` +
    cellGuides(t, ox, s, [top, oy, oy + plateHeight(s)]) +
    glow +
    basePlate +
    guide(dropPath, t, { op: 0.55, w: 0.75, dash: "3 2.4", color: sky }) +
    shardBlock +
    glyph +
    `</g>`
  );
}

/** Generic Glassworks Shard banner (banner-shard-on-{dark,light}.svg). */
export function genericShardBanner(t) {
  return partBanner(t, "shard", "Glassworks Shard", shardDrawing(t, null), {
    kicker: "GLASSWORKS · SHARD",
    nameA: "Glassworks",
    nameB: "Shard",
    code: "shards/<id>",
    desc: "An optional add-on, signed for your panel.",
    haze: "litHaze",
  });
}

/** Per-shard README banner (banner-shard-<id>-on-{dark,light}.svg). */
export function shardBanner(t, shard, tagline, iconSvg) {
  if (!tagline) throw new Error(`${shard.id}: no banner tagline in site/src/lib/shard-banners.json`);
  const code = `shards/${shard.id}`;
  checkFit(shard.id, shard.name, code, tagline);
  return partBanner(t, "shard", `${shard.name}, a Glassworks shard`, shardDrawing(t, iconInner(shard.id, iconSvg)), {
    kicker: "GLASSWORKS · SHARD",
    nameA: shard.name,
    code,
    desc: tagline,
    haze: "litHaze",
  });
}
