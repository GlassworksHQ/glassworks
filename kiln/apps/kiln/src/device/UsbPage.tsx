'use client';
// An Android device over USB debugging, the engine's page for a UsbFrame (issue 621; first built for /android, issue
// 403). The screens are the approved mockup's (maintainer, 2026-11-17): the device named or its brand asked, the brand's
// steps to turn on USB debugging, Allow on the device, the install with each grant read back, then the standard flow,
// whose Done carries the frame card or "untested device". Off unless the address has ?apk=release (the newest release
// of the frame's line) or ?apk=local (a file from this computer), or a demo, until its frame.json makes it installable
// (usbOpen). The frame's words, brands and grants come from its data and its code (kiln-core UsbFrame).
import { withBase } from '../basePath';
import { useDisplayFrame } from '../i18n/frameNames';
import { StoppedInstall } from '../report/CheckDetails';
import { UsbGuide, UsbSources } from './UsbGuide';
import { useUsbSetupGuide } from './UsbSetupGuide';
import { ConnectAction } from '../components/ConnectSteps';
import x from '../wizard/screens.module.css';
import { brandWhy, useUsbSteps } from './usbMenu';
import { Outcome } from '../components/Outcome';
import { loadOrCreateAdbKey } from '@glassworks/adb';
import { fmtSize, webUsbDevices, type SilentWords, type UsbApp, type UsbFrame, type UsbGrant, type UsbIdentified, type UsbInstalled, type UsbPhase, type UsbSilentUpdates, type UsbSim, type UsbUndoLeft } from '@glassworks/kiln-core';
import type { FrameDesign } from '@glassworks/frame-card';
import * as Collapsible from '@radix-ui/react-collapsible';
import * as RadioGroup from '@radix-ui/react-radio-group';
import Link from 'next/link';
import { usePathname } from 'next/navigation';
import { Fragment, createContext, useCallback, useContext, useEffect, useRef, useState, useSyncExternalStore } from 'react';
import { wifiSsid } from '@glassworks/app-adb';
import { INSTALLERS } from '@glassworks/frames/catalog';
import { sessionProgress } from './imageSession';
import { standardData, type StandardFrame } from '../standard/frame';
import { StandardSession } from '../standard/session';
import { StandardRoutes } from '../standard/StandardWizard';
import { status, stepOf, type Step } from '../wizard/routes';
import { Browser } from '../wizard/screens';
import type { Entry } from '../wizard/registry';
import { appDiagnostic } from '../report/sessionDiagnostic';
import { Shell, useBrowserChip } from '../components/Shell';
import { useInstallSupport } from '../components/browserSupport';
import { UsbReadingGuide } from '../components/ReadingGuide';
import { DeviceStage, StackStage, UplightStageFrame } from '../components/UplightStage';
import { WrongFrameDialog } from '../components/WrongFrameDialog';
import { Foot, NavContext, type Go } from '../components/Nav';
import { FilePick } from '../components/FilePick';
import { usbStageTruth } from '../wizard/truth';
import { Hands, Note, Problem, Progress, type ProgressRow } from '../components/Kit';
import { SilentUpdates } from '../components/SilentUpdates';
import { FRAMES, MEASURED, RENDERS } from '../frames/catalog';
import { adbKeyHolder, webUsbAdb } from './DevicePage';
import type { RailMark, RailStep } from '../wizard/state';
import { ReleaseRow } from '../release/ReleaseRow';
import { registry } from '../wizard/registry';
import { keptUsb } from './usbActivity';
import { USB_DEMOS, usbDemo, type UsbDemo } from './usbDemo';
import { ScreenLockBlock } from './ScreenLockBlock';
import { ReportButton } from '../report/ReportDialog';
import { StarOnGitHub } from '../components/StarOnGitHub';
import { usbPrefill } from '../report/prefill';
import { OnDevicePage } from './onDevice/OnDevicePage';
import { UsbSession, usbMode, usbOpen, type Device, type UsbState } from './usbSession';
import { isBetaRelease, type ApkFrom } from '../release/apk';
import { cap, useLanguage, useText } from '../i18n/I18n';
import { kilnText as t, useKilnT } from '../i18n/kiln';
import { rich } from '../i18n/rich';
import './usb.css';

/** The frame the screens are for: its words, brands and grants. */
const UsbFrameContext = createContext<UsbFrame | undefined>(undefined);
const useDevice = (): UsbFrame => useContext(UsbFrameContext)!;

const DEMO_ON = process.env.NODE_ENV === 'development' || process.env.NEXT_PUBLIC_KILN_DEMO === '1';
const SITE = 'https://www.glassworks.dev/frames';

/** The release list and Refract, from the page (a bare `fetch` held by an object is an illegal invocation). */
const releaseRoute = (...a: Parameters<typeof fetch>) => fetch(...a);

function realSession(dev: UsbFrame, base: string, on: boolean, from: ApkFrom = 'local', handOver?: (p: Device, installed: UsbInstalled) => void): UsbSession {
  if (!on) return new UsbSession({ frame: dev, findUsb: () => Promise.reject(new Error('off')), connect: () => Promise.reject(new Error('off')) }, false);
  const keys = adbKeyHolder(loadOrCreateAdbKey);
  // the browser's list once, then the picked device again with no list while it refuses the key (adbAsk.ts)
  const adb = webUsbAdb(keys, Number.POSITIVE_INFINITY);
  return new UsbSession({
    frame: dev,
    // no filter: before USB debugging is on, the device shows only as itself (charging or file transfer)
    findUsb: async () => {
      const d = await navigator.usb.requestDevice({ filters: [] });
      if (dev.prepared && !d.configurations.some((c) => c.interfaces.some((i) => i.alternates.some((a) =>
        a.interfaceClass === 255 && a.interfaceSubclass === 66 && a.interfaceProtocol === 1)))) {
        throw new Error(dev.prepared.missing);
      }
      return { vendorId: d.vendorId, ...(d.productName ? { productName: d.productName } : {}) };
    },
    connect: () => adb.request(dev.prepared && !dev.prepared.allowPrompt ? { authMs: 15_000 } : undefined),
    reopen: adb.reopen,
    picked: adb.picked,
    ...(from === 'release' ? { release: releaseRoute } : {}),
    handOver: (p, i) => { handOver?.(p, i); },
    progress: sessionProgress(`kiln:device:${base}:app`),
  }, true);
}

