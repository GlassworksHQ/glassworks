'use client';
// Screen 1: pick your panel, with the frames drawn in 3D as on glassworks.dev/frames. Full-width split layout
// (floating 3D catalog on the left, sticky inspector rail on the right; slide-over / bottom sheet on narrow screens),
// search + plain-English filters, and derived Clarity grades. All frame data comes from @glassworks/frames/catalog —
// zero frame names live here.
import {
  DeviceModel,
  StatusPill,
  cardCredit,
  cardTags,
  ships,
  testedText,
  type FrameDesign,
} from '@glassworks/frame-card';
import * as Dialog from '@radix-ui/react-dialog';
import * as RadioGroup from '@radix-ui/react-radio-group';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useEffect, useId, useMemo, useState, useSyncExternalStore } from 'react';
import { INSTALLERS, type Installer } from '@glassworks/frames/catalog';
import { CLARITY, FRAMES, RENDERS, installsAs, kilnRoute, type FrameClarity } from '../frames/catalog';
import { registry } from '../wizard/registry';
import { ROUTES, canonical, fromHash, status } from '../wizard/routes';
import { FrameCard } from './FrameCard';
import { LastRun } from './LastRun';
import { Mark } from './Mark';
import p from './Picker.module.css';
import { useBrowserChip } from './Shell';

type Filter = 'all' | 'stock' | 'custom' | 'hardware';

// a tested device installs through its base's route (kilnRoute)
const INSTALLABLE = FRAMES.filter((f) => ships(f.status) && kilnRoute(f));
const SOON = FRAMES.filter((f) => !INSTALLABLE.includes(f));
/** The first installer page's old links (/#/wifi, …) belong to the frame it was for (installer.json `legacy.hashLinks`). */
const OLD_LINKS_FRAME = Object.values(INSTALLERS).find((i) => i.legacy?.hashLinks)?.route;

const NONE: readonly never[] = [];
/** `href` is a route of the frame at `base`, its query string included (`<base>?apk=local`). */
const isUnder = (href: string, base: string) => href === base || href.startsWith(`${base}/`) || href.startsWith(`${base}?`);

/** Capabilities standard tablets share; anything else in `provides` indicates dedicated hardware panes. */
const TABLET_CAPABILITIES = new Set(['microphone', 'speaker', 'bluetooth-le', 'camera']);

/** Data-driven filter membership, with zero frame names. */
function filterBuckets(f: FrameDesign): Set<Filter> {
  const out = new Set<Filter>(['all']);
  const inst = INSTALLERS[installsAs(f)];
  const engines = new Set(Object.values(inst?.flows ?? {}).map((fl) => fl.engine).filter(Boolean));
  const testedCustom = !!f.tested && f.tested.os !== 'stock';
  const hasImageFlow = engines.has('image');
  const hasStockPath = !testedCustom && (
    f.kind === 'full'
    || f.ratings.modifiesAndroid.value === 'no'
    || engines.has('in-place')
    || engines.has('app')
    || !hasImageFlow
  );
  if (hasStockPath) out.add('stock');
  if (hasImageFlow || testedCustom) out.add('custom');
  if (f.kind === 'full' || (f.provides ?? []).some((c) => !TABLET_CAPABILITIES.has(c))) out.add('hardware');
  return out;
}

