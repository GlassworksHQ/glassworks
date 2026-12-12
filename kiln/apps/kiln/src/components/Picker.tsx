'use client';
// Screen 1: pick your panel, with the frames drawn in 3D as on glassworks.dev/frames. Full-width split layout
// (floating 3D catalog on the left, sticky inspector rail on the right; slide-over / bottom sheet on narrow screens),
// search + plain-English filters, and derived Clarity grades. All frame data comes from @glassworks/frames/catalog —
// zero frame names live here.
import { useInstaller } from '../i18n/frameNames';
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
import { useEffect, useId, useMemo, useRef, useState, useSyncExternalStore, type MouseEvent } from 'react';
import { INSTALLERS, type Installer } from '@glassworks/frames/catalog';
import { CLARITY, FRAMES, RENDERS, VITRO_CLARITY, installsAs, kilnRoute, type FrameClarity } from '../frames/catalog';
import { registry } from '../wizard/registry';
import { ROUTES, canonical, fromHash, status } from '../wizard/routes';
import { FrameCard } from './FrameCard';
import { LastRun } from './LastRun';
import { Mark } from './Mark';
import p from './Picker.module.css';
import { useBrowserChip } from './Shell';
import { LanguagePicker } from './LanguagePicker';
import { useKilnT } from '../i18n/kiln';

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

function clarityShortLabel(c: FrameClarity): string {
  if (c.state === 'graded') return `${c.name} ${c.grade}${c.provisional ? ' (provisional)' : ''}`;
  return `${c.name} · ${c.state === 'not-comparable' ? 'not comparable' : 're-measure'}`;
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

/** Compact tested-device radio chip that preserves full screen-reader descriptions (`testedText`, summary, tags). */
/** A Clarity grade as a person reads it: "Clarity A (provisional)", or why it has none. (Search reads clarityShortLabel's English.) */
function clarityText(t: ReturnType<typeof useKilnT>, c: FrameClarity): string {
  if (c.state === 'graded') return c.provisional ? t('picker.clarity.provisional', { name: c.name, grade: c.grade }) : t('picker.clarity.graded', { name: c.name, grade: c.grade });
  return c.state === 'not-comparable' ? t('picker.clarity.notComparable', { name: c.name }) : t('picker.clarity.remeasure', { name: c.name });
}

function TestedChip({ f, onActivate }: { f: FrameDesign; onActivate?: (e: MouseEvent<HTMLButtonElement>) => void }) {
  const t = useKilnT();
  const id = useId();
  const clarity = CLARITY[f.id];
  const osLabel = f.tested ? (f.tested.os === 'stock' ? t('picker.stockAndroid') : f.tested.os) : undefined;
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
        {clarity?.state === 'graded' && (
          <span className={`${p.tGrade} ${p[`c_${clarity.band}`]}`}>
            {clarity.provisional ? t('picker.chip.provisional', { grade: clarity.grade }) : clarity.grade}
          </span>
        )}
      </RadioGroup.Item>
      <span id={`${id}-summary`} className="visually-hidden">{f.summary}</span>
      {f.tested && <span id={`${id}-tested`} className="visually-hidden">{testedText(f.tested)}</span>}
      {f.legacy && <span id={`${id}-legacy`} className="visually-hidden">{f.legacy}</span>}
      <span id={`${id}-tags`} className="visually-hidden">{tags.map((t) => t.text).join(', ')}</span>
    </>
  );
}

