'use client';
// Reading guide shown when a browser lacks the APIs a frame needs (WebUSB, or Web Serial for frames
// that declare it), or by default on touch-only handhelds visiting computer-targeted panels (with a
// quiet "Plugged in over USB? Open the installer" override when WebUSB is available).
// Reuses each frame's real installer.json data, recovery diagrams, photos, and Kiln components —
// never a second copy of instructions, never fake buttons, never telemetry or install counts.
import type { DeviceFrame, KilnFrame, UsbFrame, UsbPlace } from '@glassworks/kiln-core';
import * as Collapsible from '@radix-ui/react-collapsible';
import * as Dialog from '@radix-ui/react-dialog';
import Link from 'next/link';
import { Fragment, useEffect, useMemo, useRef, useState } from 'react';
import { withBase } from '../basePath';
import { lines, rich as frameRich } from '../device/rich';
import { totalTime as deviceTotalTime, word } from '../device/words';
import { UsbGuide } from '../device/UsbGuide';
import { FRAMES } from '../frames/catalog';
import { useInstaller } from '../i18n/frameNames';
import { cap, useText } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';
import { rich } from '../i18n/rich';
import { standardData, type StandardFrame } from '../standard/frame';
import type { RailStep } from '../wizard/state';
import { canProveOriginal } from '../wizard/truth';
import x from '../wizard/screens.module.css';
import { detectInstallSupport, frameNeedsSerial, type InstallSupport } from './browserSupport';
import { copy } from './copy';
import { BuiltOn, Credit, stepCredits } from './Credit';
import { DriverNote, Instructions, Note } from './Kit';
import { QrCode } from './QrCode';
import g from './ReadingGuide.module.css';
import { Shell, usePhone } from './Shell';
import { DevicePreviewStage, PanelStage, RecoveryStage, StackStage, UplightStageFrame } from './UplightStage';

/**
 * On a phone or tablet, adapt frame prose written from a computer's point of view ("this computer")
 * into "a computer" / "the computer" in one place, leaving quoted on-device UI strings intact.
 */
