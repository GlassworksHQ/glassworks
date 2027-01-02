'use client';
import { cardTags, type FrameDesign } from '@glassworks/frame-card';
import { INSTALLERS } from '@glassworks/frames/catalog';
import * as RadioGroup from '@radix-ui/react-radio-group';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useEffect, useId, useMemo, useRef, useState, type KeyboardEvent } from 'react';
import { CLARITY, FRAMES, RENDERS, VITRO_CLARITY, installsAs, kilnRoute, offered, type FrameClarity } from '../frames/catalog';
import { useDesigns, useInstaller } from '../i18n/frameNames';
import { kilnText, useKilnT } from '../i18n/kiln';
import { ReportProblem } from '../report/ReportButtons';
import { StatsChoice } from '../report/StatsChoice';
import { browserLine } from '../report/problem';
import { useBench } from '../report/progress';
import { ROUTES, fromHash } from '../wizard/routes';
import { useRunning } from '../wizard/useRunning';
import { AdbKeyControl } from './AdbKeyDialog';
import { ApkDownload } from './ApkDownload';
import { DeviceMorphStage } from './DeviceMorphStage';
import { LanguagePicker } from './LanguagePicker';
import { LastRun } from './LastRun';
import { Mark } from './Mark';
import p from './Picker.module.css';
import { useBrowserChip } from './Shell';
import { useTell } from './WrongPanel';

/** The first installer page's old links (/#/wifi, …) belong to the frame it was for (installer.json `legacy.hashLinks`). */
const OLD_LINKS_FRAME = Object.values(INSTALLERS).find((i) => i.legacy?.hashLinks)?.route;
const APP_INSTALLER = Object.values(INSTALLERS).find((i) => i.onDevice);

/** `href` is a route of the frame at `base`, its query string included (`<base>?apk=local`). */
const isUnder = (href: string, base: string) => href === base || href.startsWith(`${base}/`) || href.startsWith(`${base}?`);

/** Remove the leading `brand ` prefix from `name`, matching frame.json's `brand` contract. */
function stripBrand(f: Pick<FrameDesign, 'name' | 'brand'>): string {
  if (f.brand && f.name.startsWith(`${f.brand} `)) {
    return f.name.slice(f.brand.length + 1);
  }
  return f.name;
}

/**
 * Short row label derived strictly from frame data: uses `installer.json` `picker.label` when provided,
 * otherwise `words.short` / `device.short` when it is a model suffix of `stripBrand(f)`, else `stripBrand(f)`.
 */
function shortModelName(f: Pick<FrameDesign, 'id' | 'name' | 'brand'>): string {
  const inst = INSTALLERS[f.id];
  if (inst?.picker?.label) return inst.picker.label;
  const withoutBrand = stripBrand(f);
  const short = inst?.words?.short ?? inst?.device?.short;
  if (short && short.length < withoutBrand.length && withoutBrand.endsWith(short)) {
    return short;
  }
  return withoutBrand;
}

export interface BrandRow {
  brand: string;
  items: FrameDesign[];
}

/**
 * Group frames into rows by brand purely from each frame's `brand`, `kind`, `display`, and `base` data.
 * Dedicated brands with full frames appear first, then other dedicated display frames, and display-less
 * generic bases with their tested devices sit together in the last row.
 */
