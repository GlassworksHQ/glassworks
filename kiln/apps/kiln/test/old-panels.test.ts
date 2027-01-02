// Kiln is live for every panel the moment it merges, also for those with an older app. Here it answers the radio and Panes
// steps against what 1.2.0 and 1.3.0-beta.2 really said: old-panels/<release>.json was written at the release's own commit, by
// its own SetupChannel, PanesStep, RadioDefinition and RadioController, with every order their radio got for each request.
// old-panels/Recording.kt says how. A request that wasn't recorded fails the test.
import type { ByteStream } from '@glassworks/improv-serial';
import { NOT_PAIRED, SetupChannel, type SetupState } from '@glassworks/setup-channel';
import { describe, expect, it } from 'vitest';
import { ChannelSetup } from '../src/setup/channelSetup';
import type { Setup } from '../src/wizard/state';
import v120 from './old-panels/1.2.0.json';
import v120nspanel from './old-panels/1.2.0-nspanel.json';
import v130beta2 from './old-panels/1.3.0-beta.2.json';
import v130beta2nspanel from './old-panels/1.3.0-beta.2-nspanel.json';

interface Step { request: Record<string, unknown>; reply: { ok: boolean; error?: string; state?: number }; pushed?: number; radioWasTold: string[]; storedRole: string }
interface Panel { roleBefore: string; roleAfter: string; steps: Step[] }
interface Release { states: SetupState[]; panels: Record<string, Panel> }

/** The panel as recorded: it may be asked for its state at any time, and for the rest only what it was asked then, in order. */
function oldPanel(release: Release, name: string) {
  const panel = release.panels[name]!;
  let at = 0;
  let cb: (c: Uint8Array) => void = () => {};
  const self = {
    /** What the radio was told, and the role the panel has stored. */
    told: [] as string[], role: panel.roleBefore, unheard: [] as string[],
    /** What it was asked then, and not now. */
    get left() { return panel.steps.slice(at).filter((s) => s.request.op !== 'state').map((s) => s.request); },
    stream: {
      onData: (f: (c: Uint8Array) => void) => { cb = f; }, close: async () => {},
      write: async (d: Uint8Array) => {
        const { id, ...request } = JSON.parse(new TextDecoder().decode(d));
        let step: Step | undefined;
        if (request.op === 'state') {
          // The state it was in then: after what has been asked so far.
          if (panel.steps[at]?.request.op === 'state') step = panel.steps[at++];
          else {
            const last = panel.steps.slice(0, at).filter((s) => (s.pushed ?? s.reply.state) !== undefined).at(-1);
            step = last && { ...last, reply: { ok: true, state: last.pushed ?? last.reply.state! }, pushed: undefined, radioWasTold: [] };
          }
        } else {
          while (panel.steps[at]?.request.op === 'state') at++;
          if (JSON.stringify(panel.steps[at]?.request) === JSON.stringify(request)) step = panel.steps[at++];
        }
        if (!step) { self.unheard.push(JSON.stringify(request)); throw new Error(`not recorded: ${JSON.stringify(request)}`); }
        self.told.push(...step.radioWasTold);
        self.role = step.storedRole;
        const { state, ...reply } = step.reply;
        const line = `${JSON.stringify({ id, ...reply, ...(state === undefined ? {} : { state: release.states[state] }) })}\n`;
        // What changed by then follows in a message of its own, as the panel sends it: a no has no state in it.
        const pushed = step.pushed === undefined ? '' : `${JSON.stringify({ event: 'state', state: release.states[step.pushed] })}\n`;
        queueMicrotask(() => { cb(new TextEncoder().encode(line)); if (pushed) setTimeout(() => cb(new TextEncoder().encode(pushed)), 5); });
      },
    } satisfies ByteStream,
  };
  return self;
}

/** Kiln's own steps on that panel, from [start]. */
async function kiln(release: Release, name: string, start: 'radio' | 'panes', act: (steps: ChannelSetup, phase: () => Setup) => Promise<void>) {
  const panel = oldPanel(release, name);
  let phase: Setup = { phase: 'waiting', note: '' };
  const steps = new ChannelSetup({
    open: async () => { const c = new SetupChannel(panel.stream); await c.getState(); return c; },
    phase: () => phase, show: (s) => { phase = s; }, here: () => true, done: () => {}, unreachable: (e) => { throw e ?? new Error('unreachable'); }, app: async () => undefined,
  });
  await (start === 'radio' ? steps.radio() : steps.panes());
  await act(steps, () => phase);
  steps.close();
  expect(panel.unheard, 'Kiln asked for something the release was never asked').toEqual([]);
  return { told: panel.told, role: panel.role, left: panel.left, phase };
}

const ROLES = ['zigbee_tcp', 'zigbee_router', 'thread', 'thread_router'];
const notNow = (s: ChannelSetup) => s.answerRadio();
const quiet = { told: [], left: [] };