/** Device, Connect, Install (or Undo), Set up, Done: where the person is on them. */
function rail(s: UsbState, guided: boolean): RailStep[] {
  const names = s.flow === 'undo'
    ? [t('usb.rail.device'), t('wizard.rail.connect'), t('app.rail.undo'), t('wizard.rail.done')]
    : [t('usb.rail.device'), t('wizard.rail.connect'), t('wizard.rail.install'), t('wizard.rail.setUp'), t('wizard.rail.done')];
  const last = s.phases.at(-1);
  const working = s.flow === 'install' && last?.step === 'handoff' ? 3 : 2;
  const started = s.flow === 'undo' ? s.undoStarted : s.phases.length > 0 || !!s.plan;
  const at = s.screen === 'done' ? names.length
    : s.screen === 'working' ? working
    : s.screen === 'error' ? (started ? working : 1)
    : guided || s.screen === 'debug' || s.screen === 'allow' ? 1 : 0;
  const turn = (s.screen === 'allow' && !s.connectError) || (s.screen === 'working' && (!!s.hand || (last?.step === 'home' && !!last.pick)));
  return names.map((name, i): RailStep => {
    const mark: RailMark = i < at ? 'done' : i > at ? 'todo' : s.screen === 'error' ? 'bad' : turn ? 'turn' : 'now';
    return { name, mark };
  });
}

function level(s: UsbState): number {
  if (s.screen === 'done') return 4;
  if (s.screen === 'working') return s.granted ? 3 : 2;
  return 0;
}

const frameOf = (i?: UsbIdentified): FrameDesign | undefined => (i?.model?.frame ? FRAMES.find((f) => f.id === i.model!.frame) : undefined);

/** What Kiln calls the device: the model it knows, else what adb or USB said, else its brand. */
function deviceName(dev: UsbFrame, s: UsbState): string {
  const d = s.plan?.device;
  return s.identified?.model?.name ?? (d ? `${d.manufacturer} ${d.model}`.trim() : undefined) ?? s.usbName ?? s.identified?.brand?.name ?? dev.short;
}

function Log({ s }: { s: UsbState }) {
  const t = useKilnT();
  const [open, setOpen] = useState(false);
  return (
    <Collapsible.Root open={open} onOpenChange={setOpen} className="tech">
      <Collapsible.Trigger className="link">{open ? t('log.hide') : t('log.show')}</Collapsible.Trigger>
      <Collapsible.Content className="tech">
        <pre className="rawlog">{[...s.log].reverse().join('\n') || t('log.empty')}</pre>
      </Collapsible.Content>
    </Collapsible.Root>
  );
}

function Off() {
  const t = useKilnT();
  const dev = useDevice();
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{dev.off.title}</h2>
      <p className="lede">{t('usb.off.lede')}</p>
      <Foot back={null}>
        <a className="btn ghost" href={dev.off.follow}>{t('usb.off.follow')}</a>
        <Link className="btn ghost" href="/">{t('device.off.pick')}</Link>
      </Foot>
    </section>
  );
}

/** The APK: the newest release's, checked, or (test only) a file from this computer. */
function ApkField({ s, session }: { s: UsbState; session: UsbSession }) {
  const t = useKilnT();
  const tx = useText();
  const dev = useDevice();
  const load = useCallback(() => { void session.loadRelease(); }, [session]);
  if (s.flow === 'undo') return null;
  if (s.release) return (
    <>
      {!usbOpen(dev) && <span className="row"><span className="pill soon">{t('usb.testOnly')}</span></span>}
      <ReleaseRow r={s.release} line={dev.apk.line} what={dev.app} device={dev.the} apkError={s.apk?.error} load={load} />
      {s.apk?.error && <span className="status err" role="alert">{tx(s.apk.error)}.</span>}
    </>
  );
  return (
    <div className="well">
      <div className="grow">
        <span className="row"><span className="pill soon">{t('usb.testOnly')}</span><span className="small">{t('usb.apk.choose')}</span></span>
        <FilePick
          label={t('app.apkFile')}
          accept=".apk,application/vnd.android.package-archive"
          fileName={s.apk?.name}
          onFile={(f) => { void session.pickApk(f.name, f.arrayBuffer().then((b) => new Uint8Array(b))); }}
        />
        {s.apk?.sha256 && <>
          <span className="small">{s.apk.name} · {s.apk.package ?? t('app.noPackage')} · {fmtSize(s.apk.size)}</span>
          <span className="small">SHA-256 <code className="sha" title={s.apk.sha256}>{s.apk.sha256.slice(0, 12)}…{s.apk.sha256.slice(-12)}</code></span>
        </>}
        {s.apk?.error && <span className="status err" role="alert">{tx(s.apk.error)}.</span>}
      </div>
    </div>
  );
}

/** The frame's page that downloads its APK from the device's own browser, no USB (installer.json `onDevice`), if it has one. */
function onDeviceHref(dev: UsbFrame, base?: string): string | undefined {
  return dev.onDevice && base !== undefined ? `${base}/${dev.onDevice.route}` : undefined;
}

function UsbConnectActions({ guided, back, busy, secondary, children }: {
  guided: boolean; back: Go; busy?: boolean; secondary?: React.ReactNode; children: React.ReactNode;
}) {
  const t = useKilnT();
  const dev = useDevice();
  if (!guided) return <Foot back={back} busy={busy}>{children}</Foot>;
  return (
    <>
      <ConnectAction hint={rich(t, 'connect.ask', { pick: <code>{dev.short}</code> })}>{children}</ConnectAction>
      <div className={x.connectFoot}>
        <Foot keepOrder back={back} busy={busy}>{secondary}</Foot>
      </div>
    </>
  );
}

function Find({ s, session, base, instructions }: { s: UsbState; session: UsbSession; base?: string; instructions?: React.ReactNode }) {
  const t = useKilnT();
  const tx = useText();
  const dev = useDevice();
  const { uplight } = useContext(NavContext);
  const apk = onDeviceHref(dev, base);
  const undo = s.flow === 'undo';
  const switchFlow = (
    <button type="button" className={instructions ? `btn ghost ${x.quietPhoto}` : 'link'} onClick={() => { session.setFlow(undo ? 'install' : 'undo'); }}>
      {undo ? t('usb.find.install') : t('usb.find.undo')}
    </button>
  );
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{s.flow === 'undo' ? t('usb.find.undoTitle', { the: dev.the }) : t('usb.find.title', { the: dev.the })}</h2>
      <p className="lede">{instructions
        ? (undo ? dev.prepared?.undoNote ?? t('usb.prepared.undoNote') : dev.prepared?.note ?? t('usb.whatKilnDoes'))
        : dev.prepared ? (undo && dev.prepared.undoIntro ? dev.prepared.undoIntro : dev.prepared.intro)
        : undo ? t('usb.find.undoLede', { the: dev.the }) : t('usb.find.cable', { the: dev.the })}</p>
      {!uplight && <UsbGuide />}
      <ApkField s={s} session={session} />
      {s.flow === 'install' && isBetaRelease(s.release) && <p className="small">{t('release.beta')}</p>}
      {instructions}
      {s.flow === 'install' && dev.prepared && !instructions && <p className="small">{dev.prepared.note ?? t('usb.find.prepared')}</p>}
      {s.flow === 'install' && !dev.prepared && <p className="small">{t('usb.find.needs', { needs: s.release ? dev.needs.release : dev.needs.local })} {t('usb.whatKilnDoes')}</p>}
      {(!instructions || (!undo && apk)) && <div className="usb-options">
        {!undo && apk && <Link className="link" href={apk}>{t('usb.downloadApk')}</Link>}
        {!dev.prepared && <button type="button" className="link" onClick={() => { session.brands(); }}>{t('usb.find.brand')}</button>}
        {!instructions && switchFlow}
      </div>}
      {s.changed && <p className="small">{t('usb.find.changed', { the: dev.the })}</p>}
      {s.finding && <p className="status work" role="status">{t('usb.find.picking', { the: dev.the })}</p>}
      {s.findError && <p className="status err" role="alert">{tx(s.findError)}</p>}
      <UsbConnectActions guided={!!instructions} back={{ href: '/' }} busy={s.finding} secondary={switchFlow}>
        <button type="button" className="btn ember" disabled={s.finding} onClick={() => void session.find()}>{t('usb.find.button')}</button>
      </UsbConnectActions>
    </section>
  );
}

