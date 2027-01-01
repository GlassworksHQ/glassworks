// @vitest-environment jsdom
// Each frame's recovery data (frames/<id>/design/recovery.json, fields in docs/design/kiln/README.md)
// is complete and drawable. The S1's design prototype keeps its own copy (with a `photo` path for its
// preview page); the two must not drift apart.
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it, vi } from 'vitest';
import type { GuideStep } from '@glassworks/kiln-core';
import { drawingNodes, LABELS, mount, timeline, type RecoveryData, type Screw } from '../src/recovery/player';

const repo = (p: string) => join(dirname(fileURLToPath(import.meta.url)), '../../../..', p);
const read = (p: string) => JSON.parse(readFileSync(repo(p), 'utf8')) as Record<string, unknown>;
const frames = readdirSync(repo('frames'), { withFileTypes: true }).filter((d) => d.isDirectory()).map((d) => d.name);
const withRecovery = frames.filter((id) => existsSync(join(repo('frames'), id, 'design', 'recovery.json')));
const data = (id: string) => read(`frames/${id}/design/recovery.json`) as unknown as RecoveryData;

const KEYS = ['frame', 'name', 'body', 'cover', 'stand', 'board', 'button', 'uart', 'port', 'cord', 'power', 'steps', 'labels', 'ready', 'screen'];
const STEP_NEEDS = {
  screws: 'cover', cover: 'cover', hold: 'button', uart: 'uart', plug: 'port', cord: 'cord', power: 'power',
  corner: 'screen', menu: 'screen', pick: 'screen', trust: 'screen', allow: 'screen',
} as const satisfies Record<GuideStep, keyof RecoveryData>;
const MOVES = Object.keys(STEP_NEEDS);

it('the design copy of the S1 recovery data equals the frame\'s, photo aside', () => {
  const { photo, ...design } = read('docs/design/kiln/recovery/aqara-s1-plus.json');
  expect(photo).toBeTypeOf('string');
  expect(design).toEqual(read('frames/aqara-s1-plus/design/recovery.json'));
});

it('the recovery steps read as instructions (#141: "Back off" read as "back off!")', () => {
  expect(LABELS).toEqual({ screws: 'Take out the screws', cover: 'Remove the back cover', uart: 'Connect the UART leads', hold: 'Hold the button', plug: 'Plug in the USB cable', cord: 'Plug in the power cord', power: 'Switch the power on' });
});

it('the S1 and the Mirror have recovery data, and each frame.json names its file', () => {
  expect(withRecovery).toEqual(expect.arrayContaining(['aqara-s1-plus', 'lululemon-mirror']));
  for (const id of frames) expect(read(`frames/${id}/design/frame.json`).recovery, id).toBe(withRecovery.includes(id) ? 'recovery.json' : undefined);
});

