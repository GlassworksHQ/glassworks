'use client';
// Kiln's component kit (docs/design/kiln/system.md): the few shapes every screen is built from, so a person learns
// them once. Progress says what is done, what runs now and what comes next, with how long each takes. Wait makes a
// long wait feel alive: how long it usually takes, how long it has taken, and that it's normal. Hands says what the
// person does (usually nothing) and must not do. Instructions numbers a physical procedure and lets the person tick it
// off. BrowserAsk warns before the browser's own device list opens. Note is the one callout. Problem is every error.
// Nothing here names a frame: the words come in from the frame's data.
import { TroubleReport } from './Nav';
import { Outcome } from './Outcome';
import * as Collapsible from '@radix-ui/react-collapsible';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { useText } from '../i18n/I18n';
import { rich } from '../i18n/rich';
import { useSetupT } from '../i18n/setup';

/* ------------------------------------------------------------------ glyphs */

const Svg = ({ children, size = 16, sw = 2 }: { children: ReactNode; size?: number; sw?: number }) => (
  <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth={sw} strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">{children}</svg>
);
export const CheckGlyph = ({ size = 14 }: { size?: number }) => <Svg size={size} sw={2.6}><path d="M5 12.5l4.2 4.2L19 7" /></Svg>;
export const PlugGlyph = () => <Svg size={18}><path d="M9 2v5M15 2v5M6 7h12v4a6 6 0 0 1-12 0zM12 17v5" /></Svg>;
export const ShieldGlyph = () => <Svg size={18}><path d="M12 3l8 3v6c0 4.5-3.4 8.2-8 9-4.6-.8-8-4.5-8-9V6z" /><path d="M8.5 12l2.5 2.5 4.5-5" /></Svg>;
export const InfoGlyph = () => <Svg size={18}><circle cx="12" cy="12" r="9" /><path d="M12 11v5M12 7.5v.01" /></Svg>;
export const AlertGlyph = () => <Svg size={18}><path d="M12 3l9.5 17h-19z" /><path d="M12 10v4M12 17v.01" /></Svg>;
export const ClockGlyph = () => <Svg size={18}><circle cx="12" cy="12" r="9" /><path d="M12 7v5l3 2" /></Svg>;
export const HandGlyph = () => <Svg size={18}><path d="M8 13V5.5a1.5 1.5 0 0 1 3 0V11M11 10.5V4a1.5 1.5 0 0 1 3 0v6.5M14 10.5V5.5a1.5 1.5 0 0 1 3 0V14c0 4-2.5 7-6 7-2.6 0-4-1.2-5.4-3.4L3.8 14a1.5 1.5 0 0 1 2.5-1.6L8 15" /></Svg>;

/* ------------------------------------------------------------------ time */

/**
 * Seconds a typical time says at most ("4–5 minutes" → 300, "about a minute" → 60, "30 seconds" → 30), so a wait can
 * tell when it runs long. Undefined when the words carry no number Kiln can read.
 */
export function typicalSeconds(t?: string): number | undefined {
  if (!t) return undefined;
  const unit = /\bsec/i.test(t) ? 1 : /\bmin/i.test(t) ? 60 : /\bhour/i.test(t) ? 3600 : 0;
  if (!unit) return undefined;
  const nums = [...t.matchAll(/\d+(?:\.\d+)?/g)].map((m) => Number(m[0]));
  const n = nums.length ? Math.max(...nums) : /\ba (?:minute|second|few)\b/i.test(t) ? (/\bfew\b/i.test(t) ? 3 : 1) : undefined;
  return n === undefined ? undefined : Math.round(n * unit);
}

/**
 * How long a whole install usually takes, as one quiet line with a clock: "Usually about 10 minutes". The time is the
 * frame's words; a frame that gives none shows nothing here.
 */
export function Usually({ time, id }: { time?: string; id?: string }) {
  const t = useSetupT();
  if (!time) return null;
  return <span className="usual" id={id}><ClockGlyph />{t('kit.usually', { time: lowerFirst(time) })}</span>;
}

/** The frame's time words inside a sentence ("About 10 minutes" → "about 10 minutes"). */
const lowerFirst = (s: string) => `${s.charAt(0).toLowerCase()}${s.slice(1)}`;

/** m:ss, as a person reads a timer. */
export const clock = (sec: number) => `${Math.floor(sec / 60)}:${String(Math.floor(sec % 60)).padStart(2, '0')}`;