function Named({ s, session }: { s: UsbState; session: UsbSession }) {
  const t = useKilnT();
  const tx = useText();
  const dev = useDevice();
  const i = s.identified!;
  const f = frameOf(i);
  const who = i.model?.name ?? i.brand?.name ?? deviceName(dev, s);
  const lede = f ? `${f.brand ?? i.brand?.name} · ${t(`frame.kindIn.${f.kind}`)}.` : i.model ? t('usb.named.untested', { brand: i.brand?.name ?? '' }) : t('usb.named.brandOnly');
  const blocked = session.blocked();
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{dev.prepared ? t('usb.named.checkSelected') : t('usb.named.title', { who })}</h2>
      {dev.prepared ? <p className="lede">{s.flow === 'undo' && dev.prepared.undoConfirm ? dev.prepared.undoConfirm : dev.prepared.confirm}</p> : <p className="lede">{lede} {s.flow === 'undo' ? t('usb.named.nextRemove') : t('usb.named.nextInstall')}</p>}
      <div className={f ? 'split' : undefined}>
        {f && (
          <div className="fc">
            {!dev.prepared?.walkthrough && RENDERS[f.id] && <img className="ph" src={RENDERS[f.id]} alt="" />}
            <div className="spread"><b>{f.name}</b><span className="pill soon">{t(`frame.stage.${f.status}`)}</span></div>
            <span className="kind">{t(`frame.kind.${f.kind}`)}</span>
          </div>
        )}
        <div className="small what"><span>{t('usb.named.what')}</span><span className="muted">{s.flow === 'undo' && dev.prepared?.undoNote ? dev.prepared.undoNote : t('usb.whatKilnDoes')}</span></div>
      </div>
      <ApkField s={s} session={session} />
      {blocked && s.apk && <p className="status err" role="alert">{tx(blocked)}</p>}
      <Foot back={{ run: () => session.restart() }}>
        {!dev.prepared && <button type="button" className="btn ghost" onClick={() => session.brands()}>{t('usb.named.notRight')}</button>}
        <button type="button" className="btn ember" disabled={!!blocked} onClick={() => session.toSteps()}>{t('common.continue')}</button>
      </Foot>
    </section>
  );
}


function Brand({ s, session }: { s: UsbState; session: UsbSession }) {
  const t = useKilnT();
  const tx = useText();
  const dev = useDevice();
  const blocked = session.blocked();
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{t('usb.brand.title')}</h2>
      <p className="lede">{s.identified?.why ? brandWhy(t, s.identified.why) : t('usb.brand.lede')}</p>
      <RadioGroup.Root className="brands" value={s.brand ?? ''} onValueChange={(v) => session.pickBrand(v)} aria-labelledby="h">
        {dev.brands.map((b) => (
          <RadioGroup.Item key={b.id} value={b.id} className="brand-pick">{b.name}</RadioGroup.Item>
        ))}
        <RadioGroup.Item value="other" className="brand-pick">{t('usb.brand.other')}<small>{t('usb.brand.otherSteps')}</small></RadioGroup.Item>
      </RadioGroup.Root>
      <ApkField s={s} session={session} />
      {blocked && s.apk && <p className="status err" role="alert">{tx(blocked)}</p>}
      {!s.brand && <p className="small">{t('usb.brand.pickOne')}</p>}
      <Foot back={{ run: () => session.back() }}>
        <button type="button" className="btn ember" disabled={!s.brand || !!blocked} onClick={() => session.chooseBrand()}>{t('common.continue')}</button>
      </Foot>
    </section>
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

function Debug({ s, session, instructions }: { s: UsbState; session: UsbSession; instructions?: React.ReactNode }) {
  const t = useKilnT();
  const tx = useText();
  const dev = useDevice();
  const own = useUsbSteps();
  if (dev.prepared) return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{s.flow === 'undo' ? t('usb.prepared.undoTitle') : instructions ? dev.connect.title : t('usb.prepared.title')}</h2>
      <p className="lede">{instructions
        ? (s.flow === 'undo' ? dev.prepared.undoNote ?? t('usb.prepared.undoNote') : t('usb.whatKilnDoes'))
        : s.flow === 'undo' && dev.prepared.undoConfirm ? dev.prepared.undoConfirm : dev.prepared.confirm}</p>
      {instructions}
      {s.flow === 'undo' && !instructions && <p className="small">{dev.prepared.undoNote ?? t('usb.prepared.undoNote')}</p>}
      {s.connectError && <p className="status err" role="alert">{tx(s.connectError)}</p>}
      <UsbConnectActions guided={!!instructions} back={{ run: () => { session.backFromSteps(); } }}>
        <button type="button" className="btn ember" onClick={() => void session.connect()}>{s.flow === 'undo' ? t('usb.prepared.connectUndo') : t('usb.prepared.connectInstall')}</button>
      </UsbConnectActions>
    </section>
  );
  if (!s.identified) return null;
  const st = own(s.identified.steps);
  const one = st.debugging.length === 1;
  const first = st.debugging[0];
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{t('usb.debug.title')}</h2>
      <p className="lede">{t('usb.debug.lede', { the: dev.the })}</p>
      <ol className="num">
        <li><b>{t('usb.debug.open')}</b> <Path path={st.unlock.path} />
          <small>{rich(t, 'usb.debug.tap', { tap: <b>{st.unlock.tap}</b> })}{st.unlock.note && <> {st.unlock.note}</>}</small>
        </li>
        <li><b>{t('usb.debug.then')}</b> {one && first && <Path path={first.path} />}
          {!one && (
            <ul className="when">
              {st.debugging.map((p) => <li key={p.path.join('/')}>{p.when && <span className="small">{p.when}: </span>}<Path path={p.path} /></li>)}
            </ul>
          )}
          <small>{rich(t, 'usb.debug.turnOn', { switch: <b>{st.turnOn}</b> })}{st.debugging.map((p) => p.note).filter(Boolean).map((n) => ` ${n}`).join('')}</small>
        </li>
      </ol>
      {st.english && <p className="small">{t('usb.menu.english')}</p>}
      {s.connectError && <p className="status err" role="alert">{tx(s.connectError)}</p>}
      <UsbSources sources={st.sources} />
      <Foot back={{ run: () => session.backFromSteps() }}>
        <button type="button" className="btn ghost" onClick={() => session.brands()}>{t('usb.debug.different')}</button>
        <button type="button" className="btn ember" onClick={() => void session.connect()}>{t('usb.debug.on')}</button>
      </Foot>
    </section>
  );
}