describe('one instruction player for the enclosure, touchscreen and computer', () => {
  const screen = { short: 'Display', settings: 'Settings', page: 'Debug', tap: 'ADB Enabled', undoSettings: 'Android settings' };
  const guide: RecoveryData = {
    frame: 'test', name: screen.short, body: { w: 250, h: 170, thickness: 20 },
    port: { edge: 'back', at: 'handle', kind: 'usb-c' }, screen,
    steps: ['corner', 'menu', 'cover', 'plug', 'pick', 'trust', 'allow'],
  };

  it('plays a screen action after the normal case sequence without moving the existing hold or plug', () => {
    const original = data('aqara-s1-plus');
    const mixed: RecoveryData = { ...original, screen, steps: [...original.steps, 'allow'] };
    const before = timeline(original);
    const after = timeline(mixed);
    expect(after.beats.slice(0, -1)).toEqual(before.beats);
    expect(after.plug).toEqual(before.plug);
    expect(after.hold).toEqual(before.hold);
    const node = document.createElement('div');
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    svg.dataset.case = '';
    node.append(svg);
    const beat = vi.fn();
    const p = mount(node, mixed, beat);
    const start = svg.innerHTML;
    p.seek(mixed.steps.indexOf('plug'));
    expect(svg.innerHTML).not.toBe(start);
    p.seek(mixed.steps.indexOf('allow'));
    expect(beat).toHaveBeenLastCalledWith(original.steps.length);
    expect(Number(node.style.getPropertyValue('--tap-opacity'))).toBeGreaterThan(0.9);
    p.seek(0);
    expect(beat).toHaveBeenLastCalledWith(0);
  });

  it('rejects malformed or interactive content before the drawing reaches the page', () => {
    const drawings = [
      '<svg xmlns="http://www.w3.org/2000/svg"><g></svg>',
      '<svg xmlns="http://www.w3.org/2000/svg"><foreignObject/></svg>',
      '<svg xmlns="http://www.w3.org/2000/svg"><g xmlns="urn:other"/></svg>',
      '<svg xmlns="http://www.w3.org/2000/svg"><path onload=""/></svg>',
      '<svg xmlns="http://www.w3.org/2000/svg"><g href="#other"/></svg>',
    ];
    for (const drawing of drawings) expect(() => drawingNodes(drawing)).toThrow(/guide drawing/);
  });

  it('renders translated instructions and device messages as literal text', () => {
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    const words = {
      hold: 'Hold <A> & wait', wiring: 'TX <-> RX & GND', vcc: 'Leave <VCC> alone',
      uartTitle: () => 'Adapter <1.8 V>',
    };
    const ready = { seconds: 2, says: 'Ready <now> & connected' };
    mount(svg, { ...data('lululemon-mirror-1.1'), ready }, undefined, words);
    expect(svg.querySelector('#kr-hold text')?.textContent).toBe(words.hold);
    expect(svg.querySelector('#kr-ready text')?.textContent).toBe(ready.says);
    expect(Array.from(svg.querySelectorAll('#kr-uartNote text'), node => node.textContent))
      .toEqual([words.uartTitle(), words.wiring, words.vcc]);
    expect(svg.querySelector('text > *')).toBeNull();
  });

  it('uses cover and plug for a recessed USB-C port without a power-on countdown', () => {
    const tl = timeline(guide);
    expect(tl.beats).toHaveLength(guide.steps.length);
    expect(tl.ready).toBeUndefined();
    expect(tl.cover?.end).toBeLessThan(tl.plug?.start ?? 0);
    if (!tl.plug) throw new Error('Missing USB insertion');
    const node = document.createElement('div');
    node.innerHTML = '<svg data-case></svg>';
    const beat = vi.fn();
    const p = mount(node, guide, beat);
    p.seek(2);
    expect(node.querySelector('#kr-driver')?.getAttribute('opacity')).toBe('1');
    expect(node.querySelector('#kr-plug')?.getAttribute('opacity')).toBe('0.000');
    p.seek(3);
    expect(node.querySelector('#kr-insert')?.getAttribute('opacity')).toBe('0');
    const plug = node.querySelector('#kr-plug')!;
    expect(Number(plug.getAttribute('opacity'))).toBeGreaterThan(0);
    expect(plug.getAttribute('transform')).not.toBe('translate(0.00 0)');
    p.draw(tl.plug.end);
    expect(plug.getAttribute('transform')).toBe('translate(0.00 0)');
    expect(Number(node.querySelector('#kr-guide')?.getAttribute('opacity'))).toBe(0);
    for (const [i, [start, end]] of tl.beats.entries()) {
      p.draw((start + end) / 2);
      expect(beat).toHaveBeenLastCalledWith(i);
    }
  });

  it.each([true, false])('turns once for the rear steps, stays there until the plug seats and turns back (cover %s)', covered => {
    const f = { ...guide, steps: guide.steps.filter(step => covered || step !== 'cover') };
    const tl = timeline(f);
    const node = document.createElement('div');
    node.innerHTML = '<svg data-case></svg>';
    const turn = vi.fn();
    const p = mount(node, f, undefined, undefined, { onTurn: turn });
    expect(turn).toHaveBeenLastCalledWith(0);
    const [start] = tl.beats[f.steps.indexOf(covered ? 'cover' : 'plug')]!;
    p.draw(start + 0.5);
    const midway = turn.mock.lastCall![0];
    expect(midway).toBeGreaterThan(0);
    expect(midway).toBeLessThan(1);
    p.draw(tl.toPort!.start);
    expect(turn).toHaveBeenLastCalledWith(1);
    p.draw(tl.plug!.end);
    expect(turn).toHaveBeenLastCalledWith(1);
    p.seek(f.steps.indexOf('pick'));
    expect(turn).toHaveBeenLastCalledWith(0);
    p.seek(f.steps.indexOf('plug'));
    expect(turn).toHaveBeenLastCalledWith(1);
    p.seek(f.steps.indexOf('menu'));
    expect(turn).toHaveBeenLastCalledWith(0);
  });

  it('keeps the handle insert flat until the blade is under it, then flexes the lip before the ends release', () => {
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    const p = mount(svg, guide);
    const { cover, reveal } = timeline(guide);
    if (!cover || !reveal) throw new Error('Missing cover motion');
    const lip = () => svg.querySelector('#kr-lip')!.getAttribute('d')!;
    const position = () => svg.querySelector('#kr-insert')!.getAttribute('transform');
    const blade = () => svg.querySelector('#kr-driver')!.getAttribute('transform');
    p.draw(cover.start - 0.6);
    const seated = position(), flat = lip(), approach = blade();
    expect(flat.match(/M/g)).toHaveLength(1);
    expect(flat.endsWith('Z')).toBe(true);
    p.draw(cover.start);
    expect(blade()).not.toBe(approach);
    expect(lip()).toBe(flat);
    p.draw((cover.start + reveal.start) / 2);
    const partial = lip();
    expect(partial).not.toBe(flat);
    expect(position()).toBe(seated);
    p.seek(guide.steps.indexOf('cover'));
    expect(lip()).not.toBe(partial);
    expect(lip()).not.toBe(flat);
    expect(position()).toBe(seated);
    expect(svg.querySelector('#kr-insert')!.getAttribute('opacity')).toBe('1');
    p.draw(reveal.end);
    expect(lip()).toBe(flat);
    expect(position()).not.toBe(seated);
    p.draw(cover.end);
    expect(svg.querySelector('#kr-insert')!.getAttribute('opacity')).toBe('0');
    expect(lip()).toBe(flat);
    p.draw(cover.start - 0.6);
    expect(position()).toBe(seated);
    expect(blade()).toBe(approach);
    expect(lip()).toBe(flat);
  });

  it('renders exactly five presses before revealing the drawer, all within three seconds', () => {
    const node = document.createElement('div');
    const p = mount(node, guide);
    let pressed = false, count = 0;
    for (let frame = 0; frame < 180; frame++) {
      p.draw(frame / 60);
      const scale = parseFloat(node.style.getPropertyValue('--corner-touch').slice(6));
      if (scale < 0.8 && !pressed) count++;
      pressed = scale < 0.8;
    }
    expect(count).toBe(5);
    p.draw(4.5);
    expect(Number(node.style.getPropertyValue('--corner-opacity'))).toBe(0);
    expect(Number(node.style.getPropertyValue('--tap-opacity'))).toBeGreaterThan(0.9);
    p.seek(0);
    expect(Number(node.style.getPropertyValue('--corner-opacity'))).toBe(1);
    expect(Number(node.style.getPropertyValue('--tap-opacity'))).toBe(1);
  });

  it('waits offscreen, resumes at the same step and respects a manual pause after scrolling back', () => {
    vi.useFakeTimers({ toFake: ['performance', 'requestAnimationFrame', 'cancelAnimationFrame'] });
    try {
      const node = document.createElement('div');
      const beat = vi.fn();
      const p = mount(node, guide, beat);
      p.play();
      vi.advanceTimersByTime(700);
      p.setVisible(false);
      const paused = node.style.cssText;
      vi.advanceTimersByTime(12_000);
      expect(node.style.cssText).toBe(paused);
      p.setVisible(true);
      vi.advanceTimersByTime(150);
      expect(node.style.cssText).not.toBe(paused);
      expect(beat).toHaveBeenCalledTimes(1);
      vi.advanceTimersByTime(5_300);
      expect(beat).toHaveBeenLastCalledWith(1);
      p.stop();
      p.setVisible(false);
      p.setVisible(true);
      vi.advanceTimersByTime(7_000);
      expect(beat).toHaveBeenLastCalledWith(1);
    } finally {
      vi.useRealTimers();
    }
  });
});

