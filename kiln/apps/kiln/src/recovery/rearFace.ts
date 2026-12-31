import type { RecoveryData } from '@glassworks/kiln-core';
import { MATERIAL as M } from './materials';

type Location = Extract<RecoveryData['port'], { edge: 'back' }>['at'];

/** Parts on the outer face, in the same coordinates as the rest of the case.
 * The socket is the origin for the rubber, the tool and the cable. */
export function rearFace(at: Location, w: number, h: number, radius: number, g: number, covered: boolean) {
  const x = w * (at === 'speaker' ? 0.66 : 0.5);
  const y = h * (at === 'handle' ? 0.22 : at === 'speaker' ? 0.5 : 0.87);
  const scale = w * 0.36 / 232;
  const mesh = `<pattern id="kr-mesh" width="4" height="4" patternUnits="userSpaceOnUse">
    <circle cx="1" cy="1" r=".85" fill="${M.caseSide}"/><circle cx="3" cy="3" r=".85" fill="${M.caseSide}"/>
  </pattern>`;
  const hardware = at === 'handle' ? `
    <rect width="${w}" height="${h}" rx="${radius}" fill="url(#kr-mesh)" opacity=".65"/>
    <path d="M${w * 0.16} 0h${w * 0.12}m${w * 0.04} 0h${w * 0.08}" stroke="${M.slot}" stroke-width="4" stroke-linecap="round"/>
    <g transform="translate(${x} ${h * 0.87})">
      <circle r="13" fill="${M.stand}" stroke="${M.slot}"/>
      <path d="M-3-5a6 6 0 1 0 6 0M0-7V0" fill="none" stroke="${M.buttonCap}" stroke-width="1.5"/>
    </g>
    <rect x="-116" y="-60" width="232" height="93" rx="36" transform="translate(${x} ${y}) scale(${scale})" fill="${M.boardBed}" stroke="${M.plugB}" stroke-width="4"/>`
    : at === 'pedestal' ? `
    <rect x="${w * 0.44}" y="-9" width="${w * 0.12}" height="11" rx="4" fill="${M.plate}" stroke="${M.stand}"/>
    <path d="M0 ${h * 0.8}h${w}" stroke="${M.caseSide}" stroke-width="2"/>
    <g transform="translate(${w * 0.18} ${h * 0.45})">
      <rect width="${w * 0.64}" height="${h * 0.54}" rx="6" fill="${M.stand}" stroke="${M.slot}"/>
      <rect width="${w * 0.64}" height="${h * 0.54}" rx="6" fill="url(#kr-mesh)"/>
    </g>
    <rect x="${x - 14}" y="${y - 10}" width="28" height="37" rx="10" fill="${M.caseB}"/>
    <circle cx="${x}" cy="${y + 17}" r="6" fill="${M.dark}" stroke="${M.slot}"/>`
    : `
    <path d="M0 ${h * 0.82}L${w} ${h * 0.24}" stroke="${M.caseSide}" stroke-width="5"/>
    <circle cx="${w / 2}" cy="${y}" r="${w * 0.2}" fill="${M.stand}" stroke="${M.caseSide}" stroke-width="3"/>
    <circle cx="${w / 2}" cy="${y}" r="${w * 0.2}" fill="url(#kr-mesh)"/>
    <path d="M${w * 0.24} ${h * 0.69}L${w * 0.05} ${h}" stroke="${M.plugB}" stroke-width="18" stroke-linecap="round"/>`;
  const socket = `<g transform="translate(${x} ${y}) scale(${g})">
    <rect x="-17" y="-9" width="34" height="18" rx="8" fill="${M.caseSide}" stroke="${M.plugB}"/>
    <rect x="-12" y="-5" width="24" height="10" rx="5" fill="${M.dark}" stroke="${M.screwEdge}" stroke-width="1.5"/>
    <path d="M-7 0H7" stroke="${M.buttonCap}" stroke-width="2"/>
  </g>`;
  const insert = at === 'handle' && covered ? `<g transform="translate(${x} ${y}) scale(${scale})">
    <linearGradient id="kr-rubber" x2="0" y2="1">
      <stop stop-color="${M.buttonCap}"/><stop offset=".32" stop-color="${M.pins}"/><stop offset="1" stop-color="${M.screw}"/>
    </linearGradient>
    <linearGradient id="kr-steel" x2="0" y2="1">
      <stop stop-color="${M.plugB}"/><stop offset=".3" stop-color="${M.sweep}"/><stop offset="1" stop-color="${M.slot}"/>
    </linearGradient>
    <linearGradient id="kr-grip" x2="0" y2="1">
      <stop style="stop-color:var(--ember-a)"/><stop offset="1" style="stop-color:var(--ember-b)"/>
    </linearGradient>
    <g id="kr-driver">
      <path d="M0-4 14-6 25-4.5H70V4.5H25L14 6 0 4Z" fill="url(#kr-steel)" stroke="${M.plugB}"/>
      <path d="M0-4 14-6 21-3 0 2Z" fill="${M.pins}"/>
      <rect x="56" y="-10" width="24" height="20" rx="4" fill="${M.caseB}" stroke="${M.plugB}"/>
      <path d="M62-9V9M67-9V9" stroke="${M.slot}" stroke-width="2"/>
      <path d="M72-12Q72-18 78-18H84Q93-12 103-15L166-20Q184-20 184 0T166 20L103 15Q93 12 84 18H78Q72 18 72 12Z" fill="url(#kr-grip)" style="stroke:var(--ember-a)"/>
      <path d="M81-13V13M104 6L164 8" stroke="${M.caseB}" stroke-width="5" opacity=".38"/>
      <path d="M103-9 164-13" stroke="${M.pins}" stroke-width="3" opacity=".7"/>
    </g>
    <g id="kr-insert">
      <path id="kr-lip" fill="url(#kr-rubber)" stroke="${M.screwEdge}" stroke-width="3"/>
      <path id="kr-edge" d="M-20 33H20" style="stroke:var(--ember-a)" stroke-width="4" stroke-linecap="round"/>
    </g>
  </g>` : '';
  return { x, y, art: mesh + hardware + socket + insert };
}

/** A single closed surface. Only the short span over the blade can flex. */
export function rubberLip(bend: number) {
  const x = -0.7 * bend, y = 33 - bend;
  return `M-80-60H80Q116-60 116-24V-3Q116 33 80 33H59C33 33 ${x + 22} ${y} ${x} ${y}S-42 33-63 33H-80Q-116 33-116-3V-24Q-116-60-80-60Z`;
}