function Allow({ s, session, instructions }: { s: UsbState; session: UsbSession; instructions?: React.ReactNode }) {
  const t = useKilnT();
  const tx = useText();
  const dev = useDevice();
  const [help, setHelp] = useState(false);
  const paired = !!dev.prepared && !dev.prepared.allowPrompt;
  return (
    <section className="card" aria-labelledby="h">
      {paired ? <>
        <h2 id="h">{t('usb.allow.paired')}</h2>
        <p className="lede">{s.flow === 'undo' && dev.prepared?.undoConfirm ? dev.prepared.undoConfirm : dev.prepared?.confirm}</p>
      </> : <>
        <span className="turn-label"><span className="pulse" />{t('wizard.yourTurn')}</span>
        <h2 id="h">{t('usb.allow.title', { the: dev.the })}</h2>
        <p className="lede">{cap(t('usb.allow.lede', { the: dev.the }))}</p>
        {instructions}
        {!dev.prepared?.walkthrough && <div className="tab" aria-hidden="true">
          <div className="scr">
            <div className="dlg">
              <b>{t('usb.allow.mock.title')}</b>
              <span>{t('usb.allow.mock.fingerprint')}</span>
              <span className="cb"><i />{t('usb.allow.mock.always')}</span>
              <div className="acts"><span>{t('usb.allow.mock.cancel')}</span><span className="ring">{t('usb.allow.mock.allow')}</span></div>
            </div>
          </div>
        </div>}
      </>}
      {s.connectError && <p className="status err" role="alert">{tx(s.connectError)}</p>}
      <Collapsible.Root open={help} onOpenChange={setHelp} className="tech">
        <Collapsible.Content>
          <ul className="tips">
            <li>{t('usb.allow.tip.pick', { the: dev.the })}</li>
            <li>{rich(t, 'usb.allow.tip.replug', { tryAgain: <b>{t('common.tryAgain')}</b> })}</li>
            {!paired && <li>{dev.prepared?.walkthrough ? dev.prepared.intro : t('usb.allow.tip.toggle')}</li>}
            <li>{rich(t, 'usb.allow.tip.otherTool', { cmd: <code>adb kill-server</code> }, { the: dev.the })}</li>
          </ul>
        </Collapsible.Content>
        {/* Back to the steps once the ask has stopped (a refusal, nothing picked): not while it still waits for the tap */}
        <Foot back={s.connectError ? { run: () => session.backToSteps() } : null} backLabel={t('usb.allow.back')}>
          <Collapsible.Trigger className="btn ghost">{t('usb.allow.nothing')}</Collapsible.Trigger>
          {s.connectError
            ? <button type="button" className="btn ember" onClick={() => void session.connect()}>{t('common.tryAgain')}</button>
            : <span className="chip inline"><span className="pulse" />{t('usb.allow.waiting', { the: dev.the })}</span>}
        </Foot>
      </Collapsible.Root>
    </section>
  );
}

type RowId = 'read' | 'apk' | 'grant' | 'start' | 'home' | 'handoff';
/** Each row: as a step still to come (`step`), while it runs (`doing`), and once done (`done`). */
const ROWS: { id: RowId; step: () => string; doing: () => string; done: () => string }[] = [
  { id: 'read', step: () => t('usb.row.read'), doing: () => t('usb.row.read.doing'), done: () => '' },
  { id: 'apk', step: () => t('image.confirm.install'), doing: () => t('firing.title'), done: () => t('usb.row.apk.done') },
  { id: 'grant', step: () => t('usb.row.grant'), doing: () => t('usb.row.grant.doing'), done: () => t('usb.row.grant.done') },
  { id: 'start', step: () => t('app.row.start'), doing: () => t('usb.row.start.doing'), done: () => t('usb.row.start.done') },
  { id: 'home', step: () => t('usb.row.home'), doing: () => t('usb.row.home.doing'), done: () => t('usb.row.home.done') },
  { id: 'handoff', step: () => t('usb.row.handoff'), doing: () => t('usb.row.handoff.doing'), done: () => t('usb.row.handoff.done') },
];
const rowOf = (p: UsbPhase): RowId => (p.step === 'updates' || p.step === 'granted' ? 'grant' : p.step);

/** A grant's words, from the frame; one its recipe added since, by its own id. */
const grantText = (dev: UsbFrame, what: string) => dev.grants[what] ?? { name: what, without: t('usb.grant.off', { what }) };

function GrantList({ grants, updates }: { grants: UsbGrant[]; updates?: UsbSilentUpdates }) {
  const t = useKilnT();
  const dev = useDevice();
  const shown = grants.filter((g) => g.result !== 'not-asked' || g.what === 'camera');
  return (
    <div className="grants">
      {shown.map((g) => (
        <div key={g.what}>{grantText(dev, g.what).name}
          {g.result === 'granted' ? <i className="y">{t('usb.grant.on')}</i> : g.result === 'refused' ? <i className="w" title={g.detail}>{t('usb.grant.refused')}</i> : <i className="n">{t('usb.grant.notAsked')}</i>}
        </div>
      ))}
      {updates && updates.state !== 'not-asked' && (
        <div>{t('usb.grant.updates')}
          {updates.state === 'allowed' ? <i className="y">{t('usb.grant.on')}</i> : updates.state === 'refused' ? <i className="w" title={updates.detail}>{t('usb.grant.refused')}</i> : <i className="n">{updates.state === 'old-android' ? t('usb.grant.android12') : t('usb.grant.off.word')}</i>}
        </div>
      )}
    </div>
  );
}

/** What didn't apply, said once, with what it means. [updates]: left out where Done's block says it. */
function Refusals({ grants, updates }: { grants: UsbGrant[]; updates?: UsbSilentUpdates }) {
  const t = useKilnT();
  const tx = useText();
  const { lang } = useLanguage();
  const dev = useDevice();
  const lines = grants.filter((g) => g.result === 'refused').map((g) => tx(grantText(dev, g.what).without));
  if (updates?.state === 'refused') lines.push(t('usb.refusals.updatesLine'));
  if (!lines.length) return null;
  const what = grants.filter((g) => g.result === 'refused').map((g) => grantText(dev, g.what).name.toLowerCase());
  if (updates?.state === 'refused') what.push(t('usb.refusals.updatesName'));
  // the lists are joined the page language's way ("a, b, and c", "a, b und c")
  const list = new Intl.ListFormat(lang, { type: 'conjunction' });
  return <div className="warnbox" role="status">{t('usb.refusals', { short: dev.short, what: list.format(what), lines: list.format(lines) })}</div>;
}

