// Every frame's routes (#621, the maintainer's step 3 rule): Kiln is declarative, and the engine owns routing and
// resume. Each step of each flow a frame declares has its address under the frame's route, every frame has the standard
// flow's (its steps after the install), and none can have a page of its own. A reload at each step resumes there: the
// contract's reload@<step> cases (contract.test.ts), one per declared step.
import { FLOW_TRANSPORTS, INSTALLERS } from '@glassworks/frames/catalog';
import { describe, expect, it } from 'vitest';
import { STANDARD_ROUTES, routesOf } from '../../src/app/[frame]/frames';
import { generateStaticParams } from '../../src/app/[frame]/[...step]/page';
import { installers } from './harness';
import { DRIVERS, cases } from './suite';

/** Every step page Kiln builds: every frame's, under [frame]. */
const pages = () => generateStaticParams().map(({ frame, step }) => `/${frame}/${step.join('/')}`);

/** Every frame with a page in Kiln: each has a contract driver (gate.test.ts). */
const WITH_A_PAGE = [...new Set(DRIVERS.map((d) => d.frame))];

describe.each(WITH_A_PAGE)('%s', (id) => {
  const data = installers().get(id)!;
  const base = INSTALLERS[id]!.route;

  it('declares no page of its own: every frame runs on Kiln\'s one page', () => {
    expect((data as unknown as { page?: unknown }).page).toBeUndefined();
  });

  it('every step of every flow has its address, and each answers', () => {
    const built = new Set(pages());
    for (const [flow, f] of Object.entries(data.flows)) {
      for (const s of f.steps as { id: string; route?: string }[]) {
        expect(s.route, `${flow}/${s.id} has no route`).toBeTypeOf('string');
        if (s.route) expect(built.has(`${base}/${s.route}`), `${base}/${s.route}`).toBe(true);
      }
    }
  });

  it('each step names a transport the engine knows (fel, fastboot, adb, usb, the device\'s own agent, a RockUSB Loader, serial, or none)', () => {
    expect([...FLOW_TRANSPORTS]).toEqual(['fel', 'fastboot', 'adb', 'usb', 'agent', 'rockusb', 'serial', 'none']);
    for (const [flow, f] of Object.entries(data.flows)) {
      for (const s of f.steps) expect(FLOW_TRANSPORTS as readonly string[], `${flow}/${s.id}`).toContain(s.transport);
    }
  });

  it('its install from the device\'s own browser, when it declares one, has its address too', () => {
    const od = (INSTALLERS[id] as { onDevice?: { route: string } }).onDevice;
    if (od) expect(new Set(pages()).has(`${base}/${od.route}`), `${base}/${od.route}`).toBe(true);
  });

  it('has the standard flow\'s routes, every one of them: a frame can\'t opt out', () => {
    const built = new Set(pages());
    for (const r of Object.keys(STANDARD_ROUTES)) expect(built.has(`${base}/${r}`), `${base}/${r}`).toBe(true);
    expect(Object.keys(routesOf(id))).toEqual(expect.arrayContaining(Object.keys(STANDARD_ROUTES)));
  });

  it('a reload in each of its steps is a contract case', () => {
    for (const [flow, f] of Object.entries(data.flows)) {
      const d = DRIVERS.find((x) => x.frame === id && x.flow === flow)!;
      expect(d, `${id} ${flow} has a driver`).toBeDefined();
      const reloads = cases(d).filter((c) => c.kind === 'reload').map((c) => c.step);
      expect(reloads).toEqual(f.steps.map((s) => s.id));
    }
  });
});

it('a page of its own in installer.json is refused where it comes in', async () => {
  const { INSTALLERS: all } = await import('@glassworks/frames/catalog');
  expect(Object.values(all).every((i) => !('page' in i))).toBe(true);
});
