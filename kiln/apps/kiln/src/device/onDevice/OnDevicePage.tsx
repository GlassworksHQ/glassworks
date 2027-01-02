'use client';
// The install from the device's own browser, no computer (issue 403, part 3; issue 621): the engine's page for a UsbFrame's
// `onDevice` (at /android/tablet for the frame whose route is /android). It names the device as far as the browser lets it (the frame's
// `identify`), offers the right APK from its build's latest release through Refract, says what the app's
// own setup asks next, and how to finish with Kiln over USB. Its words, brands and lines are the frame's.
// Kiln's look (docs/design/kiln): one idea per card, one ember button, details on request.
import type { OnDevice, UsbFrame, UsbIdentified as Identified, UsbOnDevice, UsbSim } from '@glassworks/kiln-core';
import { DeviceModel, type FrameDesign } from '@glassworks/frame-card';
import * as RadioGroup from '@radix-ui/react-radio-group';
import Link from 'next/link';
import { Fragment, createContext, useContext, useEffect, useState, type ReactNode } from 'react';
import { withBase } from '../../basePath';
import { useUsbSteps } from '../usbMenu';
import { ApkDownload } from '../../components/ApkDownload';
import { Foot, NavContext } from '../../components/Nav';
import { Shell } from '../../components/Shell';
import { StackStage, UplightStageFrame, type LampSpec } from '../../components/UplightStage';
import { onDeviceStageTruth } from '../../wizard/truth';
import { FRAMES, RENDERS } from '../../frames/catalog';
import { ReportResult } from '../../report/ReportButtons';
import { onDeviceDevice } from '../../report/prefill';
import { countApkDownload } from '../../report/installs';
import { readFacts } from './facts';
import { onDeviceDemo } from './demo';
import {
  SETTINGS_LINKS, abiFor, buildFor, download, firstScreen, loadRelease, rail, type Line, type Release, type TabletScreen,
} from './model';
import { useFrameWords, useText } from '../../i18n/I18n';
import { overlay } from '@glassworks/frames/words';
import { useKilnT } from '../../i18n/kiln';
import { rich } from '../../i18n/rich';
import '../usb.css';
import './onDevice.css';

const DEMO_ON = process.env.NODE_ENV === 'development' || process.env.NEXT_PUBLIC_KILN_DEMO === '1';

/** The frame and where its pages are: `base` its route, `here` this page's. */
interface Where { dev: UsbFrame & { onDevice: UsbOnDevice }; base: string; here: string }
const WhereContext = createContext<Where | undefined>(undefined);
const useWhere = (): Where => useContext(WhereContext)!;

function Path({ path }: { path: string[] }) {
  const t = useKilnT();
  return (
    <span className="path">
      {path.map((p, i) => <Fragment key={i}>{i > 0 && <i aria-label={t('usb.path.then')}>›</i>}<span>{p}</span></Fragment>)}
    </span>
  );
}

/** What the page calls the device, and whether it is sure (a model read, not guessed from GPU and screen). */
function nameOf(t: T, on: OnDevice): string {
  const { model, brand } = on.identified;
  if (model) return on.modelCode ? t('onDevice.name.model', { name: model.name }) : t('onDevice.name.looksLike', { name: model.name });
  if (brand) return t('onDevice.name.brand', { brand: brand.name, form: on.form });
  return t('onDevice.name.android', { form: on.form });
}

/** The release Android runs, without the word "Android" (the facts list's line), or what the page says instead. */
function versionText(t: T, on: OnDevice, needs: UsbOnDevice['needs']): string {
  if (on.release) return t('onDevice.android', { release: on.release });
  return on.app === 'generic' ? needs.generic : t('onDevice.noVersion');
}

type T = ReturnType<typeof useKilnT>;

interface P { on: OnDevice; go: (s: TabletScreen) => void }

/**
 * The device's 3D model, as the frame card draws it (its finish follows the page's theme): a model Kiln knows as a frame of
 * its own is that frame's; any other tablet is this page's frame's. A phone gets none, since this page's frame is a tablet.
 */