describe.each(withRecovery)('%s recovery.json', (id) => {
  const f = data(id);
  const { w, h, thickness } = f.body;
  const inside = ([x, y]: Screw) => x >= 0 && x <= w && y >= 0 && y <= h;

  it('ignores invalid seeks and still lets you jump to a valid step', () => {
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    const beats: number[] = [];
    const player = mount(svg, f, (beat) => { beats.push(beat); });
    const before = svg.innerHTML;
    for (const index of [-1, 0.5, NaN, Infinity, f.steps.length]) player.seek(index);
    expect(svg.innerHTML).toBe(before);
    player.seek(0);
    expect(beats.at(-1)).toBe(0);
  });

  it('names its frame, uses known fields and moves, and has what each move needs', () => {
    expect(f.frame).toBe(id);
    expect(f.name).toBe(read(`frames/${id}/design/frame.json`).name);
    expect(Object.keys(f).filter((k) => !KEYS.includes(k)), 'unknown fields').toEqual([]);
    expect([w, h, thickness].every((n) => n > 0), 'body').toBe(true);
    expect(f.steps.length).toBeGreaterThan(0);
    expect(f.steps.filter(s => !MOVES.includes(s)), 'unknown moves').toEqual([]);
    expect(new Set(f.steps).size, 'a move twice').toBe(f.steps.length);
    for (const s of f.steps) {
      const key = s === 'cover' && f.port?.edge === 'back' ? 'port' : STEP_NEEDS[s];
      expect(f[key], `${s} needs ${key}`).toBeDefined();
    }
    if (f.steps.includes('screws')) expect(f.cover?.screws.length).toBeGreaterThan(0);
    expect(Object.keys(f.labels ?? {}).filter(key => !f.steps.some(move => move === key)), 'labels for moves it doesn\'t make').toEqual([]);
    if (f.ready) expect(f.ready.seconds > 0 && /\S/.test(f.ready.says), 'ready').toBe(true);
    if (f.button) expect(f.button.what).toMatch(/\S/);
  });

  it('puts every screw, part, button and port on the device', () => {
    for (const s of f.cover?.screws ?? []) {
      expect(s.length === 2 || s.length === 3, `screw ${s}: [x, y] or [x, y, z]`).toBe(true);
      expect(inside(s), `screw ${s}`).toBe(true);
      const [x, y, z] = s;
      if (z === undefined) continue;
      expect(x === w || y === h, `screw ${s}: a side screw sits in a face the drawing shows (x = w or y = h)`).toBe(true);
      expect(z > 0 && z < thickness, `screw ${s}: z within the thickness`).toBe(true);
    }
    for (const p of [...(f.cover?.features ?? []), ...(f.board ?? [])]) {
      expect(inside(p.at), `${p.kind} at ${p.at}`).toBe(true);
      if ('size' in p) expect(inside([p.at[0] + p.size[0], p.at[1] + p.size[1]]), `${p.kind} at ${p.at}: its far corner`).toBe(true);
    }
    if (f.button) expect(inside(f.button.at), 'button').toBe(true);
    if (f.button?.bridge) {
      expect(inside(f.button.bridge.to), 'second pad').toBe(true);
      expect(f.button.bridge.to).not.toEqual(f.button.at);
      expect(f.button.bridge.labels).toEqual([expect.stringMatching(/\S/), expect.stringMatching(/\S/)]);
      const h = f.button.bridge.header;
      if (h) {
        expect(h.orientation).toMatch(/\S/);
        expect(h.rows.length).toBeGreaterThan(0);
        for (const [r, c] of h.connect) {
          expect(h.rows[r]?.[c], `bridge.header.connect [${r},${c}]`).toMatch(/\S/);
        }
        expect(h.connect[0]).not.toEqual(h.connect[1]);
      }
    }
    if (f.uart) {
      expect(inside(f.uart.at)).toBe(true);
      expect([...f.uart.pins].sort()).toEqual(['GND', 'RX', 'TX']);
      if (f.uart.square !== undefined) {
        expect(['supply', 'TX', 'RX', 'GND']).toContain(f.uart.square);
        if (f.uart.square === 'supply') expect(f.uart.supply).toBeDefined();
      }
      expect(f.uart.label).toMatch(/\S/);
      expect(f.uart.what).toMatch(/\S/);
      expect(f.uart.voltage).toBeGreaterThan(0);
    }
    if (f.port?.edge === 'back') {
      expect(['handle', 'speaker', 'pedestal']).toContain(f.port.at);
      expect(f.port.kind).toBe('usb-c');
    } else if (f.port) {
      expect(['top', 'bottom', 'left', 'right']).toContain(f.port.edge);
      expect(f.port.at).toBeGreaterThanOrEqual(0);
      expect(f.port.at).toBeLessThanOrEqual(['top', 'bottom'].includes(f.port.edge) ? w : h);
      expect(f.port.kind).toMatch(/\S/);
      if (f.port.inset !== undefined) {
        expect(f.port.inset).toBeGreaterThan(0);
        expect(f.port.inset).toBeLessThan(['top', 'bottom'].includes(f.port.edge) ? h : w);
      }
    }
    // A stand and a switch sit in a side face the drawing shows; a stand comes off with that face's screws.
    if (f.stand) {
      expect(['right', 'bottom']).toContain(f.stand.edge);
      expect(f.stand.depth !== undefined || f.stand.tube !== undefined, 'a bar, a tube or both').toBe(true);
      if (f.stand.depth !== undefined) expect(f.stand.depth).toBeGreaterThan(0);
      const inFace = (f.cover?.screws ?? []).filter(([x, y, z]) => z !== undefined && (f.stand!.edge === 'right' ? x === w : y === h));
      expect(inFace.length, 'the stand\'s screws').toBeGreaterThan(0);
    }
    if (f.cord) {
      expect(inside(f.cord.at), 'the power socket').toBe(true);
      expect(['right', 'bottom']).toContain(f.cord.toward);
    }
    if (f.power) {
      expect(['right', 'bottom']).toContain(f.power.edge);
      expect(f.power.at).toBeGreaterThanOrEqual(0);
      expect(f.power.at).toBeLessThanOrEqual(f.power.edge === 'bottom' ? w : h);
      expect(f.power.kind).toMatch(/\S/);
    }
  });

  it('keeps "keep holding" up for a hold over 2 s, in real time, before it says let go', () => {
    const tl = timeline(f);
    const seconds = f.ready?.seconds ?? 0;
    const powered = [tl.flip, tl.cordIn, tl.plug].filter((s): s is NonNullable<typeof s> => Boolean(s)).sort((a, b) => a.end - b.end).at(-1);
    if (!tl.ready || !powered || !tl.hold || seconds <= 2) return;
    expect(tl.hold.end).toBeGreaterThan(tl.hold.start);
    expect(tl.ready.start - powered.end).toBeGreaterThanOrEqual(seconds - 1e-9);
    expect(tl.hold.end).toBe(tl.ready.start);
  });

  it('draws and plays: one screw per screw, and no NaN at any moment', () => {
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    const beats: number[] = [];
    const p = mount(svg, f, (b) => beats.push(b));
    expect(p.duration).toBe(timeline(f).T);
    expect([...svg.querySelectorAll('[id]')].filter((e) => /^kr-s\d+$/.test(e.id))).toHaveLength(f.cover?.screws?.length ?? 0);
    for (let t = 0; t < p.duration; t += 0.1) p.draw(t);
    expect(svg.innerHTML).not.toMatch(/NaN|Infinity|undefined/);
    expect(Math.max(...beats), 'every step plays').toBe(f.steps.length - 1);
  }, 15_000);
});