/** Compact generic-base radio button for the Android strip. */
function BasePick({ f, onActivate }: { f: FrameDesign; onActivate?: (e: MouseEvent<HTMLButtonElement>) => void }) {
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

/** A frame's Clarity in the inspector. `vitro`: its grade on Vitro, shown under the frame's own where frame.json publishes it. */
function ClarityBlock({ frameId, clarity, vitro = false }: { frameId: string; clarity?: FrameClarity; vitro?: boolean }) {
  const t = useKilnT();
  if (!clarity) {
    return (
      <div className={p.clarityRow}>
        <div className={p.claritySealOff} aria-hidden="true">—</div>
        <div className={p.clarityText}>
          <div className={p.clarityTop}>
            <span className={p.clarityLabel}>{t('usb.done.notMeasured')}</span>
          </div>
          <span className={p.clarityDesc}>{t('picker.clarity.none')}</span>
        </div>
      </div>
    );
  }
  const reportHref = `https://www.glassworks.dev/frames/${frameId}#clarity`;
  if (clarity.state !== 'graded') {
    return (
      <div className={p.clarityRow}>
        <div className={p.claritySealOff} aria-hidden="true">—</div>
        <div className={p.clarityText}>
          <div className={p.clarityTop}>
            <span className={p.clarityLabel}>{clarityText(t, clarity)}</span>
            <a className={p.clarityLink} href={reportHref} target="_blank" rel="noreferrer">
              {t('picker.clarity.report')}
            </a>
          </div>
          {clarity.why && <span className={p.clarityDesc}>{clarity.why}</span>}
        </div>
      </div>
    );
  }
  return (
    <div className={p.clarityRow}>
      <div className={p.claritySeal} aria-label={vitro ? t('picker.clarity.withVitro', { clarity: clarityText(t, clarity) }) : clarityText(t, clarity)}>{clarity.grade}</div>
      <div className={p.clarityText}>
        <div className={p.clarityTop}>
          <span className={p.clarityLabel}>
            {vitro
              ? (clarity.provisional ? t('picker.clarity.vitroProvisional', { name: clarity.name, grade: clarity.grade }) : t('picker.clarity.vitro', { name: clarity.name, grade: clarity.grade }))
              : (clarity.provisional ? t('picker.clarity.lineProvisional', { name: clarity.name, grade: clarity.grade }) : t('picker.clarity.graded', { name: clarity.name, grade: clarity.grade }))}
          </span>
          <a className={p.clarityLink} href={reportHref} target="_blank" rel="noreferrer" aria-label={vitro ? t('picker.clarity.vitroReport') : undefined}>
            {t('picker.clarity.report')}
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
  const t = useKilnT();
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
          label={t('picker.running', { name: design.name })}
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
      {VITRO_CLARITY[design.id]?.state === 'graded' && <ClarityBlock frameId={design.id} clarity={VITRO_CLARITY[design.id]} vitro />}

      {data?.picker && (
        <div className={p.needs} role="group" aria-labelledby={needsId}>
          <h3 id={needsId}>{t('picker.needs')}</h3>
          <ul>
            <li>{t('picker.needs.browser')}</li>
            {data.picker.needs.map((x) => <li key={x}>{x}</li>)}
            {/* the install's time, from the frame's words: the same words its first screen says */}
            {data.words?.time?.total && <li>{data.words.time.total.charAt(0).toUpperCase() + data.words.time.total.slice(1)}</li>}
          </ul>
          <p>{data.picker.wayBack}</p>
        </div>
      )}

      <div className={p.railFoot}>
        <button type="button" className={`btn ember ${p.cta}`} disabled={!frame} onClick={onContinue}>
          {t('common.continue')}
        </button>
        <span className={p.returning}>
          <span>{t('picker.already', { name: design.name })}</span>
          <Link className="link" href={`${frame}${ROUTES['set-up']}`}>{t('picker.finishSetUp')}</Link>
          {undo && <><span aria-hidden="true">·</span><Link className="link" href={`${frame}${ROUTES.undo}`}>{t('usb.find.undo')}</Link></>}
        </span>
      </div>
    </div>
  );
}

export function Picker() {
  const chip = useBrowserChip();
  const t = useKilnT();
  const router = useRouter();
  const running = useRunning();
  const narrow = useNarrow(980);
  const [picked, setPicked] = useState(INSTALLABLE[0]?.id ?? '');
  const [filter, setFilter] = useState<Filter>('all');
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

  const buckets = useMemo(() => new Map(INSTALLABLE.map((f) => [f.id, filterBuckets(f)])), []);
  const q = query.trim().toLowerCase();
  const visible = useMemo(
    () => INSTALLABLE.filter((f) => (filter === 'all' || buckets.get(f.id)?.has(filter)) && matchesSearch(f, q)),
    [buckets, filter, q],
  );

  // Reconcile selection against the filtered catalog so Continue never targets a hidden panel.
  const design = visible.find((f) => f.id === picked) ?? visible[0];
  const frame = (design && kilnRoute(design)) ?? '';
  const data = useInstaller(design ? installsAs(design) : '');
  // undo has routes of its own where the way back restores a backup, or an in-place flow's restore point (restore-blocks:
  // someone back on another day, or in a new tab, finds it here); elsewhere it is on the frame's own screens
  const undo = data?.wayBack?.how === 'restore-backup'
    || Object.values(data?.flows ?? {}).some((x) => (x as { wayBack?: { how?: string } }).wayBack?.how === 'restore-blocks');

  // Data-driven groups (zero frame names):
  // - Full frames: dedicated app, root agent, hardware panes
  // - More Kiln frames: device-specific frames with their own display & Kiln recipe
  // - Any Android + Tested devices: display-less generic base + tested models (scales to dozens of tablets)
  const fullFrames = visible.filter((f) => f.kind === 'full');
  const deviceFrames = visible.filter((f) => f.kind === 'device' && Boolean(f.display));
  const genericBase = visible.find((f) => f.kind === 'device' && !f.display);
  const testedFrames = visible.filter((f) => f.kind === 'tested');

  const countFor = (k: Filter) => INSTALLABLE.filter((f) => k === 'all' || buckets.get(f.id)?.has(k)).length;
  const clearFilters = () => { setFilter('all'); setQuery(''); };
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
        <Link className="brand" href="/" aria-label={t('shell.home')}>
          <Mark />
          <span className="wide">Glassworks <b>Kiln</b></span>
          <span className="narrow">Kiln</span>
        </Link>
        <span className="top-end">
          <LanguagePicker />
          {chip && <span className={`chip ${chip.kind}`}><span className="dot" />{chip.text}</span>}
        </span>
      </header>

      <main>
        <section className="picker" aria-labelledby="pick">
          <div className={p.head}>
            <h2 id="pick">{t('picker.title')}</h2>
            <p className="lede">{t('picker.lede')}</p>
          </div>

          {running && (
            <div className="running" role="status">
              <span>{t('picker.running.working', { name: running.name })}</span>
              <Link className="link" href={running.href}>{t('picker.running.return')}</Link>
            </div>
          )}
          <LastRun />

          <div className={p.toolbar}>
            <div className={p.filters} role="group" aria-label={t('picker.filter')}>
              {([
                ['all', t('picker.filter.all')],
                ['stock', t('picker.filter.stock')],
                ['custom', t('picker.filter.custom')],
                ['hardware', t('picker.filter.hardware')],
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
                aria-label={t('picker.search')}
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                placeholder={t('picker.search.placeholder')}
              />
            </div>
          </div>

          <div className={p.split}>
            <div className={p.catalog} ref={catalogRef}>
              <RadioGroup.Root value={design?.id ?? ''} onValueChange={setPicked} aria-label={t('picker.ready')} className={p.catalog}>
                {fullFrames.length > 0 && (
                  <>
                    <div className={p.groupHead}>
                      <h3 className={p.group} id="full-frames">{t('picker.full')}</h3>
                      <span className={p.groupHint}>{t('picker.full.hint')}</span>
                    </div>
                    <div className="frames" aria-labelledby="full-frames">
                      {fullFrames.map((f) => <FrameCard key={f.id} f={f} onActivate={activateMobile} />)}
                    </div>
                  </>
                )}

                {deviceFrames.length > 0 && (
                  <>
                    <div className={p.groupHead}>
                      <h3 className={p.group} id="more-frames">{t('picker.more')}</h3>
                      <span className={p.groupHint}>{t('picker.more.hint')}</span>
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
                        <h3 className={p.testedTitle} id="android-group">{t('picker.android')}</h3>
                        <p className={p.testedSub}>{t('picker.android.hint')}</p>
                      </div>
                      {genericBase && <BasePick f={genericBase} onActivate={activateMobile} />}
                    </div>
                    {testedFrames.length > 0 && (
                      <div className={p.testedChips}>
                        <span className={p.testedLbl}>{t('picker.tested')}</span>
                        {testedFrames.map((f) => <TestedChip key={f.id} f={f} onActivate={activateMobile} />)}
                      </div>
                    )}
                  </div>
                )}

                {visible.length === 0 && (
                  <div className={p.empty}>
                    <span>{t('picker.empty')}</span>
                    <button type="button" className="btn ghost sm" onClick={clearFilters}>{t('picker.clear')}</button>
                  </div>
                )}
              </RadioGroup.Root>

              {SOON.length > 0 && (
                <>
                  <h3 className={p.group} id="soon">{t('picker.soon')}</h3>
                  <RadioGroup.Root className="frames" aria-labelledby="soon" disabled>
                    {SOON.map((f) => <FrameCard key={f.id} f={f} />)}
                  </RadioGroup.Root>
                </>
              )}
            </div>

            {!narrow && (
              <aside className={`glass ${p.rail}`} aria-label={t('picker.selected')}>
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
                    <h3>{t('picker.none.title')}</h3>
                    <p>{t('picker.none.body')}</p>
                    <button type="button" className={`btn ember ${p.cta}`} disabled>{t('common.continue')}</button>
                  </div>
                )}
              </aside>
            )}
          </div>

          {narrow && design && (
            <div className={`glass ${p.mobileBar}`}>
              <div className={p.mobilePicked}>
                <b>{design.name}</b>
                {CLARITY[design.id] && <span className="small">{clarityText(t, CLARITY[design.id]!)}</span>}
              </div>
              <div className={p.mobileActions}>
                <button ref={detailsBtnRef} type="button" className="btn ghost sm" onClick={openDetails}>{t('picker.details')}</button>
                {!mobileSheetOpen && (
                  <button type="button" className="btn ember sm" disabled={!frame} onClick={goContinue}>{t('common.continue')}</button>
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
                    <span className={p.sheetKicker}>{t('picker.selected')}</span>
                    <Dialog.Close className="btn ghost sm">{t('common.close')}</Dialog.Close>
                  </div>
                  <Dialog.Description className="visually-hidden">{t('picker.sheet.description', { name: design.name })}</Dialog.Description>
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