export function lookOf(on: OnDevice, page: string, frames: readonly FrameDesign[] = FRAMES): FrameDesign | undefined {
  const own = on.identified.model?.frame;
  if (own) return frames.find((x) => x.id === own);
  return on.form === 'tablet' ? frames.find((x) => x.id === page) : undefined;
}

function Device({ on, go, release }: P & { release?: Release }) {
  const t = useKilnT();
  const { dev, base } = useWhere();
  const needs = overlay(dev.onDevice.needs, useFrameWords(dev.id)?.onDevice?.needs);
  const { uplight } = useContext(NavContext);
  const f = on.identified.model?.frame ? FRAMES.find((x) => x.id === on.identified.model!.frame) : undefined;
  const look = lookOf(on, dev.id);
  const checking = on.app !== 'either' && (!release || release.state === 'loading');
  const guess = abiFor(on, FRAMES);
  const file = release && download(release, guess.abi);
  const facts = f ? (
    <div className="fc tab-fc">
      <div className="spread"><b>{f.name}</b><span className="pill soon">{t(`frame.stage.${f.status}`)}</span></div>
      <span className="kind">{t(`frame.kind.${f.kind}`)} · {versionText(t, on, needs)}</span>
    </div>
  ) : (
    <dl className="kv">
      <dt>Android</dt><dd>{on.release ?? (on.app === 'generic' ? needs.generic.replace(/^Android /, '') : t('onDevice.facts.noVersion'))}</dd>
      {on.modelCode && <><dt>{t('onDevice.facts.model')}</dt><dd>{on.identified.model ? `${on.identified.model.name} (${on.modelCode})` : on.modelCode}</dd></>}
      <dt>{t('onDevice.facts.tested')}</dt><dd>{t('onDevice.facts.notYet')} <ReportResult frame={dev.id} device={onDeviceDevice(on, 'device')} /></dd>
    </dl>
  );
  return (
    <section className="card" aria-labelledby="h">
      <h1 id="h">{nameOf(t, on)}</h1>
      <p className="lede">{t('onDevice.device.lede')}</p>
      {/* On Uplight, the 3D DeviceModel stands on the lit line in the stage column instead of inside the card. */}
      {look && !uplight ? (
        <div className="tab-device">
          <div className="tab-model">
            <DeviceModel id={`on-device-${look.id}`} model={look.model} label={f ? f.name : t('onDevice.model.label', { form: on.form })} screen={RENDERS[look.id]} priority />
          </div>
          {facts}
        </div>
      ) : facts}
      {on.app === 'either' && <p className="small">{needs.either}</p>}
      {release?.state === 'out' && release.beta && <p className="small">{t('release.beta')}</p>}
      <Foot back={null}>
        {file ? (
          <a
            className="btn ember"
            href={file.href}
            download={file.name}
            onClick={() => {
              countApkDownload(dev.id, buildFor(on), guess.abi, on.release);
              go('get');
            }}
          >
            {t('apk.download')}
          </a>
        ) : (
          <button type="button" className="btn ember" disabled={checking} onClick={() => { go('get'); }}>
            {checking ? t('apk.checking') : t('common.continue')}
          </button>
        )}
        <span className="links">
          {(checking || file) && <button type="button" className="link" onClick={() => { go('get'); }}>{t('onDevice.installSteps')}</button>}
          <Link className="link" href={base}>{t('onDevice.device.computer')}</Link>
        </span>
      </Foot>
    </section>
  );
}

function Elsewhere({ onTablet, load }: { onTablet: () => void; load: (line: Line) => Promise<Release> }) {
  const t = useKilnT();
  const { dev, base, here } = useWhere();
  const [shown, setShown] = useState('');
  useEffect(() => { setShown(`${location.host}${withBase(here)}`); }, [here]);
  return (
    <section className="card" aria-labelledby="h">
      <h1 id="h">{t('onDevice.downloadApp')}</h1>
      <ApkDownload lines={dev.onDevice.lines} load={load} frame={dev.id} />
      <p className="lede">{t('onDevice.chooseBuild')}</p>
      <div className="well"><span className="grow"><span className="small">{t('onDevice.elsewhere.open', { the: dev.the })}</span><code className="addr">{shown}</code></span></div>
      <Foot back={null}>
        <Link className="btn ghost" href={base}>{t('onDevice.elsewhere.computer')}</Link>
        <span className="links"><button type="button" className="link" onClick={onTablet}>{t('onDevice.elsewhere.already', { the: dev.the })}</button></span>
      </Foot>
    </section>
  );
}