function deviceLine(dev: UsbFrame, s: UsbState): string {
  const d = s.plan!.device;
  const abi = s.plan!.abi ?? d.abis[0] ?? '';
  const args = { name: deviceName(dev, s), release: d.release || dev.androidName(d.sdk) };
  return abi ? t('usb.deviceLine.bits', { ...args, bits: abi.includes('64') ? '64' : '32' }) : t('usb.deviceLine', args);
}

/** Kiln never cuts off a command that changes the device, so this is all it can say while one gets no answer. */
function StillWaiting({ s }: { s: UsbState }) {
  const t = useKilnT();
  return s.slow ? <Note tone="turn" role="status">{t('usb.working.slow')}</Note> : null;
}

function Working({ s }: { s: UsbState }) {
  const t = useKilnT();
  const tx = useText();
  const dev = useDevice();
  const last = s.phases.at(-1);
  if (s.hand) {
    return (
      <section className="card turn" aria-labelledby="h">
        <span className="turn-label"><span className="pulse" />{t('wizard.yourTurn')}</span>
        <h2 id="h">{t('usb.admin.title', { the: dev.the })}</h2>
        <p className="lede" role="status">{t('usb.admin.lede')}</p>
        <p className="small">{t('usb.admin.find')}</p>
        <StillWaiting s={s} />
        <span className="chip inline"><span className="pulse" />{t('usb.home.waiting')}</span>
        <Log s={s} />
      </section>
    );
  }
  if (s.flow === 'undo') {
    return (
      <section className="card" aria-labelledby="h">
        <h2 id="h">{t('app.working.removing')}</h2>
        <p className="lede">{t('usb.working.undoLede')}</p>
        <Hands the={dev.the} />
        <div className="bar wait"><i /></div>
        <StillWaiting s={s} />
        <p className="small">{t('usb.working.nothingElse', { the: dev.the })}</p>
        <Log s={s} />
      </section>
    );
  }
  const at = last ? ROWS.findIndex((r) => r.id === rowOf(last)) : 0;
  const pick = last?.step === 'home' ? last.pick : undefined;
  const grants = s.granted?.grants;
  const now = ROWS[at]!;
  const doing = last?.step === 'apk' && last.stage === 'copy' ? t('usb.row.copying', { the: dev.the }) : now.id === 'read' ? t('usb.row.reading', { the: dev.the }) : now.doing();
  const kept = s.phases.find((p) => p.step === 'grant')?.kept;
  const done = (r: (typeof ROWS)[number]) => (r.id === 'read' && s.plan ? tx(deviceLine(dev, s)) : r.id === 'apk' && kept && s.plan ? t('done.keptNewer.title', { app: s.plan.app.name, version: kept }) : r.id === 'apk' && s.plan?.installed ? t('usb.row.apk.updated') : r.done());
  return (
    <section className={`card${pick ? ' turn' : ''}`} aria-labelledby="h">
      {pick ? <>
        <span className="turn-label"><span className="pulse" />{t('wizard.yourTurn')}</span>
        <h2 id="h">{t('usb.home.title', { the: dev.the })}</h2>
        <p className="lede">{rich(t, 'usb.home.lede', { pick: <b className="fg">{pick}</b>, always: <b className="fg">{t('usb.home.always')}</b> })}</p>
      </> : <>
        <h2 id="h">{t('firing.title')}</h2>
        <Hands the={dev.the} />
        <Progress label={t('firing.title')} rows={ROWS.map((r, i): ProgressRow => ({
          id: r.id,
          label: i < at ? done(r) || r.step() : i === at ? doing : r.step(),
          state: i < at ? 'done' : i === at ? 'now' : 'next',
        }))} />
      </>}
      <StillWaiting s={s} />
      {grants && <GrantList grants={grants} updates={s.granted?.silentUpdates} />}
      {grants && <Refusals grants={grants} updates={s.granted?.silentUpdates} />}
      {pick ? <span className="chip inline"><span className="pulse" />{t('usb.home.waiting')}</span> : <p className="small">{t('usb.working.nothingElse', { the: dev.the })}</p>}
      <Log s={s} />
    </section>
  );
}

const isScreensaverLeft = (x: UsbUndoLeft) => x.what === 'screensaver' || x.what === 'screensaver-overlay';

function UndoLeftNote({ left }: { left: readonly UsbUndoLeft[] }) {
  const t = useKilnT();
  const dev = useDevice();
  const unknown = left.filter((x) => x.why === 'unknown');
  const unconfirmed = left.filter((x) => x.why === 'unconfirmed');
  const lines: string[] = [];
  if (unknown.length > 0) {
    if (unknown.every(isScreensaverLeft)) {
      if (unknown.length === 1) lines.push(t('usb.undo.leftUnknown', { the: dev.the }));
      else lines.push(t('usb.undo.leftUnknownPlural', { the: dev.the }));
    } else if (unknown.length === 1) {
      lines.push(t('usb.undo.leftSettingUnknown', { the: dev.the }));
    } else {
      lines.push(t('usb.undo.leftSettingUnknownPlural', { the: dev.the }));
    }
  }
  if (unconfirmed.length > 0) {
    if (unconfirmed.every(isScreensaverLeft)) {
      if (unconfirmed.length === 1) lines.push(t('usb.undo.leftUnconfirmed', { the: dev.the }));
      else lines.push(t('usb.undo.leftUnconfirmedPlural', { the: dev.the }));
    } else if (unconfirmed.length === 1) {
      lines.push(t('usb.undo.leftSettingUnconfirmed', { the: dev.the }));
    } else {
      lines.push(t('usb.undo.leftSettingUnconfirmedPlural', { the: dev.the }));
    }
  }
  if (lines.length === 0) return null;
  return (
    <Note tone="info">
      {lines.map((line, i) => <span key={i}>{i > 0 && ' '}{line}</span>)}
    </Note>
  );
}

/** The settings Undo put back, as people know them: two that belong together are said once. */
function putBack(restored: readonly string[], t: ReturnType<typeof useKilnT>): string {
  const name = (what: string) => what === 'firelauncher' ? t('usb.undo.item.home')
    : what === 'kso' || what === 'lockscreen-ads' ? t('usb.undo.item.ads')
    : what === 'stay-awake' ? t('usb.undo.item.awake')
    : t('usb.undo.item.screensaver');
  return [...new Set(restored.map(name))].join(', ');
}

