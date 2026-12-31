// @vitest-environment jsdom
// The parts and finishes of the Meta Portals and the Apolosign calendar: a pedestal, pods, lenses, a picture frame's
// moulding and a matte finish. The pedestal's model here is Meta Portal+'s shape (14-inch, 2nd gen).
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { DeviceModel, geometry, type FrameDesign, type FrameModel, type PedestalPart, type PodPart } from '../src';

const FRAMES = join(__dirname, '../../../frames');
const model = (id: string) => (JSON.parse(readFileSync(join(FRAMES, id, 'design', 'frame.json'), 'utf8')) as FrameDesign).model;
const calendar = model('apolosign-calendar');
const mirror = model('lululemon-mirror');
const tablet = model('google-pixel-tablet');

const grey = { dark: '#bdbdbb', light: '#ecebe9' };
const black = { dark: '#0b0c0d', light: '#3a3b3e' };
const portal: FrameModel = {
  body: { shape: 'rect', width: 259, height: 178, depth: 20, radius: 1.5 },
  bezel: 20.5,
  screen: { radius: 1, width: 217, height: 136, top: 21 },
  sides: { dark: '#b4b1ab', light: '#f2f0eb' },
  finish: 'matte',
  face: '#f5f3ee',
  mat: { rim: 4.6, color: '#efede8', groove: { width: 1.5, color: '#34343a', dark: { color: '#030304' } }, recess: true, dark: { color: '#2c2f35' } },
  mount: 'desk',
  lean: 13,
  view: { rx: -7, ry: -34 },
  parts: [
    { kind: 'lens', x: 11.6, y: 12, radius: 3.4, color: '#15161a', ring: '#5c5e64', dark: { color: '#08090b', ring: '#9aa0ab' } },
  ],
  dark: { face: '#222429', sides: { dark: '#101114', light: '#393c43' } },
};
const pedestal: PedestalPart = { kind: 'pedestal', width: 201, depth: 62, height: 134, gap: 66, zOffset: -31, seam: true, sides: grey, foot: { height: 2.4, sides: black, tongue: { width: 44, depth: 12 } } };
const pod: PodPart = { kind: 'pod', x: 0, y: -107.5, z: -1, width: 39, height: 14.5, depth: 16, radius: 7.2, sides: black, dark: { sides: grey }, caps: [{ dx: -12.6, radius: 5.6, color: '#111214', dark: { color: '#222222' } }] };
const plus: FrameModel = {
  body: { shape: 'rect', width: 313, height: 214, depth: 8.5, radius: 8 }, bezel: 8.5, screen: { radius: 2 },
  sides: black, finish: 'glass', mount: 'desk', lean: 48, view: { rx: -2, ry: 50 }, parts: [pedestal, pod],
};