it('Dahua VTH5341G-W: plug USB first, bridge TP1-TP2, then apply PoE cord power before Ready', () => {
  const f = data('dahua-vth5341g');
  expect(f.steps).toEqual(['screws', 'cover', 'plug', 'hold', 'cord']);
  const tl = timeline(f);
  expect(tl.hold!.start).toBeGreaterThan(tl.plug!.end);
  expect(tl.cordIn!.start).toBeGreaterThan(tl.hold!.start);
  expect(tl.ready!.start).toBeGreaterThanOrEqual(tl.cordIn!.end + f.ready!.seconds - 1e-9);
  expect(tl.hold!.end).toBe(tl.ready!.start);
});

it('the NSPanel Pro 120: remove four screws, unclip the cover, then bridge just the outer pads through USB insertion', () => {
  const f = data('sonoff-nspanel-pro-120');
  expect(f.steps).toEqual(['screws', 'cover', 'hold', 'plug']);
  expect(f.cover?.screws).toHaveLength(4);
  expect(f.cover?.features?.filter((x) => x.kind === 'clip')).toHaveLength(4);
  expect(f.port).toMatchObject({ edge: 'bottom', kind: 'micro-usb', at: f.body.w / 2 });
  expect(f.port?.edge === 'bottom' && f.port.inset).toBeGreaterThan(0);
  const [left, row] = f.button!.at;
  const [right, otherRow] = f.button!.bridge!.to;
  expect(row).toBe(otherRow);
  expect(left).toBeLessThan(right);
  expect(f.board!.filter(p => p.kind === 'pad' && p.at[1] === row).map(p => p.at[0])).toEqual([(left + right) / 2]);

  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  const player = mount(svg, f);
  const tl = timeline(f);
  const bridge = svg.querySelector('#kr-bridge')!;
  const labels = ['#kr-pad0', '#kr-pad1'].map(id => svg.querySelector(id)!);
  expect(labels.map(el => el.textContent!.trim())).toEqual(['UBOOT', 'GND']);
  expect(bridge.querySelectorAll('circle[fill="none"]')).toHaveLength(2);
  expect(tl.ready!.start - tl.plug!.end).toBeCloseTo(4);
  for (const t of [tl.cover!.end, tl.focus!.end, tl.plug!.start, tl.plug!.end, tl.ready!.start - 0.4, tl.ready!.start]) {
    player.draw(t);
    const held = t > tl.cover!.end && t < tl.ready!.start;
    for (const el of [bridge, ...labels]) expect(el.getAttribute('opacity')).toBe(held ? '1' : '0');
  }
});

