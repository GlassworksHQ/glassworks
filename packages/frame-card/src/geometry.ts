// The 3D device mockup's geometry, ported from glassworks.dev `src/components/deviceGeometry.ts`
// (fbfd364), one copy for Kiln's frame cards and the site's. The site keeps its models in a
// table there; here each frame's model comes from its own `frames/<id>/design/frame.json` (the
// `model` section in planning's decisions.md, "frame.json describes the device's look in millimetres").
// The maths is the site's: fit the body to the stage, pose it for its mount, shade the sides that
// face the viewer, and give the CSS-3D front glass the same transform. A dock part (the Pixel
// Tablet dock) is built here, on the level floor, and drawn apart from the body so the body can lift off it.
import type { ButtonPart, DockPart, FrameModel, LensPart, PedestalPart, PodPart, TubePart } from './frame';
import { PAINT } from './paint';

type V3 = [number, number, number];

/* viewing angle per mount: wall panels from a little below eye level, floor mirrors nearly face-on */
const VIEWS = {
  wall: { rx: 9, ry: -22 },
  floor: { rx: 3, ry: -24 },
  lean: { rx: 3, ry: -24 },
  /* on a desk or counter, e.g. in a dock */
  desk: { rx: 10, ry: -24 },
} as const;
const PERSPECTIVE = 170;

const rad = (deg: number) => (deg * Math.PI) / 180;

/* CSS "rotateX(rx) rotateY(ry) rotateX(lean)": p' = Rx(Ry(Rlean(p))). y down; positive lean tips the top away. */
function rotate([x0, y0, z0]: V3, view: { rx: number; ry: number }, lean = 0): V3 {
  const l = rad(lean);
  const x = x0;
  const y = Math.cos(l) * y0 - Math.sin(l) * z0;
  const z = Math.sin(l) * y0 + Math.cos(l) * z0;
  const a = rad(view.ry);
  const x1 = Math.cos(a) * x + Math.sin(a) * z;
  const z1 = -Math.sin(a) * x + Math.cos(a) * z;
  const b = rad(view.rx);
  return [x1, Math.cos(b) * y - Math.sin(b) * z1, Math.sin(b) * y + Math.cos(b) * z1];
}

/**
 * Segments per rounded corner: 6 for a corner that is small next to the body, up to 16 as it grows, so a
 * body that is all corner (a round dial) has 64 sides instead of 24 and its edge stays smooth.
 */
function cornerSteps(w: number, h: number, r: number) {
  return Math.min(16, Math.max(6, Math.round((32 * r) / Math.min(w, h))));
}

/* the rounded-rectangle outline, clockwise on screen, with outward normals */
function outline(w: number, h: number, r: number, steps = cornerSteps(w, h, r)) {
  const hw = w / 2;
  const hh = h / 2;
  const corners: [number, number, number][] = [[hw - r, -hh + r, -90], [hw - r, hh - r, 0], [-hw + r, hh - r, 90], [-hw + r, -hh + r, 180]];
  const pts: { x: number; y: number; nx: number; ny: number }[] = [];
  for (const [cx, cy, start] of corners) {
    for (let i = 0; i <= steps; i++) {
      const t = rad(start + (90 * i) / steps);
      pts.push({ x: cx + r * Math.cos(t), y: cy + r * Math.sin(t), nx: Math.cos(t), ny: Math.sin(t) });
    }
  }
  return pts;
}

const LIGHT: V3 = (() => {
  const v: V3 = [-0.45, -0.75, 0.5];
  const n = Math.hypot(...v);
  return [v[0] / n, v[1] / n, v[2] / n];
})();

/** Mixes two of the model's paint colours, as `#rrggbb`. */
function mix(a: string, b: string, t: number) {
  const pa = [1, 3, 5].map((i) => parseInt(a.slice(i, i + 2), 16));
  const pb = [1, 3, 5].map((i) => parseInt(b.slice(i, i + 2), 16));
  return `#${pa.map((v, i) => Math.round(v + (pb[i]! - v) * t).toString(16).padStart(2, '0')).join('')}`;
}

