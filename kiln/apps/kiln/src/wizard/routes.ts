// The wizard's routes under a frame (its installer.json route, then /install, /set-up/wifi, …), one per rail step and mode. The session's
// state is the truth: the URL follows it, and a URL the user goes to (a link, Back, typing it) may
// only start what that route's own screen starts. A route never starts or repeats a flow.
import type { WizardState } from './state';

/** Steps, by the path after the frame's base. */
export const ROUTES = {
  start: '',
  install: '/install',
  'set-up': '/set-up',
  wifi: '/set-up/wifi',
  'home-assistant': '/set-up/home-assistant',
  panes: '/set-up/panes',
  radio: '/set-up/radio',
  done: '/done',
  undo: '/undo',
  'undo-remove': '/undo/remove',
  'undo-connect': '/undo/connect',
  'undo-restore': '/undo/restore',
  'undo-done': '/undo/done',
  rescue: '/rescue',
  'rescue-run': '/rescue/run',
  'rescue-done': '/rescue/done',
  resume: '/resume',
} as const;

export type Step = keyof typeof ROUTES;

/**
 * Where a route can be entered from scratch, and what entering does. Entries only show a screen
 * (Connect waits for a click) or connect to an installed panel over adb; nothing here writes.
 * `route` is the session's entry (`Session.route`).
 */
export const ENTRIES: Partial<Record<Step, { route: 'install' | 'undo' | 'rescue' | 'resume' | 'wifi' | 'home-assistant' | 'panes' | 'radio' }>> = {
  start: { route: 'install' },
  undo: { route: 'undo' },
  rescue: { route: 'rescue' },
  'set-up': { route: 'resume' },
  resume: { route: 'resume' },
  wifi: { route: 'wifi' },
  'home-assistant': { route: 'home-assistant' },
  panes: { route: 'panes' },
  radio: { route: 'radio' },
};

/** A mid-flow step reached with nothing running goes to its mode's start. */
const START_OF: Record<Step, Step> = {
  start: 'start', install: 'start', done: 'start',
  'set-up': 'set-up', wifi: 'wifi', 'home-assistant': 'home-assistant', panes: 'panes', radio: 'radio', resume: 'set-up',
  undo: 'undo', 'undo-remove': 'undo', 'undo-connect': 'undo', 'undo-restore': 'undo', 'undo-done': 'undo',
  rescue: 'rescue', 'rescue-run': 'rescue', 'rescue-done': 'rescue',
};

/** The step for a path under the frame's base, or undefined for an unknown one. */
export function stepOf(subpath: string): Step | undefined {
  const p = subpath.replace(/\/+$/, '');
  return (Object.keys(ROUTES) as Step[]).find((s) => ROUTES[s] === p);
}

/** The step the state is on: where the address bar should point. */
export function canonical(s: WizardState): Step {
  const undo = s.flow === 'undo';
  const rescue = s.flow === 'rescue';
  switch (s.screen) {
    case 'connect': return undo ? 'undo-connect' : rescue ? 'rescue' : 'start';
    case 'undo': return 'undo';
    case 'undo-remove': return 'undo-remove';
    case 'firing': return undo ? 'undo-restore' : rescue ? 'rescue-run' : 'install';
    case 'done': return undo ? 'undo-done' : rescue ? 'rescue-done' : 'done';
    case 'setup': {
      const p = s.setup.phase;
      return p === 'wifi' ? 'wifi' : p === 'ha' ? 'home-assistant' : p === 'panes' ? 'panes' : p === 'radio' || p === 'radio-next' ? 'radio' : 'set-up';
    }
    case 'error': {
      const at = s.failure?.at ?? 1;
      if (undo) return at <= 0 ? 'undo' : at === 1 ? 'undo-remove' : at === 2 ? 'undo-connect' : 'undo-restore';
      if (rescue) return at <= 0 ? 'rescue' : 'rescue-run';
      return at <= 1 ? 'start' : at === 2 ? 'install' : 'set-up';
    }
  }
}

