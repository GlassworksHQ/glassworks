import type { DashboardPreviews } from '@glassworks/setup-channel';

// The app's DashboardOutline, as it crosses the setup channel, and OutlineArt.kt's layout of it. Every letter is an
// instruction to draw a fixed shape, never text or a URL.
export const WINDOW_SIZE = 17;
const MAX_CARDS = 24;
const GROUP = /^[1-4](?:[htglpxdwmrb][lvcmkspawno][1-9a-zA-N]){0,24}$/;
/** One letter for each of up to 48 columns, but for 'f': all there are. */
const WIDTHS = '123456789abcdeghijklmnopqrstuvwxyzABCDEFGHIJKLMN';
const COLOR = /^#[0-9a-f]{6}$/i;

export interface Card { kind: string; about: string; columns: number }
export interface View { form: string; most: number; groups: { span: number; cards: Card[] }[] }
export interface Look { page: string; card: string; header: string; text: string; headerText: string; primary: string; climate: string }
export interface Previews { views: Map<number, View>; look: Look; width: number; height: number; sidebar: boolean }
export interface Placed extends Card { x: number; y: number; w: number; h: number }

/** For what the panel doesn't say, as an app from before 1.3.0: the brand's night. The panel says Home Assistant's own colors itself. */
const CARD = 'color-mix(in srgb, var(--s-fg) 7%, var(--night))';
const LOOK: Look = { page: 'var(--night)', card: CARD, header: CARD, text: 'var(--s-fg)', headerText: 'var(--s-fg)', primary: 'var(--sky)', climate: 'var(--ember-a)' };

const record = (v: unknown): v is Record<string, unknown> => typeof v === 'object' && v !== null && !Array.isArray(v);

function view(raw: unknown): View | undefined {
  if (!record(raw) || typeof raw.form !== 'string' || !/^[smpb]$/.test(raw.form) || !Array.isArray(raw.groups)) return undefined;
  if (raw.groups.length < 1 || raw.groups.length > 12 || !raw.groups.every((g): g is string => typeof g === 'string' && GROUP.test(g))) return undefined;
  const groups = raw.groups.map(g => ({
    span: Number(g[0]),
    cards: Array.from(g.slice(1).matchAll(/(.)(.)(.)/g), ([, kind = '', about = '', width = 'f']) => ({ kind, about, columns: WIDTHS.indexOf(width) + 1 || 99 })),
  }));
  const cards = groups.reduce((n, g) => n + g.cards.length, 0);
  if (cards < 1 || cards > MAX_CARDS) return undefined;
  const most = typeof raw.most === 'number' && raw.most >= 1 && raw.most <= 4 ? Math.floor(raw.most) : 4;
  return { form: raw.form, most, groups };
}

/** An app from before 1.3.0 says only up to three columns of letters. */
const OLD: Record<string, string> = { o: 'tof', '2': 'to6to6', g: 'gof', d: 'dcf', w: 'wwf', m: 'mmf', p: 'pof', e: 'lof' };
function old(raw: unknown): View | undefined {
  if (!Array.isArray(raw) || raw.length < 1 || raw.length > 3 || !raw.every(c => typeof c === 'string' && /^[o2gdwmpe]{1,6}$/.test(c))) return undefined;
  // A full one has up to 12 cards in each column: each keeps its first ones, as many as the picture has room for.
  const most = Math.floor(MAX_CARDS / raw.length);
  return view({ form: 's', groups: raw.map((c: string) => `1${Array.from(c, k => OLD[k]).join('').slice(0, most * 3)}`) });
}

export function readPreviews(raw: DashboardPreviews | undefined, outlines: Record<number, string[]> | undefined, count: number): Previews {
  const said = record(raw) && record(raw.views) ? raw : undefined;
  const from: Record<number, unknown> = said ? said.views : record(outlines) ? outlines : {};
  const views = new Map<number, View>();
  for (let i = 0; i < count && views.size < WINDOW_SIZE; i++) {
    const one = said ? view(from[i]) : old(from[i]);
    if (one) views.set(i, one);
  }
  const look = { ...LOOK };
  if (record(said?.look)) {
    for (const key of Object.keys(LOOK) as (keyof Look)[]) {
      const color = said.look[key];
      if (typeof color === 'string' && COLOR.test(color)) look[key] = color;
    }
  }
  const size = (at: number, or: number) => {
    const n = Array.isArray(said?.screen) ? Number(said.screen[at]) : 0;
    return n >= 200 && n <= 8000 ? n : or;
  };
  return { views, look, width: size(0, 1280), height: size(1, 800), sidebar: said?.sidebar === true };
}

