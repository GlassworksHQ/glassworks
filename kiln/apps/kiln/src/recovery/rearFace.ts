import type { RecoveryData } from '@glassworks/kiln-core';
import { MATERIAL as M } from './materials';

type Location = Extract<RecoveryData['port'], { edge: 'back' }>['at'];

/** Only the fittings. DeviceModel supplies the enclosure, stand and fabric and
 * places this drawing on the surface they belong to. The socket is the origin
 * of the rubber, the screwdriver and the cable. */
export function rearFace(at: Location, covered: boolean) {
  const [w, h] = at === 'handle' ? [410, 254] : at === 'pedestal' ? [402, 268] : [456, 314];
  const x = w * (at === 'speaker' ? 0.68 : 0.5);
  const y = h * (at === 'handle' ? 0.24 : at === 'speaker' ? 0.5 : 0.81);
  const scale = w * 0.38 / 232;
  const hardware = at === 'handle' ? `
    <g transform="translate(${x} ${h * 0.88})">
      <circle r="11" fill="${M.stand}" stroke="${M.slot}"/>
      <path d="M-3-5a6 6 0 1 0 6 0M0-7V0" fill="none" stroke="${M.buttonCap}" stroke-width="1.5"/>
    </g>
    <rect x="-116" y="-60" width="232" height="93" rx="36" transform="translate(${x} ${y}) scale(${scale})" fill="${M.boardBed}" stroke="${M.plugB}" stroke-width="4"/>`
    : at === 'pedestal' ? `
    <g transform="translate(${x} ${y})">
      <rect x="-20" y="-16" width="40" height="58" rx="16" fill="${M.sweep}" stroke="${M.buttonCap}"/>
      <circle cy="25" r="10" fill="${M.plate}" stroke="${M.pins}" stroke-width="2"/>
      <circle cy="25" r="5" fill="${M.dark}" stroke="${M.slot}"/>
      <circle cy="25" r="1.5" fill="${M.screw}"/>
    </g>`
    : `
    <pattern id="kr-mesh" width="3.4" height="3.4" patternUnits="userSpaceOnUse">
      <circle cx=".85" cy=".85" r=".75" fill="${M.caseSide}"/><circle cx="2.55" cy="2.55" r=".75" fill="${M.caseSide}"/>
    </pattern>
    <path d="M0 ${h * 0.82}L${w} ${h * 0.18}" stroke="${M.slot}" stroke-width="9"/>
    <path d="M0 ${h * 0.82}L${w} ${h * 0.18}" stroke="${M.caseSide}" stroke-width="7"/>
    <g transform="translate(${w / 2} ${y})">
      <circle r="96" fill="${M.plate}" stroke="${M.caseSide}" stroke-width="2"/>
      <circle r="95" fill="url(#kr-mesh)"/>
    </g>`;
  const socket = `<g transform="translate(${x} ${y})">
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
    <g id="kr-driver" style="filter:drop-shadow(-3px 5px 3px var(--tool-shadow))">
      <path d="M0-4 14-6 25-4.5H70V4.5H25L14 6 0 4Z" fill="url(#kr-steel)" stroke="${M.plugB}"/>
      <path d="M0-4 14-6 21-3 0 2Z" fill="${M.pins}"/>
      <rect x="56" y="-10" width="24" height="20" rx="4" fill="${M.caseB}" stroke="${M.plugB}"/>
      <path d="M62-9V9M67-9V9" stroke="${M.slot}" stroke-width="2"/>
      <path d="M72-12Q72-18 78-18H84Q93-12 103-15L166-20Q184-20 184 0T166 20L103 15Q93 12 84 18H78Q72 18 72 12Z" fill="url(#kr-grip)" style="stroke:var(--ember-a)"/>
      <path d="M81-13V13M104 6L164 8" stroke="${M.caseB}" stroke-width="5" opacity=".38"/>
      <path d="M103-9 164-13" stroke="${M.pins}" stroke-width="3" opacity=".7"/>
    </g>
    <g id="kr-insert">
      <path id="kr-lipSide" transform="translate(-2 3)" fill="${M.screwEdge}" stroke="${M.slot}" stroke-width="2"/>
      <path id="kr-lip" fill="url(#kr-rubber)" stroke="${M.screwEdge}" stroke-width="3"/>
      <path id="kr-edge" d="M-20 33H20" style="stroke:var(--ember-a)" stroke-width="4" stroke-linecap="round"/>
    </g>
  </g>` : '';
  return { w, h, x, y, art: hardware + socket + insert };
}

/** A single closed surface. Only the short span over the blade can flex. */
export function rubberLip(bend: number) {
  const x = -0.7 * bend, y = 33 - bend;
  return `M-80-60H80Q116-60 116-24V-3Q116 33 80 33H59C33 33 ${x + 22} ${y} ${x} ${y}S-42 33-63 33H-80Q-116 33-116-3V-24Q-116-60-80-60Z`;
}