function Done({ s, session }: { s: UsbState; session: UsbSession }) {
  const t = useKilnT();
  const tx = useText();
  const dev = useDevice();
  const r = s.result!;
  if (r.flow === 'undo') {
    const play = r.left?.find(item => item.what === 'google-play');
    const other = r.left?.find(item => item.what === 'glassworks-apk');
    const settings = !r.removed.length && r.restored?.length ? t('usb.undo.putBack', { what: putBack(r.restored, t) }) : undefined;
    const title = settings ? (r.left?.some(item => item.why === 'unconfirmed') ? t('usb.undo.settingsSome') : t('usb.undo.settingsBack'))
      : !r.removed.length ? t('usb.undo.noApk')
      : r.removed.length > 1 ? t('usb.undo.both')
      : play || other ? t('usb.undo.apk') : t('app.undo.off', { the: dev.the });
    // a setting that couldn't be confirmed may have changed: then neither "back" nor "nothing"
    const detail = r.removed.length ? t('usb.undo.home') : settings ?? (r.left?.some(item => item.why === 'unconfirmed') ? '' : t('usb.undo.nothing'));
    return (
      <section className="card" aria-labelledby="h">
        <Outcome>{title}</Outcome>
        <p className="lede">{detail && `${detail} `}{t('usb.undo.unplug')}</p>
        {(play || other) && <Note tone="info">
          {other && `${t('usb.undo.otherUnknown')} `}{play && `${play.why === 'manual' ? t('usb.undo.play') : t('usb.undo.playUnknown')} `}{t('usb.undo.uninstall')}
        </Note>}
        {r.left && <UndoLeftNote left={r.left.filter(item => item !== play && item !== other)} />}
        <Foot back={null}><Link className="btn ghost" href="/">{t('done.backToKiln')}</Link></Foot>
        <Log s={s} />
      </section>
    );
  }
  const { installed } = r;
  const f = frameOf(s.identified);
  const name = deviceName(dev, s);
  const home = installed.home.state === 'set';
  const page = installed.handoff.setupPage;
  return (
    <section className="card" aria-labelledby="h">
      <Outcome>{t('done.title')}</Outcome>
      <p className="lede">
        {home && f ? t('usb.done.home', { name }) : t('usb.done.installed', { name })}
        {!home && ` ${dev.noHome ?? t('usb.done.noHome', { the: dev.the })}`}
      </p>
      {f ? (
        <div className="fc">
          <div className="spread"><b>{f.name}</b>{!MEASURED.has(f.id) && <span className="ctag">{t('usb.done.notMeasured')}</span>}</div>
          <span className="kind">{t(`frame.kind.${f.kind}`)} · <a className="link" href={`${SITE}/${f.id}`}>{t('usb.done.page')}</a> · <ReportButton prefill={usbPrefill(dev, s, 'done')} /></span>
        </div>
      ) : (
        <div className="fc">
          <b>{t('usb.done.untested')}</b>
          <span className="small">{t('usb.done.untested.body')} <ReportButton prefill={usbPrefill(dev, s, 'done')} /></span>
        </div>
      )}
      <SilentUpdates words={dev.silent(installed.silentUpdates, s.plan!.device.release || dev.androidName(s.plan!.device.sdk))} />
      <ScreenLockBlock lock={installed.screenLock} words={dev.screenLock} />
      <Refusals grants={installed.grants} />
      {page ? <>
        <div className="well">
          <span className="grow muted">{t('usb.done.network')}</span>
          <a className="btn ember" href={page} target="_blank" rel="noreferrer">{t('usb.done.openSetup')}</a>
        </div>
        <span className="small">{t('usb.done.pageUnplug', { page })}</span>
      </> : (
        <p className="small">{tx(installed.handoff.why)}{` ${t('usb.done.onDevice', { the: dev.the })}`}</p>
      )}
      <StarOnGitHub />
      <Foot back={null}>
        <button type="button" className="btn ghost" onClick={() => void session.undoFromDone()}>{t('done.undo')}</button>
        <span />
      </Foot>
      <Log s={s} />
    </section>
  );
}

function Failed({ s, session, popupOpen, base }: { s: UsbState; session: UsbSession; popupOpen?: boolean; base?: string }) {
  const t = useKilnT();
  if (s.own) {
    // English's article, by the name's first letter: a language that needs none ignores it
    const article = /^[aeiou]/i.test(s.own.name) ? 'an' : 'a';
    return (
      <section className="card err" aria-labelledby="h">
        <h2 id="h">{t('usb.own.title', { article, name: s.own.name })}</h2>
        <p className="lede">{t('usb.own.lede')}</p>
        <Foot back={null}>
          <Link className={popupOpen ? 'btn ghost' : 'btn ember'} href={s.own.route}>{t('usb.own.go', { name: s.own.name })}</Link>
        </Foot>
        <Log s={s} />
      </section>
    );
  }
  return <Stopped s={s} session={session} base={base} />;
}

/** The run stopped. Try again reconnects if the device went away; a refused APK can be swapped here, keeping the device. */
function Stopped({ s, session, base }: { s: UsbState; session: UsbSession; base?: string }) {
  const t = useKilnT();
  const tx = useText();
  const dev = useDevice();
  const [repick, setRepick] = useState(false);
  const blocked = s.flow === 'install' ? session.blocked() : undefined;
  const untouched = /Nothing was changed\.$/.test(s.error ?? '');
  // the build for this Android couldn't be had here: the device's own browser may still get it
  const itself = s.older && !s.phases.length && s.release?.state !== 'ready' ? onDeviceHref(dev, base) : undefined;
  return (
    <Problem title={s.flow === 'undo' ? t('app.failed.undo') : untouched ? t('usb.stopped.cant', { short: dev.short }) : t('image.error.title')}
      fix={untouched ? undefined : s.adminKept ? t('usb.admin.fix', { the: dev.the }) : t('usb.stopped.fix')}
      details={<><pre className="raw">{s.error}</pre><pre className="rawlog">{[...s.log].reverse().join('\n') || t('log.empty')}</pre></>}>
      {untouched && <p className="lede">{tx(s.error)}</p>}
      {itself && <Note tone="info" title={t('usb.older.title')} action={<Link className="btn ghost" href={itself}>{t('usb.older.go')}</Link>}>{t('usb.older.body')}</Note>}
      {repick && <ApkField s={s} session={session} />}
      {repick && blocked && s.apk && <Note tone="bad">{tx(blocked)}</Note>}
      {s.flow === 'install' && <StoppedInstall again frame={session.frame.id} log={s.log} stopped={s.stopped} />}
      <Foot back={null}>
        <span className="links">
          {s.flow === 'install' && <StoppedInstall frame={session.frame.id} log={s.log} stopped={s.stopped} />}
          {s.flow === 'install' && <ReportButton prefill={usbPrefill(dev, s, 'stopped')}>{t('usb.stopped.tell')}</ReportButton>}
          {s.flow === 'install' && !s.release && !repick && <button type="button" className="btn ghost" onClick={() => setRepick(true)}>{t('usb.stopped.repick')}</button>}
        </span>
        <button type="button" className="btn ember" disabled={!!blocked} onClick={() => void session.connect()}>{t('common.tryAgain')}</button>
      </Foot>
    </Problem>
  );
}