export const HEADER = 56;
const GAP = 9;
const SIDE = 12;
const TOP = 14;
const WIDEST = 500;

export const docked = (p: Pick<Previews, 'width' | 'sidebar'>) => (p.sidebar && p.width > 870 ? 256 : 0);

const HEIGHTS = new Map<string, (w: number) => number>([
  ['h', () => 28], ['t', () => 58], ['b', () => 58], ['g', () => 112], ['l', () => 122], ['p', w => w * 0.56], ['x', () => 78],
  ['d', w => (w < 220 ? 124 : 190)], ['w', () => 118], ['m', () => 92], ['r', () => 112],
]);

/** Where Home Assistant puts the cards on a page [width] CSS px wide, as OutlineArt.kt has it. */
export function layOut(v: View, p: Pick<Previews, 'width' | 'height' | 'sidebar'>): Placed[] {
  const out: Placed[] = [];
  const left = docked(p);
  const room = p.width - left;
  const flow = (g: View['groups'][number], x: number, top: number, w: number, span = 1) => {
    const columns = 12 * span;
    const one = (w + GAP) / columns;
    let at = 0;
    let y = top;
    let high = 0;
    for (const card of g.cards) {
      const takes = Math.min(card.columns, columns);
      if (at + takes > columns) { y += high + GAP; at = 0; high = 0; }
      if (card.kind === 'h' && at === 0 && y > top) y += GAP;
      const wide = takes * one - GAP;
      const h = HEIGHTS.get(card.kind)?.(wide) ?? 58;
      out.push({ ...card, x: x + at * one, y, w: wide, h });
      high = Math.max(high, h);
      at += takes;
    }
    return y + high;
  };
  const masonry = (fit: number) => {
    const groups = v.groups.filter(g => g.cards.length);
    const used = Math.max(1, Math.min(fit, groups.length));
    const col = Math.min((room - 2 * SIDE - (used - 1) * GAP) / used, WIDEST);
    const x = left + (room - used * col - (used - 1) * GAP) / 2;
    const bottoms = Array<number>(used).fill(HEADER + TOP);
    for (const g of groups) {
      const top = Math.min(...bottoms);
      const at = bottoms.indexOf(top);
      bottoms[at] = flow(g, x + at * (col + GAP), top, col) + GAP;
    }
  };
  const first = v.groups.at(0);
  const second = v.groups.at(1);
  if (v.form === 'p' && first) {
    flow(first, left, HEADER, room);
    const card = out.at(0);
    if (card && out.length === 1) card.h = Math.max(card.h, p.height - HEADER);
  } else if (v.form === 'm') {
    masonry(Math.max(1, [300, 600, 900, 1200].filter(w => p.width >= w).length - (left ? 1 : 0)));
  } else if (v.form === 'b') {
    if (room < 760 || !first || !second) masonry(1);
    else {
      const side = Math.min(380, (room - 3 * GAP) / 3);
      flow(first, left + GAP, HEADER + TOP, room - side - 3 * GAP);
      flow(second, left + room - side - GAP, HEADER + TOP, side);
    }
  } else {
    const between = room <= 600 ? 8 : 32;
    const fit = Math.max(1, Math.min(v.most, Math.floor((room - between) / (320 + between))));
    const used = Math.max(1, Math.min(fit, v.groups.reduce((n, g) => n + Math.min(g.span, fit), 0)));
    const side = room <= 600 ? SIDE : between;
    const col = Math.min((room - 2 * side - (used - 1) * between) / used, WIDEST);
    const x = left + (room - used * col - (used - 1) * between) / 2;
    let at = 0;
    let y = HEADER + TOP;
    let bottom = y;
    for (const g of v.groups) {
      const span = Math.min(g.span, used);
      if (at + span > used) { at = 0; y = bottom + 2 * GAP; }
      bottom = Math.max(bottom, flow(g, x + at * (col + between), y, span * col + (span - 1) * between, span));
      at += span;
    }
  }
  return out;
}