/** A colour in both looks: CSS light-dark() when a frame has a dark one, so the page's color-scheme picks it. */
const either = (light: string, dark?: string) => (dark && dark !== light ? `light-dark(${light}, ${dark})` : light);

const f3 = (n: number) => +n.toFixed(3);

/** no view: rotate(p, LEVEL, lean) takes a point from the body's frame to the level floor's (y down) */
const LEVEL = { rx: 0, ry: 0 } as const;

const sub = (a: V3, b: V3): V3 => [a[0] - b[0], a[1] - b[1], a[2] - b[2]];
const dot = (a: V3, b: V3) => a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
const unit = (v: V3): V3 => {
  const n = Math.hypot(...v) || 1;
  return [v[0] / n, v[1] / n, v[2] / n];
};

/** a level ellipse at height y, around z = zc, as points */
function ellipse(rx: number, rz: number, y: number, zc: number, n = 28): V3[] {
  return Array.from({ length: n }, (_, i): V3 => {
    const t = (i / n) * Math.PI * 2;
    return [Math.cos(t) * rx, y, zc + Math.sin(t) * rz];
  });
}

/**
 * A stadium (a rectangle with fully round ends), `len` long and `wide` across, as points [along, across]
 * by the direction of their outward normal, so two stadiums sampled alike can be joined point to point.
 */
function stadium(len: number, wide: number, n = 36): [number, number][] {
  const r = wide / 2;
  const half = Math.max(0, len / 2 - r);
  return Array.from({ length: n }, (_, i) => {
    const t = ((i + 0.5) / n) * Math.PI * 2;
    return [Math.sign(Math.cos(t)) * half + r * Math.cos(t), r * Math.sin(t)];
  });
}

/**
 * The dock on the level floor (mm, y down, z towards the viewer), after the Pixel Tablet's: a smooth
 * pill-shaped plate on the body's leaned back, wrapped in fabric that runs back and down from the
 * pill to a stadium-shaped foot on the floor. So its ends are cones and its side is a triangle with a
 * round top. `bodyFloor` is the body's lowest point; the floor is `gap` below it.
 */
function dockShape(dk: DockPart, body: FrameModel['body'], lean: number, bodyFloor: number) {
  const l = rad(lean);
  const back0 = rotate([0, body.height / 2, -body.depth / 2], LEVEL, lean);
  const floor = bodyFloor + dk.gap;
  const onBack = (y: number) => back0[2] + (y - back0[1]) * Math.tan(l);
  // the pill: up the body's back from just above the floor to the dock's height
  const foot = Math.min(6, dk.height / 10);
  const tall = (dk.height - foot) / Math.cos(l);
  const yc = floor - foot - (tall / 2) * Math.cos(l);
  const zc = onBack(yc);
  const onPlate = (x: number, v: number, out = 0): V3 => [x, yc - v * Math.cos(l) - out * Math.sin(l), zc - v * Math.sin(l) + out * Math.cos(l)];
  const pill = stadium(dk.width, tall).map(([x, v]) => onPlate(x, v));
  // the foot: as wide as the pill, `depth` deep, from where the body's back meets the floor. Its back
  // pairs with the pill's top, so the fabric slopes from the top down to the floor behind
  const front = onBack(floor);
  const back = front - dk.depth;
  const toe = stadium(dk.width, dk.depth).map(([x, b]): V3 => [x, floor, (front + back) / 2 - b]);
  const sides = pill.map((p, i) => {
    const j = (i + 1) % pill.length;
    return [p, pill[j]!, toe[j]!, toe[i]!];
  });
  // the smooth plate in the fabric's rim, and the four contacts near its foot
  const rim = Math.min(4, tall / 8);
  const plate = stadium(dk.width - 2 * rim, tall - 2 * rim).map(([x, v]) => onPlate(x, v, 0.4));
  const pins = [-1.5, -0.5, 0.5, 1.5].map((i) => onPlate(i * 5, -tall / 2 + rim + 7, 0.6));
  return { polygons: [...sides, pill, toe], plate, pins, floor, front, back, crown: onPlate(0, tall / 2), points: [...pill, ...toe] };
}

