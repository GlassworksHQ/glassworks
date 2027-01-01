'use client';
// The frame around every screen (docs/design/kiln): the header with Kiln's mark and the browser chip, the rail with the
// steps and the stack, and on a phone a slim step bar whose Steps sheet holds the same rail. The rail is the map
// (docs/design/kiln/navigation.md): a done step the flow lets you return to is a link, and when the steps behind you are
// locked by a write the rail says why once, in one note under it (docs/design/kiln/system.md: one note, not a lock per
// step). Every screen's Back is the rail's step before this one (NavContext, read by Foot). When a screen changes under
// the person's click, focus goes to its heading, so a screen reader and the keyboard start from the new screen.
import * as Dialog from '@radix-ui/react-dialog';
import Link from 'next/link';
import { useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { Mark } from './Mark';
import { Stack } from './Stack';
import { AdbKeyControl } from './AdbKeyDialog';
import { FlowAction, GoControl, LinkContext, LockGlyph, NavContext, type Go, type NavValue } from './Nav';
import { LanguagePicker } from './LanguagePicker';
import { useText } from '../i18n/I18n';
import { kilnText, useKilnT } from '../i18n/kiln';
import { useBench, type BenchDetails } from '../report/progress';
import type { Diagnostic } from '../report/diagnostics';
import { frameHere, ReportProblem } from '../report/ReportButtons';
import { frameName } from '../report/handoff';
import { StatsChoice } from '../report/StatsChoice';
import { browserLine, whereLine } from '../report/problem';

/** A flow's own action (Start over, Restore the original system): under the rail, and in the phone's Steps sheet. */
export interface FlowActionSpec { label: string; icon?: 'restart' | 'restore'; run(): void }
import { rich } from '../i18n/rich';
import type { RailStep } from '../wizard/state';
import d from './DialogSheet.module.css';
import u from './UplightShell.module.css';

export type Chip = { kind: 'ok' | 'work' | 'bad'; text: string };

/** Demos run in `next dev` and in a build made with NEXT_PUBLIC_KILN_DEMO=1, as the pages' own do. */
const demoOn = () => process.env.NODE_ENV === 'development' || process.env.NEXT_PUBLIC_KILN_DEMO === '1';

/**
 * WebUSB needs Chrome or Edge, and a secure page. Known only in the browser. `&browser=no-usb` (where demos run) acts
 * as a browser without WebUSB, on any page, so its Browser screen can be seen in Chrome.
 */
export function useBrowserChip(): Chip | undefined {
  const t = useKilnT();
  const [state, setState] = useState<'ready' | 'needsHttps' | 'useChrome'>();
  useEffect(() => {
    const usb = 'usb' in navigator && !(demoOn() && new URLSearchParams(location.search).get('browser') === 'no-usb');
    setState(usb && isSecureContext ? 'ready' : usb ? 'needsHttps' : 'useChrome');
  }, []);
  return useMemo(() => (state ? { kind: state === 'ready' ? 'ok' : 'bad', text: t(`shell.browser.${state}`) } : undefined), [state, t]);
}

/** Whether the page is at phone width (the stylesheet's 760px), following it as the window changes. False without matchMedia. */
export function usePhone(): boolean {
  const [on, setOn] = useState(false);
  useEffect(() => {
    if (typeof window.matchMedia !== 'function') return;
    const q = window.matchMedia('(max-width: 760px)');
    const set = () => setOn(q.matches);
    set();
    q.addEventListener?.('change', set);
    return () => q.removeEventListener?.('change', set);
  }, []);
  return on;
}

type SubRoute = NonNullable<RailStep['sub']>[number]['route'];

/** The set-up steps' links (`href`), as each sub-step's `go`: only the done ones, only while nothing runs. */
function withSubLinks(steps: RailStep[], href?: (route: SubRoute) => string): RailStep[] {
  if (!href) return steps;
  return steps.map((s) => (s.sub ? { ...s, sub: s.sub.map((x) => (x.mark === 'done' && !x.go ? { ...x, go: { href: href(x.route) } } : x)) } : s));
}

/**
 * Back, from the rail: the set-up step before this one, else the step before this one when the flow lets you return to
 * it. None while it runs (no `go` then), and `locked` when the step before is behind a write.
 */
export function backOf(steps: readonly RailStep[]): { back?: Go; locked?: boolean } {
  const i = steps.findIndex((s) => s.mark !== 'done');
  if (i < 0) return {};
  const cur = steps[i]!;
  const j = cur.sub ? cur.sub.findIndex((x) => x.mark !== 'done') : -1;
  if (cur.sub && j > 0) return cur.sub[j - 1]!.go ? { back: cur.sub[j - 1]!.go } : {};
  const prev = steps[i - 1];
  if (!prev) return {};
  return prev.go ? { back: prev.go } : { locked: !!prev.lock };
}

function Rail({ steps, onGo, onRun, readOnly }: { steps: RailStep[]; onGo?: () => void; onRun?: (run: () => void) => void; readOnly?: boolean }) {
  const t = useKilnT();
  const tx = useText();
  const deferGo = (go: Go): Go => (onRun && 'run' in go ? { run: () => { onRun(go.run); } } : go);
  return (
    <ol className={readOnly ? 'steps read-only' : 'steps'}>
      {steps.map((s) => {
        const linked = !!s.go && (readOnly || s.mark === 'done');
        return (
          <li key={s.name} className={`${s.mark}${s.sub ? ' has-sub' : ''}${linked ? ' can-go' : ''}`} aria-current={!s.sub && (s.mark === 'now' || s.mark === 'turn' || s.mark === 'bad') ? 'step' : undefined}>
            <span className="mk" />
            {linked && s.go
              ? <GoControl go={deferGo(s.go)} className="step-go" onDone={onGo} aria-label={readOnly ? tx(s.name) : t('shell.rail.backTo', { step: tx(s.name) })}>{tx(s.name)}</GoControl>
              : <span className="step-name">{tx(s.name)}</span>}
            {s.sub && (
              <ol className="sub">
                {s.sub.map((x) => (
                  <li key={x.name} className={x.mark} aria-current={x.mark === 'now' ? 'step' : undefined}>
                    {x.mark === 'done' && x.go ? <GoControl go={deferGo(x.go)} onDone={onGo}>{tx(x.name)}</GoControl> : <span>{tx(x.name)}</span>}
                  </li>
                ))}
              </ol>
            )}
          </li>
        );
      })}
    </ol>
  );
}

/** What the rail says under its steps: once, why the done ones can't be returned to, then the flow's own actions. */
function RailFoot({ steps, lock, actions, run = (a) => a.run() }: { steps: RailStep[]; lock?: string; actions?: readonly FlowActionSpec[]; run?: (a: FlowActionSpec) => void }) {
  const t = useKilnT();
  // the lock and the actions' labels may be a session's made text (i18n/made.ts)
  const tx = useText();
  const locked = !!lock && steps.some((s) => s.mark === 'done' && s.lock);
  if (!locked && !actions?.length) return null;
  return (
    <div className="rail-foot">
      {locked && lock && <p className="rail-note"><LockGlyph /><span>{t('shell.rail.locked', { lock: tx(lock) })}</span></p>}
      {!!actions?.length && <div className="rail-actions">{actions.map((a) => <FlowAction key={a.label} icon={a.icon} onClick={() => run(a)}>{tx(a.label)}</FlowAction>)}</div>}
    </div>
  );
}

/** The state Remote Bench shows: English, whatever Kiln's language (made texts, so `t` is English here). */
function benchState(stopped: boolean, complete: boolean, turn: boolean): string {
  const t = kilnText;
  return stopped ? t('shell.stopped') : complete ? t('shell.complete') : turn ? t('wizard.yourTurn') : t('shell.inProgress');
}

export function Shell({ steps: given, level, error, chip, href, lock, actions, back, diagnostic, bench, stage, howto, readOnly, children }: {
  bench?: BenchDetails;
  diagnostic?: Diagnostic;
  steps: RailStep[];
  /** where a set-up step on the rail goes back to; undefined while it can't (something runs) */
  href?: (route: SubRoute) => string;
  level: number;
  error?: boolean;
  chip?: Chip;
  /** Why the locked steps are behind you: what is written to the device. */
  lock?: string;
  /** The flow's own actions (Start over, Restore the original system): under the rail, and in the phone's Steps sheet. */
  actions?: readonly FlowActionSpec[];
  /** This screen's Back in place of the rail's; `null`: none. */
  back?: Go | null;
  /** When set, renders Kiln's Uplight layout (top horizontal step rail + two-column ground with stage in the light). */
  stage?: ReactNode;
  /** Marks the Uplight two-column layout as a physical procedure container (`.howto`) linking steps to the recovery diagram. */
  howto?: boolean;
  /** Reading guide mode: omits telemetry, ADB key controls, live bench announcements, and allows rail jump links. */
  readOnly?: boolean;
  children: ReactNode;
}) {
  const t = useKilnT();
  const steps = useMemo(() => withSubLinks(given, href), [given, href]);
  const now = Math.max(0, steps.findIndex((s) => (readOnly ? s.mark === 'now' : s.mark !== 'done')));
  const allDone = steps.every((s) => s.mark === 'done');
  const at = allDone ? steps.length : now + 1;
  const cur = steps.at(now);
  const badge = chip?.kind === 'bad' ? chip
    : error || cur?.mark === 'bad' ? { kind: 'stopped', text: t('shell.stopped') }
    : allDone ? { kind: 'ok', text: t('shell.complete') }
    : cur?.mark === 'turn' ? { kind: 'work', text: t('wizard.yourTurn') }
    : chip?.kind === 'ok' ? undefined : chip;
  const tx = useText();
  const name = allDone ? kilnText('shell.done') : cur?.sub?.find((x) => x.mark !== 'done')?.name ?? cur?.name ?? '';
  const curName = tx(name);
  // Remote Bench reads the step and state in English (tools/remote-bench/view.ts compares `Stopped`)
  useBench(name, benchState(!!error || cur?.mark === 'bad' || chip?.kind === 'bad', allDone, cur?.mark === 'turn'), diagnostic, bench, at, steps.length, !readOnly);
  const [sheet, setSheet] = useState(false);
  // an action from the Steps sheet runs once the sheet has gone: its own dialog (Start over) must not open under a closing one
  const after = useRef<FlowActionSpec | undefined>(undefined);
  // a read-only guide jump from the Steps sheet runs in onCloseAutoFocus, after Radix Dialog releases its focus trap
  const afterJump = useRef<(() => void) | undefined>(undefined);
  // set when the sheet closes for a step or a flow action: focus then goes to that step or the action's own dialog,
  // not back to Steps (which would close the action's dialog). Close and Escape leave it unset, so focus returns.
  const handOff = useRef(false);
  const runAfterJump = () => {
    const run = afterJump.current;
    if (!run) return;
    afterJump.current = undefined;
    run();
  };
  useEffect(() => {
    if (sheet) return;
    if (after.current) {
      const a = after.current;
      after.current = undefined;
      a.run();
    }
    if (!afterJump.current) return;
    const id = setTimeout(runAfterJump, 0);
    return () => { clearTimeout(id); };
  }, [sheet]);
  const phone = usePhone();
  // a new screen under a click: the button that was clicked is gone, so focus goes to the new heading (not on first load)
  const main = useRef<HTMLElement>(null);
  const heading = useRef<string | undefined>(undefined);
  useLayoutEffect(() => {
    const h = main.current?.querySelector<HTMLHeadingElement>('h1, h2');
    const text = h?.textContent ?? '';
    if (!h || text === heading.current) return;
    const first = heading.current === undefined;
    heading.current = text;
    if (first) return;
    const a = document.activeElement;
    if (a && a !== document.body && document.contains(a) && !main.current?.contains(a)) return; // the person is elsewhere (the rail, a dialog)
    if (a && a !== document.body && main.current?.contains(a)) return; // their control is still there
    if (!h.hasAttribute('tabindex')) h.setAttribute('tabindex', '-1');
    h.focus({ preventScroll: true });
    if (typeof h.scrollIntoView === 'function' && h.getBoundingClientRect().top < 0) h.scrollIntoView({ block: 'start' });
  });
  // "Report a problem" on every step: under the rail, or on a phone under the card. Both stay mounted and the stylesheet
  // shows one (report.css), so an open sheet and what's typed in it live through a resize or a rotation across 760px.
  // Each reads where Kiln is as it opens.
  // In English, as all of Kiln's part of a report.
  const whereNow = () => whereLine(frameName(frameHere()), name, !!error);
  const report = <ReportProblem diagnostic={diagnostic} where={whereNow} browser={() => browserLine()} />;
  const reportUnder = <ReportProblem diagnostic={diagnostic} where={whereNow} browser={() => browserLine()} demos={false} />;
  const nav = useMemo<NavValue>(() => {
    if (back === null) return {};
    if (back) return { back };
    const b = backOf(steps);
    return { ...(b.back ? { back: b.back } : {}), ...(b.locked && lock ? { lock } : {}) };
  }, [steps, back, lock]);
  const locked = !!lock && steps.some((s) => s.mark === 'done' && s.lock);
  const activeSub = cur?.sub;
  const brandLink = (
    <Link className="brand" href="/" aria-label={t('shell.home')}>
      <Mark width={stage !== undefined ? 28 : 26} />
      <span className="wide">Glassworks <b>Kiln</b></span>
      <span className="narrow">Kiln</span>
    </Link>
  );

  if (stage !== undefined) {
    const srOnlyBadge = badge && badge.kind === 'bad' && !error ? badge.text : undefined;
    return (
      <LinkContext.Provider value={Link}>
        <div className={readOnly ? `${u.page} ${u.readOnly}` : u.page}>
          <header className={u.top}>
            <div className={u.topBrand}>{brandLink}</div>

            <nav className={`rail ${u.topRailNav}`} aria-label={t('shell.steps')}>
              <ol className={`steps ${u.topRail}${activeSub ? ` ${u.hasSub}` : ''}`}>
                {steps.map((s) => {
                  const isCurrent = !s.sub && (s.mark === 'now' || s.mark === 'turn' || s.mark === 'bad');
                  const doneCurrent = allDone && s === steps[steps.length - 1];
                  const linked = !!s.go && (readOnly || s.mark === 'done');
                  return (
                    <li
                      key={s.name}
                      className={`${s.mark}${linked ? ' can-go' : ''}`}
                      aria-current={isCurrent || doneCurrent ? 'step' : undefined}
                    >
                      {linked && s.go ? (
                        <GoControl go={s.go} className={`step-go ${u.railLink}`} aria-label={readOnly ? tx(s.name) : t('shell.rail.backTo', { step: tx(s.name) })}>
                          {tx(s.name)}
                        </GoControl>
                      ) : (
                        <span className="step-name">{tx(s.name)}</span>
                      )}
                      {s.sub && (
                        <ol className={`sub ${u.subTrail}`}>
                          {s.sub.map((x) => (
                            <li key={x.name} className={x.mark === 'done' ? u.done : x.mark === 'now' ? u.now : undefined} aria-current={x.mark === 'now' ? 'step' : undefined}>
                              {x.mark === 'done' && x.go ? <GoControl go={x.go}>{tx(x.name)}</GoControl> : <span>{tx(x.name)}</span>}
                            </li>
                          ))}
                        </ol>
                      )}
                    </li>
                  );
                })}
              </ol>
            </nav>

            <span className={u.topEnd}>
              {srOnlyBadge && <span className="visually-hidden">{srOnlyBadge}</span>}
              <LanguagePicker />
              <Dialog.Root open={sheet} onOpenChange={setSheet}>
                <Dialog.Trigger
                  className={u.phoneStepBtn}
                  aria-label={readOnly
                    ? `${t('shell.steps')}: ${curName}`
                    : allDone
                      ? t('shell.stepsTrigger.done')
                      : t('shell.stepsTrigger', { status: t('shell.stepOf', { at, count: steps.length }), current: curName })}
                >
                  {readOnly ? t('shell.steps') : allDone ? t('shell.done') : t('shell.stepOf', { at, count: steps.length })}
                </Dialog.Trigger>
                <Dialog.Portal>
                  <Dialog.Overlay className="overlay" />
                  <Dialog.Content
                    className={`sheet steps-sheet ${d.sheet}`}
                    onCloseAutoFocus={(e) => {
                      if (handOff.current) e.preventDefault();
                      handOff.current = false;
                      runAfterJump();
                    }}
                  >
                    <Dialog.Title asChild><h3>{t('shell.steps')}</h3></Dialog.Title>
                    <Dialog.Description className="visually-hidden">{t('shell.steps.description')}</Dialog.Description>
                    <Rail
                      steps={steps}
                      readOnly={readOnly}
                      onRun={readOnly ? (run) => { afterJump.current = run; } : undefined}
                      onGo={() => { handOff.current = true; setSheet(false); }}
                    />
                    <RailFoot steps={steps} lock={lock} actions={actions} run={(a) => { after.current = a; handOff.current = true; setSheet(false); }} />
                    <Dialog.Close className="btn ghost">{t('shell.close')}</Dialog.Close>
                  </Dialog.Content>
                </Dialog.Portal>
              </Dialog.Root>
            </span>
          </header>

          <div className={`${u.layout}${howto ? ' howto' : ''}`}>
            <main className={u.col} ref={main}>
              <NavContext.Provider value={{ ...nav, report: readOnly ? undefined : reportUnder, uplight: true, outcomeLabels: { complete: t('shell.complete'), stopped: t('shell.stopped') } }}>{children}</NavContext.Provider>
              {!readOnly && (
                <div className={u.utilityFoot}>
                  {locked && lock && <p className={`rail-note ${u.lockLine}`}><LockGlyph />{t('shell.rail.locked', { lock: tx(lock) })}</p>}
                  {!!actions?.length && actions.map((a) => <FlowAction key={a.label} icon={a.icon} onClick={() => { a.run(); }}>{tx(a.label)}</FlowAction>)}
                  {report}
                  <AdbKeyControl />
                  <StatsChoice />
                </div>
              )}
            </main>
            <aside className={u.stageCol}>
              {stage}
            </aside>
          </div>
        </div>
      </LinkContext.Provider>
    );
  }

  return (
    <LinkContext.Provider value={Link}>
    <div className="app">
      <div className="pline" aria-hidden="true"><i style={{ width: `${allDone ? 100 : ((now + 0.5) / steps.length) * 100}%` }} /></div>
      <header className="top">
        {/* client-side, so a running install keeps going while the picker shows (wizard/registry.ts) */}
        {brandLink}
        <span className="top-end">
          <LanguagePicker />
          {badge && <span className={`chip ${badge.kind}`}><span className="dot" />{badge.text}</span>}
        </span>
      </header>
      <div className="body">
        <nav className="rail" aria-label={t('shell.steps')}>
          <div className="rail-progress">
            <span>{allDone
              ? rich(t, 'shell.completedOf', { at: <b>{at}</b> }, { count: steps.length })
              : rich(t, 'shell.stepOf', { at: <b>{at}</b> }, { count: steps.length })}</span>
            <div aria-hidden="true">{steps.map((step, i) => <i key={i} className={step.mark} />)}</div>
          </div>
          <Rail steps={steps} />
          <RailFoot steps={steps} lock={lock} actions={actions} />
          <div className="rail-report">{report}<AdbKeyControl /></div>
          <div className="rail-stack"><Stack level={level} error={error} /></div>
        </nav>
        {/* a phone: the step, its place, and the whole rail one tap away */}
        <div className="stepbar">
          <span className="sb-stack" aria-hidden="true"><Stack level={level} error={error} width={46} /></span>
          <span className="sb-t">
            <span className="sb-n">{allDone ? t('shell.allDone', { count: steps.length }) : t('shell.stepOf', { at, count: steps.length })}</span>
            <b>{curName}</b>
          </span>
          <Dialog.Root open={sheet} onOpenChange={setSheet}>
            <Dialog.Trigger className="btn ghost sm sb-steps">{t('shell.steps')}</Dialog.Trigger>
            <Dialog.Portal>
              <Dialog.Overlay className="overlay" />
              {/* after a step or a flow action, focus stays put: the action's own dialog opens as the sheet closes, and focus
                  going back to Steps would close it. Close and Escape give focus back to Steps, as usual */}
              <Dialog.Content className="sheet steps-sheet" onCloseAutoFocus={(e) => { if (handOff.current) e.preventDefault(); handOff.current = false; }}>
                <Dialog.Title asChild><h3>{t('shell.steps')}</h3></Dialog.Title>
                <Dialog.Description className="visually-hidden">{t('shell.steps.description')}</Dialog.Description>
                <Rail steps={steps} onGo={() => { handOff.current = true; setSheet(false); }} />
                <RailFoot steps={steps} lock={lock} actions={actions} run={(a) => { after.current = a; handOff.current = true; setSheet(false); }} />
                <Dialog.Close className="btn ghost">{t('shell.close')}</Dialog.Close>
              </Dialog.Content>
            </Dialog.Portal>
          </Dialog.Root>
        </div>
        <main className="main" ref={main}>
          <NavContext.Provider value={{ ...nav, report: reportUnder }}>{children}</NavContext.Provider>
          {/* a phone: the flow's ways out stay one tap away, under the card, not only in the Steps sheet */}
          {phone && !!actions?.length && (
            <div className="flow-under">
              {actions.map((a) => <FlowAction key={a.label} icon={a.icon} onClick={() => a.run()}>{tx(a.label)}</FlowAction>)}
            </div>
          )}
          <div className="report-under phone-only">{reportUnder}<AdbKeyControl /></div>
          <StatsChoice />
        </main>
      </div>
    </div>
    </LinkContext.Provider>
  );
}