function groupByBrand(frames: readonly FrameDesign[], catalog: readonly FrameDesign[]): BrandRow[] {
  const genericBases = frames.filter((f) => f.kind === 'device' && !f.display);
  const testedByBase = new Map<string, FrameDesign[]>();
  const dedicatedByBrand = new Map<string, { hasFull: boolean; firstFullIdx: number; firstIdx: number; items: FrameDesign[] }>();

  frames.forEach((f, idx) => {
    if (f.kind === 'tested' && f.base) {
      const list = testedByBase.get(f.base) ?? [];
      list.push(f);
      testedByBase.set(f.base, list);
      return;
    }
    if (f.kind === 'device' && !f.display) return;
    const brand = f.brand ?? f.name;
    const entry = dedicatedByBrand.get(brand) ?? {
      hasFull: false,
      firstFullIdx: Number.POSITIVE_INFINITY,
      firstIdx: idx,
      items: [],
    };
    if (f.kind === 'full') {
      entry.hasFull = true;
      entry.firstFullIdx = Math.min(entry.firstFullIdx, idx);
    }
    entry.items.push(f);
    dedicatedByBrand.set(brand, entry);
  });

  const rows: BrandRow[] = [...dedicatedByBrand.entries()]
    .sort(([, a], [, b]) => {
      if (a.hasFull !== b.hasFull) return a.hasFull ? -1 : 1;
      return a.hasFull ? a.firstFullIdx - b.firstFullIdx : a.firstIdx - b.firstIdx;
    })
    .map(([brand, entry]) => ({
      brand,
      items: [...entry.items].sort((a, b) => stripBrand(a).localeCompare(stripBrand(b), 'en', { numeric: true })),
    }));

  // Display-less generic base + its tested devices share one row (or tested hits alone when search filtered out the base).
  const coveredBases = new Set<string>();
  for (const base of genericBases) {
    coveredBases.add(base.id);
    const tested = testedByBase.get(base.id) ?? [];
    rows.push({ brand: stripBrand(base), items: [base, ...tested] });
  }
  for (const [baseId, tested] of testedByBase.entries()) {
    if (coveredBases.has(baseId)) continue;
    const base = catalog.find((x) => x.id === baseId);
    rows.push({ brand: base ? stripBrand(base) : tested[0]?.brand ?? '', items: tested });
  }

  return rows;
}

function clarityShortLabel(t: ReturnType<typeof useKilnT>, c: FrameClarity, vitro = false): string {
  const name = vitro ? t('picker.clarity.withVitro', { clarity: c.name }) : c.name;
  if (c.state === 'graded') return c.provisional ? t('picker.clarity.provisional', { name, grade: c.grade }) : t('picker.clarity.graded', { name, grade: c.grade });
  return c.state === 'not-comparable' ? t('picker.clarity.notComparable', { name }) : t('picker.clarity.remeasure', { name });
}

/** Who tested a tested device, and on what. */
const testedLine = (t: ReturnType<typeof useKilnT>, by: NonNullable<FrameDesign['tested']>) =>
  t(`frame.tested.${by.by}`, { os: by.os === 'stock' ? t('frame.stock') : by.os });

/** Whose work a frame is built on, when its card says so. */
function creditLine(t: ReturnType<typeof useKilnT>, f: FrameDesign): string | undefined {
  const c = f.credits?.find((x) => x.card);
  return c && t('frame.credit', { project: c.project.name, who: c.who.name });
}

function matchesSearch(
  t: ReturnType<typeof useKilnT>,
  f: FrameDesign,
  q: string,
  catalog: readonly FrameDesign[],
): boolean {
  if (!q) return true;
  const words = q.split(/\s+/).filter(Boolean);
  const c = CLARITY[f.id];
  const v = VITRO_CLARITY[f.id];
  const isGenericBase = f.kind === 'device' && !f.display;
  const base = f.kind === 'tested' && f.base ? catalog.find((x) => x.id === f.base) : undefined;
  const hay = [
    f.name,
    f.brand ?? '',
    shortModelName(f),
    isGenericBase ? t('picker.anyDevice') : '',
    base ? stripBrand(base) : '',
    f.aka ?? '',
    f.summary,
    INSTALLERS[f.id]?.picker?.tell ?? '', // its model names, as printed on it
    FRAMES.find((x) => x.id === f.id)?.summary ?? '', // its English too: people type what they read elsewhere
    f.status !== 'stable' ? t(`frame.stage.${f.status}`) : '',
    f.tested ? testedLine(t, f.tested) : '',
    creditLine(t, f) ?? '',
    c ? clarityShortLabel(t, c) : '',
    v?.state === 'graded' ? `Vitro ${v.grade}` : '',
  ].join(' ').toLowerCase();
  return words.every((w) => hay.includes(w));
}

function useCompact(breakpoint = 860): boolean {
  const [compact, setCompact] = useState(false);
  useEffect(() => {
    if (typeof window.matchMedia !== 'function') return;
    const mq = window.matchMedia(`(max-width: ${breakpoint}px)`);
    const update = () => { setCompact(mq.matches); };
    update();
    mq.addEventListener('change', update);
    return () => { mq.removeEventListener('change', update); };
  }, [breakpoint]);
  return compact;
}