// From the maintainer: #521, and their review of the drawing (2026-11-18, #561).
it('the Mirror: the stand\'s 4 screws first, then the back\'s 12; USB in, VOL−, then the power switch', () => {
  const f = data('lululemon-mirror');
  const { w, h } = f.body;
  const screws = f.cover!.screws;
  expect(f.stand?.edge, 'one stand along the feet\'s edge').toBe('right');
  expect(screws.slice(0, 4).every((s) => s.length === 3 && s[0] === w), 'four in the feet\'s edge, first').toBe(true);
  // The back's 12, then 2 more, one each side of the recess by the feet (maintainer, 2026-11-18).
  expect(screws.slice(4).filter((s) => s.length === 2)).toHaveLength(14);
  const recess = f.cover!.features.find((c) => c.kind === 'recess')!;
  const inRecess = ([x, y]: Screw) => x > recess.at[0] && x < recess.at[0] + recess.size[0] && y > recess.at[1] && y < recess.at[1] + recess.size[1];
  const [l, r] = screws.slice(-2) as [Screw, Screw];
  for (const [x] of [l, r]) expect(x > recess.at[0] && x < recess.at[0] + recess.size[0], 'beside the recess, along it').toBe(true);
  expect(l[1] < recess.at[1] && r[1] > recess.at[1] + recess.size[1], 'one each side, outside it').toBe(true);
  // The power cord goes back in, in that recess, once the back is off.
  expect(inRecess(f.cord!.at as Screw)).toBe(true);
  // One piece, with the two speaker grilles and the recess for the power cord near the feet.
  expect(f.cover!.features.map((c) => c.kind)).toEqual(['grille', 'grille', 'recess']);
  expect(f.cover!.features.every((c) => c.at[0] > w / 2), 'near the feet').toBe(true);
  expect(f.steps).toEqual(['screws', 'cover', 'cord', 'plug', 'hold', 'power']);
  // Side by side along the length; VOL− is the one nearer the top end's edge (x = 0).
  const others = (f.board ?? []).filter((b) => b.kind === 'button');
  expect(others).toHaveLength(1);
  expect(f.button!.at[1]).toBe(others[0]!.at[1]);
  expect(f.button!.at[0]).toBeLessThan(others[0]!.at[0]);
  expect(f.button!.what).toMatch(/^VOL− \(SW3\)/);
  // The micro-USB at the top end's far corner; the rocker switch in the feet's edge.
  expect(f.port).toMatchObject({ edge: 'left', kind: 'micro-usb' });
  expect(f.port!.at).toBeLessThan(h / 10);
  expect(f.power).toMatchObject({ edge: 'right', kind: 'rocker' });
  expect(f.power!.at).toBeGreaterThan(0);
  expect(f.power!.at).toBeLessThan(h);
});

