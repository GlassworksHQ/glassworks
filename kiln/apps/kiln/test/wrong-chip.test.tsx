// @vitest-environment jsdom
// A panel whose Rockchip chip isn't the chosen frame's: the screen says how to find out which panel it is and leads back to
// the picker, the maker's only other match marked. The check itself stays kiln-core's, and nothing goes on by itself.
import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

const router = vi.hoisted(() => ({ replace: vi.fn(), push: vi.fn() }));
vi.mock('next/navigation', () => ({ useRouter: () => router }));
vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { RockUsbLoader, type DemoFrame, type KilnFrame } from '@glassworks/kiln-core';
import { kilnFrame as x1i } from '@glassworks/shelly-wall-display-x1i-installer/kiln';
import { SIM_LAYOUT, gen2Recipe } from '@glassworks/sonoff-nspanel-pro-gen2-installer';
import { fakeGen2 } from '@glassworks/sonoff-nspanel-pro-gen2-installer/fakes';
import { kilnFrame as gen2 } from '@glassworks/sonoff-nspanel-pro-gen2-installer/kiln';
import { kilnSim as gen2Sim } from '@glassworks/sonoff-nspanel-pro-gen2-installer/sim';
import { kilnSim as x1iSim } from '@glassworks/shelly-wall-display-x1i-installer/sim';
import { INSTALLERS } from '@glassworks/frames/catalog';
import { frameWordsIn } from '@glassworks/frames/words';
import { Picker } from '../src/components/Picker';
import { classifyError } from '../src/report/installs';
import { demoSession, enterDemo, type Demo } from '../src/wizard/demo';
import { explain } from '../src/wizard/explain';
import { registry } from '../src/wizard/registry';
import type { Session } from '../src/wizard/session';
import { Wizard } from '../src/wizard/Wizard';
import { otherChip, pickerHref, wrongPanel } from '../src/wizard/wrongChip';

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: q.includes('reduce'), media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
  vi.spyOn(console, 'error').mockImplementation(() => {});
});
const open: Session[] = [];
afterEach(() => { cleanup(); for (const s of open.splice(0)) s.close(); registry.clear(); history.replaceState(null, '', '/'); });

/** What kiln-core really says to a panel that names `chip` on the Gen 2's page, and what it wrote: nothing. */
async function refusal(chip: string): Promise<Error> {
  const x = await fakeGen2({ layout: SIM_LAYOUT, chip });
  const before = x.copyA();
  const e = await gen2Recipe({ layout: SIM_LAYOUT }).fel.checkChip(new RockUsbLoader(x.device)).then(() => undefined, (why: Error) => why);
  expect(x.copyA()).toEqual(before);
  return e!;
}

async function stopped(frame: KilnFrame, sim: DemoFrame['sim'], which: Demo) {
  const d = { frame, sim };
  const s = demoSession(d, which);
  open.push(s);
  render(<Wizard session={s} frame={frame} base={`/${frame.id}`} />);
  await act(() => enterDemo(s, d, which));
  return s;
}

describe('which panel it may be', () => {
  it('reads the chip out of the real refusal, and leaves the counted reason and the raw text alone', async () => {
    const e = await refusal('PX30');
    expect(otherChip(e.message)).toBe('PX30');
    expect(classifyError(e)).toBe('wrongPanel');
    const f = explain(e, 1, 'none');
    expect(f).toMatchObject({ otherChip: 'PX30', raw: e.message, wrote: false, tips: [] });
  });

  it('says nothing of a chip that named nothing, or of another error', () => {
    expect(otherChip("the chip says nothing, not 3326. This isn't the device Kiln expects; nothing was changed.")).toBeUndefined();
    expect(otherChip('the two reads of boot differ')).toBeUndefined();
  });

  it('names a panel only when the maker has exactly one other with that chip', () => {
    expect(wrongPanel('shelly-wall-display-x1i', '3566').looksLike?.id).toBe('shelly-wall-display-xl');
    expect(wrongPanel('shelly-wall-display-xl', '3326')).toEqual({ compare: ['shelly-wall-display-xl', 'shelly-wall-display-x1i', 'shelly-wall-display-x2i'] });
    // the Dahua answers PX30 too, and nobody holding a SONOFF has one
    expect(wrongPanel('sonoff-nspanel-pro-gen2', 'PX30')).toEqual({ compare: ['sonoff-nspanel-pro-gen2', 'sonoff-nspanel-pro-120'] });
    expect(wrongPanel('dahua-vth5341g', '3566')).toEqual({ compare: [] });
    expect(wrongPanel(undefined, 'PX30')).toEqual({ compare: [] });
  });

  it('once something was written, or may have been, the way back is Undo as before', async () => {
    const e = await refusal('PX30');
    for (const f of [explain(e, 2, 'maybe'), explain(e, 2, 'verified'), explain(e, 1, 'none', false, 'written'), explain(e, 1, 'kept'), explain(e, 3, 'none', true)]) {
      expect(f.otherChip).toBeUndefined();
      expect(f.title).not.toBe('Check which panel you have');
    }
  });
});