function TooOld({ on }: { on: OnDevice }) {
  const t = useKilnT();
  return (
    <section className="card err" aria-labelledby="h">
      <h1 id="h">{t('onDevice.tooOld.title')}</h1>
      <p className="lede">{t('onDevice.tooOld.lede', { form: on.form, release: on.release ?? '' })}</p>
      <Foot back={null}><Link className="btn ghost" href="/">{t('onDevice.tooOld.pick')}</Link></Foot>
    </section>
  );
}

function Get({ on, go, releases, load }: P & { releases: Partial<Record<Line, Release>>; load: (l: Line) => void }) {
  const t = useKilnT();
  const tx = useText();
  const { dev } = useWhere();
  const [legacy, setLegacy] = useState(buildFor(on) === 'legacy');
  // Kiln picks the build from what the browser runs as (issue 700). Where the browser says nothing (Chrome on Android), the
  // 32-bit build sits right under the Download, for when Android says "App not installed" (issue 3070)
  const guess = abiFor(on, FRAMES);
  const line = dev.onDevice.lines[legacy ? 'legacy' : 'generic'];
  const r = releases[line] ?? { state: 'loading' };
  const dl = download(r, guess.abi);
  // unsure always means the 64-bit build first (abiFor), so the fallback is always the 32-bit one
  const retry = !guess.sure && download(r, 'armeabi-v7a');
  const report = <ReportResult frame={dev.id} device={onDeviceDevice(on, 'get', dl?.version)}>{t('onDevice.get.letUsKnow')}</ReportResult>;
  const buildSwitch = on.app === 'either' && <button key="build" type="button" className="link" onClick={() => { setLegacy(!legacy); }}>{legacy ? t('onDevice.get.newer') : t('onDevice.get.older')}</button>;

  if (r.state === 'none') {
    return (
      <section className="card" aria-labelledby="h">
        <span className="row"><span className="pill soon">{t('onDevice.none.pill')}</span></span>
        <h1 id="h">{t('onDevice.none.title', { app: dev.app })}</h1>
        <p className="lede">{t('onDevice.none.lede')}</p>
        <Foot back={{ run: () => { go('device'); } }} backLabel={t('common.back')}>
          <a className="btn ghost" href={dev.off.follow}>{t('usb.off.follow')}</a>
          {buildSwitch && <span className="links">{buildSwitch}</span>}
        </Foot>
      </section>
    );
  }
  return (
    <section className="card" aria-labelledby="h">
      <h1 id="h">{t('onDevice.get.title')}</h1>
      <p className="lede">{t('onDevice.get.lede')}</p>
      {r.state === 'loading' && <p className="status work" role="status">{t('onDevice.get.checking')}</p>}
      {r.state === 'error' && <>
        <p className="status err" role="alert">{t('onDevice.get.error', { why: tx(r.why) })}</p>
        <span className="row"><button type="button" className="btn ghost" onClick={() => load(line)}>{t('common.tryAgain')}</button></span>
      </>}
      {r.state === 'out' && !dl && <p className="status err" role="alert">{t('onDevice.get.noBuild', { version: r.version, form: on.form })}</p>}
      {dl && (
        <div className="well">
          <span className="grow">
            <b className="fg">{legacy ? t('onDevice.get.legacyVersion', { version: dl.version }) : t('onDevice.get.version', { version: dl.version })}</b>
            <span className="small">{legacy ? t('onDevice.get.for67') : t('onDevice.get.for8')}</span>
          </span>
          <a
            className="btn ember"
            href={dl.href}
            download={dl.name}
            onClick={() => { countApkDownload(dev.id, legacy ? 'legacy' : 'generic', guess.abi, on.release); }}
          >
            {t('done.backup.download')}
          </a>
        </div>
      )}
      {on.app === 'either' && r.state === 'out' && r.beta && <p className="small">{t('release.beta')}</p>}
      {dl && retry && (
        <div className="well">
          <span className="grow">
            <b className="fg">{t('onDevice.get.retryTitle')}</b>
            <span className="small">{t('onDevice.get.retryBody', { form: on.form })}</span>
          </span>
          <a
            className="btn ghost"
            href={retry.href}
            download={retry.name}
            onClick={() => { countApkDownload(dev.id, legacy ? 'legacy' : 'generic', 'armeabi-v7a', on.release); }}
          >
            {t('onDevice.get.retryButton')}
          </a>
        </div>
      )}
      <ol className="num">
        {legacy && (
          <li><b>{t('onDevice.get.first')}</b> <Path path={[t('onDevice.path.settings'), t('onDevice.path.security'), t('onDevice.path.unknown')]} /> <a className="link" href={SETTINGS_LINKS.settings}>{t('onDevice.get.openSettings')}</a>
            <small>{rich(t, 'onDevice.get.unknown', { unknown: <b>{t('onDevice.path.unknown')}</b> })}</small>
          </li>
        )}
        <li>{rich(t, 'onDevice.get.open', { open: <b>{t('onDevice.get.open.word')}</b> })}<small>{t('onDevice.get.open.where')}</small></li>
        {!legacy && <li>{rich(t, 'onDevice.get.allow', { allow: <b>{t('onDevice.get.allow.word')}</b> })}<small>{rich(t, 'onDevice.get.allow.how', { settings: <b>{t('onDevice.path.settings')}</b>, source: <b>{t('onDevice.get.allow.source')}</b> })}</small></li>}
        <li><b>{t('onDevice.get.install')}</b><small>{retry
          ? rich(t, 'onDevice.get.notInstalledRetry', { action: report })
          : rich(t, 'onDevice.get.notInstalled', { action: report })}</small></li>
      </ol>
      <Foot back={{ run: () => { go('device'); } }} backLabel={t('common.back')}>
        <button type="button" className="btn ghost" onClick={() => { go('setup'); }}>{t('onDevice.get.installed')}</button>
        {buildSwitch && <span className="links">{buildSwitch}</span>}
      </Foot>
    </section>
  );
}