/** A closed prism: `a` and `b` are its two ends, sampled alike. */
const prism = (a: V3[], b: V3[]): V3[][] => [
  ...a.map((p, i) => {
    const j = (i + 1) % a.length;
    return [p, a[j]!, b[j]!, b[i]!];
  }),
  a,
  b,
];

/**
 * A fixed pedestal on the level floor (mm, y down, z towards the viewer): an upright column with fully round
 * ends and a flat top, behind the leaned body, which hangs off its front (Meta Portal+). `gap` is from the
 * body's lowest point to the floor; the foot's base is the bottom `foot.height` of the column's height.
 */
function pedestalShape(ped: PedestalPart, body: FrameModel['body'], lean: number, bodyFloor: number) {
  const floor = bodyFloor + ped.gap;
  const base = floor - (ped.foot?.height ?? 0);
  const top = floor - ped.height;
  const zc = rotate([0, 0, -body.depth / 2], LEVEL, lean)[2] + (ped.zOffset ?? 0);
  const front = zc + ped.depth / 2;
  const at = (y: number) => stadium(ped.width, ped.depth, 48).map(([x, dz]): V3 => [x, y, zc - dz]);
  const column = prism(at(top), at(base));
  // the foot: a thin rim under the column and, for one with a tongue, a tab out of the front
  const foot: V3[][][] = [];
  if (ped.foot) {
    foot.push(prism(at(base), at(floor)));
    const { tongue } = ped.foot;
    if (tongue) {
      const back = front - 6;
      const tab = (y: number) => outline(tongue.width, tongue.depth + 6, Math.min(4, tongue.depth / 2), 4).map((p): V3 => [p.x, y, (front + tongue.depth + back) / 2 + p.y]);
      foot.push(prism(tab(floor - ped.foot.height * 0.7), tab(floor)));
    }
  }
  const seam: [V3, V3] | undefined = ped.seam ? [[0, top, front], [0, base, front]] : undefined;
  return { column, foot, seam, top, floor, zc, points: [...column.flat(), ...foot.flat(2)] };
}

/** A pod on the level floor's axes: a rounded block in the body's frame, leaned with it, and the discs on its front. */
function podShape(pod: PodPart, lean: number) {
  const z = pod.z ?? 0;
  const ring = outline(pod.width, pod.height, Math.min(pod.radius ?? Math.min(pod.width, pod.height) / 3, pod.width / 2, pod.height / 2), 6);
  const end = (dz: number) => ring.map((p) => rotate([pod.x + p.x, pod.y + p.y, z + dz], LEVEL, lean));
  const block = prism(end(pod.depth / 2), end(-pod.depth / 2));
  const discs = (pod.caps ?? []).map((cap) => ({
    cap,
    points: ellipse(cap.radius, cap.radius, 0, 0, 24).map(([x, , y]) => rotate([pod.x + (cap.dx ?? 0) + x, pod.y + (cap.dy ?? 0) + y, z + pod.depth / 2], LEVEL, lean)),
  }));
  return { pod, block, discs, points: block.flat() };
}

/** A face's normal (Newell's method, which a many-sided cap needs too), unit length, or undefined if it has no area. */
function normal(v: V3[]): V3 | undefined {
  const raw = v.reduce<V3>((s, p, i) => {
    const q = v[(i + 1) % v.length]!;
    return [s[0] + (p[1] - q[1]) * (p[2] + q[2]), s[1] + (p[2] - q[2]) * (p[0] + q[0]), s[2] + (p[0] - q[0]) * (p[1] + q[1])];
  }, [0, 0, 0]);
  return Math.hypot(...raw) < 1e-9 ? undefined : unit(raw);
}

const centroid = (v: V3[]): V3 => v.reduce<V3>((s, p) => [s[0] + p[0] / v.length, s[1] + p[1] / v.length, s[2] + p[2] / v.length], [0, 0, 0]);

/**
 * The faces of a closed, roughly convex solid that face the viewer, shaded like the body's sides,
 * back to front. `lift` lightens them all, for a smoother material.
 */