describe.each([['1.2.0', v120], ['1.3.0-beta.2', v130beta2]] as [string, unknown][])("Kiln and a panel with %s", (_, recorded) => {
  const old = recorded as Release;

  it.each(ROLES)('%s keeps its role, and its radio hears nothing, unless somebody asks for something else', async (role) => {
    const same = { ...quiet, role };
    expect(await kiln(old, `${role}: Not now`, 'radio', notNow)).toMatchObject(same);
    expect(await kiln(old, `${role} with its card open: Not now`, 'radio', notNow)).toMatchObject(same);
    // Continue with the role the page shows, as it opened.
    expect((await kiln(old, `${role}: Not now`, 'radio', (s) => s.applyRadio(role))).told).toEqual([]);
    expect(await kiln(old, `${role} with its card open: Not now`, 'radio', (s) => s.applyRadio(role))).toMatchObject(same);
    expect(await kiln(old, `${role}: Panes`, 'panes', (s) => s.applyPanes({}))).toMatchObject({ ...same, phase: { phase: 'radio' } });
    expect(await kiln(old, `${role}: Panes, music off`, 'panes', (s) => s.applyPanes({ sendspin: false }))).toMatchObject(same);
  });

  it.each(ROLES)('%s that failed is left alone by Not now, and Try again starts the same role', async (role) => {
    expect(await kiln(old, `${role} failed: Not now`, 'radio', notNow)).toMatchObject({ ...quiet, role });
    const again = await kiln(old, `${role} failed: Try again`, 'radio', (s) => s.applyRadio(role));
    expect(again).toMatchObject({ told: ['ctl.restart=s1kiosk_radio'], role, phase: { phase: 'radio', failed: role } });
  });

  it.each(ROLES)('%s that waits for its agent is not lost, though the panel says "off"', async (role) => {
    const same = { ...quiet, role };
    expect(await kiln(old, `${role} waiting: Not now`, 'radio', notNow)).toMatchObject(same);
    expect(await kiln(old, `${role} waiting: Panes`, 'panes', (s) => s.applyPanes({}))).toMatchObject(same);
    expect(await kiln(old, `${role} waiting with its card open: Not now`, 'radio', notNow)).toMatchObject(same);
  });

  it('why Not now sends an old panel no Off: a waiting role says just what a fresh panel says, and Off ends it', () => {
    const said = (name: string) => old.states[old.panels[name]!.steps.filter((s) => s.request.op === 'state').at(-1)!.reply.state!]!.radio;
    for (const role of ROLES) {
      expect(said(`${role} waiting with its card open: Not now`)).toEqual(said('fresh: Not now'));
      expect(old.panels[`${role} waiting with its card open: Off`]).toMatchObject({ roleBefore: role, roleAfter: 'off' });
    }
  });

  it('a role changes when somebody asks for it: picked on a fresh panel, or switched off on Panes', async () => {
    expect(await kiln(old, 'fresh: Not now', 'radio', notNow)).toMatchObject({ ...quiet, role: 'none' });
    expect(await kiln(old, 'fresh: Panes', 'panes', (s) => s.applyPanes({}))).toMatchObject({ ...quiet, role: 'none' });
    expect((await kiln(old, 'fresh: Zigbee', 'radio', (s) => s.applyRadio('zigbee_tcp'))).role).toBe('zigbee_tcp');
    for (const role of ROLES) expect((await kiln(old, `${role}: Panes, radio off`, 'panes', (s) => s.applyPanes({ radio: false }))).role).toBe('off');
  });

  it('a role that fails can be left again: turned off, or back to the one that worked', async () => {
    const [works, fails] = ['thread_router', 'zigbee_tcp'];
    for (const [name, then] of [['Turn off', 'off'], ['the first again', works]] as const) {
      const r = await kiln(old, `${works}, then ${fails} fails: ${name}`, 'radio', async (s) => { await s.applyRadio(fails); await s.applyRadio(then); });
      expect(r).toMatchObject({ role: then, left: [] });
    }
  });

  it('a panel without a radio, and a browser that has to pair again', async () => {
    expect(await kiln(old, 'no radio: Panes', 'panes', (s) => s.applyPanes({}))).toMatchObject({ ...quiet, role: 'none' });
    const role = 'thread_router';
    expect(await kiln(old, `${role}, not paired: Not now`, 'radio', notNow)).toMatchObject({ ...quiet, role, phase: { error: NOT_PAIRED } });
    expect(await kiln(old, `${role}, not paired: Panes`, 'panes', (s) => s.applyPanes({}))).toMatchObject({ ...quiet, role, phase: { error: NOT_PAIRED } });
  });
});

describe.each([['1.2.0', v120nspanel], ['1.3.0-beta.2', v130beta2nspanel]] as [string, unknown][])('Kiln and an NSPanel Pro 120 with %s', (_, recorded) => {
  const old = recorded as Release;
  const role = 'zigbee_tcp';

  it('without its agent, its role stays and nothing is asked of the radio', async () => {
    expect(await kiln(old, `${role}, no agent: Not now`, 'radio', notNow)).toMatchObject({ ...quiet, role });
    expect((await kiln(old, `${role}, no agent: Not now`, 'radio', (s) => s.applyRadio(role))).told).toEqual([]);
  });

  it('Try again reaches an agent that gave up: the same role alone tells it nothing, so Off goes first', async () => {
    expect(old.panels[`${role} given up: the same again`]!.steps.at(-1)).toMatchObject({ reply: { ok: false }, radioWasTold: [] });
    const r = await kiln(old, `${role} given up: Try again`, 'radio', (s) => s.applyRadio(role));
    expect(r).toMatchObject({ told: ['persist.glassworks.radio_mode=off', `persist.glassworks.radio_mode=${role}`], role, left: [], phase: { phase: 'radio-next' } });
    expect(await kiln(old, `${role} given up: Turn off`, 'radio', (s) => s.applyRadio('off'))).toMatchObject({ role: 'off', left: [] });
  });
});
