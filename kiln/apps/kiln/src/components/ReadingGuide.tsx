'use client';
// Reading guide shown when a browser lacks the APIs a frame needs (WebUSB, or Web Serial for frames
// that declare it on the current route), or by default on phone-sized touch handhelds visiting
// computer-targeted panels (with a one-click "Plugged in over USB? Open the installer" override).
// Reuses each frame's real installer.json data, recovery diagrams, photos, and Kiln components —
// never a second copy of instructions, never fake buttons, never telemetry or install counts.
import type { DeviceFrame, KilnFrame, UsbFrame } from '@glassworks/kiln-core';
import * as Collapsible from '@radix-ui/react-collapsible';
import * as Dialog from '@radix-ui/react-dialog';
import Link from 'next/link';
import { flushSync } from 'react-dom';
import { Fragment, useEffect, useMemo, useRef, useState, type KeyboardEvent } from 'react';
import { withBase } from '../basePath';
import { lines, rich as frameRich } from '../device/rich';
import { totalTime as deviceTotalTime, word } from '../device/words';
import { UsbGuide, UsbSources } from '../device/UsbGuide';
import { useUsbSetupGuide } from '../device/UsbSetupGuide';
import { useUsbSteps } from '../device/usbMenu';
import { useInstaller } from '../i18n/frameNames';
import { cap, useText } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';
import { rich } from '../i18n/rich';
import { useSetupT } from '../i18n/setup';
import { standardData, type StandardFrame } from '../standard/frame';
import { undoCanSkipRemove, type RailStep } from '../wizard/state';
import { canProveOriginal } from '../wizard/truth';
import x from '../wizard/screens.module.css';
import { detectInstallSupport, frameNeedsSerial, type InstallSupport } from './browserSupport';
import { copy } from './copy';
import { BuiltOn, Credit, stepCredits } from './Credit';
import { DriverNote, Instructions, Note } from './Kit';
import { QrCode } from './QrCode';
import g from './ReadingGuide.module.css';
import { Shell } from './Shell';
import { DevicePreviewStage, PanelStage, RecoveryStage, StackStage, UplightStageFrame } from './UplightStage';

/**
 * On a phone or tablet, adapt frame prose written from a computer's point of view ("this computer")
 * into "a computer" / "the computer" in one place across all 9 languages, leaving quoted on-device UI strings intact.
 */