function matchesSearch(f: FrameDesign, q: string): boolean {
  if (!q) return true;
  const c = CLARITY[f.id];
  const hay = [
    f.name,
    f.brand ?? '',
    f.aka ?? '',
    f.summary,
    f.tested ? testedText(f.tested) : '',
    cardCredit(f) ?? '',
    c ? `${c.name} ${c.grade}` : '',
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

/** Compact tested-device radio chip that preserves full screen-reader descriptions (`testedText`, summary, tags). */
function TestedChip({ f, onActivate }: { f: FrameDesign; onActivate?: () => void }) {
  const id = useId();
  const clarity = CLARITY[f.id];
  const osLabel = f.tested ? (f.tested.os === 'stock' ? 'Stock Android' : f.tested.os) : undefined;
  const tags = cardTags(f.ratings);
  return (
    <>
      <RadioGroup.Item
        value={f.id}
        onClick={onActivate}
        className={p.tchip}
        aria-label={f.name}
        aria-describedby={`${id}-summary${f.tested ? ` ${id}-tested` : ''}${f.legacy ? ` ${id}-legacy` : ''} ${id}-tags`}
      >
        <span>{f.name}</span>
        {osLabel && <small>· {osLabel}</small>}
        {clarity && <span className={`${p.tGrade} ${p[`c_${clarity.band}`]}`}>{clarity.grade}</span>}
      </RadioGroup.Item>
      <span id={`${id}-summary`} className="visually-hidden">{f.summary}</span>
      {f.tested && <span id={`${id}-tested`} className="visually-hidden">{testedText(f.tested)}</span>}
      {f.legacy && <span id={`${id}-legacy`} className="visually-hidden">{f.legacy}</span>}
      <span id={`${id}-tags`} className="visually-hidden">{tags.map((t) => t.text).join(', ')}</span>
    </>
  );
}

/** Compact generic-base radio button for the Android strip. */
function BasePick({ f, onActivate }: { f: FrameDesign; onActivate?: () => void }) {
  const id = useId();
  const tags = cardTags(f.ratings);
  return (
    <>
      <RadioGroup.Item
        value={f.id}
        onClick={onActivate}
        className={p.genericPick}
        aria-label={f.name}
        aria-describedby={`${id}-summary${f.legacy ? ` ${id}-legacy` : ''} ${id}-tags`}
      >
        {f.name}
      </RadioGroup.Item>
      <span id={`${id}-summary`} className="visually-hidden">{f.summary}</span>
      {f.legacy && <span id={`${id}-legacy`} className="visually-hidden">{f.legacy}</span>}
      <span id={`${id}-tags`} className="visually-hidden">{tags.map((t) => t.text).join(', ')}</span>
    </>
  );
}

function ClarityBlock({ frameId, clarity }: { frameId: string; clarity?: FrameClarity }) {
  if (!clarity) {
    return (
      <div className={p.clarityRow}>
        <div className={p.claritySealOff} aria-hidden="true">—</div>
        <div className={p.clarityText}>
          <div className={p.clarityTop}>
            <span className={p.clarityLabel}>Clarity · not measured yet</span>
          </div>
          <span className={p.clarityDesc}>Performance hasn&apos;t been benchmarked on this device yet.</span>
        </div>
      </div>
    );
  }
  return (
    <div className={p.clarityRow}>
      <div className={p.claritySeal} aria-label={`${clarity.name} ${clarity.grade}`}>{clarity.grade}</div>
      <div className={p.clarityText}>
        <div className={p.clarityTop}>
          <span className={p.clarityLabel}>{clarity.name} {clarity.grade}</span>
          <a
            className={p.clarityLink}
            href={`https://www.glassworks.dev/frames/${frameId}#clarity`}
            target="_blank"
            rel="noreferrer"
          >
            Full report ↗
          </a>
        </div>
        {clarity.meaning && (
          <span className={p.clarityDesc}>
            {clarity.meaning.charAt(0).toUpperCase() + clarity.meaning.slice(1)}.
          </span>
        )}
      </div>
    </div>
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
        <DeviceModel
          id={`inspector-${design.id}`}
          model={design.model}
          label={`${design.name} running Glassworks`}
          screen={RENDERS[design.id]}
          aspect={isPortrait ? 0.95 : 1.85}
          priority
        />
      </div>

      <div className={p.detailHead}>
        <div className={p.detailTitleRow}>
          {inDialog ? <Dialog.Title asChild>{titleEl}</Dialog.Title> : titleEl}
          {design.status !== 'stable' && <StatusPill stage={design.status} />}
        </div>
        <p className={p.detailSub}>{design.summary}</p>
        {design.tested && <p className={p.detailNote}>{testedText(design.tested)}</p>}
        {design.legacy && <p className={p.detailNote}>{design.legacy}</p>}
        {credit && <p className={p.detailNote}>{credit}</p>}
      </div>

      <ClarityBlock frameId={design.id} clarity={clarity} />

      {data?.picker && (
        <div className={p.needs} role="group" aria-labelledby={needsId}>
          <h3 id={needsId}>What you&apos;ll need</h3>
          <ul>
            <li>Chrome or Edge on this computer</li>
            {data.picker.needs.map((x) => <li key={x}>{x}</li>)}
            {/* the install's time, from the frame's words: the same words its first screen says */}
            {data.words?.time?.total && <li>{data.words.time.total.charAt(0).toUpperCase() + data.words.time.total.slice(1)}</li>}
          </ul>
          <p>{data.picker.wayBack}</p>
        </div>
      )}

      <div className={p.railFoot}>
        <button type="button" className={`btn ember ${p.cta}`} disabled={!frame} onClick={onContinue}>
          Continue
        </button>
        <span className={p.returning}>
          <span>{`Already installed on ${design.name}?`}</span>
          <Link className="link" href={`${frame}${ROUTES['set-up']}`}>Finish setting up</Link>
          {undo && <><span aria-hidden="true">·</span><Link className="link" href={`${frame}${ROUTES.undo}`}>Undo an install</Link></>}
        </span>
      </div>
    </div>
  );
}

export function Picker() {
  const chip = useBrowserChip();
  const router = useRouter();
  const running = useRunning();
  const narrow = useNarrow(980);
  const [picked, setPicked] = useState(INSTALLABLE[0]?.id ?? '');
  const [filter, setFilter] = useState<Filter>('all');
  const [query, setQuery] = useState('');
  const [sheetOpen, setSheetOpen] = useState(false);

  const design = FRAMES.find((f) => f.id === picked);
  const frame = (design && kilnRoute(design)) ?? '';
  const data = design ? INSTALLERS[installsAs(design)] : undefined;
  // undo has routes of its own where the way back restores a backup, or an in-place flow's restore point (restore-blocks:
  // someone back on another day, or in a new tab, finds it here); elsewhere it is on the frame's own screens
  const undo = data?.wayBack?.how === 'restore-backup'
    || Object.values(data?.flows ?? {}).some((x) => (x as { wayBack?: { how?: string } }).wayBack?.how === 'restore-blocks');

  useEffect(() => {
    const old = fromHash(location.hash);
    if (old && OLD_LINKS_FRAME) router.replace(OLD_LINKS_FRAME + ROUTES[old]);
  }, [router]);

  const buckets = useMemo(() => new Map(INSTALLABLE.map((f) => [f.id, filterBuckets(f)])), []);
  const q = query.trim().toLowerCase();
  const visible = useMemo(
    () => INSTALLABLE.filter((f) => (filter === 'all' || buckets.get(f.id)?.has(filter)) && matchesSearch(f, q)),
    [buckets, filter, q],
  );

  // Data-driven groups (zero frame names):
  // - Full frames: dedicated app, root agent, hardware panes
  // - More Kiln frames: device-specific frames with their own display & Kiln recipe
  // - Any Android + Tested devices: display-less generic base + tested models (scales to dozens of tablets)
  const fullFrames = visible.filter((f) => f.kind === 'full');
  const deviceFrames = visible.filter((f) => f.kind === 'device' && Boolean(f.display));
  const genericBase = visible.find((f) => f.kind === 'device' && !f.display);
  const testedFrames = visible.filter((f) => f.kind === 'tested');

  const countFor = (k: Filter) => INSTALLABLE.filter((f) => k === 'all' || buckets.get(f.id)?.has(k)).length;
  const goContinue = () => router.push(running && isUnder(running.href, frame) ? running.href : frame);
  const activateMobile = () => { if (narrow) setSheetOpen(true); };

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
          <div className={p.head}>
            <h2 id="pick">Pick your panel</h2>
            <p className="lede">Choose the device you want to set up. Kiln shows its Clarity grade, what you&apos;ll need, and the way back before anything starts.</p>
          </div>

          {running && (
            <div className="running" role="status">
              <span>Kiln is still working on your {running.name}.</span>
              <Link className="link" href={running.href}>Return to install</Link>
            </div>
          )}
          <LastRun />

          <div className={p.toolbar}>
            <div className={p.filters} role="group" aria-label="Filter devices">
              {([
                ['all', 'All'],
                ['stock', 'Stock OS'],
                ['custom', 'Custom OS'],
                ['hardware', 'Hardware panes'],
              ] as const).map(([key, label]) => (
                <button
                  key={key}
                  type="button"
                  className={p.fpill}
                  aria-pressed={filter === key}
                  onClick={() => setFilter(key)}
                >
                  {label} <span className={p.fcount}>{countFor(key)}</span>
                </button>
              ))}
            </div>
            <div className={p.searchWrap}>
              <span className={p.searchIco} aria-hidden="true">
                <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2">
                  <circle cx="11" cy="11" r="8" /><path d="m21 21-4.3-4.3" />
                </svg>
              </span>
              <input
                className={p.search}
                type="search"
                aria-label="Search panels"
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                placeholder="Search panels…"
              />
            </div>
          </div>

          <div className={p.split}>
            <div className={p.catalog}>
              <RadioGroup.Root value={picked} onValueChange={setPicked} aria-label="Ready to install" className={p.catalog}>
                {fullFrames.length > 0 && (
                  <>
                    <div className={p.groupHead}>
                      <h3 className={p.group} id="full-frames">Full frames</h3>
                      <span className={p.groupHint}>Stock OS, dedicated hardware panes &amp; full undo</span>
                    </div>
                    <div className="frames" aria-labelledby="full-frames">
                      {fullFrames.map((f) => <FrameCard key={f.id} f={f} onActivate={activateMobile} />)}
                    </div>
                  </>
                )}

                {deviceFrames.length > 0 && (
                  <>
                    <div className={p.groupHead}>
                      <h3 className={p.group} id="more-frames">More Kiln frames</h3>
                      <span className={p.groupHint}>Custom OS or in-place installs</span>
                    </div>
                    <div className="frames" aria-labelledby="more-frames">
                      {deviceFrames.map((f) => <FrameCard key={f.id} f={f} onActivate={activateMobile} />)}
                    </div>
                  </>
                )}

                {(genericBase || testedFrames.length > 0) && (
                  <div className={`glass ${p.testedStrip}`} aria-labelledby="android-group">
                    <div className={p.testedTop}>
                      <div className={p.testedMeta}>
                        <h3 className={p.testedTitle} id="android-group">Any Android tablet or phone</h3>
                        <p className={p.testedSub}>Standard unrooted app over USB or sideload — no OS changes.</p>
                      </div>
                      {genericBase && <BasePick f={genericBase} onActivate={activateMobile} />}
                    </div>
                    {testedFrames.length > 0 && (
                      <div className={p.testedChips}>
                        <span className={p.testedLbl}>Tested:</span>
                        {testedFrames.map((f) => <TestedChip key={f.id} f={f} onActivate={activateMobile} />)}
                      </div>
                    )}
                  </div>
                )}

                {visible.length === 0 && (
                  <div className={p.empty}>No panels match that filter. Clear search or choose All.</div>
                )}
              </RadioGroup.Root>

              {SOON.length > 0 && (
                <>
                  <h3 className={p.group} id="soon">Coming soon</h3>
                  <RadioGroup.Root className="frames" aria-labelledby="soon" disabled>
                    {SOON.map((f) => <FrameCard key={f.id} f={f} />)}
                  </RadioGroup.Root>
                </>
              )}
            </div>

            {!narrow && design && (
              <aside className={`glass ${p.rail}`} aria-label="Selected panel">
                <Inspector
                  design={design}
                  data={data}
                  frame={frame}
                  undo={undo}
                  needsId="needs"
                  onContinue={goContinue}
                />
              </aside>
            )}
          </div>

          {narrow && design && !sheetOpen && (
            <div className={`glass ${p.mobileBar}`}>
              <div className={p.mobilePicked}>
                <b>{design.name}</b>
                {CLARITY[design.id] && <span className="small">{CLARITY[design.id]!.name} {CLARITY[design.id]!.grade}</span>}
              </div>
              <div className={p.mobileActions}>
                <button type="button" className="btn ghost sm" onClick={() => setSheetOpen(true)}>Details</button>
                <button type="button" className="btn ember sm" disabled={!frame} onClick={goContinue}>Continue</button>
              </div>
            </div>
          )}

          {narrow && design && (
            <Dialog.Root open={sheetOpen} onOpenChange={setSheetOpen}>
              <Dialog.Portal>
                <Dialog.Overlay className={p.sheetOverlay} />
                <Dialog.Content className={p.sheetPanel}>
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
        </section>
      </main>
    </div>
  );
}