/** `base`: the page's route, whose step routes the address follows (installer.json); none in tests. */
export function Screens({ session, base }: { session: UsbSession; base?: string }) {
  const s = useSyncExternalStore(session.subscribe, session.get, session.get);
  const dev = useDisplayFrame(session.frame);
  const route = base === undefined || s.screen === 'off' ? undefined : installRoute(dev.id, s);
  useEffect(() => {
    if (route === undefined || base === undefined) return;
    const want = withBase(`${base}${route ? `/${route}` : ''}`);
    if (window.location.pathname.replace(/\/+$/, '') !== want) window.history.replaceState(null, '', `${want}${window.location.search}`);
  }, [base, route]);
  const chip = useBrowserChip();
  const t = useKilnT();
  const [dismissedOwn, setDismissedOwn] = useState(false);
  useEffect(() => { if (!s.own) setDismissedOwn(false); }, [s.own]);
  const ownDetected = s.own && !dismissedOwn
    ? { id: s.own.frame, name: s.own.name, route: s.own.route.replace(/\/set-up$/, ''), hasGlassworks: s.own.route.endsWith('/set-up') }
    : undefined;
  const p = { s, session };
  const usbSpec = usbStageTruth(s);
  const stageFrameId = frameOf(s.identified)?.id ?? dev.id;
  const off = usbSpec.kind === 'device' && usbSpec.off;
  const guide = useUsbSetupGuide(dev, s.screen === 'find' ? s.flow
    : s.screen === 'named' || s.screen === 'debug' || s.screen === 'allow' ? s.screen : undefined, { off });
  const steps = rail(s, !!guide);
  const turn = steps.some((x) => x.mark === 'turn');
  useEffect(() => { document.title = turn ? t('wizard.title.ask', { name: dev.name }) : t('wizard.title', { name: dev.name }); }, [turn, dev, t]);
  const stage = chip?.kind === 'bad'
    ? <StackStage lamp={{ off: true }} ember={[0, 0, 0]} />
    : guide?.illustration ?? (s.screen === 'find'
      ? (
        <UplightStageFrame lamp={off ? { off: true } : { height: 0.72 }}>
          <UsbGuide />
        </UplightStageFrame>
      )
      : <DeviceStage spec={usbSpec} frameId={stageFrameId} />);
  const usbErr = s.error ?? s.connectError ?? s.findError;
  const support = useInstallSupport(dev.id);
  if (chip?.kind === 'bad' || (support !== undefined && !support.canInstall)) {
    return <UsbReadingGuide dev={dev} base={base ?? ''} support={support} />;
  }
  return (
    <UsbFrameContext.Provider value={dev}>
      <Shell bench={{ log: s.log, phase: s.phases.at(-1)?.step ?? s.screen, failure: usbErr ? { detail: usbErr } : undefined }} diagnostic={appDiagnostic(s)} steps={steps} level={level(s)} error={s.screen === 'error'} chip={chip} stage={stage} howto={!!guide?.instructions}>
        {s.screen === 'off' ? <Off />
          : s.screen === 'find' ? <Find {...p} base={base} instructions={guide?.instructions} />
          : s.screen === 'named' ? <Named {...p} />
          : s.screen === 'brand' ? <Brand {...p} />
          : s.screen === 'debug' ? <Debug {...p} instructions={guide?.instructions} />
          : s.screen === 'allow' ? <Allow {...p} instructions={guide?.instructions} />
          : s.screen === 'working' ? <Working s={s} />
          : s.screen === 'done' ? <Done {...p} />
          : <Failed {...p} popupOpen={!!ownDetected} base={base} />}
        <WrongFrameDialog
          detected={ownDetected}
          expectedName={dev.name}
          onSwitch={() => { setDismissedOwn(true); session.close(); }}
          onDismiss={() => { setDismissedOwn(true); }}
        />
      </Shell>
    </UsbFrameContext.Provider>
  );
}

/** The app the last install put on, kept for the tab: a reload at a set-up step talks to the right one. */
const appKey = (base: string) => `kiln:standard:${base}:app`;
const keptApp = (dev: UsbFrame, base: string): UsbApp => {
  try { const pkg = sessionStorage.getItem(appKey(base)); return dev.apps.find((a) => a.package === pkg) ?? dev.apps[0]!; } catch { return dev.apps[0]!; }
};

/**
 * The device as the standard flow reads it (issue 621): the same steps on the same screens as every frame after its
 * install. `installed`: what the install found, for Done's Silent updates; without it (a reload at a set-up step), the
 * frame's words for an update setting Kiln didn't read.
 */
export function usbStandard(dev: UsbFrame, app: UsbApp, installed?: UsbInstalled, model?: string): StandardFrame {
  const release = installed ? installed.plan.device.release || dev.androidName(installed.plan.device.sdk) : '';
  const read = dev.silent(installed?.silentUpdates, release), unread = dev.silent(undefined, release), words = read ?? unread;
  return {
    id: dev.id, name: dev.name, short: dev.short, the: dev.the, app: app.name, appId: app,
    connect: { ...dev.connect, pick: model ?? dev.connect.pick },
    credits: {},
    silent: words ? { install: words, unknown: words } : {},
    wifiName: (p, signal) => wifiSsid(p, signal),
    updates: async () => ({ state: read && read.word !== unread?.word ? 'install' : 'unknown', log: 'silent updates: as the install read them back' }),
    ...standardData(dev.id),
  };
}

/** The device's standard flow, as Kiln's registry entry for its page. `device`: a demo's simulated device. */
function standardEntry(f: StandardFrame, base: string, o: { demo?: string; device?: Device } = {}): Entry {
  const device = o.device;
  const session = new StandardSession({
    standard: f,
    devices: device ? { knownAdb: async () => device, requestAdb: async () => device } : webUsbDevices,
    loadKey: device ? async () => ({ publicKey: 'QAAAAdemo kiln@demo' }) as never : loadOrCreateAdbKey,
    ...(device ? { simulated: true, sleep: (ms: number) => new Promise<void>((r) => setTimeout(r, Math.min(ms, 800))) } : {}),
  });
  return { base, name: f.name, session, demo: o.demo, standard: true };
}

/** The install's step routes from the frame's installer.json flow (`find`, `connect`, `install`). */
function installRoute(id: string, s: UsbState): string | undefined {
  const steps = (Object.values(INSTALLERS[id]?.flows ?? {})[0]?.steps ?? []) as { id: string; route?: string }[];
  const step = s.screen === 'working' || (s.screen === 'error' && s.phases.length) ? 'install' : s.screen === 'debug' || s.screen === 'allow' ? 'connect' : 'find';
  return steps.find((x) => x.id === step)?.route;
}