describe('the error screen', () => {
  it('Gen 2: how to tell the panels apart, no chip number before More help, and the way to the picker', async () => {
    const s = await stopped(gen2, gen2Sim, 'error-wrong-chip');
    const card = screen.getByRole('alert');
    expect(card.textContent).toContain("Don't worry, nothing was written to your panel.");
    expect(within(card).getAllByRole('listitem').map((x) => x.textContent)).toEqual([
      "SONOFF NSPanel Pro (Gen 2)Square, and the model name ends in “Relay”. Without “Relay”, it's the first NSPanel Pro, which Kiln can't install on yet.",
      'SONOFF NSPanel Pro 120Tall, and the model name starts with NSPanel120.',
    ]);
    expect(card.textContent).not.toMatch(/PX30|3326|chip/);
    expect(within(card).getByRole('link', { name: 'Choose your panel' }).getAttribute('href')).toBe('/?picker=1');
    expect(within(card).getByRole('button', { name: 'Try again' })).toBeTruthy();
    fireEvent.click(within(card).getByRole('button', { name: 'More help' }));
    expect(card.textContent).toContain("the chip says PX30, not 3326. This isn't the device Kiln expects; nothing was changed.");
    expect(card.textContent).not.toContain('rkdeveloptool'); // the Gen 2's write addresses, beside another panel
    expect(s.store.state.screen).toBe('error'); // it waits for the person
  });

  it('a Wall Display with the XL\'s chip: names the XL, and its button marks it in the picker', async () => {
    await stopped(x1i, x1iSim, 'error-wrong-chip-known');
    const card = screen.getByRole('alert');
    expect(within(card).getByRole('heading', { name: 'This looks like the Shelly Wall Display XL' })).toBeTruthy();
    expect(within(card).queryByRole('list')).toBeNull();
    expect(within(card).getByRole('link', { name: 'Choose Shelly Wall Display XL' }).getAttribute('href')).toBe(pickerHref('shelly-wall-display-xl'));
  });
});

describe('the picker', () => {
  const marked = () => screen.getAllByRole('radio').find((r) => r.getAttribute('aria-checked') === 'true')?.getAttribute('aria-label');

  it('opens with the panel from the link marked, and opens nothing', () => {
    history.replaceState(null, '', pickerHref('shelly-wall-display-xl'));
    render(<Picker />);
    expect(marked()).toContain('Shelly Wall Display XL');
    expect(router.push).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('radio', { name: /X1i/ }));
    expect(marked()).toContain('Shelly Wall Display X1i'); // a later choice stays
  });

  it('ignores a panel it does not have', () => {
    history.replaceState(null, '', '/?panel=nothing-like-it');
    render(<Picker />);
    expect(marked()).toContain('Aqara');
  });

  it('says how to tell the SONOFFs apart, and finds one by the name on its label', () => {
    history.replaceState(null, '', pickerHref('sonoff-nspanel-pro-gen2'));
    render(<Picker />);
    expect(screen.getByText(/^Square, and the model name ends in “Relay”/)).toBeTruthy();
    fireEvent.change(screen.getByRole('searchbox'), { target: { value: 'NSPanel120' } });
    expect(screen.getAllByRole('radio').filter((r) => !r.hasAttribute('disabled'))).toHaveLength(1);
    expect(screen.getByText('Tall, and the model name starts with NSPanel120.')).toBeTruthy();
  });

  it.each(['de', 'es', 'fr', 'it', 'nl', 'pl', 'pt-BR', 'sv'])('has the line in %s', async (lang) => {
    for (const [id, name] of [['sonoff-nspanel-pro-gen2', 'Relay'], ['sonoff-nspanel-pro-120', 'NSPanel120']] as const) {
      const own = (await frameWordsIn(id, lang))?.picker?.tell;
      expect(own).toContain(name);
      expect(own).not.toBe(INSTALLERS[id]!.picker!.tell);
    }
  });
});