function solidFaces(polygons: V3[][], centre: V3, sides: { dark: string; light: string }, view: { rx: number; ry: number }, k: number, Q: (p: V3) => [number, number], lift = 0, night?: { dark: string; light: string }): Face[] {
  const V = (p: V3) => rotate([p[0] * k, p[1] * k, p[2] * k], view);
  const mid = V(centre);
  const camera: V3 = [0, 0, PERSPECTIVE];
  const faces: { face: Face; z: number }[] = [];
  for (const q of polygons) {
    const v = q.map(V);
    const c = centroid(v);
    let n = normal(v);
    if (!n) continue;
    if (dot(n, sub(c, mid)) < 0) n = [-n[0], -n[1], -n[2]];
    if (dot(n, sub(camera, c)) <= 0) continue;
    const lit = Math.max(0, dot(n, LIGHT));
    const t = Math.min(1, 0.25 + lift + 0.75 * lit);
    faces.push({
      face: { points: q.map(Q).map(([x, y]) => `${f3(x)},${f3(y)}`).join(' '), fill: either(mix(sides.dark, sides.light, t), night && mix(night.dark, night.light, t)) },
      z: c[2],
    });
  }
  return faces.sort((a, b) => a.z - b.z).map((f) => f.face);
}

/** `fill` (and a Line's `color`) may be CSS light-dark(): draw it as a style, which takes CSS colours, not as an attribute */
export type Face = { points: string; fill: string };
export type Line = { x1: number; y1: number; x2: number; y2: number; width: number; color: string };
export type Layout = 'landscape' | 'square' | 'portrait';
/** A dock the body sits in: drawn behind the body and left in place when the body lifts off it. */
export type Dock = {
  /** its fabric's faces that face the viewer, back to front, shaded like the body's sides */
  faces: Face[];
  /** the smooth plate on its front, and the contacts on it, when the front faces the viewer */
  plate?: Face;
  pins?: { cx: number; cy: number; r: number }[];
};

/** A physical button drawn on the front face, positioned as % of the body. */
export type Button = {
  left: string;
  top: string;
  width: string;
  height: string;
  radius: string;
  color: string;
  ring?: string;
  dots: { left: string; top: string }[];
};

/** A fixed vertical pedestal drawn behind the body (no hover lift). */
export type Pedestal = {
  faces: Face[];
  fabric: boolean;
  /** the thin base under it, and its tongue */
  foot: Face[];
  /** the fabric's seam, when the front faces the viewer */
  seam?: { x1: number; y1: number; x2: number; y2: number };
  /** the column's top and bottom on the stage, for the shade the body casts on it */
  y0: number;
  y1: number;
};

/** A front-bezel circular camera lens or indicator dot, positioned as % of the body. */
export type Lens = {
  left: string;
  top: string;
  /** its height, and its width too unless it is a pill */
  size: string;
  width?: string;
  color: string;
  ring?: string;
};

export type Geometry = {
  /** stage height in stage units (width is 100) */
  stageH: number;
  faces: Face[];
  parts: Line[];
  /** 3D protruding edge modules (e.g. top camera/shutter pod) drawn in the body's slab */
  pods: Face[];
  buttons: Button[];
  lenses: Lens[];
  floorShadow?: string;
  /** a dock part, drawn apart from the body so the body can lift off it */
  dock?: Dock;
  /** a fixed vertical pedestal drawn behind the body */
  pedestal?: Pedestal;
  /** The back of the body and the plane carrying rear hardware (on a speaker, if present). */
  rear: { visible: boolean; paint: Record<string, string>; surface: Record<string, string> };
  /** CSS custom properties for the front glass, and for a docked body its lift (--ux, --uy, --us) */
  vars: Record<string, string>;
  /** 2D shift that centres what's drawn */
  transform: string;
  layout: Layout;
  finish: FrameModel['finish'];
  mount: FrameModel['mount'];
  /** the picture-frame moulding's looks, drawn in CSS (--mat-*) */
  mat?: { grain?: 'both' | 'light'; recess: boolean };
};

/** Where the camera looks from, in degrees: `rx` positive from below and negative from above, `ry` from the side (negative: from the right). */
export type View = { rx: number; ry: number };

/**
 * Fit, pose and project a model for a stage of the given aspect ratio (width / height).
 * `view` overrides the model's own camera or its mount's (VIEWS), e.g. to turn a model toward the text beside it; everything,
 * the sides, parts, dock, shadow and the glass's CSS pose, follows it.
 */