/** Seconds since this component first showed, ticking once a second. `now` and `every` are for the tests. */
export function useElapsed(o: { now?: () => number; every?: number } = {}): number {
  const now = o.now ?? Date.now;
  const start = useRef<number | undefined>(undefined);
  start.current ??= now();
  const [, tick] = useState(0);
  useEffect(() => {
    const t = setInterval(() => tick((x) => x + 1), o.every ?? 1000);
    return () => clearInterval(t);
  }, [o.every]);
  return Math.max(0, Math.floor((now() - start.current) / 1000));
}

/* ------------------------------------------------------------------ progress */

/** Where a step is: done, running now, waiting on the person (`turn`), still to come, or stopped. */
export type RowState = 'done' | 'now' | 'turn' | 'next' | 'bad';

export interface ProgressRow {
  id: string;
  label: string;
  state: RowState;
  /** How long it usually takes, said on a step still to come and on the one running ("About 5 minutes"). */
  time?: string;
  /** How far the running step is, 0..1, when it reports it. */
  x?: number;
  /** A line under the running step: what's happening, or that a pause is normal. */
  note?: ReactNode;
}

/** Rows from labels, with the one at `at` running (or waiting on the person, or stopped) and those before it done. */
export function rowsAt(rows: readonly Omit<ProgressRow, 'state'>[], at: number, cur: Exclude<RowState, 'done' | 'next'> = 'now'): ProgressRow[] {
  return rows.map((r, i) => ({ ...r, state: i < at ? 'done' : i === at ? cur : 'next' }));
}

/** An index that only moves forward while one screen shows: a step reported late never pulls the list back. */
export function useForward(at: number): number {
  const max = useRef(at);
  if (at > max.current) max.current = at;
  return max.current;
}


/**
 * The one way Kiln shows work: "Operation 2 of 5", a bar, then every step with its mark and its word (Done, Now, Your turn,
 * or how long it takes). The running step carries its note. A screen reader hears the running step when it changes.
 */
export function Progress({ rows: given, label: givenLabel, aside: givenAside, overall, live = true }: {
  rows: readonly ProgressRow[];
  label: string;
  /** When the installer measures overall work, use its fraction instead of weighting every step equally. */
  overall?: number;
  /** Said at the right of the operation count: the whole's estimate ("68% · under a minute"). */
  aside?: string;
  /** `false`: the screen announces its steps in its own words. */
  live?: boolean;
}) {
  const t = useSetupT();
  // a row a session made (i18n/made.ts) is shown in the person's language
  const tx = useText();
  const rows = given.map((r) => ({ ...r, label: tx(r.label), ...(typeof r.note === 'string' ? { note: tx(r.note) } : {}) }));
  const label = tx(givenLabel);
  const aside = tx(givenAside);
  const meta = (s: RowState) => (s === 'next' ? '' : t(`kit.progress.state.${s}`));
  const at = rows.findIndex((r) => r.state !== 'done');
  const cur = at >= 0 ? rows[at] : undefined;
  const done = at < 0 ? rows.length : at;
  const partial = cur?.state === 'now' ? cur.x ?? 0 : 0;
  const estimated = rows.length ? (done + partial) / rows.length : 1;
  const whole = overall === undefined ? Math.min(100, Math.round(estimated * 100)) : Math.floor(overall * 100);
  const count = cur ? t('kit.progress.operation', { at: at + 1, count: rows.length }) : t('kit.progress.allDone');
  return (
    <div className="progress">
      <div className="progress-head">
        <span className="progress-count">{count}</span>
        {aside && <span className="progress-time">{aside}</span>}
      </div>
      <div className={`meter${cur?.state === 'bad' ? ' bad' : ''}`} role="progressbar" aria-label={label} aria-valuemin={0} aria-valuemax={100} aria-valuenow={whole}
        aria-valuetext={cur ? aside ? t('kit.progress.withAside', { count, label: cur.label, aside }) : t('kit.progress.now', { count, label: cur.label }) : count}>
        <i style={{ width: `${whole}%` }} />
      </div>
      <ol className="plist" aria-label={label}>
        {rows.map((r, i) => {
          const pct = r.state === 'now' && r.x !== undefined && r.x > 0 && r.x < 1 ? `${Math.floor(r.x * 100)}%` : undefined;
          return (
            <li key={`${r.id}-${i}`} className={`prow ${r.state}`} aria-current={r.state === 'now' || r.state === 'turn' || r.state === 'bad' ? 'step' : undefined}>
              <span className="pmark" aria-hidden="true">{r.state === 'done' ? <CheckGlyph size={12} /> : r.state === 'bad' ? '!' : r.state === 'now' ? <span className="spin" /> : r.state === 'turn' ? <span className="dot" /> : i + 1}</span>
              <span className="pbody">
                <span className="plabel">{r.label}</span>
                {(r.state === 'now' || r.state === 'turn' || r.state === 'bad') && r.note && <span className="pnote">{r.note}</span>}
              </span>
              <span className="pmeta">{pct ?? (r.state === 'next' ? r.time ?? '' : meta(r.state))}</span>
            </li>
          );
        })}
      </ol>
      {live && <p className="visually-hidden" role="status">{cur ? t('kit.progress.said', { count, label: cur.label, state: meta(cur.state) }) : count}</p>}
    </div>
  );
}