it('the Mirror\'s stand tube is the one its 3D model draws (frame.json)', () => {
  const f = data('lululemon-mirror');
  const model = read('frames/lululemon-mirror/design/frame.json').model as {
    body: { width: number; height: number; depth: number };
    parts: { kind: string; from: number[]; to: number[]; diameter: number }[];
  };
  const tube = f.stand!.tube!;
  const ends = model.parts.flatMap((p) => [p.from, p.to]);
  // The model is centred and upright (y down); lying face down, its bottom edge is x = w here.
  expect(Math.max(...ends.map((e) => e[1]!)) - model.body.height / 2).toBeCloseTo(tube.reach, 0);
  expect(model.body.width / 2 - Math.max(...ends.map((e) => Math.abs(e[0]!)))).toBeCloseTo(tube.inset, 0);
  expect(ends[0]![2]! + model.body.depth / 2).toBeCloseTo(tube.z, 0);
  expect(model.parts.every((p) => p.kind === 'tube' && p.diameter === tube.diameter)).toBe(true);
  expect(f.stand!.depth, 'no block: the tube goes straight onto the Mirror').toBeUndefined();
  // Its top bar, the same tube, lies along the bottom edge; the 4 screws go through it (maintainer, 2026-11-18).
  expect(tube.closed).toBe(true);
  expect(f.cover!.screws.slice(0, 4).every((s) => s[2] === tube.z), 'the screws at the tube\'s height').toBe(true);
});