function Setup({ go }: Pick<P, 'go'>) {
  const t = useKilnT();
  const { dev } = useWhere();
  return (
    <section className="card" aria-labelledby="h">
      <h1 id="h">{t('onDevice.setup.title')}</h1>
      <p className="lede">{t('onDevice.setup.lede', { the: dev.the })}</p>
      <ol className="num">
        <li><b>Home Assistant</b><small>{t('onDevice.setup.ha', { the: dev.the })}</small></li>
        <li><b>{t('onDevice.setup.panesTitle')}</b><small>{t('onDevice.setup.panes')}</small></li>
        <li><b>{t('onDevice.setup.device')}</b><small>{t('onDevice.setup.device.body')}</small></li>
        <li><b>{t('onDevice.setup.updates')}</b><small>{t('onDevice.setup.updates.body')}</small></li>
      </ol>
      <div className="well">
        <span className="grow">
          <span>{t('onDevice.setup.optional')}</span>
          <span className="small">{t('onDevice.setup.optional.body')}</span>
        </span>
      </div>
      <Foot back={{ run: () => { go('get'); } }} backLabel={t('common.back')}>
        <button type="button" className="btn ghost" onClick={() => { go('kiln'); }}>{t('onDevice.setup.kiln')}</button>
      </Foot>
    </section>
  );
}