/* ------------------------------------------------------------------ the person's part */

/**
 * What the person does while Kiln works: usually nothing, and what not to do. Shown on every screen that writes, the
 * same words in the same place.
 */
export function Hands({ the, children }: { the: string; children?: ReactNode }) {
  const t = useSetupT();
  return (
    <div className="hands" role="note">
      <span className="ico"><PlugGlyph /></span>
      <span className="grow">
        <b>{t('kit.hands.working')}</b>
        <span>{children ?? t('kit.hands.body', { the })}</span>
      </span>
    </div>
  );
}

/* ------------------------------------------------------------------ waits */

/**
 * A long wait, said up front: what's happening, how long it usually takes, how long it has taken so far, and that it's
 * normal. Past the usual time it says so calmly, never as an error. Life comes from the ring and the clock; with reduced
 * motion the ring stands still and the clock still counts.
 */
export function Wait({ what, typical, note, longer, now }: {
  what: string;
  /** "Usually 4–5 minutes": how long it takes, in the frame's words. */
  typical?: string;
  /** Why it's normal, or what the person may see meanwhile. */
  note?: ReactNode;
  /** What to say once it runs past the usual time. */
  longer?: string;
  now?: () => number;
}) {
  const t = useSetupT();
  const sec = useElapsed(now ? { now } : {});
  const max = typicalSeconds(typical);
  const over = max !== undefined && sec > max * 1.25;
  return (
    <div className={`wait${over ? ' long' : ''}`}>
      <span className="wait-ring" aria-hidden="true"><i /></span>
      <span className="grow">
        <b role="status">{what}</b>
        <span className="wait-time">
          {typical && <span>{t('kit.usually', { time: lowerFirst(typical) })}</span>}
          <span className="wait-clock" aria-hidden="true">{t('kit.wait.soFar', { time: clock(sec) })}</span>
        </span>
        <span className="wait-note">{over ? longer ?? t('kit.wait.longer') : note}</span>
      </span>
    </div>
  );
}

/* ------------------------------------------------------------------ notes */

export type Tone = 'info' | 'ok' | 'turn' | 'bad';
const TONE_ICON: Record<Tone, () => ReactNode> = { info: InfoGlyph, ok: ShieldGlyph, turn: HandGlyph, bad: AlertGlyph };

/** How a frame's note looks: mains power and voltages can hurt a person or the board, so those get the warning sign. */
export const noteLook = ({ scope }: { scope?: string }): { tone: Tone; icon?: ReactNode; role?: 'note' } =>
  (scope === 'power' ? { tone: 'turn', icon: <AlertGlyph />, role: 'note' } : { tone: 'info' });

/** The one callout: an icon, a short bold line, a sentence, and at most one action. Tone is status only. */
export function Note({ tone = 'info', title, children, action, icon, role }: {
  tone?: Tone;
  title?: ReactNode;
  children?: ReactNode;
  action?: ReactNode;
  icon?: ReactNode;
  role?: 'note' | 'status' | 'alert';
}) {
  const Icon = TONE_ICON[tone];
  const words = (
    <div className="grow">
      {title && <b>{title}</b>}
      {children && <div>{children}</div>}
    </div>
  );
  return (
    <div className={`note ${tone}`} role={role ?? (tone === 'bad' ? 'alert' : 'note')}>
      <span className="ico">{icon ?? <Icon />}</span>
      {action ? <div className="note-body">{words}<span className="note-act">{action}</span></div> : words}
    </div>
  );
}

/**
 * One-time USB setup for Windows or Linux (a WinUSB driver or udev rule), shown near the top of a recovery or fastboot
 * screen when the browser runs on one of those systems. Nothing on macOS or when the frame gives none. `folded`: only its
 * title until it is opened.
 */