/** The set-up steps, in order. Each can be gone back to (Back, the rail) while set-up waits for the person. */
export const SET_UP = ['set-up', 'wifi', 'home-assistant', 'panes', 'radio'] as const satisfies readonly Step[];
export type SetUpStep = (typeof SET_UP)[number];
const inSetUp = (step: Step | undefined): step is (typeof SET_UP)[number] => SET_UP.includes(step as never);

/**
 * Whether the address bar may stay on `step` for this state: its canonical step, or, while a panel is
 * being connected for set-up, whichever set-up route it was entered by (it goes there next).
 */
export function fits(s: WizardState, step: Step | undefined): boolean {
  if (step === canonical(s)) return true;
  return s.screen === 'setup' && s.setup.phase === 'waiting' && inSetUp(step);
}

export type Status = 'idle' | 'running' | 'finished';

/**
 * running: something is happening that leaving would cut short (USB work, a picker, the app going in,
 * a Wi-Fi join in flight, a Home Assistant sign-in waiting on its tab).
 * finished: done or failed. idle: a screen waiting for the person (including the setup forms).
 */
export function status(s: WizardState): Status {
  if (s.busy || s.ask || s.screen === 'firing' || (s.screen === 'undo-remove' && s.undo.note?.kind === 'busy')) return 'running';
  if (s.screen === 'setup' && (s.setup.phase === 'waiting' || (s.setup.phase === 'ha' && s.setup.signingIn))) return 'running';
  const join = s.screen === 'setup' && s.setup.phase === 'wifi' ? s.setup.joining?.step : undefined;
  if (join === 'sent' || join === 'join') return 'running';
  if (s.screen === 'done' || s.screen === 'error') return 'finished';
  return 'idle';
}

export type Decision =
  | { kind: 'stay' }
  /** point the address bar at this step, without a history entry */
  | { kind: 'replace'; step: Step }
  /** point it at this step with a history entry, so Back returns to the step before */
  | { kind: 'push'; step: Step }
  /** enter this route; `fresh`: on a new session, the old one having started something */
  | { kind: 'enter'; step: Step; fresh: boolean };

/**
 * What to do when the person went to `step`. `started`: the session has begun a flow (FEL picked,
 * or a panel connected) at some point.
 */
export function onNavigate(s: WizardState, started: boolean, step: Step | undefined): Decision {
  const here = canonical(s);
  if (!step) return { kind: 'replace', step: here };
  if (fits(s, step)) return { kind: 'stay' };
  const st = status(s);
  if (st === 'running') return { kind: 'replace', step: here }; // a running flow stays on screen
  // another set-up step of the panel this session holds: the same session, so nothing entered is lost
  if (s.screen === 'setup' && inSetUp(step)) return { kind: 'enter', step, fresh: false };
  if (ENTRIES[step]) return { kind: 'enter', step, fresh: started };
  return st === 'finished' ? { kind: 'replace', step: here } : { kind: 'replace', step: START_OF[step] };
}

/**
 * When the state moved on by itself, the URL follows. Moving forward through set-up adds a history
 * entry, so Back goes to the step before; everything else replaces.
 */
export function onState(s: WizardState, step: Step | undefined): Decision {
  if (fits(s, step)) return { kind: 'stay' };
  const to = canonical(s);
  const forward = inSetUp(step) && inSetUp(to) && SET_UP.indexOf(to) > SET_UP.indexOf(step);
  return { kind: forward ? 'push' : 'replace', step: to };
}

/** The first installer page's hash links (the ones its install guide still has), and this app's older ones, to routes. */
export const OLD_HASH: Record<string, Step> = {
  install: 'start',
  undo: 'undo',
  resume: 'set-up',
  wifi: 'wifi',
  'home-assistant': 'home-assistant',
  radio: 'radio',
};

/** `#/wifi` → `wifi`, or undefined. */
export function fromHash(hash: string): Step | undefined {
  return OLD_HASH[hash.replace(/^#\/?/, '').replace(/\/+$/, '')];
}