function Kiln({ on, go }: P) {
  const t = useKilnT();
  const { dev, base } = useWhere();
  const [picking, setPicking] = useState(false);
  const [picked, setPicked] = useState<Identified>();
  const id = picked ?? on.identified;
  const st = useUsbSteps()(id.steps);
  const one = st.debugging.length === 1;
  const first = st.debugging[0];
  const [here, setHere] = useState('');
  useEffect(() => { setHere(`${location.host}${withBase(base)}`); }, [base]);
  return (
    <section className="card" aria-labelledby="h">
      <h1 id="h">{t('usb.debug.title')}</h1>
      <p className="lede">{t('onDevice.kiln.lede')}</p>
      <ol className="num">
        <li><b>{t('usb.debug.open')}</b> <Path path={st.unlock.path} /> <a className="link" href={SETTINGS_LINKS.about}>{t('onDevice.kiln.openIt')}</a>
          <small>{rich(t, 'usb.debug.tap', { tap: <b>{st.unlock.tap}</b> })}{st.unlock.note && <> {st.unlock.note}</>}</small>
        </li>
        <li><b>{t('usb.debug.then')}</b> {one && first && <Path path={first.path} />}
          {!one && (
            <ul className="when">
              {st.debugging.map((p) => <li key={p.path.join('/')}>{p.when && <span className="small">{p.when}: </span>}<Path path={p.path} /></li>)}
            </ul>
          )}
          <small>{rich(t, 'onDevice.kiln.turnOn', { switch: <b>{st.turnOn}</b> })}{st.debugging.map((p) => p.note).filter(Boolean).map((n) => ` ${n}`).join('')}</small>
        </li>
        <li>{rich(t, 'onDevice.kiln.computer', { onComputer: <b>{t('onDevice.kiln.onComputer')}</b>, here: <code>{here}</code> }, { form: on.form })}</li>
      </ol>
      {st.english && <p className="small">{t('usb.menu.english')}</p>}
      {picking && (
        <RadioGroup.Root className="brands" value={id.brand?.id ?? (picked ? 'other' : '')} aria-label={t('onDevice.kiln.brand')}
          onValueChange={(v) => setPicked(dev.identifyPicked(v === 'other' ? undefined : v))}>
          {dev.brands.map((b) => <RadioGroup.Item key={b.id} value={b.id} className="brand-pick">{b.name}</RadioGroup.Item>)}
          <RadioGroup.Item value="other" className="brand-pick">{t('usb.brand.other')}<small>{t('usb.brand.otherSteps')}</small></RadioGroup.Item>
        </RadioGroup.Root>
      )}
      <Foot back={{ run: () => { go('setup'); } }} backLabel={t('common.back')}>
        <span className="small">
          {rich(t, 'usb.debug.sources', { sources: st.sources.map((src, i) => <span key={src.href}>{i > 0 && ` ${t('usb.debug.and')} `}<a className="link" href={src.href} target="_blank" rel="noreferrer">{src.title.split(':')[0]}</a></span>) })}
          {' · '}{!picking && <button type="button" className="link" onClick={() => { setPicking(true); }}>{id.pick ? t('onDevice.kiln.pickBrand') : t('usb.debug.different')}</button>}
        </span>
      </Foot>
    </section>
  );
}

