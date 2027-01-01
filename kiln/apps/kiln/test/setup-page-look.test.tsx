// @vitest-environment jsdom
// The setup page the panel serves (#34) is the panel's own, so it wears the panel's look (#63), not Kiln's:
// the Glassworks mark and stack. Its colours: setup-page-css.test.ts.
import { act, cleanup, render } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import { LanPage } from '../src/lan/LanPage';
import { FULL_RAIL, LanSession, stepOf, type LanView, type RailStep } from '../src/lan/lanSession';
import { CODE, fakePanel } from './faults/lanPanel';

afterEach(cleanup);

function page(view: LanView, rail: readonly RailStep[] = FULL_RAIL) {
  const state = { view, rail };
  const lan = { subscribe: () => () => {}, get: () => state } as unknown as LanSession;
  return render(<LanPage lan={lan} />).container;
}
const setup = (phase: 'wifi' | 'ha' | 'radio') => ({ at: 'setup', setup: { phase, ha: { url: '', signedIn: false }, radio: { mode: 'off', options: [] } } }) as unknown as LanView;
/** The stack on the drawn panel's glass, top plate first. */
const plates = (c: HTMLElement) => [...c.querySelector('.panel')!.querySelectorAll('path')].reverse().map((p) => p.getAttribute('class'));

describe('the setup page wears the panel\'s look', () => {
  it('Glassworks at the top, not Kiln', () => {
    const c = page({ at: 'pair', open: true, shown: false });
    expect(c.querySelector('.brand')!.textContent).toBe('Glassworks');
    expect(c.querySelector('.brand [fill="url(#gw-lit)"]')).not.toBeNull();
    expect(c.querySelector('.top')!.textContent).not.toMatch(/Kiln/);
    expect(c.querySelector('[fill="url(#gw-ember)"]')).toBeNull(); // neither Kiln's mark nor its furnace
  });

  it('the plates set one per step, as on the panel\'s screen; done lights the top one', () => {
    expect(plates(page({ at: 'pair', open: true, shown: false }))).toEqual(['ps-ghost', 'ps-ghost', 'ps-ghost']);
    expect(plates(page(setup('wifi')))).toEqual(['ps-ghost', 'ps-ghost', 'ps-ghost']);
    expect(plates(page(setup('radio')))).toEqual(['ps-ghost', 'ps-outline', 'ps-outline']);
    expect(plates(page({ at: 'done' }))).toEqual(['ps-lit', 'ps-outline', 'ps-outline']);
  });

  it('the panel\'s glass shows the code while the panel does', () => {
    expect(page({ at: 'pair', open: true, shown: true }).querySelectorAll('.panel .code i')).toHaveLength(6);
    expect(page({ at: 'pair', open: true, shown: false }).querySelector('.panel .code')).toBeNull();
  });

  it('the lamp rises with the steps, and is dark for a panel that stopped answering', () => {
    const lamp = (v: LanView) => page(v).querySelector<HTMLElement>('.uplight-lamp')!;
    const height = (v: LanView) => Number(lamp(v).style.getPropertyValue('--h'));
    expect(height({ at: 'pair', open: true, shown: false })).toBeLessThan(height(setup('ha')));
    expect(height(setup('ha'))).toBeLessThan(height(setup('radio')));
    expect(height({ at: 'done' })).toBe(1);
    expect(lamp({ at: 'done' }).className).not.toContain('off');
    const lost = page({ at: 'lost', error: 'The panel stopped answering.' });
    expect(lost.querySelector('.uplight-lamp')!.className).toContain('off');
    expect(lost.querySelector('[role=alert]')!.textContent).toBe('The panel stopped answering.');
    expect(lost.querySelector('.chip')!.textContent).toBe('Lost connection');
  });

  it('a screen reader skips the drawing, and hears which step is on', () => {
    const c = page(setup('ha'));
    expect(c.querySelector('.panel')!.closest('[aria-hidden=true]')).not.toBeNull();
    expect(c.querySelector('nav[aria-label="Steps"] [aria-current=step]')!.textContent).toBe('Home Assistant');
  });

  it('focus goes to the new step\'s heading when its button went, and stays on a control that\'s still there', () => {
    const state = { view: setup('ha'), rail: FULL_RAIL } as { view: LanView; rail: readonly RailStep[] };
    let told = () => {};
    let now = state;
    const lan = { subscribe: (l: () => void) => { told = l; return () => {}; }, get: () => now } as unknown as LanSession;
    const c = render(<LanPage lan={lan} />).container;
    expect(document.activeElement).toBe(document.body); // not on the first load
    const go = (view: LanView) => act(() => { now = { ...state, view }; told(); });
    c.querySelector<HTMLElement>('main .btn.ember')!.focus();
    go(setup('radio'));
    expect(document.activeElement!.textContent).toBe('Got smart lights or sensors?');
    const report = c.querySelector<HTMLElement>('.report-problem')!;
    report.focus();
    go({ at: 'done' });
    expect(document.activeElement).toBe(report);
  });
});