export function forReader(text: string, handheld: boolean): string {
  if (!handheld) return text;
  const parts = text.split(/(“[^”]*”|"[^"]*")/g);
  return parts
    .map((part, i) => {
      if (i % 2 === 1) return part;
      return part
        .replace(/\bChrome or Edge on this computer\b/gi, 'Chrome or Edge on a computer')
        .replace(/\b(on|to|into) this computer\b/gi, '$1 a computer')
        .replace(/\bfrom this computer\b/gi, 'from the computer')
        .replace(/\btrust this computer\b/gi, 'trust the computer')
        .replace(/\bThis computer\b/g, 'The computer')
        .replace(/\bthis computer\b/gi, 'a computer');
    })
    .join('');
}

interface GuideClient {
  secure: boolean;
  handheld: boolean;
  canShare: boolean;
  url: string;
  displayUrl: string;
}

function useGuideClient(frameId: string, given?: InstallSupport): GuideClient {
  const [info, setInfo] = useState<GuideClient>(() => ({
    secure: given?.secure ?? true,
    handheld: given?.handheld ?? false,
    canShare: given?.canShare ?? false,
    url: 'https://kiln.glassworks.dev',
    displayUrl: 'kiln.glassworks.dev',
  }));

  useEffect(() => {
    const s = given ?? detectInstallSupport(frameId);
    const cleanPath = window.location.pathname;
    const origin = window.location.hostname === 'localhost' || window.location.hostname === '127.0.0.1'
      ? 'https://kiln.glassworks.dev'
      : window.location.origin;
    const url = `${origin}${cleanPath}`;
    const displayUrl = `${new URL(origin).host}${cleanPath}`;
    setInfo({ secure: s.secure, handheld: s.handheld, canShare: s.canShare, url, displayUrl });
  }, [frameId, given]);

  return info;
}

/** Tracks which section is in view and mirrors its hash passively so a screen-sleep or reload keeps your place. */
function useActiveSection(ids: readonly string[], initialSection?: string) {
  const [active, setActive] = useState(() => (initialSection && ids.includes(initialSection) ? initialSection : ids[0] ?? ''));

  useEffect(() => {
    const hash = window.location.hash.replace(/^#/, '');
    const startId = hash && ids.includes(hash) ? hash : initialSection && ids.includes(initialSection) ? initialSection : undefined;
    if (startId) {
      setActive(startId);
      const target = document.getElementById(startId);
      if (target && typeof target.scrollIntoView === 'function') {
        target.scrollIntoView({ behavior: 'auto', block: 'start' });
      }
    }
    if (typeof IntersectionObserver !== 'function') return;
    const nodes = ids.map((id) => document.getElementById(id)).filter((el): el is HTMLElement => Boolean(el));
    if (!nodes.length) return;
    const observer = new IntersectionObserver(
      (entries) => {
        const visible = entries
          .filter((e) => e.isIntersecting)
          .sort((a, b) => a.boundingClientRect.top - b.boundingClientRect.top);
        const top = visible[0]?.target.id;
        if (top) {
          setActive(top);
          if (window.location.hash !== `#${top}`) {
            window.history.replaceState(null, '', `${window.location.pathname}${window.location.search}#${top}`);
          }
        }
      },
      { rootMargin: '-18% 0px -58% 0px', threshold: 0 },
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
    window.history.replaceState(null, '', `${window.location.pathname}${window.location.search}#${id}`);
  };

  return { active, jump };
}

/** Flat, clearly non-interactive schematic of Chrome's chooser; hidden from screen readers with one plain sentence. */
function ChromePromptPicture({ listed, sentence }: { listed: string; sentence: string }) {
  const t = useKilnT();
  return (
    <div className={g.promptWrap}>
      <span className={g.promptCaption} aria-hidden="true">{t('guide.prompt.caption')}</span>
      <div className={g.promptFig} aria-hidden="true">
        <span className={g.promptTitle}>{t('guide.prompt.title')}</span>
        <span className={g.promptRow}>
          <span className={g.promptDot} />
          <span>{listed}</span>
          <span className={g.promptPick}>{t('guide.prompt.pick')}</span>
        </span>
        <span className={g.promptFooter}>
          <span>{t('guide.prompt.cancel')}</span>
          <span>{t('guide.prompt.connect')}</span>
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
    <div className={`${g.handoff}${compact ? ` ${g.handoffCompact}` : ''}`} role="note">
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
            {!info.handheld && <code className={g.urlPill}>{info.displayUrl}</code>}
          </div>
          {info.handheld && showQr && !compact && (
            <Collapsible.Root open={qrOpen} onOpenChange={setQrOpen}>
              <Collapsible.Trigger className={g.qrToggle}>
                {qrOpen ? t('guide.action.hideQr') : t('guide.action.showQr')}
              </Collapsible.Trigger>
              <Collapsible.Content>
                <div className={g.qrBox}>
                  <QrCode value={info.url} size={88} label={t('guide.qr.label', { url: info.displayUrl })} />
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
      </div>
    </div>
  );
}

function setupStepCopy(t: ReturnType<typeof useKilnT>, stepId: string): { title: string; body: string } | undefined {
  switch (stepId) {
    case 'wifi': return { title: t('wizard.rail.sub.wifi'), body: t('guide.setup.wifi') };
    case 'home-assistant': return { title: t('wizard.rail.sub.home-assistant'), body: t('guide.setup.ha') };
    case 'shards': return { title: t('wizard.rail.sub.shards'), body: t('guide.setup.shards') };
    case 'panes': return { title: t('wizard.rail.sub.panes'), body: t('guide.setup.panes') };
    case 'radio': return { title: t('wizard.rail.sub.radio'), body: t('guide.setup.radio') };
    default: return undefined;
  }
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
  support,
  initialSection,
  onOpenInstaller,
}: {
  frame: KilnFrame;
  base: string;
  undo?: boolean;
  support?: InstallSupport;
  initialSection?: string;
  onOpenInstaller?: () => void;
}) {
  const t = useKilnT();
  const tx = useText();
  const phone = usePhone();
  const info = useGuideClient(frame.id, support);
  const inst = useInstaller(frame.id);
  const design = FRAMES.find((f) => f.id === frame.id);
  const methods = frame.recoveryMethods;
  const [methodId, setMethodId] = useState(() => methods?.[0]?.id ?? '');
  const method = methods?.find((m) => m.id === methodId) ?? methods?.[0];
  const recoverySteps = method ? method.steps : frame.recoverySteps;
  const showRecoveryDiagram = method ? !!method.showRecovery : true;
  const recoveryNote = method?.note ?? frame.recoveryNote;
  const the = frame.the ?? `the ${frame.short}`;
  const isSerial = frameNeedsSerial(frame.id);
  const [helpOpen, setHelpOpen] = useState(false);
  const [cliOpen, setCliOpen] = useState(false);
  const std = useMemo(() => standardData(frame.id), [frame.id]);
  const sectionIds = useMemo(
    () => (undo ? ['backup', 'remove', 'recovery', 'restore'] as const : ['prepare', 'connect', 'install', 'setup', 'undo'] as const),
    [undo],
  );
  const { active, jump } = useActiveSection(sectionIds, initialSection);

  useEffect(() => {
    document.title = undo
      ? t('guide.title.docUndo', { name: frame.name })
      : t('guide.title.docInstall', { name: frame.name });
  }, [frame.name, undo, t]);

  const browserRequirement = info.secure
    ? undo
      ? info.handheld
        ? t('guide.banner.undoHandheld', { the })
        : t('guide.banner.undoComputer', { the })
      : info.handheld
        ? t('guide.banner.bodyHandheld', { the })
        : t('guide.banner.bodyComputer', { the })
    : t('browser.https.body');

  const railSteps: RailStep[] = undo
    ? [
        { name: t('wizard.rail.panel'), mark: 'todo', go: { href: '/' } },
        { name: t('wizard.rail.backup'), mark: active === 'backup' ? 'now' : 'todo', go: { run: () => jump('backup') } },
        { name: t('wizard.rail.removeGlassworks'), mark: active === 'remove' ? 'now' : 'todo', go: { run: () => jump('remove') } },
        { name: t('wizard.rail.recovery'), mark: active === 'recovery' ? 'now' : 'todo', go: { run: () => jump('recovery') } },
        { name: t('wizard.rail.restore'), mark: active === 'restore' ? 'now' : 'todo', go: { run: () => jump('restore') } },
      ]
    : [
        { name: t('wizard.rail.panel'), mark: 'todo', go: { href: '/' } },
        { name: t('guide.rail.prepare'), mark: active === 'prepare' ? 'now' : 'todo', go: { run: () => jump('prepare') } },
        { name: t('wizard.rail.connect'), mark: active === 'connect' ? 'now' : 'todo', go: { run: () => jump('connect') } },
        { name: t('wizard.rail.install'), mark: active === 'install' ? 'now' : 'todo', go: { run: () => jump('install') } },
        { name: t('wizard.rail.setUp'), mark: active === 'setup' ? 'now' : 'todo', go: { run: () => jump('setup') } },
        { name: t('image.wayBack'), mark: active === 'undo' ? 'now' : 'todo', go: { run: () => jump('undo') } },
      ];

  const proveOrig = canProveOriginal(frame);
  const backupLabel = proveOrig ? t('stage.yourOriginal') : t('stage.yourBackup');

  // Sticky desktop right-hand stage tracks the reader's current section.
  // On phone, keep the top hero stage steady (Connect renders its own full-width RecoveryStage right above the steps).
  const desktopStage = phone
    ? undo
      ? <StackStage lamp={{ height: 0.42 }} ember={[0, 0, 0]} coolTop aside="kept" asideLabel={backupLabel} />
      : <DevicePreviewStage frameId={frame.id} label={frame.name} />
    : undo
      ? active === 'recovery'
        ? (showRecoveryDiagram ? <RecoveryStage data={frame.recovery} pose="play" lamp={{ height: 0.56 }} /> : <DevicePreviewStage frameId={frame.id} label={frame.name} />)
        : active === 'restore'
          ? <StackStage lamp={{ height: 0.68 }} ember={[0, 0, 0]} originalInStack={{ at: 'bottom', label: backupLabel }} />
          : <StackStage lamp={{ height: 0.42 }} ember={[0, 0, 0]} coolTop aside="kept" asideLabel={backupLabel} />
      : active === 'connect'
        ? (showRecoveryDiagram ? <RecoveryStage data={frame.recovery} pose="play" lamp={{ height: 0.56 }} /> : <DevicePreviewStage frameId={frame.id} label={frame.name} />)
        : active === 'install'
          ? <StackStage lamp={{ height: 0.72 }} ember={[1, 1, 0]} aside="kept" asideLabel={backupLabel} />
          : active === 'setup'
            ? <PanelStage frameId={frame.id} awake lamp={{ height: 1, cool: true }} />
            : active === 'undo'
              ? <StackStage lamp={{ height: 0.58 }} ember={[0, 0, 0]} originalInStack={{ at: 'bottom', label: backupLabel }} />
              : <DevicePreviewStage frameId={frame.id} label={frame.name} />;

  const undoDepths = frame.wayBack?.depths ?? ['keep'];
  const writesLoader = Boolean(frame.recipe.fel.writes);
  const installMilestones: { title: string; note?: string }[] = [
    {
      title: writesLoader ? t('wizard.firing.startTemporary') : t('wizard.firing.start'),
      note: t('guide.install.fastbootNote', { pick: frame.asks.fastboot.pick }),
    },
    {
      title: t('wizard.firing.backUp'),
      note: t('guide.install.backupNote'),
    },
    {
      title: t('wizard.firing.write'),
      note: t('guide.install.verifyNote'),
    },
    {
      title: cap(t('wizard.firstStart', { the })),
      note: frame.time?.steps?.['first-boot']
        ? t('guide.install.firstBootTime', { time: frame.time.steps['first-boot'], pick: frame.asks.adb.pick })
        : t('guide.install.firstBoot', { pick: frame.asks.adb.pick }),
    },
  ];

  const renderRecoveryBlock = (sectionId: string, heading: string, lede: string) => (
    <section id={sectionId} className={g.section} aria-labelledby={`${sectionId}-h`}>
      <div className={g.sectionHead}>
        <h2 id={`${sectionId}-h`}>{heading}</h2>
        <p>{lede}</p>
      </div>

      {methods && methods.length > 1 && (
        <div className={g.switcher}>
          <span className={g.switcherLabel}>{t('guide.switcher.method')}</span>
          <div className={g.tabs} role="tablist" aria-label={t('guide.switcher.methodLabel')}>
            {methods.map((m) => (
              <button
                key={m.id}
                type="button"
                role="tab"
                className={g.tab}
                aria-selected={m.id === method?.id}
                onClick={() => { setMethodId(m.id); }}
              >
                {m.title}
              </button>
            ))}
          </div>
          {method?.detail && <span className={g.methodDetail}>{method.detail}</span>}
        </div>
      )}

      {recoveryNote && (
        <Note tone="info" title={forReader(recoveryNote.title, info.handheld)}>
          {forReader(recoveryNote.body, info.handheld)}
          {recoveryNote.link && <>{' '}<a className="link" href={recoveryNote.link.href} target="_blank" rel="noopener">{recoveryNote.link.text}</a></>}
        </Note>
      )}

      {showRecoveryDiagram && (
        <div className={g.phoneStage}>
          <RecoveryStage data={frame.recovery} pose="play" lamp={{ height: 0.56 }} />
        </div>
      )}

      {recoverySteps?.length ? (
        <div className={x.ticksWrap}>
          <Instructions key={`${frame.id}:${method?.id ?? ''}`} steps={recoverySteps.map((step) => frameRich(forReader(step, info.handheld)))} label={t('connect.steps')} />
        </div>
      ) : null}

      <div className={g.photoRow}>
        <PhotoDialog frame={frame} />
      </div>

      <ChromePromptPicture
        listed={frame.felPick}
        sentence={isSerial
          ? t('guide.prompt.serialSentence', { listed: frame.felPick })
          : t('guide.prompt.sentence', { listed: frame.felPick })}
      />

      <GuideHandoff
        compact
        showQr={false}
        eyebrow={t('guide.usbStart.eyebrow')}
        body={
          info.handheld
            ? t('guide.usbStart.bodyHandheld', { pick: frame.felPick })
            : t('guide.usbStart.bodyComputer', { pick: frame.felPick })
        }
        info={info}
      />

      {(frame.recoveryHelp || frame.drivers) && (
        <Collapsible.Root open={helpOpen} onOpenChange={setHelpOpen} className={g.disclosure}>
          <Collapsible.Trigger className={g.quietLink}>
            {helpOpen ? t('guide.drivers.hide') : t('guide.drivers.show')}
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

  return (
    <Shell
      readOnly
      steps={railSteps}
      level={0}
      stage={desktopStage}
      howto={!undo && active === 'connect' && showRecoveryDiagram}
    >
      <article className={g.guide}>
        <header className={g.head}>
          <span className={g.eyebrow}>
            <i className={g.dot} aria-hidden="true" />
            {undo ? t('guide.eyebrow.undo', { name: frame.name }) : t('guide.eyebrow.install', { name: frame.name })}
          </span>
          <h1>{undo ? t('undo.title') : t('guide.title.install', { name: frame.name })}</h1>
          <p className={g.lede}>
            {undo
              ? t('guide.undo.lede', { short: frame.short })
              : (design?.summary ?? t('connect.install'))}
          </p>
          {!undo && frame.time?.total && (
            <div className={g.metaRow}>
              <span>{t('picker.usually', { time: frame.time.total })}</span>
            </div>
          )}
        </header>

        <GuideHandoff
          eyebrow={info.secure ? t('guide.banner.eyebrow') : t('browser.https.title')}
          body={browserRequirement}
          sub={info.handheld ? t('guide.banner.keepPlace', { the }) : undefined}
          onOpenInstaller={onOpenInstaller}
          info={info}
        />

        {undo ? (
          <>
            <section id="backup" className={`${g.section} ${g.sectionFirst}`} aria-labelledby="backup-h">
              <div className={g.sectionHead}>
                <h2 id="backup-h">{t('guide.undo.stepBackup')}</h2>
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
            </section>

            <section id="remove" className={g.section} aria-labelledby="remove-h">
              <div className={g.sectionHead}>
                <h2 id="remove-h">{t('guide.undo.stepRemove', { title: t('undo.remove.title', { app: frame.app }) })}</h2>
                <p>{forReader(frame.undo.giveBack.lede, info.handheld)}</p>
              </div>
              <ChromePromptPicture
                listed={frame.asks.connect.pick}
                sentence={t('guide.prompt.sentence', { listed: frame.asks.connect.pick })}
              />
              <Note tone="info" title={t('guide.undo.noStartTitle')}>
                {t('guide.undo.noStartBody')}
              </Note>
            </section>

            {renderRecoveryBlock(
              'recovery',
              t('guide.undo.stepRecovery'),
              undoDepths.includes('factory') ? t('connect.undo.keep') : frame.undo.keep.detail,
            )}

            <section id="restore" className={g.section} aria-labelledby="restore-h">
              <div className={g.sectionHead}>
                <h2 id="restore-h">{t('guide.undo.stepRestore')}</h2>
                <p>{t('guide.undo.restoreBody', { the })} {frame.undo.keep.restored}</p>
              </div>
              {frame.help.undoCli && (
                <Collapsible.Root open={cliOpen} onOpenChange={setCliOpen} className={g.disclosure}>
                  <Collapsible.Trigger className={g.quietLink}>{t('undo.cli.toggle')}</Collapsible.Trigger>
                  <Collapsible.Content className={g.cliBox}>
                    <p>{rich(t, 'undo.cli', { cli: <code>{frame.help.undoCli}</code> })}</p>
                    {frame.help.undo && (
                      <p style={{ marginTop: 8 }}>
                        <a className="link" href={frame.help.undo} target="_blank" rel="noopener">{t('guide.undo.manualLink')} ↗</a>
                      </p>
                    )}
                  </Collapsible.Content>
                </Collapsible.Root>
              )}
            </section>
          </>
        ) : (
          <>
            <section id="prepare" className={`${g.section} ${g.sectionFirst}`} aria-labelledby="prepare-h">
              <div className={g.sectionHead}>
                <h2 id="prepare-h">{t('picker.needs')}</h2>
              </div>
              <ul className={g.needsList}>
                <li>{info.handheld ? t('guide.needs.browserHandheld') : t('picker.needs.browser')}</li>
                {(inst?.picker?.needs ?? []).map((item) => (
                  <li key={item}>{forReader(item, info.handheld)}</li>
                ))}
              </ul>
            </section>

            {renderRecoveryBlock(
              'connect',
              t('connect.title'),
              frame.recipe.fel.checkpoint
                ? t('connect.install.checkpoint')
                : frame.recipe.fel.writes
                  ? t('connect.install.loader')
                  : !proveOrig
                    ? t('connect.install.neutral')
                    : t('connect.install'),
            )}

            <section id="install" className={g.section} aria-labelledby="install-h">
              <div className={g.sectionHead}>
                <h2 id="install-h">{t('guide.install.title')}</h2>
                <p>{t('guide.install.lede')}</p>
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

            <section id="setup" className={g.section} aria-labelledby="setup-h">
              <div className={g.sectionHead}>
                <h2 id="setup-h">{t('wizard.rail.setUp')}</h2>
                <p>{t('guide.setup.lede')}</p>
              </div>
              <div className={g.plainCards}>
                {std.steps.map((stepId) => {
                  const detail = setupStepCopy(t, stepId);
                  if (!detail) return null;
                  return (
                    <div key={stepId} className={g.plainCard}>
                      <b>{detail.title}</b>
                      <span>{detail.body}</span>
                    </div>
                  );
                })}
              </div>
            </section>

            <section id="undo" className={g.section} aria-labelledby="undo-h">
              <div className={g.sectionHead}>
                <h2 id="undo-h">{t('image.wayBack')}</h2>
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
  support,
  initialSection,
  onOpenInstaller,
}: {
  frame: DeviceFrame;
  base: string;
  undo?: boolean;
  support?: InstallSupport;
  initialSection?: string;
  onOpenInstaller?: () => void;
}) {
  const t = useKilnT();
  const phone = usePhone();
  const info = useGuideClient(frame.id, support);
  const inst = useInstaller(frame.id);
  const design = FRAMES.find((f) => f.id === frame.id);
  const [pathTab, setPathTab] = useState<'inPlace' | 'image'>('inPlace');
  const [helpOpen, setHelpOpen] = useState(false);
  const std = useMemo(() => standardData(frame.id), [frame.id]);
  const w = frame.words;
  const inPlaceW = frame.imageFlow.inPlace?.words;
  const listed = frame.listed ?? 'Android';
  const fastbootSteps = useMemo(() => lines(w['fastboot.byHandSteps'] ?? ''), [w]);
  const secondFastbootSteps = useMemo(() => lines(inPlaceW?.['inPlace.fastboot.again'] ?? word(frame, 'inPlace.fastboot.again') ?? ''), [inPlaceW, frame]);
  const sectionIds = useMemo(
    () => (undo ? ['restore-point', 'fastboot', 'restore'] as const : ['prepare', 'fastboot', 'install', 'setup', 'undo'] as const),
    [undo],
  );
  const { active, jump } = useActiveSection(sectionIds, initialSection);

  useEffect(() => {
    document.title = undo
      ? t('guide.title.docUndo', { name: frame.name })
      : t('guide.title.docInstall', { name: frame.name });
  }, [frame.name, undo, t]);

  const browserRequirement = info.secure
    ? undo
      ? info.handheld
        ? t('guide.banner.undoHandheld', { the: frame.the })
        : t('guide.banner.undoComputer', { the: frame.the })
      : info.handheld
        ? t('guide.banner.bodyHandheld', { the: frame.the })
        : t('guide.banner.bodyComputer', { the: frame.the })
    : t('browser.https.body');

  const railSteps: RailStep[] = undo
    ? [
        { name: t('wizard.rail.panel'), mark: 'todo', go: { href: '/' } },
        { name: t('image.rail.restorePoint'), mark: active === 'restore-point' ? 'now' : 'todo', go: { run: () => jump('restore-point') } },
        { name: t('guide.rail.fastboot'), mark: active === 'fastboot' ? 'now' : 'todo', go: { run: () => jump('fastboot') } },
        { name: t('wizard.rail.restore'), mark: active === 'restore' ? 'now' : 'todo', go: { run: () => jump('restore') } },
      ]
    : [
        { name: t('wizard.rail.panel'), mark: 'todo', go: { href: '/' } },
        { name: t('guide.rail.prepare'), mark: active === 'prepare' ? 'now' : 'todo', go: { run: () => jump('prepare') } },
        { name: t('guide.rail.fastboot'), mark: active === 'fastboot' ? 'now' : 'todo', go: { run: () => jump('fastboot') } },
        { name: t('wizard.rail.install'), mark: active === 'install' ? 'now' : 'todo', go: { run: () => jump('install') } },
        { name: t('wizard.rail.setUp'), mark: active === 'setup' ? 'now' : 'todo', go: { run: () => jump('setup') } },
        { name: t('image.wayBack'), mark: active === 'undo' ? 'now' : 'todo', go: { run: () => jump('undo') } },
      ];

  const desktopStage = phone
    ? undo
      ? <StackStage lamp={{ height: 0.42 }} ember={[0, 0, 0]} coolTop aside="kept" asideLabel={t('stage.yourOriginal')} />
      : <DevicePreviewStage frameId={frame.id} label={frame.name} />
    : undo
      ? active === 'fastboot' && frame.recovery
        ? <RecoveryStage data={frame.recovery} pose="play" lamp={{ height: 0.56 }} />
        : active === 'restore'
          ? <StackStage lamp={{ height: 0.68 }} ember={[0, 0, 0]} originalInStack={{ at: 'bottom', label: t('stage.yourOriginal') }} />
          : <StackStage lamp={{ height: 0.42 }} ember={[0, 0, 0]} coolTop aside="kept" asideLabel={t('stage.yourOriginal')} />
      : active === 'fastboot' && frame.recovery
        ? <RecoveryStage data={frame.recovery} pose="play" lamp={{ height: 0.56 }} />
        : active === 'install'
          ? <StackStage lamp={{ height: 0.72 }} ember={[1, 1, 0]} aside={pathTab === 'inPlace' ? 'kept' : 'none'} asideLabel={t('stage.yourOriginal')} />
          : active === 'setup'
            ? <PanelStage frameId={frame.id} awake lamp={{ height: 1, cool: true }} />
            : active === 'undo'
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

  return (
    <Shell
      readOnly
      steps={railSteps}
      level={0}
      stage={desktopStage}
      howto={!undo && active === 'fastboot' && Boolean(frame.recovery)}
    >
      <article className={g.guide}>
        <header className={g.head}>
          <span className={g.eyebrow}>
            <i className={g.dot} aria-hidden="true" />
            {undo ? t('guide.eyebrow.undo', { name: frame.name }) : t('guide.eyebrow.install', { name: frame.name })}
          </span>
          <h1>{undo ? t('undo.title') : t('guide.title.install', { name: frame.name })}</h1>
          <p className={g.lede}>
            {undo ? t('guide.undo.deviceLede', { the: frame.the }) : (design?.summary ?? inPlaceStageLede)}
          </p>
          {!undo && totalTime && (
            <div className={g.metaRow}>
              <span>{t('picker.usually', { time: totalTime })}</span>
            </div>
          )}
        </header>

        <GuideHandoff
          eyebrow={info.secure ? t('guide.banner.eyebrow') : t('browser.https.title')}
          body={browserRequirement}
          sub={info.handheld ? t('guide.banner.keepPlace', { the: frame.the }) : undefined}
          onOpenInstaller={onOpenInstaller}
          info={info}
        />

        {undo ? (
          <>
            <section id="restore-point" className={`${g.section} ${g.sectionFirst}`} aria-labelledby="restore-point-h">
              <div className={g.sectionHead}>
                <h2 id="restore-point-h">{t('guide.device.undoStep1')}</h2>
                <p>{inPlaceChanges}</p>
              </div>
              <Note tone="info" title={t('image.wayBack')}>
                {t('guide.device.imageRestoreNote')}
              </Note>
            </section>

            <section id="fastboot" className={g.section} aria-labelledby="fastboot-h">
              <div className={g.sectionHead}>
                <h2 id="fastboot-h">{t('guide.device.undoStep2', { the: frame.the })}</h2>
                <p>{fastbootLede}</p>
              </div>
              {frame.recovery && (
                <div className={g.phoneStage}>
                  <RecoveryStage data={frame.recovery} pose="play" lamp={{ height: 0.56 }} />
                </div>
              )}
              <div className={x.ticksWrap}>
                <Instructions steps={fastbootSteps.map((step) => frameRich(forReader(step, info.handheld)))} label={t('connect.steps')} />
              </div>
              <ChromePromptPicture
                listed={listed}
                sentence={t('guide.prompt.sentence', { listed })}
              />
              <GuideHandoff
                compact
                showQr={false}
                eyebrow={t('guide.usbStart.eyebrow')}
                body={
                  info.handheld
                    ? t('guide.usbStart.bodyHandheld', { pick: listed })
                    : t('guide.usbStart.bodyComputer', { pick: listed })
                }
                info={info}
              />
            </section>

            <section id="restore" className={g.section} aria-labelledby="restore-h">
              <div className={g.sectionHead}>
                <h2 id="restore-h">{t('guide.device.undoStep3')}</h2>
                <p>{inPlaceWayBack}</p>
              </div>
            </section>
          </>
        ) : (
          <>
            <section id="prepare" className={`${g.section} ${g.sectionFirst}`} aria-labelledby="prepare-h">
              <div className={g.sectionHead}>
                <h2 id="prepare-h">{t('picker.needs')}</h2>
              </div>
              <ul className={g.needsList}>
                <li>{info.handheld ? t('guide.needs.browserHandheld') : t('picker.needs.browser')}</li>
                {(inst?.picker?.needs ?? []).map((item) => (
                  <li key={item}>{forReader(item, info.handheld)}</li>
                ))}
              </ul>

              <div className={g.switcher}>
                <span className={g.switcherLabel}>{t('guide.switcher.method')}</span>
                <div className={g.tabs} role="tablist" aria-label={t('guide.switcher.methodLabel')}>
                  <button
                    type="button"
                    role="tab"
                    className={g.tab}
                    aria-selected={pathTab === 'inPlace'}
                    onClick={() => { setPathTab('inPlace'); }}
                  >
                    {t('guide.device.inPlaceTab')}
                  </button>
                  <button
                    type="button"
                    role="tab"
                    className={g.tab}
                    aria-selected={pathTab === 'image'}
                    onClick={() => { setPathTab('image'); }}
                  >
                    {t('guide.device.imageTab')}
                  </button>
                </div>
                <span className={g.methodDetail}>
                  {pathTab === 'inPlace' ? inPlaceStageLede : w['image.lede']}
                </span>
              </div>

              {pathTab === 'inPlace' ? (
                <Note tone="info" title={t('guide.device.inPlaceTab')}>
                  {inPlaceConfirmLede} {inPlaceCoverNote}
                </Note>
              ) : (
                <Note tone="turn" title={w['confirm.title']}>
                  {w['confirm.lede']}
                </Note>
              )}
            </section>

            <section id="fastboot" className={g.section} aria-labelledby="fastboot-h">
              <div className={g.sectionHead}>
                <h2 id="fastboot-h">{t('guide.device.fastbootTitle', { the: frame.the })}</h2>
                <p>{fastbootLede}</p>
              </div>

              {frame.recovery && (
                <div className={g.phoneStage}>
                  <RecoveryStage data={frame.recovery} pose="play" lamp={{ height: 0.56 }} />
                </div>
              )}

              <div className={x.ticksWrap}>
                <Instructions key={pathTab} steps={fastbootSteps.map((step) => frameRich(forReader(step, info.handheld)))} label={t('connect.steps')} />
              </div>

              <ChromePromptPicture
                listed={listed}
                sentence={t('guide.prompt.sentence', { listed })}
              />

              <GuideHandoff
                compact
                showQr={false}
                eyebrow={t('guide.usbStart.eyebrow')}
                body={
                  info.handheld
                    ? t('guide.usbStart.bodyHandheld', { pick: listed })
                    : t('guide.usbStart.bodyComputer', { pick: listed })
                }
                info={info}
              />

              {frame.drivers && (
                <Collapsible.Root open={helpOpen} onOpenChange={setHelpOpen} className={g.disclosure}>
                  <Collapsible.Trigger className={g.quietLink}>
                    {helpOpen ? t('guide.drivers.hide') : t('guide.drivers.show')}
                  </Collapsible.Trigger>
                  <Collapsible.Content className={g.disclosureBody}>
                    {frame.drivers.win && <DriverNote os="win" line={forReader(frame.drivers.win, info.handheld)} guide={frame.drivers.guide} />}
                    {frame.drivers.linux && <DriverNote os="linux" line={forReader(frame.drivers.linux, info.handheld)} guide={frame.drivers.guide} />}
                  </Collapsible.Content>
                </Collapsible.Root>
              )}
            </section>

            <section id="install" className={g.section} aria-labelledby="install-h">
              <div className={g.sectionHead}>
                <h2 id="install-h">{t('guide.install.title')}</h2>
                <p>{pathTab === 'inPlace' ? inPlaceStageLede : w['image.lede']}</p>
              </div>
              {pathTab === 'inPlace' ? (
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
                      <b>{t('guide.device.secondFastboot')}</b>
                      <span className={g.mNote}>{secondFastbootSteps.map((s) => s.replace(/\*\*/g, '')).join(' ')}</span>
                    </span>
                  </li>
                  <li>
                    <span className={g.mNum} aria-hidden="true">4</span>
                    <span>
                      <b>{t('guide.device.afterCopy')}</b>
                      <span className={g.mNote}>{inPlaceAppLede}</span>
                    </span>
                  </li>
                </ol>
              ) : (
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
                        <b>{t('wizard.rail.install')}</b>
                        <span className={g.mNote}>{forReader(w['adb.firstStart'] ?? '', info.handheld)}</span>
                      </span>
                    </li>
                  </ol>
                  {imageCredits.map((c) => <Credit key={c.id} c={c} built="image" />)}
                  {w['image.vendor'] && <p className="small">{w['image.vendor']}</p>}
                </>
              )}
              <Note tone="info" title={t('guide.device.appNote')}>
                {forReader(w['app.connectHelp'] ?? w['app.pick.release'] ?? '', info.handheld)}
              </Note>
            </section>

            <section id="setup" className={g.section} aria-labelledby="setup-h">
              <div className={g.sectionHead}>
                <h2 id="setup-h">{t('wizard.rail.setUp')}</h2>
                <p>{t('guide.setup.lede')}</p>
              </div>
              <div className={g.plainCards}>
                {std.steps.map((stepId) => {
                  const detail = setupStepCopy(t, stepId);
                  if (!detail) return null;
                  return (
                    <div key={stepId} className={g.plainCard}>
                      <b>{detail.title}</b>
                      <span>{detail.body}</span>
                    </div>
                  );
                })}
              </div>
            </section>

            <section id="undo" className={g.section} aria-labelledby="undo-h">
              <div className={g.sectionHead}>
                <h2 id="undo-h">{t('image.wayBack')}</h2>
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

const SWITCH = 'USB debugging';
const pageOf = (p: UsbPlace) => (p.path.at(-1) === SWITCH ? p.path.slice(0, -1) : p.path);

/** Reading guide for any USB-debugging Android UsbFrame. */
export function UsbReadingGuide({
  dev,
  base,
  support,
  initialSection,
}: {
  dev: UsbFrame;
  base: string;
  support?: InstallSupport;
  initialSection?: string;
}) {
  const t = useKilnT();
  const phone = usePhone();
  const info = useGuideClient(dev.id, support);
  const inst = useInstaller(dev.id);
  const [brandId, setBrandId] = useState(() => dev.brands[0]?.id ?? 'other');
  const steps = useMemo(
    () => dev.identifyPicked(brandId === 'other' ? undefined : brandId).steps,
    [dev, brandId],
  );
  const one = steps.debugging.length === 1;
  const first = steps.debugging[0];
  const onDeviceHref = dev.onDevice ? `${base}/${dev.onDevice.route}` : undefined;
  const onDeviceFullUrl = onDeviceHref
    ? `${info.url.replace(new RegExp(`${base.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}.*$`), '')}${withBase(onDeviceHref)}`
    : info.url;
  const sectionIds = useMemo(() => ['prepare', 'debug', 'allow', 'permissions', 'undo'] as const, []);
  const { active, jump } = useActiveSection(sectionIds, initialSection);

  useEffect(() => {
    document.title = t('guide.title.docInstall', { name: dev.name });
  }, [dev.name, t]);

  const railSteps: RailStep[] = [
    { name: t('wizard.rail.panel'), mark: 'todo', go: { href: '/' } },
    { name: t('guide.rail.prepare'), mark: active === 'prepare' ? 'now' : 'todo', go: { run: () => jump('prepare') } },
    { name: t('guide.rail.debug'), mark: active === 'debug' ? 'now' : 'todo', go: { run: () => jump('debug') } },
    { name: t('guide.rail.allow'), mark: active === 'allow' ? 'now' : 'todo', go: { run: () => jump('allow') } },
    { name: t('guide.rail.permissions'), mark: active === 'permissions' ? 'now' : 'todo', go: { run: () => jump('permissions') } },
    { name: t('image.wayBack'), mark: active === 'undo' ? 'now' : 'todo', go: { run: () => jump('undo') } },
  ];

  const desktopStage = !phone && active === 'permissions'
    ? <PanelStage frameId={dev.id} awake lamp={{ height: 1, cool: true }} />
    : (
      <UplightStageFrame lamp={{ height: 0.72 }}>
        <UsbGuide />
      </UplightStageFrame>
    );

  const grants = Object.entries(dev.grants).filter((entry): entry is [string, NonNullable<typeof entry[1]>] => Boolean(entry[1]));

  return (
    <Shell readOnly steps={railSteps} level={0} stage={desktopStage}>
      <article className={g.guide}>
        <header className={g.head}>
          <span className={g.eyebrow}>
            <i className={`${g.dot} ${g.dotInfo}`} aria-hidden="true" />
            {t('guide.eyebrow.install', { name: dev.name })}
          </span>
          <h1>{t('guide.title.installThe', { the: dev.the })}</h1>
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

        <section id="prepare" className={`${g.section} ${g.sectionFirst}`} aria-labelledby="prepare-h">
          <div className={g.sectionHead}>
            <h2 id="prepare-h">{t('picker.needs')}</h2>
            <p>
              {t('usb.find.needs', { needs: dev.needs.release })}
              {dev.onDevice?.lines.legacy && dev.onDevice.lines.legacy !== dev.onDevice.lines.generic ? ` ${t('guide.tablet.legacyNote')}` : ''}
            </p>
          </div>
          <ul className={g.needsList}>
            <li>{info.handheld ? t('guide.tablet.browserHandheld') : t('guide.tablet.browserComputer')}</li>
            {(inst?.picker?.needs ?? []).map((item) => <li key={item}>{forReader(item, info.handheld)}</li>)}
          </ul>
          {inst?.picker?.wayBack && (
            <div className={g.wayBackBox}>
              <b>{t('image.wayBack')}</b>
              <p>{inst.picker.wayBack}</p>
            </div>
          )}
        </section>

        <section id="debug" className={g.section} aria-labelledby="debug-h">
          <div className={g.sectionHead}>
            <h2 id="debug-h">{t('usb.debug.title')}</h2>
            <p>{t('usb.debug.lede', { the: dev.the })}</p>
          </div>

          {!dev.prepared && (
            <div className={g.switcher}>
              <span className={g.switcherLabel}>{t('guide.switcher.brand')}</span>
              <div className={g.tabs} role="tablist" aria-label={t('guide.switcher.brandLabel')}>
                {dev.brands.map((b) => (
                  <button
                    key={b.id}
                    type="button"
                    role="tab"
                    className={g.tab}
                    aria-selected={b.id === brandId}
                    onClick={() => { setBrandId(b.id); }}
                  >
                    {b.name}
                  </button>
                ))}
                <button
                  type="button"
                  role="tab"
                  className={g.tab}
                  aria-selected={brandId === 'other'}
                  onClick={() => { setBrandId('other'); }}
                >
                  {t('usb.brand.other')}
                </button>
              </div>
            </div>
          )}

          <ol className="num">
            <li>
              <b>{t('usb.debug.open')}</b> <Path path={steps.unlock.path} />
              <small>{rich(t, 'usb.debug.tap', { tap: <b>{steps.unlock.tap}</b> })}{steps.unlock.note && <> {forReader(steps.unlock.note, info.handheld)}</>}</small>
            </li>
            <li>
              <b>{t('usb.debug.then')}</b> {one && first && <Path path={pageOf(first)} />}
              {!one && (
                <ul className="when">
                  {steps.debugging.map((p) => (
                    <li key={p.path.join('/')}>{p.when && <span className="small">{p.when}: </span>}<Path path={pageOf(p)} /></li>
                  ))}
                </ul>
              )}
              <small>
                {rich(t, 'usb.debug.turnOn', { switch: <b>{SWITCH}</b> })}
                {steps.debugging.map((p) => p.note).filter(Boolean).map((n) => ` ${forReader(n!, info.handheld)}`).join('')}
              </small>
            </li>
          </ol>

          <p className="small">
            {rich(t, 'usb.debug.sources', {
              sources: steps.sources.map((src, i) => (
                <span key={src.href}>
                  {i > 0 && ` ${t('usb.debug.and')} `}
                  <a className="link" href={src.href} target="_blank" rel="noreferrer">{src.title.split(':')[0]}</a>
                </span>
              )),
            })}
          </p>
        </section>

        <section id="allow" className={g.section} aria-labelledby="allow-h">
          <div className={g.sectionHead}>
            <h2 id="allow-h">{t('usb.allow.title', { the: dev.the })}</h2>
            <p>{forReader(cap(t('usb.allow.lede', { the: dev.the })), info.handheld)}</p>
          </div>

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
        </section>

        <section id="permissions" className={g.section} aria-labelledby="permissions-h">
          <div className={g.sectionHead}>
            <h2 id="permissions-h">{t('guide.tablet.grantsTitle')}</h2>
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
            <Note tone="info" title={t('guide.tablet.screenLockTitle')}>{dev.screenLock.line}</Note>
          )}
        </section>

        <section id="undo" className={g.section} aria-labelledby="undo-h">
          <div className={g.sectionHead}>
            <h2 id="undo-h">{t('image.wayBack')}</h2>
            <p>{t('usb.find.undoLede', { the: dev.the })}</p>
          </div>
          <p className="small">{t('guide.tablet.uninstallNote')}</p>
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
  support,
}: {
  frame: StandardFrame;
  base: string;
  support?: InstallSupport;
}) {
  const t = useKilnT();
  const info = useGuideClient(frame.id, support);
  const the = frame.the ?? `the ${frame.short}`;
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
            ? (info.handheld ? t('guide.banner.bodyHandheld', { the }) : t('guide.banner.bodyComputer', { the }))
            : t('browser.https.body')}
          info={info}
        />

        <section id="setup" className={`${g.section} ${g.sectionFirst}`} aria-labelledby="setup-h">
          <div className={g.sectionHead}>
            <h2 id="setup-h">{t('wizard.rail.setUp')}</h2>
            <p>{t('guide.setup.lede')}</p>
          </div>
          <div className={g.plainCards}>
            {frame.steps.map((stepId) => {
              const detail = setupStepCopy(t, stepId);
              if (!detail) return null;
              return (
                <div key={stepId} className={g.plainCard}>
                  <b>{detail.title}</b>
                  <span>{detail.body}</span>
                </div>
              );
            })}
          </div>
        </section>

        <footer className={g.guideFoot}>
          <Link className={g.quietLink} href="/">{t('guide.foot.allPanels')}</Link>
          <Link className={g.quietLink} href={base}>{t('guide.install.link')}</Link>
        </footer>
      </article>
    </Shell>
  );
}