export function DriverNote({ os, line, guide, folded }: { os: 'win' | 'linux' | 'other'; line?: string; guide?: string; folded?: boolean }) {
  const t = useSetupT();
  if (os === 'other' || !line) return null;
  const title = os === 'win' ? t('kit.driver.windows') : t('kit.driver.linux');
  const body = <>{line}{guide && <>{' '}<a className="link" href={guide} target="_blank" rel="noopener">{t('kit.driver.guide')}</a></>}</>;
  return folded ? <Details label={title} hide={title}><Note tone="info">{body}</Note></Details> : <Note tone="info" title={title}>{body}</Note>;
}

/* ------------------------------------------------------------------ instructions */

/**
 * A physical procedure, one numbered step per line. Each step can be ticked off while the person's hands are busy:
 * a mark for them only, nothing Kiln acts on.
 */
export function Instructions({ steps, label, start = 1 }: { steps: readonly ReactNode[]; label?: string; start?: number }) {
  const t = useSetupT();
  const [ticked, setTicked] = useState<readonly boolean[]>(() => steps.map(() => false));
  const next = ticked.findIndex((x) => !x);
  return (
    <ol className="isteps" start={start} aria-label={label ?? t('kit.steps')}>
      {steps.map((s, i) => {
        const n = start + i;
        return (
          <li key={i} className={ticked[i] ? 'ticked' : i === next ? 'up' : undefined}>
            <button type="button" className="inum" aria-pressed={!!ticked[i]} aria-label={ticked[i] ? t('kit.steps.done', { n }) : t('kit.steps.step', { n })}
              onClick={() => setTicked((was) => was.map((x, j) => (j === i ? !x : x)))}>
              {ticked[i] ? <CheckGlyph size={13} /> : n}
            </button>
            <span className="itext">{s}</span>
          </li>
        );
      })}
    </ol>
  );
}

/**
 * Before the browser opens its own device list: what it looks like, and the one line to pick. `listed`: the line as the
 * list shows it when that isn't the device's own name ("Android", a USB id); `short`: the device's name otherwise.
 */
export function BrowserAsk({ listed, short, the, children }: { listed?: string; short: string; the: string; children?: ReactNode }) {
  const t = useSetupT();
  return (
    <div className="ask" role="note">
      <div className="ask-mock" aria-hidden="true">
        <span className="ask-top">{t('kit.ask.mock.title')}</span>
        <span className="ask-row"><span className="ask-dot" />{listed ?? short}<span className="ask-pick">{t('kit.ask.mock.pick')}</span></span>
        <span className="ask-btns"><i>{t('kit.ask.mock.cancel')}</i><i className="on">{t('kit.ask.mock.connect')}</i></span>
      </div>
      <span className="grow">
        <b>{t('kit.ask.title')}</b>
        <span>{children ?? (listed
          ? rich(t, 'kit.ask.listed', { listed: <code>{listed}</code> }, { the })
          : t('kit.ask.body', { the }))}</span>
      </span>
    </div>
  );
}

/* ------------------------------------------------------------------ errors */

/** Raw details and the log, closed until asked for: what happened in Kiln's words is on the screen, this is for help. */
export function Details({ children, label, hide }: { children: ReactNode; label?: string; hide?: string }) {
  const t = useSetupT();
  const [open, setOpen] = useState(false);
  const shown = open ? hide ?? (label ? t('kit.details.hideLabel', { label: label.toLowerCase() }) : t('kit.details.hide')) : label ?? t('kit.details');
  return (
    <Collapsible.Root open={open} onOpenChange={setOpen} className="details">
      <Collapsible.Trigger className="link details-t">{shown}</Collapsible.Trigger>
      <Collapsible.Content className="details-c">{children}</Collapsible.Content>
    </Collapsible.Root>
  );
}

/**
 * Every error, laid out the same way: what happened as the heading, whether the device is safe (always, first), what to
 * do, the actions, then the details on request. `safe`: the device's state in one line; `fix`: the most likely fix.
 */
export function Problem({ title, safe, safeTone = 'ok', fix, children, details }: {
  title: string;
  safe?: ReactNode;
  safeTone?: Tone;
  fix?: ReactNode;
  /** The foot. */
  children?: ReactNode;
  details?: ReactNode;
}) {
  const t = useSetupT();
  return (
    <section className="card err" aria-labelledby="h">
      <Outcome stopped>{title}</Outcome>
      {safe && <Note tone={safeTone} role="status">{safe}</Note>}
      {fix && <div className="fix"><b>{t('kit.problem.fix')}</b><div>{fix}</div></div>}
      {children}
      <TroubleReport />
      {details && <Details>{details}</Details>}
    </section>
  );
}