export function forReader(text: string, handheld: boolean): string {
  if (!handheld) return text;
  const parts = text.split(/(“[^”]*”|"[^"]*"|„[^“]*“|«[^»]*»)/g);
  return parts
    .map((part, i) => {
      if (i % 2 === 1) return part;
      return part
        // English
        .replace(/\b(on|to|into) this computer\b/gi, '$1 a computer')
        .replace(/\bfrom this computer\b/gi, 'from the computer')
        .replace(/\btrust this computer\b/gi, 'trust the computer')
        .replace(/\b(T)his computer\b/g, '$1he computer')
        .replace(/\bthis computer\b/gi, 'a computer')
        // German
        .replace(/\b(an|auf|mit|von) diesem Computer\b/g, '$1 einem Computer')
        .replace(/\b(an|auf|mit|von) diesen Computer\b/g, '$1 einen Computer')
        .replace(/\bdiesem Computer\b/g, 'einem Computer')
        .replace(/\bdiesen Computer\b/g, 'einen Computer')
        // Spanish
        .replace(/\beste ordenador\b/gi, 'un ordenador')
        .replace(/\besta computadora\b/gi, 'una computadora')
        // French
        .replace(/\bcet ordinateur\b/gi, 'un ordinateur')
        // Italian
        .replace(/\bquesto computer\b/gi, 'un computer')
        // Dutch
        .replace(/\bdeze computer\b/gi, 'een computer')
        // Polish
        .replace(/\bna tym komputerze\b/gi, 'na komputerze')
        .replace(/\bdo tego komputera\b/gi, 'do komputera')
        .replace(/\btego komputera\b/gi, 'komputera')
        // Portuguese
        .replace(/\b(neste|nesse) computador\b/gi, 'em um computador')
        .replace(/\b(deste|desse) computador\b/gi, 'do computador')
        .replace(/\b(este|esse) computador\b/gi, 'um computador')
        // Swedish
        .replace(/\bden här datorn\b/gi, 'en dator')
        .replace(/\bdenna dator\b/gi, 'en dator');
    })
    .join('');
}

/** Matches the exact single-column breakpoint (`860px`) of UplightShell.module.css and ReadingGuide.module.css. */
function useNarrowLayout(): boolean {
  const [narrow, setNarrow] = useState(false);
  useEffect(() => {
    if (typeof window.matchMedia !== 'function') return;
    const mq: {
      matches: boolean;
      addEventListener?: MediaQueryList['addEventListener'];
      removeEventListener?: MediaQueryList['removeEventListener'];
    } = window.matchMedia('(max-width: 860px)');
    const sync = () => { setNarrow(mq.matches); };
    sync();
    mq.addEventListener?.('change', sync);
    return () => { mq.removeEventListener?.('change', sync); };
  }, []);
  return narrow;
}

interface GuideClient {
  printing: boolean;
  secure: boolean;
  handheld: boolean;
  canShare: boolean;
  origin: string;
  url: string;
  displayUrl: string;
}

function useGuideClient(frameId: string, routePath?: string, given?: InstallSupport, routeKey?: string): GuideClient {
  // Tabs and closed disclosures omit their content from the DOM. Mount it before the browser takes its print snapshot.
  const [printing, setPrinting] = useState(false);
  useEffect(() => {
    const before = () => { flushSync(() => { setPrinting(true); }); };
    const after = () => { setPrinting(false); };
    window.addEventListener('beforeprint', before);
    window.addEventListener('afterprint', after);
    return () => {
      window.removeEventListener('beforeprint', before);
      window.removeEventListener('afterprint', after);
    };
  }, []);

  const [info, setInfo] = useState(() => ({
    secure: given?.secure ?? true,
    handheld: given?.handheld ?? false,
    canShare: given?.canShare ?? false,
    origin: 'https://kiln.glassworks.dev',
    url: 'https://kiln.glassworks.dev',
    displayUrl: 'kiln.glassworks.dev',
  }));

  useEffect(() => {
    const s = given ?? detectInstallSupport(frameId, routePath);
    const cleanPath = routePath ? withBase(routePath) : window.location.pathname;
    const params = new URLSearchParams(window.location.search);
    const kept = new URLSearchParams();
    if (params.get('mode') === 'app') kept.set('mode', 'app');
    const query = kept.size > 0 ? `?${kept.toString()}` : '';
    const origin = window.location.hostname === 'localhost' || window.location.hostname === '127.0.0.1'
      ? 'https://kiln.glassworks.dev'
      : window.location.origin;
    const url = `${origin}${cleanPath}${query}`;
    const displayUrl = `${new URL(origin).host}${cleanPath}${query}`;
    setInfo({ secure: s.secure, handheld: s.handheld, canShare: s.canShare, origin, url, displayUrl });
  }, [frameId, routePath, given, routeKey]);

  return { ...info, printing };
}

/** Tracks which section is in view and mirrors its `#guide-*` hash passively so a screen-sleep or reload keeps your place. */
function useActiveSection(ids: readonly string[], initialSection?: string) {
  const [active, setActive] = useState(() => (initialSection && ids.includes(initialSection) ? initialSection : ids.at(0) ?? ''));

  useEffect(() => {
    const hash = window.location.hash.replace(/^#/, '');
    const startId = hash && ids.includes(hash) ? hash : initialSection && ids.includes(initialSection) ? initialSection : undefined;
    if (startId) {
      setActive(startId);
      const target = document.getElementById(startId);
      if (target && typeof target.scrollIntoView === 'function') {
        target.scrollIntoView({ behavior: 'auto', block: 'start' });
      }
    } else if (ids[0]) {
      setActive(ids[0]);
    }
    if (typeof IntersectionObserver !== 'function') return;
    const nodes = ids.map((id) => document.getElementById(id)).filter((el): el is HTMLElement => Boolean(el));
    const first = nodes.at(0);
    if (!first) return;
    // A short chapter can fit entirely above a percentage-based top margin on
    // a tall screen. Track it from the same position scrollIntoView uses.
    const inset = getComputedStyle(first).scrollMarginTop || '0px';
    // On a tall screen the last chapter can reach the bottom of the page
    // without ever reaching the top of the viewport.
    const last = nodes.at(-1)?.id;
    const visible = new Map<string, number>();
    const observer = new IntersectionObserver(
      (entries) => {
        // A jump can bring two sections into view together. Prefer the chosen
        // one on arrival, but let the guide follow a reader scrolling away.
        const requested = window.location.hash.slice(1);
        const picked = entries.some(entry => entry.target.id === requested && entry.isIntersecting
          && (!visible.has(requested) || entry.intersectionRatio === 1));
        for (const entry of entries) {
          if (entry.isIntersecting) visible.set(entry.target.id, entry.intersectionRatio);
          else visible.delete(entry.target.id);
        }
        const atEnd = last && visible.get(last) === 1;
        const top = picked ? requested : atEnd ? last : ids.find(id => visible.has(id));
        if (top) {
          setActive(top);
          if (window.location.hash !== `#${top}`) {
            window.history.replaceState(null, '', `${window.location.pathname}${window.location.search}#${top}`);
          }
        }
      },
      { rootMargin: `-${inset} 0px 0px 0px`, threshold: [0, 1] },
    );
    for (const el of nodes) observer.observe(el);
    return () => { observer.disconnect(); };
  }, [ids, initialSection]);

  const jump = (id: string) => {
    setActive(id);
    const el = document.getElementById(id);
    const reduced = typeof window.matchMedia === 'function' && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    if (el && typeof el.scrollIntoView === 'function') {
      el.scrollIntoView({ behavior: reduced ? 'auto' : 'smooth', block: 'start' });
    }
    const heading = document.getElementById(`${id}-h`);
    if (heading && typeof heading.focus === 'function') {
      heading.focus({ preventScroll: true });
    }
    window.history.replaceState(null, '', `${window.location.pathname}${window.location.search}#${id}`);
  };

  return { active, jump };
}

/** ArrowLeft/ArrowRight/Home/End keyboard navigation for a `role="tablist"` view switcher. */
function onTabListKeyDown<T extends string>(
  e: KeyboardEvent<HTMLButtonElement>,
  ids: readonly T[],
  current: T,
  select: (next: T) => void,
  tabPrefix: string,
) {
  const idx = ids.indexOf(current);
  if (idx < 0) return;
  const key = e.key.toLowerCase();
  let nextIdx: number | undefined;
  if (key === 'arrowright' || key === 'arrowdown') nextIdx = (idx + 1) % ids.length;
  else if (key === 'arrowleft' || key === 'arrowup') nextIdx = (idx - 1 + ids.length) % ids.length;
  else if (key === 'home') nextIdx = 0;
  else if (key === 'end') nextIdx = ids.length - 1;
  if (nextIdx === undefined) return;
  e.preventDefault();
  const nextId = ids.at(nextIdx);
  if (nextId === undefined) return;
  select(nextId);
  document.getElementById(`${tabPrefix}-tab-${nextId}`)?.focus();
}

/** Flat, clearly non-interactive schematic of Chrome's chooser; hidden from screen readers with one plain sentence. */
function ChromePromptPicture({ listed, sentence }: { listed: string; sentence: string }) {
  const t = useKilnT();
  const st = useSetupT();
  return (
    <div className={g.promptWrap}>
      <span className={g.promptCaption} aria-hidden="true">{t('guide.prompt.caption')}</span>
      <div className={g.promptFig} aria-hidden="true">
        <span className={g.promptTitle}>{st('kit.ask.mock.title')}</span>
        <span className={g.promptRow}>
          <span className={g.promptDot} />
          <span>{listed}</span>
          <span className={g.promptPick}>{st('kit.ask.mock.pick')}</span>
        </span>
        <span className={g.promptFooter}>
          <span>{st('kit.ask.mock.cancel')}</span>
          <span>{st('kit.ask.mock.connect')}</span>
        </span>
      </div>
      <p className={g.promptSentence}>{sentence}</p>
    </div>
  );
}

function GuideHandoff({
  eyebrow,
  body,
  sub,
  compact = false,
  showQr = true,
  onOpenInstaller,
  info,
}: {
  eyebrow: string;
  body: string;
  sub?: string;
  compact?: boolean;
  showQr?: boolean;
  onOpenInstaller?: () => void;
  info: GuideClient;
}) {
  const t = useKilnT();
  const [copied, setCopied] = useState(false);
  const [qrOpen, setQrOpen] = useState(false);
  const timerRef = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  useEffect(() => () => { if (timerRef.current !== undefined) clearTimeout(timerRef.current); }, []);

  const onCopy = async () => {
    if (await copy(info.url)) {
      setCopied(true);
      if (timerRef.current !== undefined) clearTimeout(timerRef.current);
      timerRef.current = setTimeout(() => { setCopied(false); }, 2200);
    }
  };

  const onShare = async () => {
    if (typeof navigator !== 'undefined' && typeof navigator.share === 'function') {
      try {
        await navigator.share({ title: document.title, url: info.url });
        return;
      } catch (err) {
        const name = err && typeof err === 'object' && 'name' in err ? String((err as { name?: unknown }).name ?? '') : '';
        if (name.toLowerCase() === 'aborterror') return;
      }
    }
    await onCopy();
  };

  return (
    <div className={`${g.handoff}${compact ? ` ${g.handoffCompact}` : ''}`} role="note" data-handoff={compact ? 'usb' : 'top'}>
      <div className={g.handoffGrid}>
        <div className={g.handoffBody}>
          <span className={g.eyebrow}>
            <i className={g.dot} aria-hidden="true" />
            {eyebrow}
          </span>
          <p>{body}</p>
          {sub && <span className={g.handoffSub}>{sub}</span>}
          <div className={g.handoffActions}>
            {info.handheld && info.canShare && (
              <button type="button" className={`btn ghost ${g.handoffBtn}`} onClick={() => { void onShare(); }}>
                {t('guide.action.share')}
              </button>
            )}
            <button type="button" className={`btn ghost ${g.handoffBtn}`} onClick={() => { void onCopy(); }}>
              {copied ? t('landing.android.linkCopied') : t('guide.action.copy')}
            </button>
            {(!info.handheld || info.printing) && <code className={g.urlPill}>{info.displayUrl}</code>}
          </div>
          {info.handheld && !info.printing && showQr && !compact && (
            <Collapsible.Root open={qrOpen} onOpenChange={setQrOpen}>
              <Collapsible.Trigger className={g.qrToggle}>
                {qrOpen ? t('guide.action.hideQr') : t('guide.action.showQr')}
              </Collapsible.Trigger>
              <Collapsible.Content>
                <div className={g.qrBox}>
                  <QrCode value={info.url} size={152} label={t('guide.qr.label', { url: info.displayUrl })} />
                  <span className={g.qrCaption}>{t('guide.qr.caption')}</span>
                </div>
              </Collapsible.Content>
            </Collapsible.Root>
          )}
          {onOpenInstaller && !compact && (
            <button type="button" className={g.qrToggle} onClick={onOpenInstaller}>
              {t('guide.action.openInstaller')}
            </button>
          )}
        </div>
        {info.printing && showQr && !compact && (
          <QrCode value={info.url} label={t('guide.qr.label', { url: info.displayUrl })} />
        )}
      </div>
    </div>
  );
}

function setupStepCopy(t: ReturnType<typeof useKilnT>, st: ReturnType<typeof useSetupT>, stepId: string): { title: string; body: string } | undefined {
  switch (stepId) {
    case 'wifi': return { title: t('wizard.rail.sub.wifi'), body: t('guide.setup.wifi') };
    case 'home-assistant': return { title: t('wizard.rail.sub.home-assistant'), body: t('guide.setup.ha') };
    case 'shards': return { title: t('wizard.rail.sub.shards'), body: t('shards.lede') };
    case 'panes': return { title: t('wizard.rail.sub.panes'), body: st('panes.lede') };
    case 'radio': return { title: t('wizard.rail.sub.radio'), body: st('radio.lede') };
    default: return undefined;
  }
}

function SetupCards({ steps }: { steps: readonly string[] }) {
  const t = useKilnT();
  const st = useSetupT();
  return (
    <div className={g.plainCards}>
      {steps.map((stepId) => {
        const detail = setupStepCopy(t, st, stepId);
        if (!detail) return null;
        return (
          <div key={stepId} className={g.plainCard}>
            <b>{detail.title}</b>
            <span>{detail.body}</span>
          </div>
        );
      })}
    </div>
  );
}

function PhotoDialog({ frame }: { frame: KilnFrame }) {
  const t = useKilnT();
  const uart = frame.recovery.uart;
  const pads = !!frame.recovery.button?.bridge;
  return (
    <Dialog.Root>
      <Dialog.Trigger className={`btn ghost ${x.quietPhoto}`}>{t('connect.photo')}</Dialog.Trigger>
      <Dialog.Portal>
        <Dialog.Overlay className="overlay" />
        <Dialog.Content className="sheet" style={{ width: 'min(640px, calc(100vw - 32px))' }}>
          <Dialog.Title asChild>
            <h3>{uart ? t('connect.photo.uart', { label: uart.label }) : pads ? t('connect.photo.pads') : t('connect.photo.title')}</h3>
          </Dialog.Title>
          <img className="photo" src={frame.photo.src} width={frame.photo.width} height={frame.photo.height} alt={frame.photoAlt} />
          <Dialog.Description>
            {uart
              ? uart.what
              : pads
                ? t('connect.photo.padsLook')
                : frame.recovery.cover
                  ? t('connect.photo.lookCover', { what: frame.recovery.button?.what ?? '' })
                  : t('connect.photo.look', { what: frame.recovery.button?.what ?? '' })}
          </Dialog.Description>
          <Dialog.Close className="btn ghost">{t('common.close')}</Dialog.Close>
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}

/** Reading guide for any shared-wizard frame — Install or Undo. */
export function WizardReadingGuide({
  frame,
  base,
  undo = false,
  pathname,
  support,
  initialSection,
  onOpenInstaller,
}: {
  frame: KilnFrame;
  base: string;
  undo?: boolean;
  pathname?: string;
  support?: InstallSupport;
  initialSection?: string;
  onOpenInstaller?: () => void;
}) {
  const t = useKilnT();
  const tx = useText();
  const narrow = useNarrowLayout();
  const info = useGuideClient(frame.id, pathname, support, undo ? 'undo' : 'install');
  const inst = useInstaller(frame.id);
  const methods = frame.recoveryMethods;
  const [methodId, setMethodId] = useState(() => methods?.[0]?.id ?? '');
  const method = methods?.find((m) => m.id === methodId) ?? methods?.[0];
  const showRecoveryDiagram = method ? !!method.showRecovery : true;
  const the = frame.the ?? `the ${frame.short}`;
  // Whether this frame's own recovery step uses Web Serial (independent of whether the reader arrived via /set-up).
  const isSerial = frameNeedsSerial(frame.id);
  const [helpOpen, setHelpOpen] = useState(false);
  const [cliOpen, setCliOpen] = useState(false);
  const [manualOpen, setManualOpen] = useState(false);
  const std = useMemo(() => standardData(frame.id), [frame.id]);

  // When Undo erases app storage directly (BackupPlan.erasesStorage), the Remove Glassworks step is omitted automatically.
  const skipsRemove = Boolean(frame.recipe.backup.erasesStorage);
  const autoRecoveryOnUndo = Boolean(undo && frame.rebootsToRecoveryOnRemoval && !skipsRemove);
  const proveOrig = canProveOriginal(frame);
  const backupLabel = proveOrig ? t('stage.yourOriginal') : t('stage.yourBackup');
  const undoDepths = frame.wayBack?.depths ?? ['keep'];
  const wipes = undoDepths.includes('factory') && Boolean(frame.wayBack?.wipe);
  const canSkipRemove = undoCanSkipRemove({ depth: undoDepths[0] }, frame) || wipes;

  const sectionIds = useMemo(
    () => (undo
      ? (skipsRemove
        ? ['guide-backup', 'guide-recovery', 'guide-restore'] as const
        : ['guide-backup', 'guide-remove', 'guide-recovery', 'guide-restore'] as const)
      : ['guide-prepare', 'guide-connect', 'guide-install', 'guide-setup', 'guide-undo'] as const),
    [undo, skipsRemove],
  );
  const { active, jump } = useActiveSection(sectionIds, initialSection);

  useEffect(() => {
    document.title = undo
      ? t('guide.title.docUndo', { name: frame.name })
      : t('guide.title.docInstall', { name: frame.name });
  }, [frame.name, undo, t]);

  const installLede = frame.recipe.fel.checkpoint
    ? t('connect.install.checkpoint')
    : frame.recipe.fel.writes
      ? t('connect.install.loader')
      : !proveOrig
        ? t('connect.install.neutral')
        : t('connect.install');

  const firingLede = frame.recipe.fel.checkpoint
    ? t('firing.note.checkpoint')
    : frame.recipe.fel.writes
      ? t('firing.note.loader')
      : t('firing.note.backup', { short: frame.short });

  const browserRequirement = info.secure
    ? forReader(undo ? t('guide.banner.undoComputer', { the }) : t('guide.banner.bodyComputer', { the }), info.handheld)
    : t('browser.https.body');

  const railSteps: RailStep[] = undo
    ? [
        { name: t('wizard.rail.panel'), mark: 'todo', go: { href: '/' } },
        { name: t('wizard.rail.backup'), mark: active === 'guide-backup' ? 'now' : 'todo', go: { run: () => { jump('guide-backup'); } } },
        ...(skipsRemove ? [] : [{ name: t('wizard.rail.removeGlassworks'), mark: (active === 'guide-remove' ? 'now' : 'todo') as RailStep['mark'], go: { run: () => { jump('guide-remove'); } } }]),
        { name: t('wizard.rail.recovery'), mark: active === 'guide-recovery' ? 'now' : 'todo', go: { run: () => { jump('guide-recovery'); } } },
        { name: t('wizard.rail.restore'), mark: active === 'guide-restore' ? 'now' : 'todo', go: { run: () => { jump('guide-restore'); } } },
      ]
    : [
        { name: t('wizard.rail.panel'), mark: 'todo', go: { href: '/' } },
        { name: t('guide.rail.prepare'), mark: active === 'guide-prepare' ? 'now' : 'todo', go: { run: () => { jump('guide-prepare'); } } },
        { name: t('wizard.rail.connect'), mark: active === 'guide-connect' ? 'now' : 'todo', go: { run: () => { jump('guide-connect'); } } },
        { name: t('wizard.rail.install'), mark: active === 'guide-install' ? 'now' : 'todo', go: { run: () => { jump('guide-install'); } } },
        { name: t('wizard.rail.setUp'), mark: active === 'guide-setup' ? 'now' : 'todo', go: { run: () => { jump('guide-setup'); } } },
        { name: t('image.wayBack'), mark: active === 'guide-undo' ? 'now' : 'todo', go: { run: () => { jump('guide-undo'); } } },
      ];

  // Sticky desktop right-hand stage tracks the reader's current section.
  // At <= 860px (CSS single-column mode), keep the top hero stage steady so RecoveryStage never renders twice.
  const showDesktopRecovery = !narrow && showRecoveryDiagram && (!autoRecoveryOnUndo || manualOpen);
  const desktopStage = narrow
    ? undo
      ? <StackStage lamp={{ height: 0.42 }} ember={[0, 0, 0]} coolTop aside="kept" asideLabel={backupLabel} />
      : <DevicePreviewStage frameId={frame.id} label={frame.name} />
    : undo
      ? active === 'guide-recovery'
        ? (showDesktopRecovery ? <RecoveryStage data={frame.recovery} pose="play" lamp={{ height: 0.56 }} /> : <DevicePreviewStage frameId={frame.id} label={frame.name} />)
        : active === 'guide-restore'
          ? <StackStage lamp={{ height: 0.68 }} ember={[0, 0, 0]} originalInStack={{ at: 'bottom', label: backupLabel }} />
          : <StackStage lamp={{ height: 0.42 }} ember={[0, 0, 0]} coolTop aside="kept" asideLabel={backupLabel} />
      : active === 'guide-connect'
        ? (showDesktopRecovery ? <RecoveryStage data={frame.recovery} pose="play" lamp={{ height: 0.56 }} /> : <DevicePreviewStage frameId={frame.id} label={frame.name} />)
        : active === 'guide-install'
          ? <StackStage lamp={{ height: 0.72 }} ember={[1, 1, 0]} aside="kept" asideLabel={backupLabel} />
          : active === 'guide-setup'
            ? <PanelStage frameId={frame.id} awake lamp={{ height: 1, cool: true }} />
            : active === 'guide-undo'
              ? <StackStage lamp={{ height: 0.58 }} ember={[0, 0, 0]} originalInStack={{ at: 'bottom', label: backupLabel }} />
              : <DevicePreviewStage frameId={frame.id} label={frame.name} />;

  const writesLoader = Boolean(frame.recipe.fel.writes);
  const installMilestones: { title: string; note?: string }[] = [
    {
      title: writesLoader ? t('wizard.firing.startTemporary') : t('wizard.firing.start'),
      note: t('guide.install.fastbootNote', { pick: frame.asks.fastboot.pick }),
    },
    {
      title: proveOrig ? t('wizard.firing.backUp') : t('wizard.firing.backUpNeutral'),
      note: t('guide.install.backupNote'),
    },
    {
      title: t('wizard.firing.write'),
    },
    {
      title: cap(t('wizard.firstStart', { the })),
      note: frame.time?.steps?.['first-boot']
        ? t('guide.install.firstBootTime', { time: frame.time.steps['first-boot'], pick: frame.asks.adb.pick })
        : t('guide.install.firstBoot', { pick: frame.asks.adb.pick }),
    },
  ];

  const recoveryStepsFor = (
    choice: typeof method,
    includeHandoff: boolean,
    includeNote: boolean,
    includePrompt: boolean,
    stepsOverride?: readonly string[],
  ) => {
    const recoveryNote = choice?.note ?? frame.recoveryNote;
    const recoverySteps = choice ? choice.steps : frame.recoverySteps;
    const kilnFrom = choice ? choice.kilnFromStep : frame.kilnFromStep;
    const adbLoader = !undo && choice?.action === 'adb-loader';
    const firstPick = adbLoader ? frame.asks.connect.pick : frame.felPick;
    const promptSentence = isSerial && !adbLoader
      ? t('guide.prompt.serialSentence', { listed: firstPick })
      : t('guide.prompt.sentence', { listed: firstPick });

    const activeSteps = stepsOverride ?? recoverySteps;
    const effectiveKilnFrom = stepsOverride ? undefined : kilnFrom;
    const preSteps = activeSteps
      ? (effectiveKilnFrom !== undefined ? activeSteps.slice(0, effectiveKilnFrom) : activeSteps)
      : [];
    const postSteps = activeSteps && effectiveKilnFrom !== undefined
      ? activeSteps.slice(effectiveKilnFrom)
      : [];

    return (
      <>
        {includeNote && recoveryNote && (
          <Note tone="info" title={forReader(recoveryNote.title, info.handheld)}>
            {forReader(recoveryNote.body, info.handheld)}
            {recoveryNote.link && <>{' '}<a className="link" href={recoveryNote.link.href} target="_blank" rel="noopener">{recoveryNote.link.text}</a></>}
          </Note>
        )}

        {(!choice || choice.showRecovery) && (
          <div className={g.phoneStage}>
            <RecoveryStage data={frame.recovery} pose={info.printing ? 'waiting' : 'play'} lamp={{ height: 0.56 }} />
          </div>
        )}

        {preSteps.length > 0 && (
          <div className={x.ticksWrap} data-steps="pre-usb">
            <Instructions key={`${frame.id}:${choice?.id ?? ''}:pre`} start={1} steps={preSteps.map((step) => frameRich(forReader(step, info.handheld)))} label={t('connect.steps')} />
          </div>
        )}

        <div className={g.photoRow}>
          <PhotoDialog frame={frame} />
        </div>

        {includePrompt && <ChromePromptPicture listed={firstPick} sentence={promptSentence} />}

        {includeHandoff && (
          <GuideHandoff
            compact
            showQr={false}
            eyebrow={t('guide.usbStart.eyebrow')}
            body={forReader(t('guide.usbStart.bodyComputer', { pick: firstPick }), info.handheld)}
            info={info}
          />
        )}

        {postSteps.length > 0 && (
          <div className={g.afterHandoff} data-steps="in-kiln">
            <span className={g.afterHandoffTitle}>{t('guide.usbStart.thenTitle')}</span>
            <div className={x.ticksWrap}>
              <Instructions
                key={`${frame.id}:${choice?.id ?? ''}:post`}
                start={preSteps.length + 1}
                steps={postSteps.map((step) => frameRich(forReader(step, info.handheld)))}
                label={t('guide.usbStart.thenTitle')}
              />
            </div>
          </div>
        )}
      </>
    );
  };

  const renderManualRecovery = (includeHandoff: boolean, includeNote: boolean, includePrompt: boolean, stepsOverride?: readonly string[]) => {
    const stepsFor = (choice: typeof method) => recoveryStepsFor(choice, includeHandoff, includeNote, includePrompt, stepsOverride);
    if (!methods || methods.length < 2) return stepsFor(method);
    const methodIds = methods.map(m => m.id);
    return (
      <>
        {!info.printing && (
          <div className={g.switcher}>
            <span className={g.switcherLabel}>{t('guide.switcher.method')}</span>
            <div className={g.tabs} role="tablist" aria-label={t('guide.switcher.methodLabel')}>
              {methods.map((m) => (
                <button
                  key={m.id}
                  id={`method-tab-${m.id}`}
                  type="button"
                  role="tab"
                  className={g.tab}
                  aria-selected={m.id === method?.id}
                  aria-controls={`method-panel-${m.id}`}
                  tabIndex={m.id === method?.id ? 0 : -1}
                  onClick={() => { setMethodId(m.id); }}
                  onKeyDown={(e) => {
                    const currentId = method?.id ?? methodIds.at(0);
                    if (currentId !== undefined) onTabListKeyDown(e, methodIds, currentId, setMethodId, 'method');
                  }}
                >
                  {m.title}
                </button>
              ))}
            </div>
            {method?.detail && <span className={g.methodDetail}>{method.detail}</span>}
          </div>
        )}
        {methods.filter(m => info.printing || m.id === method?.id).map(m => (
          <div key={m.id} id={`method-panel-${m.id}`} role="tabpanel" aria-labelledby={`method-tab-${m.id}`} className={g.disclosureBody}>
            {info.printing && <h3 id={`method-tab-${m.id}`}>{m.title}</h3>}
            {info.printing && m.detail && <p className={g.methodDetail}>{m.detail}</p>}
            {stepsFor(m)}
          </div>
        ))}
      </>
    );
  };

  const noteForStep2 = Boolean(frame.recoveryNote && (frame.recoveryNote.scope === 'power' || frame.recoveryNote.scope === 'cable'));

  const renderRecoverySection = (sectionId: string, heading: string, lede?: string) => {
    const handoffInRecovery = !undo || skipsRemove;
    const noteAlreadyShownInRemove = undo && !skipsRemove && noteForStep2;
    const alreadyOpenOnUndo = Boolean(undo && !skipsRemove && !autoRecoveryOnUndo && frame.usbAccessSteps && !methods?.length);
    const trimmedUndoSteps = alreadyOpenOnUndo && frame.recoverySteps
      ? [
          ...(frame.usbConnectStep ? [t('guide.undo.unplugUsb')] : []),
          ...frame.recoverySteps.slice(frame.usbAccessSteps),
        ]
      : undefined;
    return (
      <section id={sectionId} className={g.section} aria-labelledby={`${sectionId}-h`}>
        <div className={g.sectionHead}>
          <h2 id={`${sectionId}-h`} tabIndex={-1}>{heading}</h2>
          {lede && <p>{lede}</p>}
        </div>

        {autoRecoveryOnUndo ? (
          <>
            <Note tone="info" title={cap(t('connect.undo.inRecovery', { the }))}>
              {t('guide.undo.autoRecoveryBody', { app: frame.app, the })}
            </Note>
            <ChromePromptPicture listed={frame.felPick} sentence={t('guide.prompt.sentence', { listed: frame.felPick })} />
            {handoffInRecovery && (
              <GuideHandoff
                compact
                showQr={false}
                eyebrow={t('guide.usbStart.eyebrow')}
                body={forReader(t('guide.usbStart.bodyComputer', { pick: frame.felPick }), info.handheld)}
                info={info}
              />
            )}
            <Collapsible.Root open={info.printing || manualOpen} onOpenChange={setManualOpen} className={g.disclosure}>
              <Collapsible.Trigger className={g.quietLink}>
                {t('connect.manualFallback.toggle')}
              </Collapsible.Trigger>
              <Collapsible.Content className={g.disclosureBody}>
                {renderManualRecovery(false, !noteAlreadyShownInRemove, false)}
              </Collapsible.Content>
            </Collapsible.Root>
          </>
        ) : (
          <>
            {alreadyOpenOnUndo && <p className="small">{t('guide.undo.skippedStep2')}</p>}
            {renderManualRecovery(handoffInRecovery, !noteAlreadyShownInRemove, true, trimmedUndoSteps)}
          </>
        )}

      {(frame.recoveryHelp || frame.drivers) && (
        <Collapsible.Root open={info.printing || helpOpen} onOpenChange={setHelpOpen} className={g.disclosure}>
          <Collapsible.Trigger className={g.quietLink}>
            {helpOpen && !info.printing ? t('guide.drivers.hide') : t('guide.drivers.show')}
          </Collapsible.Trigger>
          <Collapsible.Content className={g.disclosureBody}>
            {frame.recoveryHelp && (
              <Note tone="info" title={forReader(frame.recoveryHelp.title, info.handheld)}>
                {forReader(frame.recoveryHelp.body, info.handheld)}
              </Note>
            )}
            {frame.drivers?.win && <DriverNote os="win" line={forReader(frame.drivers.win, info.handheld)} guide={frame.help.drivers} />}
            {frame.drivers?.linux && <DriverNote os="linux" line={forReader(frame.drivers.linux, info.handheld)} guide={frame.help.drivers} />}
          </Collapsible.Content>
        </Collapsible.Root>
      )}
      </section>
    );
  };

  const undoStepNumbers = skipsRemove
    ? { backup: 1, recovery: 2, restore: 3 }
    : { backup: 1, remove: 2, recovery: 3, restore: 4 };

  const skipConsequence = wipes
    ? t('undo.remove.skipWipes', { the, app: frame.app })
    : frame.launcherOffIfSkipped
      ? t('undo.remove.skipLauncher', { maker: frame.launcherOffIfSkipped, app: frame.app })
      : t('undo.remove.skip', { the, app: frame.app });

  const primaryUndoDetail = frame.undo[undoDepths.at(0) ?? 'keep'].detail;

  return (
    <Shell
      readOnly
      steps={railSteps}
      level={0}
      stage={desktopStage}
      howto={!undo && active === 'guide-connect' && showDesktopRecovery}
    >
      <article className={g.guide}>
        <header className={g.head}>
          <span className={g.eyebrow}>
            <i className={g.dot} aria-hidden="true" />
            {undo ? t('guide.eyebrow.undo', { name: frame.name }) : t('guide.eyebrow.install', { name: frame.name })}
          </span>
          <h1>{undo ? (proveOrig ? t('undo.title') : t('undo.title.neutral')) : t('guide.title.install', { name: frame.name })}</h1>
          <p className={g.lede}>
            {undo ? primaryUndoDetail : installLede}
          </p>
          {!undo && frame.time?.total && (
            <div className={g.metaRow}>
              <span>{t('picker.usually', { time: frame.time.total })}</span>
            </div>
          )}
        </header>

        <GuideHandoff
          eyebrow={info.secure ? (undo ? t('guide.banner.undoEyebrow') : t('guide.banner.eyebrow')) : t('browser.https.title')}
          body={browserRequirement}
          sub={info.handheld ? t('guide.banner.keepPlace', { the }) : undefined}
          onOpenInstaller={onOpenInstaller}
          info={info}
        />

        {undo ? (
          <>
            <section id="guide-backup" className={`${g.section} ${g.sectionFirst}`} aria-labelledby="guide-backup-h">
              <div className={g.sectionHead}>
                <h2 id="guide-backup-h" tabIndex={-1}>{`${undoStepNumbers.backup}. ${t('wizard.rail.backup')}`}</h2>
                <p>{t('guide.undo.backupBody')}</p>
              </div>
              <div className={g.plainCards}>
                {undoDepths.includes('keep') && (
                  <div className={g.plainCard}>
                    <b>{frame.undo.keep.title}</b>
                    <span>{frame.undo.keep.detail}</span>
                  </div>
                )}
                {undoDepths.includes('factory') && (
                  <div className={g.plainCard}>
                    <b>{frame.undo.factory.title}</b>
                    <span>{frame.undo.factory.detail}</span>
                  </div>
                )}
              </div>
              {skipsRemove && (
                <p className="small">{forReader(t('undo.copy.ahead'), info.handheld)}</p>
              )}
            </section>

            {!skipsRemove && (
              <section id="guide-remove" className={g.section} aria-labelledby="guide-remove-h">
                <div className={g.sectionHead}>
                  <h2 id="guide-remove-h" tabIndex={-1}>{`${undoStepNumbers.remove}. ${t('undo.remove.title', { app: frame.app })}`}</h2>
                  <p>{forReader(frame.undo.giveBack.lede, info.handheld)}</p>
                </div>
                {noteForStep2 && frame.recoveryNote && (
                  <Note tone="info" title={forReader(frame.recoveryNote.title, info.handheld)}>
                    {forReader(frame.recoveryNote.body, info.handheld)}
                    {frame.recoveryNote.link && <>{' '}<a className="link" href={frame.recoveryNote.link.href} target="_blank" rel="noopener">{frame.recoveryNote.link.text}</a></>}
                  </Note>
                )}
                {frame.usbAccessSteps && frame.recoverySteps && (
                  <>
                    <div className={x.ticksWrap} data-steps="pre-usb">
                      <Instructions
                        key={`${frame.id}:usb-access`}
                        start={1}
                        steps={[
                          ...frame.recoverySteps.slice(0, frame.usbAccessSteps),
                          ...(frame.usbConnectStep ? [frame.usbConnectStep] : []),
                        ].map((step) => frameRich(forReader(step, info.handheld)))}
                        label={t('connect.steps')}
                      />
                    </div>
                    <div className={g.photoRow}>
                      <PhotoDialog frame={frame} />
                    </div>
                  </>
                )}
                <ChromePromptPicture
                  listed={frame.asks.connect.pick}
                  sentence={t('guide.prompt.sentence', { listed: frame.asks.connect.pick })}
                />
                <GuideHandoff
                  compact
                  showQr={false}
                  eyebrow={t('guide.usbStart.eyebrow')}
                  body={forReader(t('guide.usbStart.bodyComputer', { pick: frame.asks.connect.pick }), info.handheld)}
                  info={info}
                />
                {canSkipRemove && (
                  <Note tone="info" title={t('undo.remove.skipButton')}>
                    {wipes && undoDepths.includes('keep') && (
                      <>{t('guide.undo.skipFactoryOnly', { factory: frame.undo.factory.title, keep: frame.undo.keep.title })}{' '}</>
                    )}
                    {skipConsequence}
                    {frame.restoresControllerFirmwareOnRemoval && <>{' '}{frame.undo.controllerSkipped?.next ?? t('undo.done.radioNext')}</>}
                  </Note>
                )}
              </section>
            )}

            {renderRecoverySection(
              'guide-recovery',
              `${undoStepNumbers.recovery}. ${t('wizard.rail.recovery')}`,
              proveOrig ? t('connect.undo.keep') : undefined,
            )}

            <section id="guide-restore" className={g.section} aria-labelledby="guide-restore-h">
              <div className={g.sectionHead}>
                <h2 id="guide-restore-h" tabIndex={-1}>{`${undoStepNumbers.restore}. ${t('wizard.rail.restore')}`}</h2>
                <p>{t('firing.note.undo')}</p>
              </div>
              {skipsRemove && frame.asks.fastboot.body && (
                <p className="small">{forReader(frame.asks.fastboot.body, info.handheld)}</p>
              )}
              {undoDepths.length > 1 ? (
                <div className={g.plainCards}>
                  {undoDepths.map((depth) => (
                    <div key={depth} className={g.plainCard}>
                      <b>{frame.undo[depth].title}</b>
                      <span>{frame.undo[depth].restored}</span>
                    </div>
                  ))}
                </div>
              ) : (
                <p className="small">{frame.undo[undoDepths.at(0) ?? 'keep'].restored}</p>
              )}
              {frame.help.undoCli ? (
                <Collapsible.Root open={info.printing || cliOpen} onOpenChange={setCliOpen} className={g.disclosure}>
                  <Collapsible.Trigger className={g.quietLink}>{t('undo.cli.toggle')}</Collapsible.Trigger>
                  <Collapsible.Content className={g.cliBox}>
                    <p>{rich(t, 'undo.cli', { cli: <code>{frame.help.undoCli}</code> })}</p>
                    {frame.help.undo && (
                      <p style={{ marginTop: 8 }}>
                        <a className="link" href={frame.help.undo} target="_blank" rel="noopener">{t('undo.check.guide')} ↗</a>
                      </p>
                    )}
                  </Collapsible.Content>
                </Collapsible.Root>
              ) : frame.help.undo ? (
                <p className="small">
                  <a className="link" href={frame.help.undo} target="_blank" rel="noopener">{t('undo.check.guide')} ↗</a>
                </p>
              ) : null}
            </section>
          </>
        ) : (
          <>
            <section id="guide-prepare" className={`${g.section} ${g.sectionFirst}`} aria-labelledby="guide-prepare-h">
              <div className={g.sectionHead}>
                <h2 id="guide-prepare-h" tabIndex={-1}>{t('picker.needs')}</h2>
              </div>
              <ul className={g.needsList}>
                <li>{forReader(t('picker.needs.browser'), info.handheld)}</li>
                {(inst?.picker?.needs ?? []).map((item) => (
                  <li key={item}>{forReader(item, info.handheld)}</li>
                ))}
              </ul>
            </section>

            {renderRecoverySection('guide-connect', t('connect.title'), installLede)}

            <section id="guide-install" className={g.section} aria-labelledby="guide-install-h">
              <div className={g.sectionHead}>
                <h2 id="guide-install-h" tabIndex={-1}>{t('guide.install.title')}</h2>
                <p>{firingLede}</p>
              </div>
              <ol className={g.milestones}>
                {installMilestones.map((m, idx) => (
                  <li key={m.title}>
                    <span className={g.mNum} aria-hidden="true">{idx + 1}</span>
                    <span>
                      <b>{m.title}</b>
                      {m.note && <span className={g.mNote}>{m.note}</span>}
                    </span>
                  </li>
                ))}
              </ol>
              <BuiltOn credits={stepCredits(frame.id, frame.credits)} />
            </section>

            <section id="guide-setup" className={g.section} aria-labelledby="guide-setup-h">
              <div className={g.sectionHead}>
                <h2 id="guide-setup-h" tabIndex={-1}>{t('wizard.rail.setUp')}</h2>
                <p>{t('guide.setup.lede')}</p>
              </div>
              <SetupCards steps={std.steps} />
            </section>

            <section id="guide-undo" className={g.section} aria-labelledby="guide-undo-h">
              <div className={g.sectionHead}>
                <h2 id="guide-undo-h" tabIndex={-1}>{t('image.wayBack')}</h2>
                <p>{inst?.picker?.wayBack ?? tx(frame.undo.keep.detail)}</p>
              </div>
              <div className={g.photoRow}>
                <Link className="btn ghost" href={`${base}/undo`}>{t('guide.undo.readGuide')}</Link>
                {frame.help.learn && (
                  <a className={g.quietLink} href={frame.help.learn} target="_blank" rel="noopener">
                    {t('guide.foot.readme')} ↗
                  </a>
                )}
              </div>
            </section>
          </>
        )}

        <footer className={g.guideFoot}>
          <Link className={g.quietLink} href="/">{t('guide.foot.allPanels')}</Link>
          {undo
            ? <Link className={g.quietLink} href={base}>{t('guide.install.link')}</Link>
            : <Link className={g.quietLink} href={`${base}/undo`}>{t('guide.undo.link')}</Link>}
        </footer>
      </article>
    </Shell>
  );
}

/** Reading guide for any fastboot/in-place DeviceFrame — Keep original system, Full image, and Undo. */
export function DeviceReadingGuide({
  frame,
  base,
  undo = false,
  appOnly = false,
  pathname,
  support,
  initialSection,
  onOpenInstaller,
}: {
  frame: DeviceFrame;
  base: string;
  undo?: boolean;
  appOnly?: boolean;
  pathname?: string;
  support?: InstallSupport;
  initialSection?: string;
  onOpenInstaller?: () => void;
}) {
  const t = useKilnT();
  const narrow = useNarrowLayout();
  const info = useGuideClient(frame.id, pathname, support, undo ? 'undo' : appOnly ? 'app' : 'install');
  const inst = useInstaller(frame.id);
  const [pathTab, setPathTab] = useState<'inPlace' | 'image'>('inPlace');
  const [helpOpen, setHelpOpen] = useState(false);
  const [manualOpen, setManualOpen] = useState(false);
  const std = useMemo(() => standardData(frame.id), [frame.id]);
  const w = frame.words;
  const inPlaceW = frame.imageFlow.inPlace?.words;
  const listed = frame.listed ?? frame.short;
  const fastbootSteps = useMemo(() => lines(w['fastboot.byHandSteps'] ?? ''), [w]);
  const secondFastbootSteps = useMemo(() => lines(inPlaceW?.['inPlace.fastboot.again'] ?? word(frame, 'inPlace.fastboot.again') ?? ''), [inPlaceW, frame]);
  const sectionIds = useMemo(
    () => (undo
      ? ['guide-restore-point', 'guide-fastboot', 'guide-restore'] as const
      : appOnly
        ? ['guide-prepare', 'guide-connect', 'guide-install', 'guide-setup', 'guide-undo'] as const
        : ['guide-prepare', 'guide-fastboot', 'guide-install', 'guide-setup', 'guide-undo'] as const),
    [undo, appOnly],
  );
  const { active, jump } = useActiveSection(sectionIds, initialSection);

  useEffect(() => {
    document.title = undo
      ? t('guide.title.docUndo', { name: frame.name })
      : t('guide.title.docInstall', { name: frame.name });
  }, [frame.name, undo, t]);

  const browserRequirement = info.secure
    ? forReader(undo ? t('guide.banner.undoComputer', { the: frame.the }) : t('guide.banner.bodyComputer', { the: frame.the }), info.handheld)
    : t('browser.https.body');

  const railSteps: RailStep[] = undo
    ? [
        { name: t('wizard.rail.panel'), mark: 'todo', go: { href: '/' } },
        { name: t('image.rail.restorePoint'), mark: active === 'guide-restore-point' ? 'now' : 'todo', go: { run: () => { jump('guide-restore-point'); } } },
        { name: t('image.rail.fastboot'), mark: active === 'guide-fastboot' ? 'now' : 'todo', go: { run: () => { jump('guide-fastboot'); } } },
        { name: t('wizard.rail.restore'), mark: active === 'guide-restore' ? 'now' : 'todo', go: { run: () => { jump('guide-restore'); } } },
      ]
    : appOnly
      ? [
          { name: t('wizard.rail.panel'), mark: 'todo', go: { href: '/' } },
          { name: t('guide.rail.prepare'), mark: active === 'guide-prepare' ? 'now' : 'todo', go: { run: () => { jump('guide-prepare'); } } },
          { name: t('wizard.rail.connect'), mark: active === 'guide-connect' ? 'now' : 'todo', go: { run: () => { jump('guide-connect'); } } },
          { name: t('wizard.rail.install'), mark: active === 'guide-install' ? 'now' : 'todo', go: { run: () => { jump('guide-install'); } } },
          { name: t('wizard.rail.setUp'), mark: active === 'guide-setup' ? 'now' : 'todo', go: { run: () => { jump('guide-setup'); } } },
          { name: t('image.wayBack'), mark: active === 'guide-undo' ? 'now' : 'todo', go: { run: () => { jump('guide-undo'); } } },
        ]
      : [
          { name: t('wizard.rail.panel'), mark: 'todo', go: { href: '/' } },
          { name: t('guide.rail.prepare'), mark: active === 'guide-prepare' ? 'now' : 'todo', go: { run: () => { jump('guide-prepare'); } } },
          { name: t('image.rail.fastboot'), mark: active === 'guide-fastboot' ? 'now' : 'todo', go: { run: () => { jump('guide-fastboot'); } } },
          { name: t('wizard.rail.install'), mark: active === 'guide-install' ? 'now' : 'todo', go: { run: () => { jump('guide-install'); } } },
          { name: t('wizard.rail.setUp'), mark: active === 'guide-setup' ? 'now' : 'todo', go: { run: () => { jump('guide-setup'); } } },
          { name: t('image.wayBack'), mark: active === 'guide-undo' ? 'now' : 'todo', go: { run: () => { jump('guide-undo'); } } },
        ];

  const showDesktopRecovery = !narrow && !appOnly && Boolean(frame.recovery) && (!undo || manualOpen);
  const desktopStage = narrow
    ? undo
      ? <StackStage lamp={{ height: 0.42 }} ember={[0, 0, 0]} coolTop aside="kept" asideLabel={t('stage.yourOriginal')} />
      : <DevicePreviewStage frameId={frame.id} label={frame.name} />
    : undo
      ? active === 'guide-fastboot' && showDesktopRecovery && frame.recovery
        ? <RecoveryStage data={frame.recovery} pose="play" lamp={{ height: 0.56 }} />
        : active === 'guide-restore'
          ? <StackStage lamp={{ height: 0.68 }} ember={[0, 0, 0]} originalInStack={{ at: 'bottom', label: t('stage.yourOriginal') }} />
          : <StackStage lamp={{ height: 0.42 }} ember={[0, 0, 0]} coolTop aside="kept" asideLabel={t('stage.yourOriginal')} />
      : active === 'guide-fastboot' && showDesktopRecovery && frame.recovery
        ? <RecoveryStage data={frame.recovery} pose="play" lamp={{ height: 0.56 }} />
        : active === 'guide-install'
          ? <StackStage lamp={{ height: 0.72 }} ember={[1, 1, 0]} aside={pathTab === 'inPlace' ? 'kept' : 'none'} asideLabel={t('stage.yourOriginal')} />
          : active === 'guide-setup'
            ? <PanelStage frameId={frame.id} awake lamp={{ height: 1, cool: true }} />
            : active === 'guide-undo'
              ? <StackStage lamp={{ height: 0.58 }} ember={[0, 0, 0]} originalInStack={{ at: 'bottom', label: t('stage.yourOriginal') }} />
              : <DevicePreviewStage frameId={frame.id} label={frame.name} />;

  const totalTime = pathTab === 'inPlace'
    ? deviceTotalTime(frame, 'glassworks-in-place')
    : deviceTotalTime(frame, 'glassworks');
  const inPlaceStageLede = inPlaceW?.['inPlace.stage.lede'] ?? word(frame, 'inPlace.stage.lede') ?? '';
  const inPlaceConfirmLede = inPlaceW?.['inPlace.confirm.lede'] ?? word(frame, 'inPlace.confirm.lede') ?? '';
  const inPlaceCoverNote = inPlaceW?.['inPlace.coverNote'] ?? word(frame, 'inPlace.coverNote') ?? '';
  const inPlaceChanges = inPlaceW?.['inPlace.changes'] ?? word(frame, 'inPlace.changes') ?? '';
  const inPlaceWayBack = inPlaceW?.['inPlace.wayBack'] ?? word(frame, 'inPlace.wayBack') ?? '';
  const inPlaceReceiveLede = inPlaceW?.['inPlace.receive.lede'] ?? word(frame, 'inPlace.receive.lede') ?? '';
  const inPlaceRestoreLede = inPlaceW?.['inPlace.restorePoint.lede'] ?? word(frame, 'inPlace.restorePoint.lede') ?? '';
  const inPlaceAppLede = inPlaceW?.['inPlace.appInstall.lede'] ?? word(frame, 'inPlace.appInstall.lede') ?? '';
  const fastbootLede = word(frame, 'fastboot.lede') ?? '';
  const imageCredits = stepCredits(frame.id, frame.credits, ['image']);
  const pathTabs = ['inPlace', 'image'] as const;

  return (
    <Shell
      readOnly
      steps={railSteps}
      level={0}
      stage={desktopStage}
      howto={!undo && active === 'guide-fastboot' && showDesktopRecovery}
    >
      <article className={g.guide}>
        <header className={g.head}>
          <span className={g.eyebrow}>
            <i className={g.dot} aria-hidden="true" />
            {undo ? t('guide.eyebrow.undo', { name: frame.name }) : t('guide.eyebrow.install', { name: frame.name })}
          </span>
          <h1>{undo ? t('image.restoreOriginal') : t('guide.title.install', { name: frame.name })}</h1>
          {(undo || appOnly || !info.printing) && (
            <p className={g.lede}>
              {undo ? inPlaceWayBack : appOnly ? (w['app.pick.release'] ?? inPlaceStageLede) : inPlaceStageLede}
            </p>
          )}
          {!undo && !appOnly && !info.printing && totalTime && (
            <div className={g.metaRow}>
              <span>{t('picker.usually', { time: totalTime })}</span>
            </div>
          )}
        </header>

        <GuideHandoff
          eyebrow={info.secure ? (undo ? t('guide.banner.undoEyebrow') : t('guide.banner.eyebrow')) : t('browser.https.title')}
          body={browserRequirement}
          sub={info.handheld ? t('guide.banner.keepPlace', { the: frame.the }) : undefined}
          onOpenInstaller={onOpenInstaller}
          info={info}
        />

        {undo ? (
          <>
            <section id="guide-restore-point" className={`${g.section} ${g.sectionFirst}`} aria-labelledby="guide-restore-point-h">
              <div className={g.sectionHead}>
                <h2 id="guide-restore-point-h" tabIndex={-1}>{`1. ${t('image.rail.restorePoint')}`}</h2>
                <p>{inPlaceChanges}</p>
              </div>
              <Note tone="info" title={t('image.wayBack')}>
                {t('guide.device.imageRestoreNote')}
              </Note>
            </section>

            <section id="guide-fastboot" className={g.section} aria-labelledby="guide-fastboot-h">
              <div className={g.sectionHead}>
                <h2 id="guide-fastboot-h" tabIndex={-1}>{`2. ${t('image.fastboot.title', { the: frame.the })}`}</h2>
              </div>
              <Note tone="info" title={t('image.undo.restartUsb')}>
                {forReader(t('image.undo.restartNote', { the: frame.the }), info.handheld)}
              </Note>
              <ChromePromptPicture
                listed={listed}
                sentence={t('guide.prompt.sentence', { listed })}
              />
              <GuideHandoff
                compact
                showQr={false}
                eyebrow={t('guide.usbStart.eyebrow')}
                body={forReader(t('guide.usbStart.bodyComputer', { pick: listed }), info.handheld)}
                info={info}
              />
              <Collapsible.Root open={info.printing || manualOpen} onOpenChange={setManualOpen} className={g.disclosure}>
                <Collapsible.Trigger className={g.quietLink}>
                  {t('image.undo.byHand')}
                </Collapsible.Trigger>
                <Collapsible.Content className={g.disclosureBody}>
                  <p className="small">{fastbootLede}</p>
                  {frame.recovery && (
                    <div className={g.phoneStage}>
                      <RecoveryStage data={frame.recovery} pose={info.printing ? 'waiting' : 'play'} lamp={{ height: 0.56 }} />
                    </div>
                  )}
                  <div className={x.ticksWrap}>
                    <Instructions steps={fastbootSteps.map((step) => frameRich(forReader(step, info.handheld)))} label={t('image.fastboot.byHand')} />
                  </div>
                </Collapsible.Content>
              </Collapsible.Root>
              {frame.drivers && (
                <Collapsible.Root open={info.printing || helpOpen} onOpenChange={setHelpOpen} className={g.disclosure}>
                  <Collapsible.Trigger className={g.quietLink}>
                    {helpOpen && !info.printing ? t('guide.drivers.hide') : t('guide.drivers.show')}
                  </Collapsible.Trigger>
                  <Collapsible.Content className={g.disclosureBody}>
                    {frame.drivers.win && <DriverNote os="win" line={forReader(frame.drivers.win, info.handheld)} guide={frame.drivers.guide} />}
                    {frame.drivers.linux && <DriverNote os="linux" line={forReader(frame.drivers.linux, info.handheld)} guide={frame.drivers.guide} />}
                  </Collapsible.Content>
                </Collapsible.Root>
              )}
            </section>

            <section id="guide-restore" className={g.section} aria-labelledby="guide-restore-h">
              <div className={g.sectionHead}>
                <h2 id="guide-restore-h" tabIndex={-1}>{`3. ${t('wizard.rail.restore')}`}</h2>
                <p>{inPlaceWayBack}</p>
              </div>
              <p className="small">{cap(t('image.undo.done.unreadable', { the: frame.the }))}</p>
            </section>
          </>
        ) : appOnly ? (
          <>
            <section id="guide-prepare" className={`${g.section} ${g.sectionFirst}`} aria-labelledby="guide-prepare-h">
              <div className={g.sectionHead}>
                <h2 id="guide-prepare-h" tabIndex={-1}>{t('picker.needs')}</h2>
              </div>
              <ul className={g.needsList}>
                <li>{forReader(t('picker.needs.browser'), info.handheld)}</li>
                {(inst?.picker?.needs ?? []).map((item) => (
                  <li key={item}>{forReader(item, info.handheld)}</li>
                ))}
              </ul>
            </section>

            <section id="guide-connect" className={g.section} aria-labelledby="guide-connect-h">
              <div className={g.sectionHead}>
                <h2 id="guide-connect-h" tabIndex={-1}>{frame.connect.title}</h2>
                <p>{forReader(frame.connect.body, info.handheld)}</p>
              </div>
              {w['app.connectHelp'] && (
                <div className={x.ticksWrap} data-steps="pre-usb">
                  <Instructions steps={[frameRich(forReader(w['app.connectHelp'], info.handheld))]} label={t('connect.steps')} />
                </div>
              )}
              <ChromePromptPicture
                listed={listed}
                sentence={t('guide.prompt.sentence', { listed })}
              />
              <GuideHandoff
                compact
                showQr={false}
                eyebrow={t('guide.usbStart.eyebrow')}
                body={forReader(t('guide.usbStart.bodyComputer', { pick: listed }), info.handheld)}
                info={info}
              />
              {frame.drivers && (
                <Collapsible.Root open={info.printing || helpOpen} onOpenChange={setHelpOpen} className={g.disclosure}>
                  <Collapsible.Trigger className={g.quietLink}>
                    {helpOpen && !info.printing ? t('guide.drivers.hide') : t('guide.drivers.show')}
                  </Collapsible.Trigger>
                  <Collapsible.Content className={g.disclosureBody}>
                    {frame.drivers.win && <DriverNote os="win" line={forReader(frame.drivers.win, info.handheld)} guide={frame.drivers.guide} />}
                    {frame.drivers.linux && <DriverNote os="linux" line={forReader(frame.drivers.linux, info.handheld)} guide={frame.drivers.guide} />}
                  </Collapsible.Content>
                </Collapsible.Root>
              )}
            </section>

            <section id="guide-install" className={g.section} aria-labelledby="guide-install-h">
              <div className={g.sectionHead}>
                <h2 id="guide-install-h" tabIndex={-1}>{t('guide.install.title')}</h2>
                <p>{forReader(w['app.pick.release'] ?? '', info.handheld)}</p>
              </div>
              {inst?.touch === false && (
                <Note tone="info" title={t('guide.device.appNote')}>
                  {t('guide.device.mouseAllow', { the: frame.the })}
                </Note>
              )}
            </section>

            <section id="guide-setup" className={g.section} aria-labelledby="guide-setup-h">
              <div className={g.sectionHead}>
                <h2 id="guide-setup-h" tabIndex={-1}>{t('wizard.rail.setUp')}</h2>
                <p>{t('guide.setup.lede')}</p>
              </div>
              <SetupCards steps={std.steps} />
            </section>

            <section id="guide-undo" className={g.section} aria-labelledby="guide-undo-h">
              <div className={g.sectionHead}>
                <h2 id="guide-undo-h" tabIndex={-1}>{t('image.wayBack')}</h2>
                <p>{inst?.picker?.wayBack ?? inPlaceWayBack}</p>
              </div>
              <div className={g.photoRow}>
                <Link className="btn ghost" href={`${base}/undo`}>{t('guide.undo.readGuide')}</Link>
              </div>
            </section>
          </>
        ) : (
          <>
            <section id="guide-prepare" className={`${g.section} ${g.sectionFirst}`} aria-labelledby="guide-prepare-h">
              <div className={g.sectionHead}>
                <h2 id="guide-prepare-h" tabIndex={-1}>{t('picker.needs')}</h2>
              </div>
              <ul className={g.needsList}>
                <li>{forReader(t('picker.needs.browser'), info.handheld)}</li>
                {(inst?.picker?.needs ?? []).map((item) => (
                  <li key={item}>{forReader(item, info.handheld)}</li>
                ))}
              </ul>

              <div className={g.switcher}>
                <span className={g.switcherLabel}>{t('guide.switcher.method')}</span>
                <div className={g.tabs} role="tablist" aria-label={t('guide.switcher.methodLabel')}>
                  <button
                    id="device-tab-inPlace"
                    type="button"
                    role="tab"
                    className={g.tab}
                    aria-selected={pathTab === 'inPlace'}
                    aria-controls="device-panel-inPlace"
                    tabIndex={pathTab === 'inPlace' ? 0 : -1}
                    onClick={() => { setPathTab('inPlace'); }}
                    onKeyDown={(e) => { onTabListKeyDown(e, pathTabs, pathTab, setPathTab, 'device'); }}
                  >
                    {t('choice.mode.inPlace')}
                  </button>
                  <button
                    id="device-tab-image"
                    type="button"
                    role="tab"
                    className={g.tab}
                    aria-selected={pathTab === 'image'}
                    aria-controls="device-panel-image"
                    tabIndex={pathTab === 'image' ? 0 : -1}
                    onClick={() => { setPathTab('image'); }}
                    onKeyDown={(e) => { onTabListKeyDown(e, pathTabs, pathTab, setPathTab, 'device'); }}
                  >
                    {t('choice.mode.replace')}
                  </button>
                </div>
                <span className={g.methodDetail}>
                  {pathTab === 'inPlace' ? inPlaceStageLede : w['image.lede']}
                </span>
              </div>

              {pathTabs.filter(path => info.printing || path === pathTab).map(path => (
                <div key={path} id={`device-panel-${path}`} role="tabpanel" aria-labelledby={`device-tab-${path}`}>
                  {info.printing && path === 'image' && <h3>{t('choice.mode.replace')}</h3>}
                  {path === 'inPlace' ? (
                    <Note tone="info" title={t('choice.mode.inPlace')}>
                      {inPlaceConfirmLede} {inPlaceCoverNote}
                    </Note>
                  ) : (
                    <Note tone="turn" title={w['confirm.title']}>
                      {w['confirm.lede']}
                    </Note>
                  )}
                </div>
              ))}
            </section>

            <section id="guide-fastboot" className={g.section} aria-labelledby="guide-fastboot-h">
              <div className={g.sectionHead}>
                <h2 id="guide-fastboot-h" tabIndex={-1}>{t('image.fastboot.title', { the: frame.the })}</h2>
                <p>{fastbootLede}</p>
              </div>

              {frame.recovery && (
                <div className={g.phoneStage}>
                  <RecoveryStage data={frame.recovery} pose={info.printing ? 'waiting' : 'play'} lamp={{ height: 0.56 }} />
                </div>
              )}

              <div className={x.ticksWrap} data-steps="pre-usb">
                <Instructions key={pathTab} steps={fastbootSteps.map((step) => frameRich(forReader(step, info.handheld)))} label={t('image.fastboot.byHand')} />
              </div>

              <ChromePromptPicture
                listed={listed}
                sentence={t('guide.prompt.sentence', { listed })}
              />

              <GuideHandoff
                compact
                showQr={false}
                eyebrow={t('guide.usbStart.eyebrow')}
                body={forReader(t('guide.usbStart.bodyComputer', { pick: listed }), info.handheld)}
                info={info}
              />

              {frame.drivers && (
                <Collapsible.Root open={info.printing || helpOpen} onOpenChange={setHelpOpen} className={g.disclosure}>
                  <Collapsible.Trigger className={g.quietLink}>
                    {helpOpen && !info.printing ? t('guide.drivers.hide') : t('guide.drivers.show')}
                  </Collapsible.Trigger>
                  <Collapsible.Content className={g.disclosureBody}>
                    {frame.drivers.win && <DriverNote os="win" line={forReader(frame.drivers.win, info.handheld)} guide={frame.drivers.guide} />}
                    {frame.drivers.linux && <DriverNote os="linux" line={forReader(frame.drivers.linux, info.handheld)} guide={frame.drivers.guide} />}
                  </Collapsible.Content>
                </Collapsible.Root>
              )}
            </section>

            <section id="guide-install" className={g.section} aria-labelledby="guide-install-h">
              <div className={g.sectionHead}>
                <h2 id="guide-install-h" tabIndex={-1}>{t('guide.install.title')}</h2>
                {!info.printing && <p>{pathTab === 'inPlace' ? inPlaceStageLede : w['image.lede']}</p>}
              </div>
              {info.printing && <><h3>{t('choice.mode.inPlace')}</h3><p>{inPlaceStageLede}</p></>}
              {(info.printing || pathTab === 'inPlace') && (
                <ol className={g.milestones}>
                  <li>
                    <span className={g.mNum} aria-hidden="true">1</span>
                    <span>
                      <b>{t('image.rail.copy')}</b>
                      <span className={g.mNote}>{forReader(inPlaceReceiveLede, info.handheld)}</span>
                    </span>
                  </li>
                  <li>
                    <span className={g.mNum} aria-hidden="true">2</span>
                    <span>
                      <b>{t('image.rail.restorePoint')}</b>
                      <span className={g.mNote}>{forReader(inPlaceRestoreLede, info.handheld)}</span>
                    </span>
                  </li>
                  <li>
                    <span className={g.mNum} aria-hidden="true">3</span>
                    <span>
                      <b>{t('image.fastboot.again')}</b>
                      <span className={g.mNote}>{secondFastbootSteps.map((s) => s.replace(/\*\*/g, '')).join(' ')}</span>
                    </span>
                  </li>
                  <li>
                    <span className={g.mNum} aria-hidden="true">4</span>
                    <span>
                      <b>{t('image.road.appInstall')}</b>
                      <span className={g.mNote}>{inPlaceAppLede}</span>
                    </span>
                  </li>
                </ol>
              )}
              {info.printing && <><h3>{t('choice.mode.replace')}</h3><p>{w['image.lede']}</p></>}
              {(info.printing || pathTab === 'image') && (
                <>
                  <ol className={g.milestones}>
                    <li>
                      <span className={g.mNum} aria-hidden="true">1</span>
                      <span>
                        <b>{t('image.rail.download')}</b>
                        <span className={g.mNote}>{w['image.lede']}</span>
                      </span>
                    </li>
                    <li>
                      <span className={g.mNum} aria-hidden="true">2</span>
                      <span>
                        <b>{t('image.row.firstStart')}</b>
                        <span className={g.mNote}>{word(frame, 'firstStart.note') ?? t('image.row.firstStart.note')} {t('image.road.appInstall')}</span>
                      </span>
                    </li>
                  </ol>
                  {imageCredits.map((c) => <Credit key={c.id} c={c} built="image" />)}
                  {w['image.vendor'] && <p className="small">{w['image.vendor']}</p>}
                </>
              )}
              {w['app.pick.release'] && (
                <Note tone="info" title={t('guide.device.appNote')}>
                  {forReader(w['app.pick.release'], info.handheld)}
                  {inst?.touch === false && <>{' '}{t('guide.device.mouseAllow', { the: frame.the })}</>}
                </Note>
              )}
            </section>

            <section id="guide-setup" className={g.section} aria-labelledby="guide-setup-h">
              <div className={g.sectionHead}>
                <h2 id="guide-setup-h" tabIndex={-1}>{t('wizard.rail.setUp')}</h2>
                <p>{t('guide.setup.lede')}</p>
              </div>
              <SetupCards steps={std.steps} />
            </section>

            <section id="guide-undo" className={g.section} aria-labelledby="guide-undo-h">
              <div className={g.sectionHead}>
                <h2 id="guide-undo-h" tabIndex={-1}>{t('image.wayBack')}</h2>
                <p>{inst?.picker?.wayBack ?? inPlaceWayBack}</p>
              </div>
              <div className={g.photoRow}>
                <Link className="btn ghost" href={`${base}/undo`}>{t('guide.undo.readGuide')}</Link>
              </div>
            </section>
          </>
        )}

        <footer className={g.guideFoot}>
          <Link className={g.quietLink} href="/">{t('guide.foot.allPanels')}</Link>
          {undo
            ? <Link className={g.quietLink} href={base}>{t('guide.install.link')}</Link>
            : <Link className={g.quietLink} href={`${base}/undo`}>{t('guide.undo.link')}</Link>}
        </footer>
      </article>
    </Shell>
  );
}

function Path({ path }: { path: string[] }) {
  const t = useKilnT();
  return (
    <span className="path">
      {path.map((p, i) => <Fragment key={i}>{i > 0 && <i aria-label={t('usb.path.then')}>›</i>}<span>{p}</span></Fragment>)}
    </span>
  );
}

/** Reading guide for any USB-debugging Android UsbFrame. */
export function UsbReadingGuide({
  dev,
  base,
  pathname,
  support,
  initialSection,
}: {
  dev: UsbFrame;
  base: string;
  pathname?: string;
  support?: InstallSupport;
  initialSection?: string;
}) {
  const t = useKilnT();
  const narrow = useNarrowLayout();
  const info = useGuideClient(dev.id, pathname, support);
  const inst = useInstaller(dev.id);
  const ownSteps = useUsbSteps();
  const std = useMemo(() => standardData(dev.id), [dev.id]);
  const [brandId, setBrandId] = useState(() => dev.brands[0]?.id ?? 'other');
  const onDeviceHref = dev.onDevice ? `${base}/${dev.onDevice.route}` : undefined;
  const onDeviceFullUrl = onDeviceHref ? `${info.origin}${withBase(onDeviceHref)}` : info.url;
  const sectionIds = useMemo(
    () => ['guide-prepare', 'guide-debug', 'guide-allow', 'guide-permissions', 'guide-setup', 'guide-undo'] as const,
    [],
  );
  const { active, jump } = useActiveSection(sectionIds, initialSection);

  useEffect(() => {
    document.title = t('guide.title.docInstall', { name: dev.name });
  }, [dev.name, t]);

  const railSteps: RailStep[] = [
    { name: t('wizard.rail.panel'), mark: 'todo', go: { href: '/' } },
    { name: t('guide.rail.prepare'), mark: active === 'guide-prepare' ? 'now' : 'todo', go: { run: () => { jump('guide-prepare'); } } },
    { name: t('guide.rail.debug'), mark: active === 'guide-debug' ? 'now' : 'todo', go: { run: () => { jump('guide-debug'); } } },
    { name: t('guide.rail.allow'), mark: active === 'guide-allow' ? 'now' : 'todo', go: { run: () => { jump('guide-allow'); } } },
    { name: t('guide.rail.permissions'), mark: active === 'guide-permissions' ? 'now' : 'todo', go: { run: () => { jump('guide-permissions'); } } },
    { name: t('wizard.rail.setUp'), mark: active === 'guide-setup' ? 'now' : 'todo', go: { run: () => { jump('guide-setup'); } } },
    { name: t('image.wayBack'), mark: active === 'guide-undo' ? 'now' : 'todo', go: { run: () => { jump('guide-undo'); } } },
  ];

  // The desktop stage follows the current section. On phones each player stays with its steps.
  const inline = narrow || info.printing;
  const chapter = active === 'guide-prepare' ? 'guide-debug' : active;
  const reveal = (section: string) => inline || chapter === section ? undefined : () => { jump(section); };
  const guide = useUsbSetupGuide(dev, 'install', { reveal: reveal('guide-debug') });
  const undo = useUsbSetupGuide(dev, 'undo', { reveal: reveal('guide-undo') });
  const allow = useUsbSetupGuide(dev, 'allow', { reveal: reveal('guide-allow') });
  const current = chapter === 'guide-undo' ? undo : chapter === 'guide-allow' ? allow : guide;
  const desktopStage = inline && guide
    ? <DevicePreviewStage frameId={dev.id} label={dev.name} />
    : !narrow && (chapter === 'guide-permissions' || chapter === 'guide-setup')
      ? <PanelStage frameId={dev.id} awake lamp={{ height: 1, cool: true }} />
      : current?.illustration ?? (
        <UplightStageFrame lamp={{ height: 0.72 }}>
          <UsbGuide />
        </UplightStageFrame>
      );

  const grants = Object.entries(dev.grants).filter((entry): entry is [string, NonNullable<typeof entry[1]>] => Boolean(entry[1]));
  const brandIds = useMemo(() => [...dev.brands.map((b) => b.id), 'other'], [dev.brands]);

  return (
    <Shell readOnly steps={railSteps} level={0} stage={desktopStage}>
      <article className={g.guide}>
        <header className={g.head}>
          <span className={g.eyebrow}>
            <i className={`${g.dot} ${g.dotInfo}`} aria-hidden="true" />
            {t('guide.eyebrow.install', { name: dev.name })}
          </span>
          <h1>{t('image.title', { the: dev.the })}</h1>
          <p className={g.lede}>{t('usb.whatKilnDoes')}</p>
        </header>

        {onDeviceHref && (
          <div className={g.tabletCard}>
            <b>{t('guide.tablet.title', { the: dev.the })}</b>
            <p>{t('guide.tablet.body', { the: dev.the })}</p>
            <div className={g.tabletActions}>
              <Link className="btn ember" href={onDeviceHref}>{t('picker.tablet')}</Link>
              <code className={g.urlPill}>{onDeviceFullUrl.replace(/^https?:\/\//, '')}</code>
            </div>
          </div>
        )}

        <GuideHandoff
          eyebrow={info.secure ? t('guide.banner.usbEyebrow') : t('browser.https.title')}
          body={
            info.secure
              ? info.handheld
                ? t('guide.banner.usbHandheld')
                : t('guide.banner.usbComputer')
              : t('browser.https.body')
          }
          info={info}
        />

        <section id="guide-prepare" className={`${g.section} ${g.sectionFirst}`} aria-labelledby="guide-prepare-h">
          <div className={g.sectionHead}>
            <h2 id="guide-prepare-h" tabIndex={-1}>{t('picker.needs')}</h2>
            <p>
              {t('usb.find.needs', { needs: dev.needs.release })}
            </p>
          </div>
          <ul className={g.needsList}>
            <li>{forReader(t('guide.tablet.browserComputer'), info.handheld)}</li>
            {(inst?.picker?.needs ?? []).map((item) => <li key={item}>{forReader(item, info.handheld)}</li>)}
          </ul>
          {inst?.picker?.wayBack && (
            <div className={g.wayBackBox}>
              <b>{t('image.wayBack')}</b>
              <p>{inst.picker.wayBack}</p>
            </div>
          )}
        </section>

        <section id="guide-debug" className={g.section} aria-labelledby="guide-debug-h">
          <div className={g.sectionHead}>
            <h2 id="guide-debug-h" tabIndex={-1}>{t('usb.debug.title')}</h2>
            <p>{t('usb.debug.lede', { the: dev.the })}</p>
          </div>

          {!dev.prepared && (
            <div className={g.switcher}>
              <span className={g.switcherLabel}>{t('guide.switcher.brand')}</span>
              <div className={g.tabs} role="tablist" aria-label={t('guide.switcher.brandLabel')}>
                {dev.brands.map((b) => (
                  <button
                    key={b.id}
                    id={`brand-tab-${b.id}`}
                    type="button"
                    role="tab"
                    className={g.tab}
                    aria-selected={b.id === brandId}
                    aria-controls={`brand-panel-${b.id}`}
                    tabIndex={b.id === brandId ? 0 : -1}
                    onClick={() => { setBrandId(b.id); }}
                    onKeyDown={(e) => { onTabListKeyDown(e, brandIds, brandId, setBrandId, 'brand'); }}
                  >
                    {b.name}
                  </button>
                ))}
                <button
                  id="brand-tab-other"
                  type="button"
                  role="tab"
                  className={g.tab}
                  aria-selected={brandId === 'other'}
                  aria-controls="brand-panel-other"
                  tabIndex={brandId === 'other' ? 0 : -1}
                  onClick={() => { setBrandId('other'); }}
                  onKeyDown={(e) => { onTabListKeyDown(e, brandIds, brandId, setBrandId, 'brand'); }}
                >
                  {t('usb.brand.other')}
                </button>
              </div>
            </div>
          )}

          {guide ? (
            <div className={g.guidedSteps} data-steps="pre-usb">
              {inline && <div className={g.phoneStage}>{guide.illustration}</div>}
              {guide.instructions}
              <UsbSources sources={dev.identifyPicked().steps.sources} />
            </div>
          ) : (info.printing && !dev.prepared ? brandIds : [brandId]).map(id => {
            const steps = ownSteps(dev.identifyPicked(id === 'other' ? undefined : id).steps);
            const one = steps.debugging.length === 1;
            const first = steps.debugging[0];
            return (
              <div
                key={id}
                id={!dev.prepared ? `brand-panel-${id}` : undefined}
                role={!dev.prepared ? 'tabpanel' : undefined}
                aria-labelledby={!dev.prepared ? `brand-tab-${id}` : undefined}
                data-steps="pre-usb"
              >
                {info.printing && !dev.prepared && <h3>{dev.brands.find(b => b.id === id)?.name ?? t('usb.brand.other')}</h3>}
                <ol className="num">
                  <li>
                    <b>{t('usb.debug.open')}</b> <Path path={steps.unlock.path} />
                    <small>{rich(t, 'usb.debug.tap', { tap: <b>{steps.unlock.tap}</b> })}{steps.unlock.note && <> {forReader(steps.unlock.note, info.handheld)}</>}</small>
                  </li>
                  <li>
                    <b>{t('usb.debug.then')}</b> {one && first && <Path path={first.path} />}
                    {!one && (
                      <ul className="when">
                        {steps.debugging.map((p) => (
                          <li key={p.path.join('/')}>{p.when && <span className="small">{p.when}: </span>}<Path path={p.path} /></li>
                        ))}
                      </ul>
                    )}
                    <small>
                      {rich(t, 'usb.debug.turnOn', { switch: <b>{steps.turnOn}</b> })}
                      {steps.debugging.map((p) => p.note).filter((n): n is string => Boolean(n)).map((n) => ` ${forReader(n, info.handheld)}`).join('')}
                    </small>
                  </li>
                </ol>
                {steps.english && <p className="small">{t('usb.menu.english')}</p>}

                <UsbSources sources={steps.sources} />
              </div>
            );
          })}
        </section>

        <GuideHandoff
          compact
          showQr={false}
          eyebrow={t('guide.usbStart.eyebrow')}
          body={
            info.handheld
              ? t('guide.usbStart.tabletHandheld', { the: dev.the })
              : t('guide.usbStart.tabletComputer', { the: dev.the })
          }
          info={info}
        />

        <section id="guide-allow" className={g.section} aria-labelledby="guide-allow-h">
          <div className={g.sectionHead}>
            <h2 id="guide-allow-h" tabIndex={-1}>{t('usb.allow.title', { the: dev.the })}</h2>
            <p>{forReader(cap(t('usb.allow.lede', { the: dev.the })), info.handheld)}</p>
          </div>

          {allow && !info.printing ? <>
            {narrow && <div className={g.phoneStage}>{allow.illustration}</div>}
            {allow.instructions}
          </> : (
            <div className={`tab ${g.allowMock}`} aria-hidden="true">
              <div className="scr">
                <div className="dlg">
                  <b>{t('usb.allow.mock.title')}</b>
                  <span>{t('usb.allow.mock.fingerprint')}</span>
                  <span className="cb"><i />{t('usb.allow.mock.always')}</span>
                  <div className="acts"><span>{t('usb.allow.mock.cancel')}</span><span className="ring">{t('usb.allow.mock.allow')}</span></div>
                </div>
              </div>
            </div>
          )}
        </section>

        <section id="guide-permissions" className={g.section} aria-labelledby="guide-permissions-h">
          <div className={g.sectionHead}>
            <h2 id="guide-permissions-h" tabIndex={-1}>{t('guide.tablet.grantsTitle')}</h2>
            <p>{t('guide.tablet.grantsLede')}</p>
          </div>
          <div className={g.grantList}>
            {grants.map(([key, grant]) => (
              <div key={key} className={g.grantRow}>
                <b>{grant.name}</b>
                <span>{t('guide.tablet.without', { without: grant.without })}</span>
              </div>
            ))}
          </div>
          {dev.screenLock && (
            <Note tone="info" title={t('screenLock.title')}>
              {t('guide.tablet.screenLockNote', { the: dev.the })}
              {dev.screenLock.help && <>{' '}<a className="link" href={dev.screenLock.help} target="_blank" rel="noopener">{t('screenLock.how')} ↗</a></>}
            </Note>
          )}
        </section>

        <section id="guide-setup" className={g.section} aria-labelledby="guide-setup-h">
          <div className={g.sectionHead}>
            <h2 id="guide-setup-h" tabIndex={-1}>{t('wizard.rail.setUp')}</h2>
            <p>{t('guide.setup.lede')}</p>
          </div>
          <SetupCards steps={std.steps} />
        </section>

        <section id="guide-undo" className={g.section} aria-labelledby="guide-undo-h">
          <div className={g.sectionHead}>
            <h2 id="guide-undo-h" tabIndex={-1}>{t('image.wayBack')}</h2>
            {!undo && <p>{dev.prepared?.undoIntro ?? t('usb.find.undoLede', { the: dev.the })}</p>}
          </div>
          {inline && undo && <div className={g.phoneStage}>{undo.illustration}</div>}
          {undo?.instructions}
          {dev.prepared?.undoNote && <p>{dev.prepared.undoNote}</p>}
        </section>

        <footer className={g.guideFoot}>
          <Link className={g.quietLink} href="/">{t('guide.foot.allPanels')}</Link>
          {onDeviceHref && <Link className={g.quietLink} href={onDeviceHref}>{t('picker.tablet')}</Link>}
        </footer>
      </article>
    </Shell>
  );
}

/** Reading guide fallback for StandardWizard when opened directly on /set-up without WebUSB. */
export function SetupReadingGuide({
  frame,
  base,
  pathname,
  support,
}: {
  frame: StandardFrame;
  base: string;
  pathname?: string;
  support?: InstallSupport;
}) {
  const t = useKilnT();
  const info = useGuideClient(frame.id, pathname, support);
  const the = frame.the;
  const railSteps: RailStep[] = [
    { name: t('wizard.rail.panel'), mark: 'todo', go: { href: '/' } },
    { name: t('wizard.rail.setUp'), mark: 'now', go: { run: () => {} } },
  ];

  return (
    <Shell readOnly steps={railSteps} level={0} stage={<PanelStage frameId={frame.id} awake lamp={{ height: 1, cool: true }} />}>
      <article className={g.guide}>
        <header className={g.head}>
          <span className={g.eyebrow}>
            <i className={g.dot} aria-hidden="true" />
            {t('guide.eyebrow.install', { name: frame.name })}
          </span>
          <h1>{t('guide.standard.title', { name: frame.name })}</h1>
          <p className={g.lede}>{t('guide.standard.lede', { the })}</p>
        </header>

        <GuideHandoff
          eyebrow={info.secure ? t('guide.banner.eyebrow') : t('browser.https.title')}
          body={info.secure
            ? forReader(t('guide.banner.bodyComputer', { the }), info.handheld)
            : t('browser.https.body')}
          info={info}
        />

        <section id="guide-setup" className={`${g.section} ${g.sectionFirst}`} aria-labelledby="guide-setup-h">
          <div className={g.sectionHead}>
            <h2 id="guide-setup-h" tabIndex={-1}>{t('wizard.rail.setUp')}</h2>
            <p>{t('guide.setup.lede')}</p>
          </div>
          <SetupCards steps={frame.steps} />
        </section>

        <footer className={g.guideFoot}>
          <Link className={g.quietLink} href="/">{t('guide.foot.allPanels')}</Link>
          <Link className={g.quietLink} href={base}>{t('guide.install.link')}</Link>
        </footer>
      </article>
    </Shell>
  );
}