it('says ready after the later of plug and power, whichever order a frame has them in', () => {
  const f = data('lululemon-mirror');
  const plugLast = timeline({ ...f, steps: ['screws', 'cover', 'cord', 'hold', 'power', 'plug'] });
  expect(plugLast.ready!.start).toBeGreaterThanOrEqual(plugLast.plug!.end + f.ready!.seconds - 1e-9);
  expect(plugLast.hold!.end).toBe(plugLast.ready!.start);
  const powerLast = timeline(f);
  expect(powerLast.ready!.start).toBeGreaterThanOrEqual(powerLast.flip!.end + f.ready!.seconds - 1e-9);
});

it('keeps "Keep holding" in view while the camera is on the Mirror\'s switch, far from the button', () => {
  const f = data('lululemon-mirror');
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  const p = mount(svg, f);
  const tl = timeline(f);
  p.draw(tl.flip!.end - 0.05);
  expect(svg.querySelector('#kr-hold')!.getAttribute('opacity')).toBe('1');
  const [x, y] = svg.querySelector('#kr-hold')!.getAttribute('transform')!.match(/-?[\d.]+/g)!.map(Number);
  expect(x! >= 0 && x! + 132 <= 640 && y! - 16 >= 0 && y! + 16 <= 400, `at ${x}, ${y}`).toBe(true);
});