const render = (m: FrameModel) => {
  const el = document.createElement('div');
  el.innerHTML = renderToStaticMarkup(<DeviceModel id="x" model={m} label="x" screen="/render.webp" />);
  return el;
};
const css = (file: string) => readFileSync(join(__dirname, '../src', file), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
const points = (faces: { points: string }[]) => faces.flatMap((f) => f.points.split(' ').map((p) => p.split(',').map(Number) as [number, number]));
/** what is drawn, after the shift that centres it, is on the stage */
const onStage = (m: FrameModel, aspect: number) => {
  const g = geometry(m, aspect);
  const [dx, dy] = g.transform.match(/-?[\d.]+(?=%)/g)!.map(Number) as [number, number];
  for (const [x, y] of points([...g.faces, ...g.pods, ...(g.pedestal ? [...g.pedestal.faces, ...g.pedestal.foot] : [])])) {
    expect(x + dx).toBeGreaterThanOrEqual(0);
    expect(x + dx).toBeLessThanOrEqual(100);
    expect(y + (dy * g.stageH) / 100).toBeGreaterThanOrEqual(0);
    expect(y + (dy * g.stageH) / 100).toBeLessThanOrEqual(g.stageH);
  }
};

describe('rear hardware', () => {
  it.each(['meta-portal', 'meta-portal-go', 'meta-portal-plus'])('turns through a side view and exposes the back of %s', id => {
    const m = model(id);
    const views = [-15, -60, -90, -120, -145, -180, 145];
    const turned = views.map(ry => {
      const g = geometry(m, 1.6, { rx: -5, ry });
      expect(g.faces.length).toBeGreaterThan(0);
      expect(JSON.stringify(g)).not.toMatch(/NaN|Infinity/);
      return g.rear.visible;
    });
    expect(turned).toEqual([false, false, false, true, true, true, true]);
  });

  it('anchors to the tilted case, upright pedestal or sloping fabric, in the same units as the body', () => {
    const view = { rx: 0, ry: 180 };
    const body = geometry(portal, 1.6, view);
    expect(body.rear.surface['--rear-tilt']).toBe('13deg');
    expect(Number(body.rear.surface['--rear-w'])).toBe(parseFloat(body.vars['--wp']!));
    const stand = geometry(plus, 1.6, view);
    const k = parseFloat(stand.vars['--wp']!) / plus.body.width;
    expect(stand.rear.surface['--rear-tilt']).toBe('0deg');
    expect(Number(stand.rear.surface['--rear-w'])).toBeCloseTo(pedestal.width * k, 2);
    expect(Number(stand.rear.surface['--rear-h'])).toBeCloseTo(pedestal.height * k, 2);
    const speaker = geometry(model('meta-portal-go'), 1.6, view);
    expect(parseFloat(speaker.rear.surface['--rear-tilt']!)).toBeLessThan(0);
    expect(Number(speaker.rear.surface['--rear-z'])).toBeLessThan(-Number(speaker.vars['--du']) / 2);
  });
});

describe('a pedestal', () => {
  it.each([0, 12, 28, 48])('draws the column, its foot and a finite scene at a lean of %s, from any side', (lean) => {
    for (const view of [undefined, { rx: -10, ry: -24 }, { rx: 10, ry: 24 }]) {
      const g = geometry({ ...plus, lean }, 1.5, view);
      expect(g.pedestal!.faces.length).toBeGreaterThan(10);
      expect(g.pedestal!.foot.length).toBeGreaterThan(5);
      expect(g.floorShadow).toBeDefined();
      expect(JSON.stringify(g)).not.toMatch(/NaN|Infinity/);
    }
  });

  it.each([2, 1.5, 0.8])('fits a %s stage with the pod and the foot', (aspect) => { onStage(plus, aspect); });

  it('has a flat top: from the front, level with it, the column is a rectangle', () => {
    const g = geometry({ ...plus, parts: [{ ...pedestal, foot: undefined }] }, 1.5, { rx: 0, ry: 0 });
    const front = g.pedestal!.faces.at(-1)!;
    const ys = new Set(points([front]).map(([, y]) => y));
    expect(ys.size).toBe(2);
  });

  it('keeps its top behind the leaned back it carries', () => {
    const l = (plus.lean! * Math.PI) / 180;
    const { height: h, depth: d } = plus.body;
    const backZ = -(d / 2) * Math.cos(l);
    const backY = (d / 2) * Math.sin(l);
    const floor = (h / 2) * Math.cos(l) + backY + pedestal.gap;
    const front = backZ + pedestal.zOffset! + pedestal.depth / 2;
    const planeZ = backZ + (floor - pedestal.height - backY) * Math.tan(l);
    expect(front).toBeLessThan(planeZ);
  });

  it('shows the seam only when the front faces the viewer, and only when asked', () => {
    expect(geometry(plus, 1.5).pedestal!.seam).toBeDefined();
    expect(geometry(plus, 1.5, { rx: 0, ry: 180 }).pedestal!.seam).toBeUndefined();
    expect(geometry({ ...plus, parts: [{ ...pedestal, seam: false }] }, 1.5).pedestal!.seam).toBeUndefined();
  });

  it('stays on the ground: no dock, no lift, outside the body, and the card does not float it', () => {
    const g = geometry(plus, 1.5);
    expect(g.dock).toBeUndefined();
    expect(g.vars['--ux']).toBeUndefined();
    const el = render(plus);
    expect(el.querySelector('[data-dock]')).toBeNull();
    expect(el.querySelector('[data-pedestal]')).not.toBeNull();
    const body = el.querySelector('[data-body]')!;
    expect(body.contains(el.querySelector('pattern'))).toBe(false);
    expect(css('FrameCard.module.css')).toMatch(/\.card:hover \.bob:has\(\[data-pedestal\]\),[^{]*\{\s*animation: none;/);
  });

  it('is woven unless fabric is false', () => {
    expect(render(plus).querySelector('pattern')).not.toBeNull();
    expect(render({ ...plus, parts: [{ ...pedestal, fabric: false }] }).querySelector('pattern')).toBeNull();
  });
});

describe('a pod', () => {
  it('is drawn over the glass, its discs last, in both looks', () => {
    const g = geometry(plus, 1.5);
    expect(g.pods.length).toBeGreaterThan(5);
    expect(g.pods.at(-1)!.fill).toBe('light-dark(#111214, #222222)');
    for (const f of g.pods) expect(f.fill).toMatch(/^light-dark\(/);
    const kids = [...render(plus).querySelector('[data-body]')!.children];
    expect(kids.map((k) => k.tagName.toLowerCase())).toEqual(['svg', 'div', 'svg']);
    expect(kids[2]!.querySelectorAll('polygon')).toHaveLength(g.pods.length);
  });

  it('hides its discs from behind', () => {
    expect(geometry(plus, 1.5, { rx: 0, ry: 180 }).pods.some((f) => f.fill.includes('#111214'))).toBe(false);
  });
});

describe('a lens', () => {
  it('sits where the frame puts it, and scales with the body', () => {
    const spec = portal.parts!.find((p) => p.kind === 'lens')!;
    for (const aspect of [2, 0.8]) {
      const g = geometry(portal, aspect);
      const [lens] = g.lenses;
      expect(parseFloat(lens!.left)).toBeCloseTo((spec.x / portal.body.width) * 100, 2);
      expect(parseFloat(lens!.top)).toBeCloseTo((spec.y / portal.body.height) * 100, 2);
      const units = Number(lens!.size.match(/\* ([\d.]+)/)![1]);
      expect(units / parseFloat(g.vars['--wp']!)).toBeCloseTo((2 * spec.radius) / portal.body.width, 3);
    }
  });

  it('falls back to the paint\'s lens', () => {
    const [lens] = geometry({ ...portal, parts: [{ kind: 'lens', x: 10, y: 10, radius: 2 }] }, 2).lenses;
    expect(lens!.color).toMatch(/^#[0-9a-f]{6}$/);
    expect(lens!.ring).toBeUndefined();
  });
});

describe('a pill-shaped sensor and a ringed button', () => {
  it('draws the X1i\'s sensor window wider than tall, in the silver panel\'s white front', () => {
    const x1i = model('shelly-wall-display-x1i');
    const g = geometry(x1i, 2);
    const units = (v: string) => Number(v.match(/\* ([\d.]+)/)![1]);
    expect(units(g.lenses[0]!.width!)).toBeGreaterThan(units(g.lenses[0]!.size) * 2);
    expect(g.vars['--dev-face']).toBe(`light-dark(${x1i.face}, ${x1i.dark!.face})`);
  });

  it('rings the 2016 Tab A\'s home button, on the right in landscape, and no button without a ring', () => {
    const tab = render(model('samsung-galaxy-tab-a-10-1-2016')).querySelector<HTMLElement>('[data-ring]')!;
    expect(parseFloat(tab.style.left)).toBeGreaterThan(90);
    expect(tab.style.borderColor).not.toBe('');
    expect(render(model('shelly-wall-display-xl')).querySelector('[data-ring]')).toBeNull();
  });
});

describe('the screens of the wide and square panels', () => {
  it.each(['aqara-s1-plus', 'shelly-wall-display-x2i', 'shelly-wall-display-x1i', 'sonoff-nspanel-pro-gen2'])('%s: has its display\'s shape, so the render isn\'t cropped', (id) => {
    const f = JSON.parse(readFileSync(join(FRAMES, id, 'design', 'frame.json'), 'utf8')) as FrameDesign;
    const { width, height } = f.model.screen;
    expect(width! / height!).toBeCloseTo(f.display!.width / f.display!.height, 2);
  });
});

describe('a picture frame (mat)', () => {
  it('gives the moulding, groove and lip to the CSS in stage units', () => {
    const g = geometry(portal, 2);
    const k = parseFloat(g.vars['--wp']!) / portal.body.width;
    expect(Number(g.vars['--mat-rim'])).toBeCloseTo(portal.mat!.rim * k, 2);
    expect(Number(g.vars['--mat-groove'])).toBeCloseTo(portal.mat!.groove!.width * k, 2);
    expect(g.vars['--mat-color']).toMatch(/^light-dark\(/);
    expect(Number(geometry(calendar, 2).vars['--mat-lip'])).toBeGreaterThan(0);
  });

  it('is under the screen, with a grain only where the finish has one', () => {
    const rim = render(calendar).querySelector('[data-grain]')!;
    expect(rim.getAttribute('data-grain')).toBe('light');
    expect(rim.nextElementSibling!.querySelector('img')).not.toBeNull();
    expect(render(portal).querySelector('[data-grain]')).toBeNull();
    expect(render({ ...calendar, mat: { ...calendar.mat!, dark: undefined } }).querySelector('[data-grain="both"]')).not.toBeNull();
  });

  it('shades a recessed screen above its picture, not beneath it', () => {
    expect(render(portal).querySelector('[data-recess]')).not.toBeNull();
    expect(css('DeviceModel.module.css')).toMatch(/\.model\[data-recess\] \.screen::after \{[^}]*inset: 0;[^}]*pointer-events: none;[^}]*box-shadow:/);
  });
});

describe('the frames from before', () => {
  const others = readdirSync(FRAMES, { withFileTypes: true }).filter((d) => d.isDirectory() && !/^(meta-portal|apolosign)/.test(d.name)).map((d) => d.name);

  it.each(others)('%s: has no pedestal or pod, and keeps its mount\'s camera', (id) => {
    const m = model(id);
    const g = geometry(m, 2);
    expect([g.pods, g.pedestal]).toEqual([[], undefined]);
    expect(g.vars['--ry']).toBe(m.mount === 'wall' ? '-22deg' : '-24deg');
    expect(Object.keys(g.vars).some((v) => v.startsWith('--mat'))).toBe(Boolean(m.mat));
  });

  it.each([['the Mirror', mirror, '0.5', '1.6'], ['the Pixel Tablet', tablet, '0.32', '1.1']])('%s keeps its floor shadow', (_, m, opacity, blur) => {
    const el = render(m);
    expect(el.querySelector('polygon[filter]')!.getAttribute('fill-opacity')).toBe(opacity);
    expect(el.innerHTML).toMatch(new RegExp(`stdDeviation="${blur}"`, 'i'));
  });
});