export function geometry(m: FrameModel, stageAspect: number, view: View = m.view ?? VIEWS[m.mount]): Geometry {
  const lean = m.mount === 'lean' || m.mount === 'desk' ? (m.lean ?? 0) : 0;
  const stageH = 100 / stageAspect;
  const cx = 50;
  const cy = stageH / 2;
  const project = ([x, y, z]: V3): [number, number] => {
    const s = PERSPECTIVE / (PERSPECTIVE - z);
    return [cx + x * s, cy + y * s];
  };

  const { width: w, height: h, depth: d, radius: r } = m.body;
  const ring = outline(w, h, r);
  const tubes = (m.parts ?? []).filter((p): p is TubePart => p.kind === 'tube');
  const dockPart = (m.parts ?? []).find((p): p is DockPart => p.kind === 'dock');
  const pedestalPart = (m.parts ?? []).find((p): p is PedestalPart => p.kind === 'pedestal');
  const podParts = (m.parts ?? []).filter((p): p is PodPart => p.kind === 'pod');
  const buttonParts = (m.parts ?? []).filter((p): p is ButtonPart => p.kind === 'button');
  const lensParts = (m.parts ?? []).filter((p): p is LensPart => p.kind === 'lens');
  const shell: V3[] = [
    ...ring.map((p): V3 => [p.x, p.y, d / 2]),
    ...ring.map((p): V3 => [p.x, p.y, -d / 2]),
  ];
  const bodyFloor = Math.max(...shell.map((p) => rotate(p, LEVEL, lean)[1]));
  const dock = dockPart && dockShape(dockPart, m.body, lean, bodyFloor);
  const ped = pedestalPart && pedestalShape(pedestalPart, m.body, lean, bodyFloor);
  const podShapes = podParts.map((p) => podShape(p, lean));
  const silhouette: V3[] = [
    ...shell,
    ...tubes.flatMap((p) => [p.from, p.to]),
    // docks, pedestals and pods are built on the level floor; turn them back into the body's frame, which P leans
    ...[...(dock?.points ?? []), ...(ped?.points ?? []), ...podShapes.flatMap((p) => p.points)].map((p) => rotate(p, LEVEL, -lean)),
  ];

  // scale mm to stage units so the drawing fills the stage with a margin; perspective makes this
  // slightly non-linear, so refine a few times
  const maxW = 72;
  const maxH = stageH * 0.86;
  let k = Math.min(maxW / w, maxH / h);
  const measure = () => {
    const pts = silhouette.map((p) => project(rotate([p[0] * k, p[1] * k, p[2] * k], view, lean)));
    const xs = pts.map((p) => p[0]);
    const ys = pts.map((p) => p[1]);
    return { x0: Math.min(...xs), x1: Math.max(...xs), y0: Math.min(...ys), y1: Math.max(...ys) };
  };
  let box = measure();
  for (let i = 0; i < 4; i++) {
    box = measure();
    k *= Math.min(maxW / (box.x1 - box.x0), maxH / (box.y1 - box.y0));
  }
  box = measure();
  const P = (p: V3) => project(rotate([p[0] * k, p[1] * k, p[2] * k], view, lean));

  // side faces that face the viewer
  const camera: V3 = [0, 0, PERSPECTIVE];
  const faces: Face[] = [];
  for (let i = 0; i < ring.length; i++) {
    const a = ring[i]!;
    const b = ring[(i + 1) % ring.length]!;
    if (Math.hypot(b.x - a.x, b.y - a.y) < 1e-6) continue;
    const n = rotate([(a.nx + b.nx) / 2, (a.ny + b.ny) / 2, 0], view, lean);
    const mid = rotate([((a.x + b.x) / 2) * k, ((a.y + b.y) / 2) * k, 0], view, lean);
    const toCam: V3 = [camera[0] - mid[0], camera[1] - mid[1], camera[2] - mid[2]];
    if (n[0] * toCam[0] + n[1] * toCam[1] + n[2] * toCam[2] <= 0) continue;
    const quad: V3[] = [[a.x, a.y, d / 2], [b.x, b.y, d / 2], [b.x, b.y, -d / 2], [a.x, a.y, -d / 2]];
    const lit = Math.max(0, n[0] * LIGHT[0] + n[1] * LIGHT[1] + n[2] * LIGHT[2]);
    faces.push({
      points: quad.map(P).map(([x, y]) => `${f3(x)},${f3(y)}`).join(' '),
      fill: either(mix(m.sides.dark, m.sides.light, 0.25 + 0.75 * lit), m.dark?.sides && mix(m.dark.sides.dark, m.dark.sides.light, 0.25 + 0.75 * lit)),
    });
  }

  // parts as thick projected lines, drawn back to front
  const parts: Line[] = tubes
    .map((p) => {
      const [x1, y1] = P(p.from);
      const [x2, y2] = P(p.to);
      const z = rotate([0, ((p.from[1] + p.to[1]) / 2) * k, ((p.from[2] + p.to[2]) / 2) * k], view, lean)[2];
      return { line: { x1: f3(x1), y1: f3(y1), x2: f3(x2), y2: f3(y2), width: f3(p.diameter * k), color: either(p.color, p.dark?.color) }, z };
    })
    .sort((a, b) => a.z - b.z)
    .map((p) => p.line);

  // a soft shadow on the level floor under a standing or leaning device, or under its dock/pedestal
  let floorShadow: string | undefined;
  if (dock) {
    const { floor, front, back } = dock;
    const rx = dockPart!.width * 0.56 * k;
    const rz = (front - back) * 0.6 * k;
    const zc = ((front + back) / 2) * k;
    floorShadow = ellipse(rx, rz, floor * k, zc).map((p) => project(rotate(p, view))).map(([x, y]) => `${f3(x)},${f3(y)}`).join(' ');
  } else if (ped && pedestalPart) {
    const rx = pedestalPart.width * 0.6 * k;
    const rz = pedestalPart.depth * 0.66 * k;
    floorShadow = ellipse(rx, rz, ped.floor * k, ped.zc * k).map((p) => project(rotate(p, view))).map(([x, y]) => `${f3(x)},${f3(y)}`).join(' ');
  } else if (m.mount !== 'wall') {
    const leaned = silhouette.map((p) => rotate([p[0] * k, p[1] * k, p[2] * k], { rx: 0, ry: 0 }, lean));
    const floorY = Math.max(...leaned.map((p) => p[1]));
    const base = leaned.filter((p) => p[1] > floorY - 0.5);
    const zc = base.reduce((sum, p) => sum + p[2], 0) / base.length;
    const isDesk = m.mount === 'desk';
    const rx = w * (isDesk ? 0.56 : 0.62) * k;
    const rz = (isDesk ? Math.max(d * 1.6, h * 0.26) : 220) * k;
    const zShift = (isDesk ? Math.max(d * 0.6, h * 0.1) : 60) * k;
    floorShadow = Array.from({ length: 28 }, (_, i): V3 => {
      const t = (i / 28) * Math.PI * 2;
      return [Math.cos(t) * rx, floorY, zc - zShift + Math.sin(t) * rz];
    })
      .map((p) => project(rotate(p, view)))
      .map(([x, y]) => `${f3(x)},${f3(y)}`)
      .join(' ');
  }

  // the dock or pedestal, in the level floor's frame
  let docked: Dock | undefined;
  let pedestal: Pedestal | undefined;
  const lift: Record<string, string> = {};
  if (dock && dockPart) {
    const Q = (p: V3) => project(rotate([p[0] * k, p[1] * k, p[2] * k], view));
    const centre = centroid(dock.points);
    const night = dockPart.dark?.sides;
    const faces = solidFaces(dock.polygons, centre, dockPart.sides, view, k, Q, 0, night);
    // the plate shows when the front of the fabric does: it lies on it
    const plate = solidFaces([dock.plate], centre, dockPart.sides, view, k, Q, 0.12, night)[0];
    docked = { faces };
    if (plate) {
      docked.plate = plate;
      const r = 0.9 * k;
      docked.pins = dock.pins.map(Q).map(([x, y]) => ({ cx: f3(x), cy: f3(y), r: f3(r) }));
    }
    // lifted off: up two fifths of the dock's height and a little towards the viewer, as a 2D move and
    // scale of what's drawn, about the body's centre (the stage's centre before the shift below)
    const up = rotate([0, -dockPart.height * 0.4 * k, dockPart.height * 0.16 * k], view);
    const [ux, uy] = project(up);
    Object.assign(lift, {
      '--ux': `${f3(ux - cx)}%`,
      '--uy': `${f3(((uy - cy) / stageH) * 100)}%`,
      '--us': String(f3(PERSPECTIVE / (PERSPECTIVE - up[2]) - 1)),
    });
  }
  // the level floor's frame on the stage, for the solids built there
  const Q = (p: V3) => project(rotate([p[0] * k, p[1] * k, p[2] * k], view));
  const facing = (at: V3, n: V3) => {
    const c = rotate([at[0] * k, at[1] * k, at[2] * k], view);
    return dot(rotate(n, view), sub([0, 0, PERSPECTIVE], c)) > 0;
  };
  if (ped && pedestalPart) {
    const { foot } = pedestalPart;
    const faces = solidFaces(ped.column, centroid(ped.column.flat()), pedestalPart.sides, view, k, Q, 0, pedestalPart.dark?.sides);
    const ys = faces.flatMap((f) => f.points.split(' ').map((p) => Number(p.split(',')[1])));
    pedestal = {
      faces,
      fabric: pedestalPart.fabric ?? true,
      foot: foot ? ped.foot.flatMap((s) => solidFaces(s, centroid(s.flat()), foot.sides, view, k, Q, 0, foot.dark?.sides)) : [],
      y0: Math.min(...ys),
      y1: Math.max(...ys),
    };
    if (ped.seam && facing(ped.seam[0], [0, 0, 1])) {
      const [[x1, y1], [x2, y2]] = [Q(ped.seam[0]), Q(ped.seam[1])];
      pedestal.seam = { x1: f3(x1), y1: f3(y1), x2: f3(x2), y2: f3(y2) };
    }
  }

  const front = rotate([0, 0, 1], LEVEL, lean);
  const back = rotate([0, 0, -d / 2], LEVEL, lean);
  // The rear slot follows the actual surface, including the slope of a fabric dock.
  // Translate its centre in the level frame, then apply the same view as the solids.
  const surface = (width: number, height: number, y: number, z: number, tilt: number) => ({
    '--rear-w': String(f3(width * k)), '--rear-h': String(f3(height * k)),
    '--rear-y': String(f3(y * k)), '--rear-z': String(f3(z * k)), '--rear-tilt': `${tilt}deg`,
  });
  let rearSurface = surface(w, h, back[1], back[2], lean);
  if (ped && pedestalPart) {
    rearSurface = surface(pedestalPart.width, pedestalPart.height, (ped.top + ped.floor) / 2, ped.zc - pedestalPart.depth / 2, 0);
  } else if (dock && dockPart) {
    const [, top, z] = dock.crown;
    const dy = dock.floor - top, dz = dock.back - z;
    rearSurface = surface(dockPart.width, Math.hypot(dy, dz), (top + dock.floor) / 2, (z + dock.back) / 2, Math.atan2(dz, dy) * 180 / Math.PI);
  }
  const pods: Face[] = podShapes.flatMap(({ pod, block, discs }) => [
    ...solidFaces(block, centroid(block.flat()), pod.sides, view, k, Q, 0, pod.dark?.sides),
    ...discs.filter((c) => facing(c.points[0]!, front)).map(({ cap, points }) => ({
      points: points.map(Q).map(([x, y]) => `${f3(x)},${f3(y)}`).join(' '),
      fill: either(cap.color, cap.dark?.color),
    })),
  ]);

  const dx = cx - (box.x0 + box.x1) / 2;
  const dy = cy - (box.y0 + box.y1) / 2;
  const ar = w / h;
  const sw = w * k;
  const sh = h * k;
  const pct = (n: number) => `${f3(n)}%`;
  const buttons: Button[] = buttonParts.map((b) => ({
    left: pct((b.x / w) * 100),
    top: pct((b.y / h) * 100),
    width: pct((b.width / w) * 100),
    height: pct((b.height / h) * 100),
    radius: b.radius ? `calc(var(--u) * ${f3(b.radius * k)})` : '0',
    color: either(b.color, b.dark?.color),
    ...(b.ring ? { ring: either(b.ring, b.dark?.ring) } : {}),
    dots: (b.dots ?? []).map(([dx, dy]) => ({ left: pct((dx / b.width) * 100), top: pct((dy / b.height) * 100) })),
  }));
  const lenses: Lens[] = lensParts.map((ln) => ({
    left: pct((ln.x / w) * 100),
    top: pct((ln.y / h) * 100),
    size: `calc(var(--u) * ${f3(ln.radius * 2 * k)})`,
    ...(ln.width ? { width: `calc(var(--u) * ${f3(ln.width * k)})` } : {}),
    color: either(ln.color ?? PAINT.lens, ln.dark?.color),
    ...(ln.ring || ln.dark?.ring ? { ring: either(ln.ring ?? PAINT.lensRing, ln.dark?.ring) } : {}),
  }));
  return {
    stageH,
    faces,
    parts,
    pods,
    buttons,
    lenses,
    floorShadow,
    dock: docked,
    pedestal,
    rear: {
      visible: facing(back, [0, -front[1], -front[2]]),
      surface: rearSurface,
      paint: {
        '--dev-back-dark': either(m.sides.dark, m.dark?.sides?.dark),
        '--dev-back-light': either(m.sides.light, m.dark?.sides?.light),
      },
    },
    vars: {
      '--wp': pct(sw),
      '--ar': `${f3(ar)} / 1`,
      '--rad': `${pct(((r * k) / sw) * 100)} / ${pct(((r * k) / sh) * 100)}`,
      ...screenBox(m),
      '--du': String(f3(d * k)),
      '--sr': String(f3(m.screen.radius * k)),
      '--rx': `${view.rx}deg`,
      '--ry': `${view.ry}deg`,
      '--lean': `${lean}deg`,
      // the front around the screen; a dark look's own, or black glass, on a dark page
      ...(m.face || m.dark?.face ? { '--dev-face': either(m.face ?? PAINT.glass, m.dark?.face) } : {}),
      ...(m.mat ? {
        '--mat-rim': String(f3(m.mat.rim * k)),
        '--mat-color': either(m.mat.color, m.mat.dark?.color),
        '--mat-groove': String(f3((m.mat.groove?.width ?? 0) * k)),
        ...(m.mat.groove ? { '--mat-groove-color': either(m.mat.groove.color, m.mat.groove.dark?.color) } : {}),
        '--mat-lip': String(f3((m.mat.lip ?? 0) * k)),
      } : {}),
      ...lift,
    },
    transform: `translate(${f3(dx)}%, ${f3((dy / stageH) * 100)}%)`,
    layout: ar >= 1.3 ? 'landscape' : ar <= 0.8 ? 'portrait' : 'square',
    finish: m.finish,
    mount: m.mount,
    ...(m.mat ? { mat: { ...(m.mat.grain ? { grain: m.mat.dark?.grain === false ? 'light' as const : 'both' as const } : {}), recess: m.mat.recess ?? false } } : {}),
  };
}

/* The screen's box as % of the body: the given screen rectangle, or the face minus the bezel. */
function screenBox(m: FrameModel): Record<string, string> {
  const { width: w, height: h } = m.body;
  const sc = m.screen.width && m.screen.height
    ? { w: m.screen.width, h: m.screen.height, top: m.screen.top ?? m.bezel, left: m.screen.left }
    : { w: w - 2 * m.bezel, h: h - 2 * m.bezel, top: m.bezel, left: m.screen.left };
  const left = sc.left ?? (w - sc.w) / 2;
  const pct = (n: number) => `${f3(n)}%`;
  return {
    '--scr-x': pct((left / w) * 100),
    '--scr-y': pct((sc.top / h) * 100),
    '--scr-w': pct((sc.w / w) * 100),
    '--scr-h': pct((sc.h / h) * 100),
  };
}