export function TabletScreens({ on: read, start, load }: { on: OnDevice; start?: TabletScreen; load: (line: Line) => Promise<Release> }) {
  const { dev } = useWhere();
  const [on, setOn] = useState(read);
  const [screen, setScreen] = useState<TabletScreen>(start ?? firstScreen(read));
  const [releases, setReleases] = useState<Partial<Record<Line, Release>>>({});
  const fetchLine = (line: Line) => {
    setReleases((m) => ({ ...m, [line]: { state: 'loading' } }));
    void load(line).then((r) => setReleases((m) => ({ ...m, [line]: r })));
  };
  useEffect(() => {
    if (screen !== 'get' && screen !== 'device') return;
    if (screen === 'device' && on.app === 'either') return;
    const lines: Line[] = on.app === 'either' ? [dev.onDevice.lines.generic, dev.onDevice.lines.legacy] : [dev.onDevice.lines[buildFor(on)]];
    for (const l of lines) if (!releases[l]) fetchLine(l);
  }, [screen, on]);
  const t = useKilnT();
  useEffect(() => { document.title = t('onDevice.title', { short: dev.short }); }, [dev, t]);
  useEffect(() => { window.scrollTo?.(0, 0); }, [screen]);
  const steps = rail(screen);
  const level = { device: 0, elsewhere: 0, 'too-old': 0, get: 1, setup: 2, kiln: 2 }[screen];
  const p = { on, go: setScreen };
  const fetched = Object.values(releases);
  const releaseFailed = screen === 'get' && fetched.length > 0 && fetched.every((r) => r?.state === 'error');
  const look = lookOf(on, dev.id);
  const knownFrame = on.identified.model?.frame ? FRAMES.find((x) => x.id === on.identified.model?.frame) : undefined;
  const stageSpec = onDeviceStageTruth(screen, releaseFailed);
  const stageLamp: LampSpec = stageSpec.lamp === 'off'
    ? { off: true }
    : { height: stageSpec.lamp === 'cool' ? 1 : 0.72, cool: stageSpec.lamp === 'cool' };
  const stage = look
    ? (
      <UplightStageFrame lamp={stageLamp}>
        <div className="tab-model">
          <DeviceModel id={`on-device-${look.id}`} model={look.model} label={knownFrame ? knownFrame.name : t('onDevice.model.label', { form: on.form })} screen={RENDERS[look.id]} priority />
        </div>
      </UplightStageFrame>
    )
    : <StackStage lamp={stageLamp} ember={[0, 0, 0]} coolTop={stageSpec.coolTop} />;
  return (
    <Shell diagnostic={releaseFailed ? 'release' : undefined} steps={steps} level={level} error={screen === 'too-old'} stage={stage}>
      {screen === 'elsewhere' ? <Elsewhere load={load} onTablet={() => { setOn({ ...on, android: true, app: 'either', form: 'tablet' }); setScreen('device'); }} />
        : screen === 'too-old' ? <TooOld on={on} />
        : screen === 'device' ? <Device {...p} release={on.app === 'either' ? undefined : releases[dev.onDevice.lines[buildFor(on)]]} />
        : screen === 'get' ? <Get {...p} releases={releases} load={fetchLine} />
        : screen === 'setup' ? <Setup go={setScreen} />
        : <Kiln {...p} />}
    </Shell>
  );
}

/** The on-device screens' frame and routes, for the screens below it (OnDevicePage gives them; tests too). */
export function OnDeviceFrame({ frame: dev, base, children }: { frame: UsbFrame & { onDevice: UsbOnDevice }; base: string; children: ReactNode }) {
  return <WhereContext.Provider value={{ dev, base, here: `${base}/${dev.onDevice.route}` }}>{children}</WhereContext.Provider>;
}

/**
 * The page at the frame's `onDevice` route (`base` its own route): the browser's facts read, or a demo's browser from
 * the frame's sim (?demo=…, development only).
 */
export function OnDevicePage({ frame: dev, sim, base }: { frame: UsbFrame & { onDevice: UsbOnDevice }; sim?: UsbSim; base: string }) {
  const t = useKilnT();
  const [start, setStart] = useState<{ on: OnDevice; screen?: TabletScreen; load: (line: Line) => Promise<Release> }>();
  useEffect(() => {
    const params = new URLSearchParams(location.search);
    const demo = DEMO_ON ? params.get('demo') : null;
    const d = demo && sim?.browsers ? onDeviceDemo(dev.onDevice, sim.browsers, demo) : undefined;
    if (d) { setStart(d); return; }
    const step = params.get('step');
    void readFacts().then((f) => {
      const on = dev.onDevice.identify(f);
      const screen: TabletScreen | undefined = step === 'setup' && on.app !== 'too-old' ? 'setup' : undefined;
      setStart({ on, ...(screen ? { screen } : {}), load: (line) => loadRelease(line) });
    });
  }, [dev, sim]);
  return (
    <OnDeviceFrame frame={dev} base={base}>
      {start ? <TabletScreens on={start.on} start={start.screen} load={start.load} /> : (
        <Shell steps={rail('device')} level={0} stage={<StackStage lamp={{ height: 0.6 }} ember={[0, 0, 0]} />}>
          <section className="card"><p className="status work" role="status">{t('onDevice.checking')}</p></section>
        </Shell>
      )}
    </OnDeviceFrame>
  );
}