it('the Mirror\'s stand screws\' halos leave with its tube stand', () => {
  const f = data('lululemon-mirror');
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  const p = mount(svg, f);
  const stand = svg.querySelector('#kr-stand')!;
  expect(stand.querySelectorAll('.kr-halo')).toHaveLength(4);
  p.draw(timeline(f).stand!.end + 0.05);
  expect(stand.getAttribute('opacity')).toBe('0.000');
});

it('Mirror 1.1 keeps the enclosure and uses A53_UART before USB and power, with no button hold', () => {
  const original = data('lululemon-mirror');
  const f = data('lululemon-mirror-1.1');
  for (const key of ['body', 'cover', 'stand', 'port', 'power'] as const) expect(f[key]).toEqual(original[key]);
  expect(f.steps).toEqual(['screws', 'cover', 'uart', 'plug', 'power']);
  expect(f.uart).toMatchObject({ label: 'A53_UART', voltage: 1.8, pins: ['TX', 'RX', 'GND'], supply: 'before', square: 'supply' });
  expect(f.button).toBeUndefined();
  const tl = timeline(f);
  expect(tl.hold).toBeUndefined();
  expect(tl.uart!.start).toBeGreaterThan(tl.cover!.end);
  expect(tl.uart!.end).toBeLessThan(tl.plug!.start);
  expect(tl.ready!.start).toBeGreaterThan(tl.flip!.end);
  expect(f.ready!.says).toContain('u-boot=>');
});

it('seats three jumpers in sequence, keeps them connected through power and resets on replay', () => {
  const f = data('lululemon-mirror-1.1');
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  const player = mount(svg, f);
  const { start, end } = timeline(f).uart!;
  const leads = [...svg.querySelectorAll('[id^="kr-lead"]')];
  const seated = () => leads.filter((lead) => lead.getAttribute('transform') === 'translate(0 0)');
  // Pin 1 (VCC) on both A53_UART and M4_UART is drawn as a square brass polygon matching the real PCB.
  const squarePads = [...svg.querySelectorAll('polygon[fill="#e6bb73"]')];
  expect(squarePads).toHaveLength(2);
  const note = svg.querySelector('#kr-uartNote')!;
  expect(note.textContent).toContain('A53_UART · 1.8 V');
  expect(note.textContent).toContain('RX → TX · TX → RX · GND → GND');
  for (let count = 0; count <= 3; count++) {
    player.draw(start + count * (end - start) / 3 + 0.01);
    expect(seated()).toHaveLength(count);
  }
  player.seek(f.steps.indexOf('uart'));
  expect(note.getAttribute('opacity')).toBe('1');
  expect(seated()).toHaveLength(3);
  player.seek(f.steps.indexOf('power'));
  expect(note.getAttribute('opacity')).toBe('0');
  expect(seated()).toHaveLength(3);
  player.seek(0);
  expect(leads.map((lead) => lead.getAttribute('opacity'))).toEqual(['0', '0', '0']);
});
