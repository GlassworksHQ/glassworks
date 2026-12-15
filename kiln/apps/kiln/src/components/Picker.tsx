'use client';
import { useBench } from '../report/Bench';
import { ApkDownload } from './ApkDownload';
import {
  DeviceModel,
  StatusPill,
  cardCredit,
  ships,
  testedText,
  type FrameDesign,
} from '@glassworks/frame-card';
import * as Dialog from '@radix-ui/react-dialog';
import * as RadioGroup from '@radix-ui/react-radio-group';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useEffect, useMemo, useRef, useState, useSyncExternalStore, type MouseEvent } from 'react';
import { INSTALLERS, type Installer } from '@glassworks/frames/catalog';
import { CLARITY, FRAMES, RENDERS, VITRO_CLARITY, installsAs, kilnRoute, type FrameClarity } from '../frames/catalog';
import { registry } from '../wizard/registry';
import { ROUTES, canonical, fromHash, status } from '../wizard/routes';
import { FrameCard } from './FrameCard';
import { LastRun } from './LastRun';
import { Mark } from './Mark';
import { AdbKeyControl } from './AdbKeyDialog';
import { ReportProblem } from '../report/ProblemDialog';
import { browserLine } from '../report/problem';
import p from './Picker.module.css';
import { useBrowserChip } from './Shell';

// a tested device installs through its base's route (kilnRoute)
const INSTALLABLE = FRAMES.filter((f) => ships(f.status) && kilnRoute(f));
// Keep one choice per installer. Model searches can still surface the tested device's notes and grades.
const CHOICES = INSTALLABLE.filter((f) => f.kind !== 'tested' || !INSTALLABLE.some(
  (base) => base.id === f.base && kilnRoute(base) === kilnRoute(f),
));
const SOON = FRAMES.filter((f) => !INSTALLABLE.includes(f));
/** The first installer page's old links (/#/wifi, …) belong to the frame it was for (installer.json `legacy.hashLinks`). */
const OLD_LINKS_FRAME = Object.values(INSTALLERS).find((i) => i.legacy?.hashLinks)?.route;

const NONE: readonly never[] = [];
/** `href` is a route of the frame at `base`, its query string included (`<base>?apk=local`). */
const isUnder = (href: string, base: string) => href === base || href.startsWith(`${base}/`) || href.startsWith(`${base}?`);

function clarityShortLabel(c: FrameClarity, vitro = false): string {
  const name = vitro ? `${c.name} with Vitro` : c.name;
  if (c.state === 'graded') return `${name} ${c.grade}${c.provisional ? ' (provisional)' : ''}`;
  return `${name} · ${c.state === 'not-comparable' ? 'not comparable' : 're-measure'}`;
}

function matchesSearch(f: FrameDesign, q: string): boolean {
  if (!q) return true;
  const c = CLARITY[f.id];
  const v = VITRO_CLARITY[f.id];
  const hay = [
    f.name,
    f.brand ?? '',
    f.aka ?? '',
    f.summary,
    f.tested ? testedText(f.tested) : '',
    cardCredit(f) ?? '',
    c ? clarityShortLabel(c) : '',
    v?.state === 'graded' ? `Vitro ${v.grade}` : '',
  ].join(' ').toLowerCase();
  return hay.includes(q);
}

function useNarrow(breakpoint = 980): boolean {
  const [narrow, setNarrow] = useState(false);
  useEffect(() => {
    if (typeof window.matchMedia !== 'function') return;
    const mq = window.matchMedia(`(max-width: ${breakpoint}px)`);
    const update = () => setNarrow(mq.matches);
    update();
    mq.addEventListener?.('change', update);
    return () => mq.removeEventListener?.('change', update);
  }, [breakpoint]);
  return narrow;
}

function useRunning(): { href: string; name: string } | undefined {
  const entry = useSyncExternalStore(registry.subscribe, registry.get, () => undefined);
  const others = useSyncExternalStore(registry.subscribe, registry.activities, () => NONE);
  const [, tick] = useState(0);
  useEffect(() => {
    const offs = [...(entry ? [entry.session.store.subscribe(() => tick((n) => n + 1))] : []), ...others.map((a) => a.subscribe(() => tick((n) => n + 1)))];
    return () => { for (const off of offs) off(); };
  }, [entry, others]);
  const s = entry?.session.store.state;
  if (entry && s && (status(s) === 'running' || s.screen === 'setup')) return { href: entry.base + ROUTES[canonical(s)], name: entry.name };
  for (const a of others) {
    const href = a.running();
    if (href) return { href, name: a.name };
  }
  return undefined;
}