describe('the rail is the panel\'s own steps (#453)', () => {
  const NO_RADIO: RailStep[] = ['pair', 'wifi', 'ha', 'done'];
  const steps = (c: HTMLElement) => [...c.querySelectorAll('.steps li')].map((li) => `${li.textContent} ${li.className}`);
  const counter = (c: HTMLElement) => c.querySelector('.top .narrow')!.textContent;

  it('a panel without a radio lists no radio step', () => {
    const c = page(setup('ha'), NO_RADIO);
    expect(steps(c)).toEqual(['Pair with the panel done', 'Wi-Fi done', 'Home Assistant now', 'Done todo']);
    expect(counter(c)).toBe('3 of 4');
    expect(plates(c)).toEqual(['ps-ghost', 'ps-outline', 'ps-outline']);
  });

  it('and ends on Done with every step done', () => {
    const c = page({ at: 'done' }, NO_RADIO);
    expect(steps(c)).toEqual(['Pair with the panel done', 'Wi-Fi done', 'Home Assistant done', 'Done done']);
    expect(counter(c)).toBe('Done');
  });

  it('a radio step on a rail that left it out (out of date) lists every step, not "1 of 4"', () => {
    const c = page(setup('radio'), NO_RADIO);
    expect(steps(c)).toEqual(['Pair with the panel done', 'Wi-Fi done', 'Home Assistant done', 'Radio now', 'Done todo']);
    expect(counter(c)).toBe('4 of 5');
  });

  it('a panel that lost only the last request stands at Done, not at the first step', () => {
    const c = page({ at: 'lost', error: 'Your settings are saved.', again: 'done' }, NO_RADIO);
    expect(counter(c)).toBe('4 of 4');
    expect(steps(c)).toEqual(['Pair with the panel done', 'Wi-Fi done', 'Home Assistant done', 'Done bad']);
    expect(plates(c)).toEqual(['ps-outline', 'ps-outline', 'ps-outline']);
    expect(c.querySelector('.uplight-lamp')!.className).toContain('off');
  });

  it('a panel lost on a later step stays on it, also while the page connects again', async () => {
    const panel = fakePanel({ online: true });
    const lan = new LanSession(panel);
    await lan.start();
    const c = render(<LanPage lan={lan} />).container;
    await act(async () => { await lan.showCode(); await lan.enterCode(CODE); });
    await act(() => lan.radio());
    expect(counter(c)).toBe('4 of 5');
    const connecting: RailStep[] = [];
    lan.subscribe(() => { const { view, last } = lan.get(); if (view.at === 'connecting') connecting.push(stepOf(view, last)); });
    panel.channelDead = true;
    for (let i = 0; i < 2; i++) { // lost, and lost again after Try again
      await act(() => lan.click('again', () => (i ? lan.retry() : lan.radio())));
      expect(c.querySelector('main h2')!.textContent).toBe('Lost connection to the panel');
      expect(counter(c)).toBe('4 of 5');
      expect(steps(c)).toEqual(['Pair with the panel done', 'Wi-Fi done', 'Home Assistant done', 'Radio bad', 'Done todo']);
      expect(plates(c)).toEqual(['ps-ghost', 'ps-outline', 'ps-outline']);
    }
    expect(connecting.length).toBeGreaterThan(0);
    expect(connecting.every((s) => s === 'radio')).toBe(true);
  });

  it('a panel that never answered is lost at the first step, and one lost on the way back from the sign-in at Home Assistant', async () => {
    const at = async (backFromSignIn: boolean) => {
      const panel = fakePanel();
      panel.fetch = async () => { throw new TypeError('Failed to fetch'); };
      const lan = new LanSession({ ...panel, backFromSignIn });
      await lan.start();
      return counter(render(<LanPage lan={lan} />).container);
    };
    expect(await at(false)).toBe('1 of 5');
    expect(await at(true)).toBe('3 of 5');
  });

  it('a panel with a radio lists it', () => {
    const c = page(setup('radio'));
    expect(steps(c)).toEqual(['Pair with the panel done', 'Wi-Fi done', 'Home Assistant done', 'Radio now', 'Done todo']);
    expect(counter(c)).toBe('4 of 5');
  });
});

describe('the Home Assistant step offers one way on (maintainer, 2026-11-18)', () => {
  const ha = (signedIn: boolean, signingIn = false) =>
    ({ at: 'setup', setup: { phase: 'ha', signingIn, ha: { url: '', discovered: 'http://homeassistant.local:8123', signedIn } } }) as unknown as LanView;
  const buttons = (c: HTMLElement) => [...c.querySelectorAll('main .card button')].map((b) => `${b.textContent}${b.className.includes('ember') ? ' (ember)' : ''}${(b as HTMLButtonElement).disabled ? ' (off)' : ''}`);

  it('not signed in: Sign in, and a quiet way to leave it to the panel; no Continue', () => {
    expect(buttons(page(ha(false)))).toEqual(['Sign in (ember)', 'Sign in on the panel']);
  });

  it('signed in: Continue only', () => {
    const c = page(ha(true));
    expect(buttons(c)).toEqual(['Continue (ember)']);
    expect(c.textContent).toContain('Your panel uses homeassistant.local:8123.');
    expect(c.textContent).not.toMatch(/couldn't spot|We found/);
  });

  it('while the sign-in is under way, Sign in waits', () => {
    expect(buttons(page(ha(false, true)))).toEqual(['Sign in (ember) (off)', 'Sign in on the panel']);
  });
});