function ClarityBlock({ frameId, clarity, vitro = false }: { frameId: string; clarity?: FrameClarity; vitro?: boolean }) {
  const t = useKilnT();
  if (!clarity) return <span>{t('usb.done.notMeasured')}</span>;
  return (
    <span>
      <b>{clarityShortLabel(t, clarity, vitro)}</b>
      {' '}
      <a
        className="link"
        href={`https://www.glassworks.dev/frames/${frameId}#clarity`}
        target="_blank"
        rel="noreferrer"
        aria-label={vitro ? t('picker.clarity.vitroReport') : undefined}
      >
        {t('picker.clarity.report')}
      </a>
    </span>
  );
}

function DevicePill({
  f,
  isGenericBase,
  onWarm,
}: {
  f: FrameDesign;
  isGenericBase: boolean;
  onWarm: (id: string) => void;
}) {
  const t = useKilnT();
  const id = useId();
  const installable = offered([f]).length > 0;
  const stage = f.status === 'stable' ? '' : `, ${t(`frame.stage.${f.status}`)}`;
  const tags = cardTags(f.ratings).map((x) => (x.key === 'reversible' && f.ratings.reversible.label ? x.text : t(`frame.tag.${x.key}.${x.value}`)));
  const tested = f.tested && testedLine(t, f.tested);
  const inst = INSTALLERS[f.id];
  const pillLabel = isGenericBase ? t('picker.anyDevice') : shortModelName(f);
  const hasDistinctShort = isGenericBase || Boolean(inst?.picker?.label) || !f.name.toLowerCase().includes(pillLabel.toLowerCase());
  const accessibleName = hasDistinctShort ? `${pillLabel}, ${f.name}` : f.name;

  return (
    <>
      <RadioGroup.Item
        value={f.id}
        disabled={!installable}
        className={p.pillBtn}
        aria-label={`${accessibleName}${stage}${installable ? '' : t('picker.notInstallable')}`}
        aria-describedby={id}
        onPointerEnter={() => { onWarm(f.id); }}
        onFocus={() => { onWarm(f.id); }}
      >
        <span>{pillLabel}</span>
        {f.status !== 'stable' && <small className={p.stageTag} aria-hidden="true">{t(`frame.stage.${f.status}`)}</small>}
      </RadioGroup.Item>
      {/* hidden keeps the description out of browse-mode text traversal while aria-describedby still reads it once */}
      <span id={id} hidden>
        {[f.summary, tested, f.legacy, ...tags].filter(Boolean).join(' ')}
      </span>
    </>
  );
}