/** What the install left to say on the standard flow's Done: the frame card, the screen lock, what didn't apply, the home screen. */
export function UsbOutcome({ session }: { session: UsbSession }) {
  const t = useKilnT();
  const s = useSyncExternalStore(session.subscribe, session.get, session.get);
  const dev = useDisplayFrame(session.frame);
  const r = s.result;
  if (r?.flow !== 'install') return null;
  const { installed } = r;
  const f = frameOf(s.identified);
  return (
    <UsbFrameContext.Provider value={dev}>
      {installed.home.state !== 'set' && <p className="small" role="alert">{dev.noHome ?? t('usb.outcome.noHome', { the: dev.the })}</p>}
      {f ? (
        <div className="fc">
          <div className="spread"><b>{f.name}</b>{!MEASURED.has(f.id) && <span className="ctag">{t('usb.done.notMeasured')}</span>}</div>
          <span className="kind">{t(`frame.kind.${f.kind}`)} · <a className="link" href={`${SITE}/${f.id}`}>{t('usb.done.page')}</a> · <ReportButton prefill={usbPrefill(dev, s, 'done')} /></span>
        </div>
      ) : (
        <div className="fc">
          <b>{t('usb.done.untested')}</b>
          <span className="small">{t('usb.done.untested.body')} <ReportButton prefill={usbPrefill(dev, s, 'done')} /></span>
        </div>
      )}
      <ScreenLockBlock lock={installed.screenLock} words={dev.screenLock} />
      <Refusals grants={installed.grants} />
    </UsbFrameContext.Provider>
  );
}

type UsbHandOver = (p: Device, installed: UsbInstalled) => StandardSession | undefined;
/** The page up now for each base: sessions kept in the registry reach today's, not the mount that made them. */
const HANDS = new Map<string, UsbHandOver>();
/** An install that ended while no page of its frame was up: its page takes it when it opens (as DevicePage's PENDING). */
const PENDING = new Map<string, { p: Device; installed: UsbInstalled }>();

/**
 * The hand-over a frame's session is made with: its page's, while one is up, or else held for it. Never another frame's
 * standard session replaced by an install that ended in the background.
 */
export const usbHandOver = (base: string): UsbHandOver => (p, installed) => {
  const page = HANDS.get(base);
  if (page) return page(p, installed);
  PENDING.set(base, { p, installed });
  return undefined;
};

const STANDARD_STEPS: readonly Step[] = ['set-up', 'resume', 'wifi', 'home-assistant', 'shards', 'panes', 'radio', 'done'];
const noSubscribe = () => () => {};
const noState = () => undefined as never;

/** The page for a UsbFrame at `base` (its installer.json route): its install, then the standard flow. */
export function UsbPage({ frame: dev, demo: sim, base }: { frame: UsbFrame; demo?: { sim: UsbSim }; base: string }) {
  const path = usePathname() ?? '';
  const support = useInstallSupport(dev.id, path);
  const displayDev = useDisplayFrame(dev);
  if (support === undefined) return null;
  if (!support.canInstall) {
    const step = path.startsWith(base) ? stepOf(path.slice(base.length)) : undefined;
    const isSetup = !!step && STANDARD_STEPS.includes(step);
    return <UsbReadingGuide dev={displayDev} base={base} pathname={path || undefined} support={support} initialSection={isSetup ? 'guide-setup' : undefined} />;
  }
  return <ActiveUsbPage frame={dev} demo={sim} base={base} />;
}

function ActiveUsbPage({ frame: dev, demo: sim, base }: { frame: UsbFrame; demo?: { sim: UsbSim }; base: string }) {
  const path = usePathname() ?? '';
  const [start] = useState(() => {
    const m = usbMode(location.search, DEMO_ON && !!sim, USB_DEMOS, usbOpen(dev));
    if (m.demo) return { m, demo: m.demo as UsbDemo, search: location.search };
    // a running install outlives the picker (wizard/registry.ts), so a link back without ?apk=… finds it
    if (!m.on && !registry.activity(base)) return { m, search: location.search, real: realSession(dev, base, false) };
    // a session kept from an earlier visit hands over through whichever page is up then (usbHandOver), not the one that made it
    return { m, search: location.search, real: keptUsb(base, dev.name, () => realSession(dev, base, true, m.apk, usbHandOver(base)), m.apk).session };
  });
  const handRef = useRef<UsbHandOver | undefined>(undefined);
  // registered while this page is up: gone when it goes, so an install that ends meanwhile waits for it (PENDING)
  const mine = useRef<UsbHandOver>((p, installed) => handRef.current?.(p, installed));
  HANDS.set(base, mine.current);
  useEffect(() => {
    HANDS.set(base, mine.current);
    const waiting = PENDING.get(base);
    if (waiting) { PENDING.delete(base); handRef.current?.(waiting.p, waiting.installed); }
    return () => { if (HANDS.get(base) === mine.current) HANDS.delete(base); };
  }, [base]);
  handRef.current = (p, installed) => {
    try { sessionStorage.setItem(appKey(base), installed.plan.app.package); } catch { /* storage off: a reload talks to the frame's first app */ }
    const e = registry.set(standardEntry(usbStandard(dev, installed.plan.app, installed, installed.plan.device.model), base, { demo: start.demo, device: start.demo ? p : undefined }));
    e.handed = true;
    void e.session.handOver(p, { keptNewer: installed.keptNewer, fastStart: installed.fastStart });
    return e.session;
  };
  const [demo, setDemo] = useState<UsbSession>();
  useEffect(() => { if (start.demo && sim) void usbDemo(dev, sim.sim, start.demo, false, (p, i) => handRef.current?.(p, i)).then(setDemo); }, [start, dev, sim]);
  const current = useCallback(() => { const e = registry.get(); return e?.base === base && e.standard ? e : undefined; }, [base]);
  const entry = useSyncExternalStore(registry.subscribe, current, current);
  const ws = useSyncExternalStore(entry?.session.store.subscribe ?? noSubscribe, entry?.session.store.get ?? noState, entry?.session.store.get ?? noState);
  const step = path.startsWith(base) ? stepOf(path.slice(base.length)) : undefined;
  const onStandard = !!step && STANDARD_STEPS.includes(step);
  // a set-up step opened with no session for it (a reload, a link): a new one, which connects to the device
  useEffect(() => { if (onStandard && !current() && !start.demo) registry.set(standardEntry(usbStandard(dev, keptApp(dev, base)), base)); }, [onStandard, current, start, dev, base]);
  const renew = useCallback(() => registry.set(standardEntry(usbStandard(dev, keptApp(dev, base)), base)), [dev, base]);
  const live = start.real ?? demo;
  useEffect(() => () => live?.undoStats.leave(), [live]);
  if (entry && (onStandard || (entry.handed && status(ws) !== 'finished'))) {
    return <StandardRoutes entry={entry} renew={renew} before={[t('usb.rail.device'), t('wizard.rail.connect'), t('wizard.rail.install')]} outcome={live ? <UsbOutcome session={live} /> : undefined} />;
  }
  if (onStandard) return null;
  return live ? <Screens session={live} base={base} /> : null;
}

/** A UsbFrame's routes: the install from the device's own browser at its `onDevice` route, the USB page everywhere else. */
export function UsbRoutes(p: { frame: UsbFrame; demo?: { sim: UsbSim }; base: string }) {
  const path = (usePathname() ?? '').replace(/\/+$/, '');
  const od = p.frame.onDevice;
  if (od && path === `${p.base}/${od.route}`) return <OnDevicePage frame={{ ...p.frame, onDevice: od }} sim={p.demo?.sim} base={p.base} />;
  return <UsbPage {...p} />;
}