function ClarityBlock({ frameId, clarity, vitro = false }: { frameId: string; clarity?: FrameClarity; vitro?: boolean }) {
  if (!clarity) return <span>Clarity · not measured yet</span>;
  return (
    <span>
      <b>{clarityShortLabel(clarity, vitro)}</b>
      {' '}
      <a className="link" href={`https://www.glassworks.dev/frames/${frameId}#clarity`} target="_blank" rel="noreferrer" aria-label={vitro ? 'Vitro full report' : undefined}>Full report ↗</a>
    </span>
  );
}

function Inspector({
  design,
  data,
  frame,
  undo,
  needsId,
  inDialog = false,
  onContinue,
}: {
  design: FrameDesign;
  data?: Installer;
  frame: string;
  undo: boolean;
  needsId: string;
  inDialog?: boolean;
  onContinue: () => void;
}) {
  const clarity = CLARITY[design.id];
  const credit = cardCredit(design);
  const isPortrait = design.model.body.height > design.model.body.width * 1.3;
  const titleEl = <h3 className={p.detailTitle}>{design.name}</h3>;
  return (
    <div className={p.detail}>
      <div className={`${p.preview} ${isPortrait ? p.previewPortrait : ''}`}>
        <div className={p.model} key={design.id}>
          <DeviceModel
            id={`inspector-${design.id}`}
            model={design.model}
            label={`${design.name} running Glassworks`}
            screen={RENDERS[design.id]}
            aspect={isPortrait ? 0.95 : 2}
            priority
          />
        </div>
      </div>

      <div>
        <div className={p.detailTitleRow}>
          {inDialog ? <Dialog.Title asChild>{titleEl}</Dialog.Title> : titleEl}
          {design.status !== 'stable' && <StatusPill stage={design.status} />}
        </div>
        <p className={p.detailSub}>{design.summary}</p>
        {design.tested && <p className={p.detailNote}>{testedText(design.tested)}</p>}
        {design.legacy && <p className={p.detailNote}>{design.legacy}</p>}
        {credit && <p className={p.detailNote}>{credit}</p>}
      </div>

      {data?.picker && (
        <div className={p.needs} role="group" aria-labelledby={needsId}>
          <div>
            <h3 id={needsId}>What you&apos;ll need</h3>
            <ul>
              <li>Chrome or Edge on this computer</li>
              {data.picker.needs.map((x) => <li key={x}>{x}</li>)}
              {/* the install's time, from the frame's words: the same words its first screen says */}
              {data.words?.time?.total && <li>{data.words.time.total.charAt(0).toUpperCase() + data.words.time.total.slice(1)}</li>}
            </ul>
          </div>
          <div>
            <h3>How to go back</h3>
            <p>{data.picker.wayBack}</p>
          </div>
        </div>
      )}

      <div className={p.railFoot}>
        {data?.onDevice && <Link className="link" href={`${frame}/${data.onDevice.route}`}>Install from the tablet instead →</Link>}
        <button type="button" className={`btn ember ${p.cta}`} disabled={!frame} onClick={onContinue}>
          Continue
        </button>
        <span className={p.returning}>
          <span>{`Already installed on ${design.name}?`}</span>
          <Link className="link" href={`${frame}${ROUTES['set-up']}`}>Finish setting up</Link>
          {undo && <><span aria-hidden="true">·</span><Link className="link" href={`${frame}${ROUTES.undo}`}>Undo an install</Link></>}
        </span>
      </div>
      <div className={p.clarity}>
        <ClarityBlock frameId={design.id} clarity={clarity} />
        {VITRO_CLARITY[design.id]?.state === 'graded' && <ClarityBlock frameId={design.id} clarity={VITRO_CLARITY[design.id]} vitro />}
      </div>
    </div>
  );
}

const app = Object.values(INSTALLERS).find((i) => i.onDevice);