export function Picker({ frames = FRAMES }: { frames?: readonly FrameDesign[] }) {
  const t = useKilnT();
  const designs = useDesigns(frames);
  const tell = useTell();
  useBench('Choose a device', 'Ready');
  const chip = useBrowserChip();
  const router = useRouter();
  const running = useRunning();
  const compact = useCompact(860);
  const [picked, setPicked] = useState<string>();
  const [query, setQuery] = useState('');
  const [showNeed, setShowNeed] = useState(false);
  const [apkOpen, setApkOpen] = useState(false);
  const [apkBuild, setApkBuild] = useState(0);
  const apkPopId = useId();
  const catalogRef = useRef<HTMLDivElement | null>(null);
  const searchRef = useRef<HTMLInputElement | null>(null);
  const needBtnRef = useRef<HTMLButtonElement | null>(null);
  const apkBtnRef = useRef<HTMLButtonElement | null>(null);
  const apkPopRef = useRef<HTMLDivElement | null>(null);
  const apkBarRef = useRef<HTMLDivElement | null>(null);
  const lastApkControlRef = useRef<'select' | 'detect' | 'action' | null>(null);
  const prevShowInlineRef = useRef<boolean | null>(null);
  const prevApkOpenRef = useRef(false);
  const warmedRef = useRef<Set<string>>(new Set());
  const wasNeedOpenRef = useRef(false);

  const warmRender = (id: string) => {
    if (typeof window === 'undefined' || typeof Image === 'undefined') return;
    const src = RENDERS[id];
    if (!src || warmedRef.current.has(src)) return;
    warmedRef.current.add(src);
    const img = new Image();
    img.src = src;
    if (typeof img.decode === 'function') void img.decode().catch(() => {});
  };

  const detectApkControl = (el: EventTarget | null): 'select' | 'detect' | 'action' | null => {
    if (!(el instanceof Element)) return null;
    if (el.tagName === 'SELECT') return 'select';
    if (el.matches('a.link')) return 'detect';
    if (el.matches('.btn')) return 'action';
    return null;
  };

  const focusApkControl = (root: HTMLElement | null, kind: 'select' | 'detect' | 'action') => {
    if (!root) return;
    const selector = kind === 'select' ? 'select' : kind === 'detect' ? 'a.link' : '.btn';
    const match = root.querySelector<HTMLElement>(selector);
    const unavailable = !match || match.hasAttribute('disabled') || match.getAttribute('aria-disabled') === 'true';
    const target = unavailable ? root.querySelector<HTMLElement>('select') : match;
    target?.focus();
  };

  const installable = useMemo(() => offered(designs), [designs]);
  const soon = useMemo(() => designs.filter((f) => f.kind !== 'tested' && !installable.includes(f)), [designs, installable]);
  const genericBase = useMemo(() => installable.find((f) => f.kind === 'device' && !f.display), [installable]);

  useEffect(() => {
    const old = fromHash(location.hash);
    if (old && OLD_LINKS_FRAME) router.replace(OLD_LINKS_FRAME + ROUTES[old]);
  }, [router]);

  // The error screen sends a person here with the panel theirs looks like (wrongChip.ts pickerHref): marked, not opened.
  useEffect(() => {
    const marked = new URLSearchParams(location.search).get('panel');
    if (marked && installable.some((f) => f.id === marked)) setPicked(marked);
    // eslint-disable-next-line react-hooks/exhaustive-deps -- once, on arrival: a later choice stays
  }, []);

  // Pre-decode device renders on full desktop connections only; on phones or Save-Data, warm only the active/hovered device.
  useEffect(() => {
    if (typeof window === 'undefined' || typeof Image === 'undefined') return;
    const isNarrow = compact || (typeof window.matchMedia === 'function' && window.matchMedia('(max-width: 860px)').matches);
    const saveData = Boolean((navigator as { connection?: { saveData?: boolean } }).connection?.saveData);
    if (isNarrow || saveData) return;
    const urls = [...new Set(Object.values(RENDERS))];
    const timer = window.setTimeout(() => {
      for (const src of urls) {
        if (warmedRef.current.has(src)) continue;
        warmedRef.current.add(src);
        const img = new Image();
        img.src = src;
        if (typeof img.decode === 'function') void img.decode().catch(() => {});
      }
    }, 250);
    return () => { window.clearTimeout(timer); };
  }, [compact]);

  const q = query.trim().toLowerCase();
  const visible = useMemo(() => installable.filter((f) => matchesSearch(t, f, q, designs)), [installable, designs, q, t]);
  const rows = useMemo(() => groupByBrand(visible, designs), [visible, designs]);
  const soonRows = useMemo(() => (soon.length > 0 ? groupByBrand(soon, designs) : []), [soon, designs]);

  // Reconcile selection against filtered catalog; never changes device if current pick still matches.
  const firstVisible = rows[0]?.items[0];
  const design = visible.find((f) => f.id === picked) ?? firstVisible;
  const frame = (design && kilnRoute(design)) ?? '';
  const data = useInstaller(design ? installsAs(design) : '');
  const undo = data?.wayBack?.how === 'restore-backup'
    || Object.values(data?.flows ?? {}).some((x) => (x as { wayBack?: { how?: string } }).wayBack?.how === 'restore-blocks');

  // Clear compact details view whenever leaving compact mode or losing selection so the list/search never disappear.
  const needOpen = compact && showNeed && Boolean(design);
  const showInlineApk = Boolean(APP_INSTALLER?.onDevice) && (compact || Boolean(data?.onDevice));
  useEffect(() => {
    if ((!compact || !design) && showNeed) {
      setShowNeed(false);
    }
  }, [compact, design, showNeed]);

  // Always warm the currently selected device render (including on phones and Save-Data).
  useEffect(() => {
    if (design) warmRender(design.id);
  }, [design]);

  // Close the quiet desktop APK popover when inline APK takes over, on Escape (returning focus), outside click, or focus leaving.
  useEffect(() => {
    const prevShow = prevShowInlineRef.current;
    const prevOpen = prevApkOpenRef.current;
    prevShowInlineRef.current = showInlineApk;
    prevApkOpenRef.current = apkOpen;

    if (prevShow === false && showInlineApk) {
      const pendingControl = prevOpen ? lastApkControlRef.current : null;
      if (apkOpen) setApkOpen(false);
      if (pendingControl) {
        focusApkControl(apkBarRef.current, pendingControl);
      }
    } else if (prevShow === true && !showInlineApk) {
      const pendingControl = lastApkControlRef.current;
      if (pendingControl && !apkOpen) {
        setApkOpen(true);
      }
    } else if (!showInlineApk && !prevOpen && apkOpen && lastApkControlRef.current) {
      focusApkControl(apkPopRef.current, lastApkControlRef.current);
    }
  }, [showInlineApk, apkOpen]);

  useEffect(() => {
    if (!apkOpen && !showInlineApk) return;
    const isInsideApk = (target: Node | null) => Boolean(
      target && (
        apkBtnRef.current?.contains(target)
        || apkPopRef.current?.contains(target)
        || apkBarRef.current?.contains(target)
      ),
    );
    const onPointer = (e: PointerEvent) => {
      if (!isInsideApk(e.target as Node | null)) {
        lastApkControlRef.current = null;
        if (apkOpen) setApkOpen(false);
      }
    };
    const onFocusIn = (e: FocusEvent) => {
      if (!isInsideApk(e.target as Node | null)) {
        lastApkControlRef.current = null;
        if (apkOpen) setApkOpen(false);
      }
    };
    const onKey = (e: globalThis.KeyboardEvent) => {
      if (!apkOpen || e.key.toLowerCase() !== 'escape') return;
      e.preventDefault();
      lastApkControlRef.current = null;
      setApkOpen(false);
      apkBtnRef.current?.focus();
    };
    document.addEventListener('pointerdown', onPointer);
    document.addEventListener('focusin', onFocusIn);
    if (apkOpen) document.addEventListener('keydown', onKey);
    return () => {
      document.removeEventListener('pointerdown', onPointer);
      document.removeEventListener('focusin', onFocusIn);
      if (apkOpen) document.removeEventListener('keydown', onKey);
    };
  }, [apkOpen, showInlineApk]);

  // Keep focus predictable when closing phone details or resizing out of compact mode.
  useEffect(() => {
    if (wasNeedOpenRef.current && !needOpen) {
      if (compact && needBtnRef.current?.isConnected) {
        needBtnRef.current.focus();
      } else {
        const target = catalogRef.current?.querySelector<HTMLElement>('[role="radio"][data-state="checked"]')
          ?? searchRef.current;
        target?.focus();
      }
    }
    wasNeedOpenRef.current = needOpen;
  }, [needOpen, compact]);

  const clarity = design ? CLARITY[design.id] : undefined;
  const vitroClarity = design ? VITRO_CLARITY[design.id] : undefined;
  const credit = design ? creditLine(t, design) : undefined;
  const totalTime = data?.words?.time?.total;
  const timeSentence = totalTime ? t('picker.usually', { time: totalTime }) : '';

  const goContinue = () => {
    if (!frame) return;
    router.push(running && isUnder(running.href, frame) ? running.href : frame);
  };

  const onSearchKeyDown = (e: KeyboardEvent<HTMLInputElement>) => {
    if (e.key.toLowerCase() !== 'arrowdown') return;
    const target = catalogRef.current?.querySelector<HTMLElement>('[role="radio"][data-state="checked"]')
      ?? catalogRef.current?.querySelector<HTMLElement>('[role="radio"]:not([disabled])');
    if (target) {
      e.preventDefault();
      target.focus();
    }
  };

  const railSteps = [
    t('wizard.rail.panel'),
    t('wizard.rail.connect'),
    t('wizard.rail.install'),
    t('wizard.rail.setUp'),
    t('wizard.rail.done'),
  ];

  return (
    <div className={p.page}>
      <header className={p.top}>
        <div className={p.topBrand}>
          <Link className="brand" href="/" aria-label={t('shell.home')}>
            <Mark width={28} />
            <span className="wide">Glassworks <b>Kiln</b></span>
            <span className="narrow">Kiln</span>
          </Link>
        </div>

        <ol className={p.topRail} aria-hidden="true">
          {railSteps.map((step, i) => (
            <li key={step} aria-current={i === 0 ? 'step' : undefined}>{step}</li>
          ))}
        </ol>

        <span className={p.topEnd}>
          {chip && <span className={`chip ${chip.kind}`}><span className="dot" />{chip.text}</span>}
          <LanguagePicker />
        </span>
      </header>

      <main className={p.main}>
        {running && (
          <div className={p.banners}>
            <div className="running" role="status">
              <span>{t('picker.running.working', { name: running.name })}</span>
              <Link className="link" href={running.href}>{t('picker.running.return')}</Link>
            </div>
          </div>
        )}
        <LastRun />

        <section
          className={`${p.picker} ${needOpen ? p.needOpen : ''}`}
          aria-labelledby="pick"
        >
          <div className={p.head}>
            <h1 id="pick">{t('picker.choose')}</h1>
            <p className={p.lede}>{t('picker.lede')}</p>
          </div>

          <label className={p.find}>
            <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" aria-hidden="true">
              <circle cx="11" cy="11" r="7.5" />
              <path d="m20.5 20.5-4-4" />
            </svg>
            <input
              ref={searchRef}
              type="search"
              aria-label={t('picker.searchDevices')}
              value={query}
              onChange={(e) => { setQuery(e.target.value); }}
              onKeyDown={onSearchKeyDown}
              placeholder={t('picker.searchDevicesHint')}
              autoComplete="off"
            />
          </label>

          <div className={p.catalog} ref={catalogRef}>
            <RadioGroup.Root
              value={design?.id ?? ''}
              onValueChange={setPicked}
              aria-label={t('picker.ready')}
            >
              {rows.map((row) => (
                <div key={row.brand} className={p.brandRow} role="group" aria-label={row.brand}>
                  <span className={p.brandName} aria-hidden="true">{row.brand}</span>
                  <div className={p.models}>
                    {row.items.map((f) => (
                      <DevicePill
                        key={f.id}
                        f={f}
                        isGenericBase={f.kind === 'device' && !f.display}
                        onWarm={warmRender}
                      />
                    ))}
                  </div>
                </div>
              ))}
            </RadioGroup.Root>

            {visible.length === 0 && (
              <div className={p.empty}>
                <b>{t('picker.noMatch')}</b>
                <p>{t('picker.noMatchHint')}</p>
                <div className={p.emptyActions}>
                  {genericBase && (
                    <button
                      type="button"
                      className={p.emptyBtn}
                      onClick={() => {
                        setQuery('');
                        setPicked(genericBase.id);
                      }}
                    >
                      {t('picker.anyDevice')}
                    </button>
                  )}
                  <button type="button" className={p.emptyBtn} onClick={() => { setQuery(''); }}>
                    {t('picker.clearSearch')}
                  </button>
                </div>
              </div>
            )}

            {soonRows.length > 0 && (
              <>
                <h3 className={p.soonHead} id="soon">{t('picker.soon')}</h3>
                <RadioGroup.Root aria-labelledby="soon" disabled>
                  {soonRows.map((row) => (
                    <div key={row.brand} className={p.brandRow} role="group" aria-label={row.brand}>
                      <span className={p.brandName} aria-hidden="true">{row.brand}</span>
                      <div className={p.models}>
                        {row.items.map((f) => <DevicePill key={f.id} f={f} isGenericBase={false} onWarm={warmRender} />)}
                      </div>
                    </div>
                  ))}
                </RadioGroup.Root>
              </>
            )}
          </div>

          {showInlineApk && APP_INSTALLER?.onDevice && (
            <div
              ref={apkBarRef}
              className={p.apkBar}
              onFocusCapture={(e) => {
                const ctrl = detectApkControl(e.target);
                if (ctrl) lastApkControlRef.current = ctrl;
              }}
              onBlurCapture={(e) => {
                const next = e.relatedTarget as Node | null;
                if (next && !apkBarRef.current?.contains(next) && !apkPopRef.current?.contains(next)) {
                  lastApkControlRef.current = null;
                }
              }}
            >
              <ApkDownload
                lines={APP_INSTALLER.onDevice.lines}
                primary={false}
                detectHref={`${APP_INSTALLER.route}/${APP_INSTALLER.onDevice.route}`}
                buildIndex={apkBuild}
                onBuildChange={setApkBuild}
              />
            </div>
          )}

          <aside className={p.stageCol} aria-label={t('picker.selected')}>
            <DeviceMorphStage
              design={design}
              compact={compact}
              label={design ? t('picker.running', { name: design.name }) : undefined}
            />

            <div className={`${p.info} ${!design ? p.infoHidden : ''}`}>
              {design && (
                <>
                  <div className={p.infoCenter}>
                    <h2 className={p.infoTitle}>
                      {design.name}
                      {design.status !== 'stable' && <small className={p.stageTag}>{t(`frame.stage.${design.status}`)}</small>}
                    </h2>
                    {tell(design.id) && <p className={p.tell}>{tell(design.id)}</p>}
                    <button
                      ref={needBtnRef}
                      type="button"
                      className={`${p.quietLink} ${p.needToggle}`}
                      aria-expanded={needOpen}
                      onClick={() => { setShowNeed((v) => !v); }}
                    >
                      {needOpen ? t('picker.backToList') : t('picker.needs')}
                    </button>
                  </div>

                  <div className={p.detailsBody}>
                    <p className={p.summary}>{design.summary}</p>
                    {design.tested && <p className={p.metaNote}>{testedLine(t, design.tested)}</p>}
                    {design.legacy && <p className={p.metaNote}>{design.legacy}</p>}
                    {credit && <p className={p.metaNote}>{credit}</p>}
                    {compact && timeSentence && <p className={p.phoneTime}>{timeSentence}</p>}

                    {data?.picker && (
                      <div className={p.two} role="group" aria-labelledby="needs">
                        <div>
                          <h3 id="needs">{t('picker.needs')}</h3>
                          <ul>
                            <li>{t('picker.needs.browser')}</li>
                            {data.picker.needs.map((item) => <li key={item}>{item}</li>)}
                          </ul>
                        </div>
                        <div>
                          <h3>{t('image.wayBack')}</h3>
                          <p>{data.picker.wayBack}</p>
                        </div>
                      </div>
                    )}

                    {data?.onDevice && (
                      <div className={p.tabletLinkWrap}>
                        <Link className={`${p.quietLink} ${p.tabletLink}`} href={`${frame}/${data.onDevice.route}`}>
                          {t('picker.tablet')}
                        </Link>
                      </div>
                    )}

                    <div className={p.clarityRow}>
                      <ClarityBlock frameId={design.id} clarity={clarity} />
                      {vitroClarity?.state === 'graded' && (
                        <ClarityBlock frameId={design.id} clarity={vitroClarity} vitro />
                      )}
                    </div>
                  </div>
                </>
              )}
            </div>
          </aside>

          <div className={p.footBar}>
            <div className={p.footLeft}>
              {frame && (
                <>
                  <Link className={p.quietLink} href={`${frame}${ROUTES['set-up']}`}>
                    {t('picker.finishSetUp')}
                  </Link>
                  {undo && (
                    <Link className={p.quietLink} href={`${frame}${ROUTES.undo}`}>
                      {t('usb.find.undo')}
                    </Link>
                  )}
                </>
              )}
              {!showInlineApk && APP_INSTALLER?.onDevice && (
                <>
                  <button
                    ref={apkBtnRef}
                    type="button"
                    className={p.quietLink}
                    aria-expanded={apkOpen}
                    aria-controls={apkPopId}
                    onClick={() => { setApkOpen((v) => !v); }}
                  >
                    {t('apk.forAndroid')}
                  </button>
                  {apkOpen && (
                    <div
                      ref={apkPopRef}
                      id={apkPopId}
                      className={p.apkPopover}
                      role="region"
                      aria-label={t('apk.android')}
                      onFocusCapture={(e) => {
                        const ctrl = detectApkControl(e.target);
                        if (ctrl) lastApkControlRef.current = ctrl;
                      }}
                      onBlurCapture={(e) => {
                        const next = e.relatedTarget as Node | null;
                        if (next && !apkPopRef.current?.contains(next) && !apkBarRef.current?.contains(next)) {
                          lastApkControlRef.current = null;
                        }
                      }}
                    >
                      <ApkDownload
                        lines={APP_INSTALLER.onDevice.lines}
                        primary={false}
                        detectHref={`${APP_INSTALLER.route}/${APP_INSTALLER.onDevice.route}`}
                        buildIndex={apkBuild}
                        onBuildChange={setApkBuild}
                      />
                    </div>
                  )}
                </>
              )}
            </div>

            <div className={p.footRight}>
              {!compact && <span className={p.timeLine}>{timeSentence}</span>}
              <button
                type="button"
                className={`btn ember ${p.cta}`}
                disabled={!frame}
                onClick={goContinue}
              >
                {t('common.continue')}
              </button>
            </div>

            <div className={p.utilityFoot}>
              <ReportProblem where={() => kilnText('picker.choose')} browser={() => browserLine()} />
              <AdbKeyControl />
              <StatsChoice />
            </div>
          </div>
        </section>
      </main>
    </div>
  );
}