export function Picker() {
  useBench('Choose a device', 'Ready');
  const chip = useBrowserChip();
  const router = useRouter();
  const running = useRunning();
  const narrow = useNarrow(980);
  const [picked, setPicked] = useState<string>();
  const [query, setQuery] = useState('');
  const [sheetOpen, setSheetOpen] = useState(false);
  const returnFocusRef = useRef<HTMLElement | null>(null);
  const detailsBtnRef = useRef<HTMLButtonElement | null>(null);
  const catalogRef = useRef<HTMLDivElement | null>(null);
  const wasSheetOpenRef = useRef(false);

  useEffect(() => {
    const old = fromHash(location.hash);
    if (old && OLD_LINKS_FRAME) router.replace(OLD_LINKS_FRAME + ROUTES[old]);
  }, [router]);

  const q = query.trim().toLowerCase();
  const visible = useMemo(() => {
    if (!q) return CHOICES;
    return CHOICES.flatMap((base) => {
      if (matchesSearch(base, q)) return [base];
      return INSTALLABLE.filter((f) => f.kind === 'tested' && f.base === base.id && kilnRoute(f) === kilnRoute(base) && matchesSearch(f, q));
    });
  }, [q]);
  // Reconcile selection against the filtered catalog so Continue never targets a hidden panel.
  const design = visible.find((f) => f.id === picked) ?? (narrow && !picked ? undefined : visible[0]);
  const frame = (design && kilnRoute(design)) ?? '';
  const data = design ? INSTALLERS[installsAs(design)] : undefined;
  // undo has routes of its own where the way back restores a backup, or an in-place flow's restore point (restore-blocks:
  // someone back on another day, or in a new tab, finds it here); elsewhere it is on the frame's own screens
  const undo = data?.wayBack?.how === 'restore-backup'
    || Object.values(data?.flows ?? {}).some((x) => (x as { wayBack?: { how?: string } }).wayBack?.how === 'restore-blocks');

  // Data-driven groups (zero frame names):
  // - Full frames: boot patch, root frame agent, full Kiln recipe
  // - More Kiln frames: device-specific frames with their own display & Kiln recipe
  // - Any Android + Tested devices: display-less generic base + tested models (scales to dozens of tablets)
  const fullFrames = visible.filter((f) => f.kind === 'full');
  const deviceFrames = visible.filter((f) => f.kind === 'device' && Boolean(f.display));
  const genericBase = visible.find((f) => f.kind === 'device' && !f.display);
  const testedFrames = visible.filter((f) => f.kind === 'tested');

  const goContinue = () => {
    if (!frame) return;
    router.push(running && isUnder(running.href, frame) ? running.href : frame);
  };
  // Only open the mobile details sheet on explicit pointer clicks (detail > 0), never on Radix's synthetic
  // programmatic click() during arrow-key radio navigation (detail === 0).
  const activateMobile = (e: MouseEvent<HTMLButtonElement>) => {
    if (!narrow || e.detail === 0) return;
    returnFocusRef.current = e.currentTarget;
    setSheetOpen(true);
  };
  const openDetails = (e: MouseEvent<HTMLButtonElement>) => {
    returnFocusRef.current = e.currentTarget;
    setSheetOpen(true);
  };
  const mobileSheetOpen = narrow && sheetOpen && Boolean(design);

  useEffect(() => {
    if (wasSheetOpenRef.current && !mobileSheetOpen) {
      const target = (returnFocusRef.current?.isConnected ? returnFocusRef.current : null)
        ?? (detailsBtnRef.current?.isConnected ? detailsBtnRef.current : null)
        ?? catalogRef.current?.querySelector<HTMLElement>('[role="radio"][data-state="checked"]');
      target?.focus();
    }
    wasSheetOpenRef.current = mobileSheetOpen;
  }, [mobileSheetOpen]);

  return (
    <div className={p.page}>
      <header className="top">
        <Link className="brand" href="/" aria-label="Glassworks Kiln, pick another panel">
          <Mark />
          <span className="wide">Glassworks <b>Kiln</b></span>
          <span className="narrow">Kiln</span>
        </Link>
        {chip && <span className={`chip ${chip.kind}`}><span className="dot" />{chip.text}</span>}
      </header>

      <main>
        <section className="picker" aria-labelledby="pick">
          {running && (
            <div className="running" role="status">
              <span>Kiln is still working on your {running.name}.</span>
              <Link className="link" href={running.href}>Return to install</Link>
            </div>
          )}
          <LastRun />

          {app?.onDevice && (
            <ApkDownload
              lines={app.onDevice.lines}
              primary={narrow && !design}
              detectHref={`${app.route}/${app.onDevice.route}`}
            />
          )}
          <div className={p.head}>
            <h1 id="pick">Choose your device</h1>
            <div className={p.searchWrap}>
              <span className={p.searchIco} aria-hidden="true">
                <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2">
                  <circle cx="11" cy="11" r="8" /><path d="m21 21-4.3-4.3" />
                </svg>
              </span>
              <input
                className={p.search}
                type="search"
                aria-label="Search devices"
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                placeholder="Search devices…"
              />
            </div>
          </div>

          <div className={p.split}>
            <div className={p.catalog} ref={catalogRef}>
              <RadioGroup.Root value={design?.id ?? ''} onValueChange={setPicked} aria-label="Ready to install" className={p.catalog}>
                {[
                  { id: 'full-frames', label: 'Full frames', frames: fullFrames },
                  { id: 'more-frames', label: 'More Kiln frames', frames: deviceFrames },
                  { id: 'android-group', label: 'Any Android tablet or phone', frames: genericBase ? [genericBase, ...testedFrames] : testedFrames },
                ].map(({ id, label, frames }) => frames.length > 0 && (
                  <div key={id} className={p.group} aria-labelledby={id}>
                    <h3 id={id}>{label}</h3>
                    {frames.map((f) => <FrameCard key={f.id} f={f} onActivate={activateMobile} />)}
                  </div>
                ))}

                {visible.length === 0 && (
                  <div className={p.empty}>
                    <span>No devices match your search.</span>
                    <button type="button" className="btn ghost sm" onClick={() => { setQuery(''); }}>Clear search</button>
                  </div>
                )}
              </RadioGroup.Root>

              {SOON.length > 0 && (
                <>
                  <h3 className={p.group} id="soon">Coming soon</h3>
                  <RadioGroup.Root className={p.group} aria-labelledby="soon" disabled>
                    {SOON.map((f) => <FrameCard key={f.id} f={f} />)}
                  </RadioGroup.Root>
                </>
              )}
            </div>

            {!narrow && (
              <aside className={`glass ${p.rail}`} aria-label="Selected panel">
                {design ? (
                  <Inspector
                    design={design}
                    data={data}
                    frame={frame}
                    undo={undo}
                    needsId="needs"
                    onContinue={goContinue}
                  />
                ) : (
                  <div className={p.emptyRail}>
                    <h3>No device selected</h3>
                    <p>Try a different device name.</p>
                    <button type="button" className={`btn ember ${p.cta}`} disabled>Continue</button>
                  </div>
                )}
              </aside>
            )}
          </div>

          {narrow && design && (
            <div className={`glass ${p.mobileBar}`}>
              <div className={p.mobilePicked}>
                <b>{design.name}</b>
                {CLARITY[design.id] && <span className="small">{clarityShortLabel(CLARITY[design.id]!)}</span>}
              </div>
              <div className={p.mobileActions}>
                <button ref={detailsBtnRef} type="button" className="btn ghost sm" onClick={openDetails}>Details</button>
                {!mobileSheetOpen && (
                  <button type="button" className="btn ember sm" disabled={!frame} onClick={goContinue}>Continue</button>
                )}
              </div>
            </div>
          )}

          {narrow && design && (
            <Dialog.Root open={mobileSheetOpen} onOpenChange={setSheetOpen}>
              <Dialog.Portal>
                <Dialog.Overlay className={p.sheetOverlay} />
                <Dialog.Content
                  className={p.sheetPanel}
                  onCloseAutoFocus={(e) => {
                    e.preventDefault();
                  }}
                >
                  <div className={p.sheetTop}>
                    <span className={p.sheetKicker}>Selected panel</span>
                    <Dialog.Close className="btn ghost sm">Close</Dialog.Close>
                  </div>
                  <Dialog.Description className="visually-hidden">Install details for {design.name}</Dialog.Description>
                  <Inspector
                    design={design}
                    data={data}
                    frame={frame}
                    undo={undo}
                    needsId="needs"
                    inDialog
                    onContinue={goContinue}
                  />
                </Dialog.Content>
              </Dialog.Portal>
            </Dialog.Root>
          )}
          <div className="report-under"><ReportProblem where={() => 'Choose your device'} browser={() => browserLine()} /><AdbKeyControl /></div>
        </section>
      </main>
    </div>
  );
}
