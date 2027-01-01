'use client';
// An image over fastboot (ImageSession): what goes on the device (Glassworks or a community image, choice/), the
// download, fastboot, the warning, building and flashing, the first start, and Done with the way back. Same design as
// the rest of Kiln (docs/design/kiln): one idea per screen, one ember button, the log one click away. What the device
// is called and what only it needs said come from the frame (DeviceFrame `the`, `short`, `words`).
import { Outcome } from '../components/Outcome';
import { StoppedInstall } from '../report/CheckDetails';
import { fmtSize, type DeviceFrame } from '@glassworks/kiln-core';
import Link from 'next/link';
import { useContext, useMemo, useState } from 'react';
import { BuiltOn, Credit, stepCredits } from '../components/Credit';
import { FilePick } from '../components/FilePick';
import { Recovery } from '../recovery/Recovery';
import type { RailMark, RailStep } from '../wizard/state';
import type { ImageSession, ImageState, WorkStep } from './imageSession';
import { Choose, ConfirmCommunity, DoneCommunity, Download, DownloadButton, FileRow, ImageRelease, WayBack, Whose } from './choice/ChoiceScreens';
import { ReleaseApk, TestOnly } from './ReleaseApk';
import { isBetaRelease } from '../release/apk';
import type { AppSession, AppState } from './appSession';
import { SilentUpdates } from '../components/SilentUpdates';
import { ImageKeep, KeyOutcome, keyHeld } from './KeepScreens';
import { lines, rich as frameRich } from './rich';
import { totalTime, word } from './words';
import { InPlaceNotice, ReceiveScreen, RestorePointScreen, type InPlaceWords } from './InPlaceScreens';
import { Foot, NavContext, StartOverDialog } from '../components/Nav';
import { BrowserAsk, ClockGlyph, Details, DriverNote, Hands, Instructions, Note, Problem, Progress, Wait, rowsAt, useForward, type ProgressRow } from '../components/Kit';
import type { FlowActionSpec } from '../components/Shell';
import { ManagePageRow } from '../wizard/screens';
import { WindowsUsb } from '../components/WindowsUsb';
import { hostOs } from '../wizard/explain';
import { cap, useText } from '../i18n/I18n';
import { kilnText as t, useKilnT } from '../i18n/kiln';
import { rich } from '../i18n/rich';
import { picking } from './say';
import { UndoChoice, UndoDoubts, UndoKind, UndoStuck } from './UndoParts';

type P = { d?: DeviceFrame; f: ImageSession; s: ImageState; m: AppSession; ms: AppState };

/**
 * The install's steps on the rail, before the standard flow's Set up and Done. Arriving by an image's link skips the
 * choice. An in-place install (`inPlace`) has no download: it prepares, connects fastboot, copies the parts of the system
 * it changes (the receive step), then installs.
 */
export const imageSteps = (f: Pick<DeviceFrame, 'short'>, link: boolean, inPlace = false): string[] =>
  (inPlace
    ? [f.short, t('image.rail.choose'), t('image.rail.prepare'), t('image.rail.fastboot'), t('image.rail.copy'), t('image.rail.install')]
    : [f.short, t('image.rail.choose'), t('image.rail.download'), t('image.rail.fastboot'), t('image.rail.install')]).filter((x) => !link || x !== t('image.rail.choose'));

/** Where an in-place install's screens sit on its rail: its first fastboot session, the receive, then its second. */
function inPlaceAt(s: ImageState, done: number): number {
  if (s.screen === 'done') return done;
  if (s.screen === 'choose') return 1;
  if (s.screen === 'image' || s.screen === 'download') return 2;
  if (s.screen === 'receive') return 4;
  if (s.screen === 'undo') return 5;
  return s.round === 2 ? 5 : 3;
}

/** Set up is Glassworks' (the standard flow, after the first start): a community image's install ends at Install. */
export function imageRail(s: ImageState, f: Pick<DeviceFrame, 'short' | 'id'>, community = false, inPlace = false): RailStep[] {
  // the way back has its own short rail: a restore isn't an install's step
  if (s.screen === 'undo') {
    const step = s.undo?.at ?? 'start';
    const last = step === 'startup' || step === 'restart-error' ? t('image.undo.startup.check') : t('wizard.rail.done');
    const undo = [t('image.rail.restorePoint'), t('image.rail.fastboot'), t('image.rail.restore'), last];
    const at = ({ start: 0, fastboot: 1, working: 2, error: 2, 'restart-error': 3, startup: 3, done: 3 } as const)[step];
    const failed = step === 'error' || step === 'restart-error';
    return undo.map((name, i): RailStep => ({ name, mark: i < at || step === 'done' ? 'done' : i > at ? 'todo' : failed ? 'bad' : 'now' }));
  }
  const names = [...imageSteps(f, false, inPlace), ...(community ? [] : [t('wizard.rail.setUp')]), t('wizard.rail.done')];
  const at = inPlace ? inPlaceAt(s, names.length)
    : ({ choose: 1, image: 2, download: 2, keep: 3, fastboot: 3, confirm: 3, working: 4, adb: 4, error: 4, done: names.length, receive: 4, 'restore-point': 4, undo: 4 } as const)[s.screen];
  return names.map((name, i): RailStep => {
    // the first start's Connect is the person's turn; once picked, the wait for it isn't
    const mark: RailMark = i < at ? 'done' : i > at ? 'todo' : s.screen === 'error' ? 'bad' : s.screen === 'adb' && !s.connecting ? 'turn' : 'now';
    return { name, mark };
  }).filter((x) => !s.link || x.name !== t('image.rail.choose'));
}

/** The stack's layers are Glassworks' layers: it stays empty while a community image installs. */
export function imageLevel(s: ImageState, community = false): number {
  if (community) return 0;
  if (s.screen === 'done') return 4;
  if (s.screen === 'adb') return 3;
  if (s.screen === 'working') return s.work?.step.startsWith('flash') || s.work?.step === 'restart' ? 2 : 1;
  return 0;
}

/** Who built the image the frame starts from, from its frame.json `credits` (frames/README.md#credits). */
const imageCredits = (f: DeviceFrame) => stepCredits(f.id, f.credits, ['image']);
/** The frame's reversibility, as its frame.json labels it (issue 146). */
/** How far back an image install goes: its own words, not the frame's rating, which covers the frame's every way in. */
const reversible = (f: DeviceFrame) => f.words['image.wayBack'];

/** At the step that hands over the image: who built it, and whose its vendor files are. */
function ImageCredit({ f }: { f: DeviceFrame }) {
  return (
    <>
      {imageCredits(f).map((c) => <Credit key={c.id} c={c} built="image" />)}
      <p className="small">{f.words['image.vendor']}</p>
    </>
  );
}

/** The technical log, closed until asked for. */
function Log({ s }: { s: ImageState }) {
  const t = useKilnT();
  return (
    <Details label={t('log.show')} hide={t('log.hide')}>
      {s.log.length > 0 && <span className="small">{t('log.newestFirst')}</span>}
      <pre className="rawlog">{[...s.log].reverse().join('\n') || t('log.empty')}</pre>
    </Details>
  );
}


/** The in-place screens' words, from the frame's data (its `inPlace.*` words). */
export function inPlaceWordsOf(d: DeviceFrame): InPlaceWords {
  const w = d.imageFlow.inPlace?.words;
  return {
    the: d.the,
    ...(w ? { bootHint: w['inPlace.receive.lede'], coverNote: w['inPlace.coverNote'], changes: w['inPlace.changes'], restoreLede: w['inPlace.restorePoint.lede'] } : {}),
    ...(word(d, 'time.agent') ? { agentTime: word(d, 'time.agent') } : {}),
  };
}

/** The APK, from its release or a file: on the first screen, and on the app's install when it's missing. */
function ApkInput({ d, m, ms }: { d: DeviceFrame; m: AppSession; ms: AppState }) {
  const tx = useText();
  return (
    <>
      {ms.release && <ReleaseApk m={m} ms={ms} />}
      {!ms.release && (
        <div className="fields">
          <FilePick
            label={d.words['image.apkLabel']}
            accept=".apk,application/vnd.android.package-archive"
            fileName={ms.apk?.name}
            onFile={(x) => { void m.pickApk(x.name, x.arrayBuffer().then((b) => new Uint8Array(b))); }}
          />
        </div>
      )}
      {ms.apk && (!ms.release || ms.apk.error) && <p className={`small${ms.apk.error ? ' status err' : ''}`}>{ms.apk.name}: {ms.apk.error ? tx(ms.apk.error) : `${ms.apk.package}, ${fmtSize(ms.apk.size)}`}</p>}
    </>
  );
}

/** The person's Wi-Fi, before fastboot: Glassworks joins it on its first start. Optional. */
function YourWifi({ f, s, d = f.frame }: Pick<P, 'f' | 's' | 'd'>) {
  const t = useKilnT();
  const tx = useText();
  const [show, setShow] = useState(false);
  const hotspot = !!d.imageFlow.inPlace?.channels.lan?.hotspot;
  const { ssid, password } = s.wifi;
  return (
    <div className="wifi">
      <div className="wifi-head">
        <span className="ico" aria-hidden="true">
          <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round"><path d="M2 8.8a15 15 0 0 1 20 0" /><path d="M5 12.4a10 10 0 0 1 14 0" /><path d="M8.5 15.9a5 5 0 0 1 7 0" /><circle cx="12" cy="19.5" r="1" fill="currentColor" /></svg>
        </span>
        <span>
          <span className="t">{t('image.wifi.title')} <span className="opt-tag">{t('image.wifi.optional')}</span></span>
          <span className="d" style={{ display: 'block' }}>
            {hotspot ? t('image.wifi.hotspot', { the: d.the }) : t('image.wifi.faster', { the: d.the })}
          </span>
        </span>
      </div>
      <div className="fields">
        <label className="field"><span>{t('image.wifi.network')}</span>
          <input className="input" autoComplete="off" value={ssid} onChange={(e) => f.setWifi({ ssid: e.target.value })} />
        </label>
        <label className="field"><span>{t('image.wifi.password')}</span>
          <span className="pw">
            <input className="input" type={show ? 'text' : 'password'} autoComplete="off" value={password} onChange={(e) => f.setWifi({ password: e.target.value })} />
            <button type="button" className="link eye" onClick={() => setShow(!show)} aria-pressed={show}>{show ? t('image.wifi.hide') : t('image.wifi.show')}</button>
          </span>
        </label>
      </div>
      {ssid && !f.blocked() && <p className="live ok" role="status"><span className="tick" aria-hidden="true">✓</span>{cap(t('image.wifi.willJoin', { the: d.the, ssid }))}</p>}
    </div>
  );
}

/**
 * What an in-place install asks of the person and does by itself, in order, read from the recipe's own steps (kiln-core
 * plan()): the whole road on its first screen, with the parts that are the person's marked. Frame words say how long.
 */
export function inPlaceRoad(f: ImageSession, d = f.frame): { you: boolean; text: string; time?: string }[] {
  const hotspot = !!d.imageFlow.inPlace?.channels.lan?.hotspot;
  let fastboots = 0;
  let kept = false;
  let wrote = false;
  return f.writes().length ? [
    { you: true, text: t('image.fastboot.title', { the: d.the }), time: word(d, 'time.fastboot') },
    ...f.writes().flatMap((x) => {
      switch (x.do) {
        case 'stage': return [{ you: false, text: t('image.road.stage') }];
        case 'receive': return [{ you: hotspot, text: hotspot ? t('image.road.receiveHotspot', { the: d.the }) : t('image.road.receive'), time: word(d, 'time.agent') }];
        case 'fastboot': return fastboots++ ? [] : [{ you: true, text: t('image.fastboot.again') }];
        case 'in-place': return [{ you: false, text: t('image.road.inPlace') }];
        case 'restore-point': kept = true; return [{ you: true, text: t('image.road.restorePoint') }];
        // the writes after the restore point, as one: the first session's write is the helper's, said above
        case 'flash': return wrote || !kept ? [] : (wrote = true, [{ you: false, text: t('image.road.flash') }]);
        case 'app-install': return [{ you: false, text: t('image.road.appInstall'), time: word(d, 'time.first-start') }];
        default: return [];
      }
    }),
    { you: true, text: t('image.road.setUp') },
  ] : [];
}

/** Glassworks on the device's own software: what happens, the person's Wi-Fi for its first start, and the app. */
export function InPlaceStart({ f, s, m, ms, d = f.frame }: P) {
  const t = useKilnT();
  const tx = useText();
  const w = d.imageFlow.inPlace?.words;
  const blocked = f.blocked();
  const road = inPlaceRoad(f, d);
  return (
    <section className="card" aria-labelledby="h">
      <TestOnly f={f.frame} />
      <h2 id="h">{t('image.inPlace.title', { the: d.the })}</h2>
      <p className="lede">{w?.['inPlace.stage.lede']}</p>
      {s.changed && <Note tone="info">{t('image.changed', { the: d.the })}</Note>}
      {road.length > 0 && (
        <div className="road">
          <span className="road-h">{((time) => (time ? t('image.road.titleTime', { time }) : t('image.road.title')))(totalTime(d, f.recipe.id))}</span>
          <ol className="road-list">
            {road.map((x) => (
              <li key={x.text} className={x.you ? 'you' : undefined}>
                <span className="road-t">{tx(x.text)}</span>
                <span className="road-m">{x.time && <span className="road-time">{x.time}</span>}{x.you && <span className="road-you">{t('image.road.you')}</span>}</span>
              </li>
            ))}
          </ol>
        </div>
      )}
      <InPlaceNotice words={inPlaceWordsOf(d)} />
      <YourWifi d={d} f={f} s={s} />
      <ApkInput d={d} m={m} ms={ms} />
      {isBetaRelease(ms.release) && <p className="small">{t('release.beta')}</p>}
      {blocked && <Note tone="bad">{tx(blocked)}</Note>}
      <Foot>
        <button type="button" className="btn ember" disabled={!!blocked} onClick={() => f.toFastboot()}>{t('common.continue')}</button>
      </Foot>
    </section>
  );
}

/** Glassworks: its image, downloaded and checked, and what Kiln builds into it. */
export function ImageImage({ f, s, m, ms, d = f.frame }: P) {
  const t = useKilnT();
  const tx = useText();
  if (f.inPlace) return <InPlaceStart d={d} f={f} s={s} m={m} ms={ms} />;
  const blocked = f.blocked();
  const ready = s.files.every((x) => x.state === 'ok');
  return (
    <section className="card" aria-labelledby="h">
      <TestOnly f={f.frame} />
      <h2 id="h">{t('image.title', { the: d.the })}</h2>
      <p className="lede">{d.words['image.lede']}</p>
      {s.changed && <Note tone="info">{t('image.changed', { the: d.the })}</Note>}
      {s.files.map((x) => <FileRow key={x.name} f={f} file={x} />)}
      {f.recipe.release && <p className="small"><ImageRelease r={f.recipe} link /></p>}
      <ImageCredit f={d} />
      {ms.release && <ReleaseApk m={m} ms={ms} />}
      {isBetaRelease(ms.release) && <p className="small">{t('release.beta')}</p>}
      {/* Home Assistant and the Wi-Fi are set-up's, after the first start, as on every frame */}
      {!ms.release && (
        <div className="fields">
          <FilePick
            label={d.words['image.apkLabel']}
            accept=".apk,application/vnd.android.package-archive"
            fileName={ms.apk?.name}
            onFile={(x) => { void m.pickApk(x.name, x.arrayBuffer().then((b) => new Uint8Array(b))); }}
          />
        </div>
      )}
      {ms.apk && (!ms.release || ms.apk.error) && <p className={`small${ms.apk.error ? ' status err' : ''}`}>{ms.apk.name}: {ms.apk.error ? tx(ms.apk.error) : `${ms.apk.package}, ${fmtSize(ms.apk.size)}`}</p>}
      {blocked && ready && <Note tone="bad">{tx(blocked)}</Note>}
      {/* the flashed device is fine and keeps this browser's key: only the first start over adb is left (a real run, 2026-11-19) */}
      <p className="small">{rich(t, 'image.finishFirstStart', { finish: <button type="button" className="link" onClick={() => f.finishFirstStart()}>{t('image.finishFirstStart.button')}</button> })}</p>
      <Foot>
        <DownloadButton f={f} s={s} label={t('image.download')} />
      </Foot>
    </section>
  );
}

/** The frame's `winUsb`, on Windows only. */
function useWinUsb(d: DeviceFrame) {
  return useMemo(() => (hostOs() === 'win' ? d.drivers?.winUsb : undefined), [d]);
}

/** Fastboot by hand: the drawing, the numbered steps to tick off, what to watch for, then the browser's list. */
function ByHandFastboot({ d, cover }: { d: DeviceFrame; cover?: string }) {
  const t = useKilnT();
  const { uplight } = useContext(NavContext);
  const note = word(d, 'fastboot.byHandNote');
  const winUsb = useWinUsb(d);
  // last, as Zadig lists the device only once it is in fastboot
  const list = [
    ...lines(d.words['fastboot.byHandSteps']).map((x) => frameRich(x)),
    ...(winUsb ? [<WindowsUsb key="win-usb" setup={winUsb} the={d.the} guide={d.drivers?.guide} />] : []),
  ];
  const steps = <Instructions steps={list} label={t('image.fastboot.byHand')} />;
  return (
    <>
      {/* On Uplight, RecoveryStage renders the drawing on the fixed lit line in the stage column. */}
      {uplight ? steps : (
        <div className="howto">
          <div className="howto-art"><Recovery data={d.recovery} /></div>
          {steps}
        </div>
      )}
      {note && <Note tone="info">{note}</Note>}
      {cover && <Note tone="turn" title={t('image.fastboot.coverOff')}>{cover}</Note>}
    </>
  );
}

export function ImageFastboot({ f, s, d = f.frame }: P) {
  const t = useKilnT();
  const tx = useText();
  const r = s.fastboot;
  const again = f.inPlace && s.round === 2;
  const intro = word(d, 'fastboot.lede');
  return (
    <section className="card" aria-labelledby="h">
      {f.recipe.community && <Whose r={f.recipe} />}
      <h2 id="h">{again ? t('image.fastboot.again') : t('image.fastboot.title', { the: d.the })}</h2>
      {/* by hand first: most people install over the vendor's software, which Kiln can't reach over adb (the maintainer, 2026-11-19) */}
      {again ? <>
        {s.leftHotspot && <Note tone="ok" title={t('image.received.title', { the: d.the })}>{t('image.fastboot.backToWifi')}</Note>}
        <p className="lede">{t('image.fastboot.againLede')}</p>
        <UsbSetup d={d} />
        <Instructions steps={lines(d.imageFlow.inPlace?.words['inPlace.fastboot.again'] ?? '').map((x) => frameRich(x))} label={t('image.fastboot.againSteps')} />
      </> : s.restarted ? <>
        <p className="lede">{frameRich(d.words['fastboot.restarted'])}</p>
        <UsbSetup d={d} how="restarted" />
      </> : <>
        {intro && <p className="lede">{intro}</p>}
        <UsbSetup d={d} how="byHand" />
        <ByHandFastboot d={d} cover={f.inPlace ? d.imageFlow.inPlace?.words['inPlace.coverNote'] : undefined} />
      </>}
      {r && !r.ok && (
        <Note tone="bad" title={t('image.fastboot.wrong')}>
          <ul className="checks">{r.checks.map((c) => <li key={c.what} className={c.ok ? 'ok' : 'fail'}>{c.ok ? t('image.check', { what: tx(c.what), found: tx(c.found) }) : t('image.check.needs', { what: tx(c.what), found: tx(c.found), need: tx(c.need) })}</li>)}</ul>
        </Note>
      )}
      {!s.connecting && <BrowserAsk listed={d.listed} short={d.short} the={d.the} />}
      {s.connecting && <p className="status work" role="status">{tx(picking(d))}</p>}
      {s.connectError && <Note tone="bad">{tx(s.connectError)}</Note>}
      <Foot busy={s.connecting}>
        {/* Glassworks goes through the keep step, which reads Home Assistant's key and then restarts the device (PR 603); an
            in-place reinstall restarts straight away, after the frame's check of whether the device's own Wi-Fi is gone */}
        {!s.restarted && !again ? <button type="button" className="link foot-alt" disabled={s.connecting} onClick={() => { if (f.recipe.community || f.inPlace) void f.restartToFastboot(); else f.toKeep(); }}>{d.words['fastboot.overUsb']}</button> : <span />}
        <button type="button" className="btn ember" disabled={s.connecting} onClick={() => void f.connectFastboot()}>{t('common.connect')}</button>
      </Foot>
    </section>
  );
}

/**
 * The frame's one-time USB setup for this computer's system, near the top of a fastboot screen (installer.json
 * `device.drivers`, as the wizard's Connect shows a wizard frame's `drivers`): nothing on macOS, or for a frame that gives none.
 * On Windows, a frame that always needs it (`winUsb`) has the exact clicks instead: as the last of the steps into fastboot
 * `byHand`, or here when Kiln `restarted` the device into it. Neither: the second fastboot of one install, which the
 * first already set up.
 */
function UsbSetup({ d, how }: { d: DeviceFrame; how?: 'byHand' | 'restarted' }) {
  const os = useMemo(() => hostOs(), []);
  const winUsb = useWinUsb(d);
  if (winUsb && how === 'byHand') return null;
  if (winUsb && how === 'restarted') return <Note tone="info"><WindowsUsb afterEmpty restarted setup={winUsb} the={d.the} guide={d.drivers?.guide} /></Note>;
  return <DriverNote os={os} line={os === 'other' ? undefined : d.drivers?.[os]} guide={d.drivers?.guide} />;
}

/** What Kiln's checks read in fastboot, all passed: one calm line, the details beside it. */
function Checked({ d, checks }: { d: DeviceFrame; checks: readonly { what: string; found: string }[] }) {
  const t = useKilnT();
  const tx = useText();
  return (
    <Note tone="ok" title={cap(t('image.checked.title', { the: d.the }))}>
      {t('image.checked.body')}
      <Details label={t('image.checked.details')} hide={t('image.checked.hide')}><ul className="checks">{checks.map((c) => <li key={c.what}>{t('image.check', { what: tx(c.what), found: tx(c.found) })}</li>)}</ul></Details>
    </Note>
  );
}

export function ImageConfirm(p: P) {
  const t = useKilnT();
  const { f, s, d = f.frame } = p;
  const rev = reversible(d);
  if (f.recipe.community) return <ConfirmCommunity vendor={d.words['community.ifVendor']} f={f} s={s} reversible={rev} />;
  const r = s.fastboot!;
  if (f.inPlace) {
    return (
      <section className="card" aria-labelledby="h">
        <h2 id="h">{t('image.confirm.helper')}</h2>
        <Checked d={d} checks={r.checks} />
        <p className="lede">{d.imageFlow.inPlace?.words['inPlace.confirm.lede']}</p>
        <InPlaceNotice words={inPlaceWordsOf(d)} />
        <label className="check"><input type="checkbox" checked={s.understood} onChange={(e) => f.understand(e.target.checked)} />{' '}{t('image.confirm.understand', { the: d.the })}</label>
        <Foot>
          <button type="button" className="btn ember" disabled={!s.understood} onClick={() => void f.flash()}>{t('common.continue')}</button>
        </Foot>
      </section>
    );
  }
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{d.words['confirm.title']}</h2>
      <Checked d={d} checks={r.checks} />
      <Note tone="turn" title={t('image.confirm.before')}>{d.words['confirm.lede']}{rev ? ` ${rev}.` : ''}</Note>
      <label className="check"><input type="checkbox" checked={s.understood} onChange={(e) => f.understand(e.target.checked)} />{` ${d.words['confirm.understand']}`}</label>
      <Foot>
        <button type="button" className="btn ember" disabled={!s.understood} onClick={() => void f.flash()}>{t('image.confirm.install')}</button>
      </Foot>
    </section>
  );
}

type RowId = WorkStep | 'connect';
type RowDef = { id: RowId; label: string; time?: string; note?: string };

/**
 * The working screen's rows for each planned step from the warning on (ImageSession.writes()), in plain words: what
 * happens to the device, never how. `stage`: the in-place install's first fastboot session, which writes the helper.
 */
function rowsOf(d: DeviceFrame, stage: boolean): Record<string, RowDef[]> {
  const time = (k: string) => word(d, `time.${k}`);
  const firstStart = { id: 'first-boot' as const, label: t('image.row.firstStart'), time: time('first-start'), note: word(d, 'firstStart.note') ?? t('image.row.firstStart.note') };
  return {
    patch: [
      { id: 'patch', label: t('image.row.patch') },
      { id: 'system', label: t('image.row.system') },
      { id: 'userdata', label: t('image.row.userdata') },
    ],
    'flash-system': [{ id: 'flash-system', label: t('image.row.flashSystem'), time: time('flash-system') }],
    'flash-userdata': [stage
      ? { id: 'flash-userdata', label: t('image.row.flashHelper') }
      : { id: 'flash-userdata', label: t('image.row.flashUserdata'), time: time('flash-userdata'), note: t('image.row.flashUserdata.note') }],
    restart: [{ id: 'restart', label: stage ? t('image.row.restartHelper', { the: d.the }) : t('image.row.restart', { the: d.the }) }],
    'first-start': [firstStart],
    'system-key': [{ id: 'system-key', label: t('image.row.systemKey') }],
    'adb-key': [{ id: 'adb-key', label: t('image.row.adbKey') }],
    wifi: [{ id: 'wifi', label: t('image.row.wifi') }],
    'wifi-on': [{ id: 'wifi-on', label: t('image.row.wifiOn') }],
    stage: [{ id: 'stage', label: t('image.row.stage') }],
    'in-place': [{ id: 'in-place', label: t('image.row.inPlace') }],
    // an in-place install has no first start of its own: its wait is here, before the app goes in
    'app-install': [firstStart, { id: 'app-install', label: t('image.row.appInstall') }],
  };
}

/** Issue 580: the hand-back row joins Glassworks' first start, when the tab holds Home Assistant's key. */
const handBack = (): RowDef => ({ id: 'hand-back', label: t('image.row.handBack') });

/**
 * Every row of this part of the install, from the first write to the end, with the person's one click among them: the
 * working screen and the first start's screen show the same list, so nothing appears to go back. An in-place install
 * shows its first fastboot session's rows, or its second's.
 */
export function installRows(f: ImageSession, s: ImageState, d = f.frame): ProgressRow[] {
  const all = f.writes();
  const cut = all.findIndex((x) => x.do === 'receive');
  const stage = f.inPlace && s.round !== 2;
  const steps = !f.inPlace ? all : stage ? all.slice(0, cut) : all.slice(cut + 1);
  const ROWS = rowsOf(d, stage);
  const defs: RowDef[] = steps.flatMap((x) => [...(ROWS[x.do === 'flash' ? `flash-${x.partition}` : x.do] ?? []), ...(x.do === 'first-start' && keyHeld(s.key) ? [handBack()] : [])]);
  // the person's click: before the first start (or a community image's Wi-Fi on)
  const click = defs.findIndex((r) => r.id === 'first-boot' || r.id === 'wifi-on');
  if (click >= 0) defs.splice(click, 0, { id: 'connect', label: t('image.row.connect', { the: d.the }), note: t('image.row.connect.note') });
  const idx = (id?: string) => defs.findIndex((r) => r.id === id);
  let at: number;
  let cur: 'now' | 'turn' | 'bad' = 'now';
  if (s.screen === 'adb') {
    at = s.connecting && s.adbWaiting && idx('first-boot') >= 0 ? idx('first-boot') : idx('connect');
    cur = s.connecting ? 'now' : 'turn';
  } else {
    const step = s.work?.step;
    at = idx(step);
    if (at < 0 && step === 'first-boot') at = idx('connect') + 1;
    if (at < 0) at = 0;
    if (s.screen === 'error') cur = 'bad';
  }
  return rowsAt(defs.map((r, i) => (i === at && s.screen === 'working' && s.work?.step === r.id ? { ...r, x: s.work.x } : r)), Math.max(0, at), cur);
}

export function ImageWorking({ f, s, d = f.frame }: P) {
  const t = useKilnT();
  const rows = installRows(f, s, d);
  const at = useForward(rows.findIndex((r) => r.state !== 'done'));
  const shown = rows.map((r, i): ProgressRow => (i < at ? { ...r, state: 'done' } : i === at ? { ...r, state: r.state === 'next' ? 'now' : r.state } : { ...r, state: 'next' }));
  const starting = s.work?.step === 'first-boot';
  const stage = f.inPlace && s.round !== 2;
  const title = starting ? cap(t('image.firstStart.title', { the: d.the }))
    : stage ? t('image.working.helper')
    : f.recipe.community ? t('image.working.community', { name: f.recipe.name }) : t('firing.title');
  return (
    <section className="card" aria-labelledby="h">
      {f.recipe.community && <Whose r={f.recipe} />}
      <h2 id="h">{title}</h2>
      {starting
        ? <Wait what={t('image.working.waitFirstStart')} typical={word(d, 'time.first-start')} note={t('image.working.waitNote', { the: d.the })} />
        : <Hands the={d.the} />}
      <Progress rows={shown} label={title} />
      <Log s={s} />
    </section>
  );
}

export function ImageAdb({ f, s, m, ms, d = f.frame }: P) {
  const t = useKilnT();
  const tx = useText();
  const r = f.recipe;
  const waiting = s.connecting && s.adbWaiting;
  const rows = installRows(f, s, d);
  return (
    <section className="card" aria-labelledby="h">
      {r.community && <Whose r={r} />}
      {!s.connecting && <span className="turn-label"><span className="pulse" />{t('wizard.yourTurn')}</span>}
      <h2 id="h">{waiting ? cap(t('image.firstStart.title', { the: d.the })) : t('image.row.connect', { the: d.the })}</h2>
      {!waiting && (r.community
        ? <p className="lede">{t('image.adb.community')}</p>
        : <p className="lede">{frameRich(d.words['adb.firstStart'])}</p>)}
      {f.inPlace && !waiting && <p className="small">{d.imageFlow.inPlace?.words['inPlace.appInstall.lede']}</p>}
      {/* until an APK passes its checks: one the checks refused (another app's, say) keeps the picker, with why */}
      {f.inPlace && !m.apkBytes() && <ApkInput d={d} m={m} ms={ms} />}
      {waiting
        ? <Wait what={t('image.adb.waitStarting')} typical={word(d, 'time.first-start')} note={t('image.adb.waitNote')} />
        : s.connecting ? <p className="status work" role="status">{tx(picking(d))}</p>
        : <BrowserAsk listed={d.listed} short={d.short} the={d.the} />}
      {s.connectError && <Note tone="bad">{tx(s.connectError)}</Note>}
      <Progress rows={rows} label={t('image.adb.progress')} />
      {/* the system is written: no Start over. The honest ways out are the restore point (the rail's), or writing the image again */}
      {!s.connecting && (
        <Foot>
          {!r.community && !f.inPlace ? <button type="button" className="btn ghost" onClick={() => f.retry()}>{t('image.adb.writeAgain')}</button> : <span />}
          <button type="button" className="btn ember pulsing" disabled={f.inPlace && !m.apkBytes()} onClick={() => void f.connectAdb()}>{t('common.connect')}</button>
        </Foot>
      )}
      <Log s={s} />
    </section>
  );
}

/** A community image's Done (Glassworks' is the standard flow's, with ImageOutcome under it). */
export function ImageDone({ f, s }: P) {
  return <DoneCommunity f={f} log={<Log s={s} />} />;
}

/**
 * What Glassworks' first start left to say on the standard flow's Done: whether it is the only home screen (with the
 * fix), Home Assistant's key, the way back to the community image, and how reversible it is. `away`: the way back
 * opens the install's first screen again.
 */
export function ImageOutcome({ f, s, away, d = f.frame }: { d?: DeviceFrame; f: ImageSession; s: ImageState; away: () => void }) {
  const t = useKilnT();
  const rev = reversible(d);
  const fb = s.firstBoot;
  const noHome = fb?.home.result === 'none';
  const stranded = fb && fb.home.result !== 'set' && !noHome;
  const other = f.recipes.find((r) => r.community);
  return (
    <>
      {stranded && (
        <Note tone="bad" title={t('image.home.notOnly')}
          action={<button type="button" className="btn ghost" disabled={s.fixing} onClick={() => void f.fixHome()}>{s.fixing ? t('image.home.hiding') : t('image.home.hideAgain')}</button>}>
          {fb.home.result === 'chooser'
            ? (fb.home.left.length ? rich(t, 'image.home.chooserLeft', { left: <code>{fb.home.left.join(', ')}</code> }) : t('image.home.chooser'))
            : fb.home.focused
              ? (fb.home.left.length ? rich(t, 'image.home.openedLeft', { app: <code>{fb.home.focused}</code>, left: <code>{fb.home.left.join(', ')}</code> }) : rich(t, 'image.home.opened', { app: <code>{fb.home.focused}</code> }))
              : (fb.home.left.length ? rich(t, 'image.home.otherLeft', { other: <code>{t('image.home.other')}</code>, left: <code>{fb.home.left.join(', ')}</code> }) : rich(t, 'image.home.otherOpened', { other: <code>{t('image.home.other')}</code> }))}
          {` ${d.words['done.noTouch']}`}
        </Note>
      )}
      {noHome && (
        <Note tone="bad" title={t('image.home.none')}>
          {fb.home.left.length ? rich(t, 'image.home.staysApp', { app: <code>{fb.home.left.join(', ')}</code> }) : t('image.home.staysLauncher')}
          {` ${d.words['done.noHomeFix']}`}
        </Note>
      )}
      {fb && <KeyOutcome k={s.key} d={d} />}
      {f.inPlace && (
        <Note tone="info" title={t('image.wayBack')} icon={<UndoGlyph />}
          action={<button type="button" className="btn ghost" onClick={() => { away(); void f.startUndo(); }}>{t('image.restoreOriginal')}</button>}>
          {d.imageFlow.inPlace?.words['inPlace.wayBack']}
        </Note>
      )}
      {other && !f.inPlace && <WayBack f={f} other={other} then={away} />}
      {/* the frame's rating is for the image install; an in-place install keeps the stock system and its way back above */}
      {rev && !f.inPlace && <p className="small">{rev}.</p>}
    </>
  );
}

const UndoGlyph = () => (
  <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d="M9 14L4 9l5-5" /><path d="M4 9h10.5a5.5 5.5 0 0 1 0 11H11" /></svg>
);

export function ImageError({ f, s, d = f.frame }: P) {
  const t = useKilnT();
  const tx = useText();
  const inFastboot = !!s.work && !s.bundleLost && !['first-boot', 'hand-back', 'restart', 'wifi-on', 'app-install'].includes(s.work.step);
  const kept = f.inPlace && s.restorePoint?.status === 'ready';
  // an in-place install that can't go on: its bundle is gone after a write, or the system didn't take the change. The
  // way back, on the restore point saved before the first write, is the one way on
  const restoreOnly = f.inPlace && (s.bundleLost === 'restore' || !!s.notTaken);
  const safe = s.wifiOnFailed ? cap(t('image.error.safe.wifiOn', { the: d.the }))
    : f.inPlace && s.notTaken ? cap(t('image.error.safe.notTaken', { the: d.the }))
    : f.inPlace && s.bundleLost === 'restore' ? t('image.error.safe.bundleLost')
    : inFastboot ? cap(kept ? t('image.error.safe.fastbootKept', { the: d.the }) : t('image.error.safe.fastboot', { the: d.the }))
    : kept ? t('image.error.safe.kept') : undefined;
  const fix = s.wifiOnFailed ? t('image.error.fix.wifiOn')
    : restoreOnly ? (s.notTaken ? t('image.error.fix.restoreWrite') : t('image.error.fix.restoreFirstWrite'))
    : inFastboot ? (s.files.every((x) => x.state === 'ok') ? t('image.error.fix.reconnect') : t('image.error.fix.redownload'))
    : t('image.error.fix.ready');
  return (
    <Problem title={s.wifiOnFailed ? t('image.error.wifiOn') : t('image.error.title')} safe={safe} safeTone={restoreOnly || inFastboot ? 'info' : 'ok'} fix={<>
      <p>{fix}</p>
      {s.flashFailed && !f.recipe.community && !f.inPlace && !s.noFill && <p className="small">{d.words['error.noFill']}</p>}
    </>} details={<><pre className="raw">{s.error}</pre><pre className="rawlog">{[...s.log].reverse().join('\n') || t('log.empty')}</pre></>}>
      {f.recipe.community && <Whose r={f.recipe} />}
      {s.wifiOnFailed && s.connecting && <p className="status work" role="status">{tx(picking(d))}</p>}
      {s.wifiOnFailed && s.connectError && <Note tone="bad">{tx(s.connectError)}</Note>}
      {!restoreOnly && !s.undo && !f.recipe.community && <StoppedInstall again frame={f.frame.id} log={s.log} stopped={s.stopped} />}
      {/* Back to the download, when the step that stopped can start over from it; Start over and the restore point are the rail's */}
      <Foot back={!s.wifiOnFailed && !f.inPlace && f.tryAgainLands() !== 'image' ? { run: () => f.retry() } : undefined} backLabel={t('image.error.backToDownload')}>
        <span className="links">
          {!restoreOnly && !s.undo && !f.recipe.community && <StoppedInstall frame={f.frame.id} log={s.log} stopped={s.stopped} />}
          {s.flashFailed && !f.recipe.community && !f.inPlace && !s.noFill && <button type="button" className="btn ghost" onClick={() => f.retryWithoutFill()}>{t('image.error.noFill')}</button>}
          {s.wifiOnFailed && <button type="button" className="btn ghost" disabled={s.connecting} onClick={() => void f.connectAdb()}>{t('image.error.connectAgain')}</button>}
        </span>
        {/* the step that stopped, on its own screen: the first start over adb, a write over fastboot, else the download. A
            bundle lost after a write can't be built from again, and a system that didn't take the change can't be
            installed on: the way back, on the restore point saved before it (the rail doesn't offer it twice) */}
        {restoreOnly ? <button type="button" className="btn ember" onClick={() => void f.restoreAfterError()}>{t('image.restoreOriginal')}</button>
          : !s.wifiOnFailed && <button type="button" className="btn ember" onClick={() => f.tryAgain()}>{t('common.tryAgain')}</button>}
      </Foot>
    </Problem>
  );
}

/** Saves a Blob as a file, from the page (the restore point's download). */
function saveFile(blob: Blob, name: string) {
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = name;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 10_000);
}

/** The receive step: the bundle from the device's setup agent (InPlaceScreens). */
export function InPlaceReceive({ f, s, d = f.frame }: P) {
  const r = s.receive ?? { stage: 'waiting-boot', channel: null, progress: null, pageUrl: null, fallback: null, error: null, bluetooth: true, network: null, joined: false };
  return (
    <>
      <ReceiveScreen log={<Log s={s} />} stage={r.stage} channel={r.channel} bluetoothAvailable={r.bluetooth} progress={r.progress} agentPageUrl={r.pageUrl}
        agentPageGuessed={r.pageGuessed} agentPort={f.frame.imageFlow.inPlace?.channels.lan?.port}
        fallbackReason={r.fallback} errorMessage={r.error} words={inPlaceWordsOf(d)}
        onConnectBluetooth={() => void f.receive()} onRetryLan={() => void f.receive()} onPickFile={(x) => void f.receiveFile(x)}
        onCancel={r.stage === 'transferring' || r.stage === 'connecting' ? () => void f.cancelReceive() : undefined}
        onRetry={() => f.receiveAgain()} onContinueUnverified={() => void f.receiveUnverified()}
        network={r.network} joined={r.joined} wifiFailed={r.wifiFailed} onContinueWifi={() => void f.receiveWifi()} onByHand={() => f.receiveByHand()} />
    </>
  );
}

/** The restore point, saved in this browser and read back before any system write. */
export function InPlaceRestorePoint({ f, s, d = f.frame }: P) {
  const r = s.restorePoint ?? { status: 'saving', digest: null, downloaded: false, error: null, filename: 'restore.sparse' };
  const [failed, setFailed] = useState<string | null>(null);
  return (
    <>
      <RestorePointScreen log={<Log s={s} />} status={r.status} verifiedDigest={r.digest} downloaded={r.downloaded} offered={r.offered} restoreFilename={r.filename} errorMessage={r.error} full={r.full} notOriginal={r.notOriginal}
        words={inPlaceWordsOf(d)} downloadError={failed}
        onDownload={() => { setFailed(null); void f.restoreZip().then(({ blob, name }) => saveFile(blob, name)).catch((e: Error) => setFailed(e.message)); }}
        onConfirmCopy={() => void f.confirmCopy()}
        onContinue={() => void f.continueInstall()} onRetry={() => f.retryRestorePoint()} />
    </>
  );
}

/** The way back from an in-place install: the restore point written over the blocks it changed. */
export function InPlaceUndo({ f, s, d = f.frame }: P) {
  const t = useKilnT();
  const tx = useText();
  const u = s.undo ?? { at: 'start' };
  const words = d.imageFlow.inPlace?.words;
  const changed = u.kind === 'changed';
  const kind = <><UndoKind u={u} the={d.the} /><UndoDoubts u={u} the={d.the} /></>;
  const checking = u.checking && <p className="status work" role="status">{t('image.undo.row.check')}</p>;
  const notKept = u.notKept && <Note tone="turn">{t('image.undo.notKept', { the: d.the })}</Note>;
  if (u.at === 'startup' || u.at === 'restart-error') {
    const failed = u.at === 'restart-error';
    return (
      <section className="card" aria-labelledby="h">
        <h2 id="h">{failed ? t('image.undo.startup.failed') : t('image.undo.startup.check')}</h2>
        <p className="lede">{cap(t('image.undo.startup.written', { the: d.the }))} {failed ? t('image.undo.startup.retry') : t('image.undo.done.lede', { the: d.the })}</p>
        <p className="small">{t('image.undo.done.checked')} {cap(changed ? t('image.undo.changed.unreadable', { the: d.the }) : t('image.undo.done.unreadable', { the: d.the }))}</p>
        {kind}
        {notKept}
        {checking}
        {s.connectError && <Note tone="bad">{tx(s.connectError)}</Note>}
        <Foot back={null} busy={s.connecting}>
          {failed ? <button type="button" className="btn ghost" disabled={s.connecting} onClick={() => { void f.undoFlash(); }}>{t('common.tryAgain')}</button>
            : <Link className="btn ghost" href="/">{t('done.backToKiln')}</Link>}
          <button type="button" className="btn ember" disabled={s.connecting} onClick={() => { f.confirmUndoStartup(); }}>{changed ? cap(t('image.undo.changed.confirm', { the: d.the })) : t('image.undo.startup.confirm')}</button>
        </Foot>
        <Log s={s} />
      </section>
    );
  }
  if (u.at === 'done') {
    return (
      <section className="card" aria-labelledby="h">
        <Outcome>{t('image.undo.done.title')}</Outcome>
        <p className="lede">{changed ? t('image.undo.changed.seen', { the: d.the }) : t('image.undo.startup.seen')}</p>
        {/* the restore's exception to read-back (AGENTS.md hard rule 1): checked before the write, not after it */}
        <p className="small">{t('image.undo.done.checked')} {cap(changed ? t('image.undo.changed.unreadable', { the: d.the }) : t('image.undo.done.unreadable', { the: d.the }))}</p>
        {kind}
        <Foot back={null}>
          <button type="button" className="btn ghost" onClick={() => f.backToChoice()}>{t('image.undo.installAgain')}</button>
          <Link className="btn ember" href="/">{t('done.backToKiln')}</Link>
        </Foot>
        <Log s={s} />
      </section>
    );
  }
  if (u.refused) {
    // a check before the first write failed (restore.ts): nothing was written, and the way out is another restore point
    // or another install
    return (
      <Problem title={t('image.undo.refused.title')} safeTone="info" safe={tx(u.refused)}
        fix={t('image.undo.refused.fix')}
        details={<pre className="rawlog">{[...s.log].reverse().join('\n') || t('log.empty')}</pre>}>
        <Foot back={null}>
          <button type="button" className="btn ghost" onClick={() => void f.startUndo()}>{t('image.undo.pickAnother')}</button>
          <button type="button" className="btn ember" onClick={() => f.backToChoice()}>{t('image.undo.chooseInstall')}</button>
        </Foot>
      </Problem>
    );
  }
  if (u.at === 'error') {
    return (
      <Problem title={t('image.undo.error.title')} safeTone="info"
        safe={cap(u.notKept ? t('image.undo.error.safeNotKept', { the: d.the }) : t('image.undo.error.safe', { the: d.the }))}
        fix={u.notKept ? t('image.undo.notKept', { the: d.the }) : t('image.undo.error.fix', { the: d.the })}
        details={<>{u.error && <pre className="raw">{u.error}</pre>}<pre className="rawlog">{[...s.log].reverse().join('\n') || t('log.empty')}</pre></>}>
        {checking}
        {s.connectError && <Note tone="bad">{tx(s.connectError)}</Note>}
        <Foot back={null} busy={s.connecting}><button type="button" className="btn ember" disabled={s.connecting} onClick={() => void f.undoFlash()}>{t('common.tryAgain')}</button></Foot>
      </Problem>
    );
  }
  if (u.at === 'working') {
    // the checks ran before the first write; no read-back row after it: the restore can't be read back (the log says so)
    const rows = rowsAt([{ id: 'check', label: t('image.undo.row.check') }, { id: 'write', label: changed ? t('image.undo.working.progress') : t('image.undo.row.write'), x: u.x ?? 0 }, { id: 'restart', label: t('image.row.restart', { the: d.the }) }], 1);
    return (
      <section className="card" aria-labelledby="h">
        <h2 id="h">{changed ? t('image.undo.working.progress') : t('image.undo.working.title')}</h2>
        <Hands the={d.the} />
        {kind}
        {notKept}
        <Progress rows={rows} label={t('image.undo.working.progress')} />
        <Log s={s} />
      </section>
    );
  }
  if (u.at === 'fastboot') {
    return (
      <section className="card" aria-labelledby="h">
        <h2 id="h">{t('image.fastboot.title', { the: d.the })}</h2>
        {kind}
        {/* beside what it is about: the button waits for it, and the steps are long */}
        {changed && <label className="check"><input type="checkbox" checked={!!u.understood} disabled={s.connecting} onChange={(e) => { f.understandRestore(e.target.checked); }} />{' '}{t('image.undo.changed.understand')}</label>}
        {u.restarted ? <>
          <p className="lede">{frameRich(d.words['fastboot.restarted'])}</p>
          <UsbSetup d={d} how="restarted" />
        </> : <>
          <UsbSetup d={d} how="byHand" />
          <ByHandFastboot d={d} />
        </>}
        {u.error && <Note tone="bad">{frameRich(tx(u.error))}</Note>}
        {!s.connecting && <BrowserAsk listed={d.listed} short={d.short} the={d.the} />}
        {!u.compared && !u.run && !u.misfit && <Note tone="turn">{t('image.undo.notCompared', { the: d.the })}</Note>}
        {checking}
        {s.connectError && <Note tone="bad">{tx(s.connectError)}</Note>}
        <Foot busy={s.connecting}>
          <button type="button" className="btn ember" disabled={s.connecting || (changed && !u.understood)} onClick={() => void f.undoFlash()}>{t('image.undo.connectRestore')}</button>
        </Foot>
      </section>
    );
  }
  const risky = u.blocked || u.misfit?.why === 'unknown';
  // over USB Kiln writes only an original: where there is none, that way isn't offered
  const usb = u.options ? u.options.some((x) => x.kind !== 'changed') && !(u.fitAll && !u.source) : !!u.source && !changed;
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{t('image.restoreOriginal')}</h2>
      {!changed && <p className="lede">{words?.['inPlace.wayBack']}</p>}
      {u.switched && <Note tone="turn" title={t('image.undo.switched.title')}>{t('image.undo.switched.body')}</Note>}
      {u.source && kind}
      {u.source && u.helped && <Note tone="info">{t('image.undo.file.helped', { the: d.the })}</Note>}
      {u.source === 'browser' && !u.kind && !u.blocked && !u.misfit && !u.options && <Note tone="ok" title={t('image.undo.found.title')}>{t('image.undo.found.body')}</Note>}
      {u.source === 'file' && <Note tone="ok" title={t('image.undo.file.title')}>{u.fileName ?? t('image.undo.file.picked')}</Note>}
      {checking}
      {!u.source && !u.options && !u.checking && <Note tone="turn" title={t('image.undo.pick.title')}>{u.needs ? t('image.undo.pick.first', { the: d.the }) : t('image.undo.pick.body')}</Note>}
      {u.options && !u.checking && <UndoChoice f={f} u={u} the={d.the} busy={s.connecting} />}
      {u.blocked && !u.checking && <Note tone="turn" title={u.unlisted ? t('image.undo.unlisted.title') : t('image.undo.blocked.title')}>{u.unlisted ? t('image.undo.unlisted.body', { the: d.the }) : t('image.undo.blocked.body', { the: d.the })}{usb && !u.onlyZip && <> {t('image.undo.blocked.usb', { the: d.the })}</>}</Note>}
      {u.unlisted && !u.checking && <pre className="raw">{u.unlisted}</pre>}
      {risky && u.source && !u.checking && <label className="check"><input type="checkbox" checked={!!u.risk} disabled={s.connecting} onChange={(e) => { f.takeRisk(e.target.checked); }} />{' '}{cap(t('image.undo.blocked.risk', { the: d.the }))}</label>}
      <div className="fields">
        <FilePick
          label={u.source ? t('image.undo.field.another') : t('image.undo.field')}
          hint={frameRich(t('undo.backup.fileHint', { prefix: f.recipe.id }))}
          accept=".zip,application/zip"
          fileName={u.fileName}
          disabled={s.connecting}
          onFile={(x) => { void f.pickRestoreZip(x); }}
        />
      </div>
      {u.error && <Note tone="bad">{frameRich(tx(u.error))}</Note>}
      {s.connecting && !u.checking && <p className="status work" role="status">{tx(picking(d))}</p>}
      {s.connectError && <Note tone="bad">{tx(s.connectError)}</Note>}
      {!changed && !risky && <p className="small">{t('image.undo.restartNote', { the: d.the })}</p>}
      {(u.blocked || u.misfit || u.needs || u.error || (!u.source && !u.options)) && !u.checking && <UndoStuck f={f} s={s} the={d.the} />}
      <Foot back={{ run: () => f.backToChoice() }} busy={s.connecting}>
        <button type="button" className="btn ghost" disabled={!u.source || (risky && !u.risk) || u.checking || s.connecting} onClick={() => { f.undoByHand(); }}>{t('image.undo.byHand')}</button>
        <button type="button" className="btn ember" disabled={!usb || u.checking || s.connecting} onClick={() => void f.undoRestart()}>{t('image.undo.restartUsb')}</button>
      </Foot>
    </section>
  );
}

export function ImageScreens(p: P) {
  const { s } = p;
  return s.resumed ? <ImageResume {...p} />
    : s.screen === 'receive' ? <InPlaceReceive {...p} />
    : s.screen === 'restore-point' ? <InPlaceRestorePoint {...p} />
    : s.screen === 'undo' ? <InPlaceUndo {...p} />
    : s.screen === 'choose' ? <Choose d={p.d} f={p.f} s={s} />
    : s.screen === 'image' ? <ImageImage {...p} />
    : s.screen === 'download' ? <Download f={p.f} s={s} />
    : s.screen === 'keep' ? <ImageKeep {...p} />
    : s.screen === 'fastboot' ? <ImageFastboot {...p} />
    : s.screen === 'confirm' ? <ImageConfirm {...p} />
    : s.screen === 'working' ? <ImageWorking {...p} />
    : s.screen === 'adb' ? <ImageAdb {...p} />
    : s.screen === 'done' ? <ImageDone {...p} />
    : <ImageError {...p} />;
}

/** Start over's dialog, while the session asks it (`startingOver`): what starts again, what stays, then the confirm. */
export function ImageStartOver({ f, s, d = f.frame }: Pick<P, 'f' | 's' | 'd'>) {
  const t = useKilnT();
  const what = f.inPlace ? d.imageFlow.inPlace?.words['inPlace.startOver'] : undefined;
  if (!what) return null;
  return (
    <StartOverDialog open={!!s.startingOver} onOpenChange={(o) => f.askStartOver(o)} onConfirm={() => f.startOver()} the={d.the}
      resets={[what, t('image.startOver.where')]}
      keeps={[t('image.startOver.wifiApp'), t('image.startOver.copied', { the: d.the })]} />
  );
}

/** The image flow's ways out, under the rail: Start over while it is honest, else the restore point once the system is changed. */
export function imageActions({ f, s }: Pick<P, 'f' | 's' | 'd'>): FlowActionSpec[] {
  if (s.screen === 'undo' || !f.idle()) return [];
  if (f.canStartOver() && f.frame.imageFlow.inPlace?.words['inPlace.startOver']) return [{ label: t('image.startOver'), run: () => f.askStartOver() }];
  if (f.inPlace && f.written() === 'system') {
    // the error's own foot offers it as its one action: a bundle lost after a write, a system that didn't take the change
    if (s.screen === 'error' && (s.bundleLost === 'restore' || s.notTaken)) return [];
    // a stop in the second fastboot session: the restore point from fastboot, where the device still is. A stop in the
    // app's install (after a reload too): this run's restore point, in this browser or in its zip
    const fromError = s.screen === 'error' && s.round === 2 && (s.restorePoint?.status === 'ready' || s.work?.step === 'app-install');
    return [{ label: t('image.restoreOriginal'), icon: 'restore', run: () => (fromError ? f.restoreAfterError() : void f.startUndo()) }];
  }
  return [];
}

/** Why the steps behind a write can't be returned to: what is on the device now. */
export function imageLock(f: ImageSession): string | undefined {
  const d = f.frame;
  const w = f.written();
  if (w === 'none') return undefined;
  if (f.inPlace) return w === 'stage' ? t('image.lock.helper', { the: d.the }) : cap(t('image.lock.changed', { the: d.the }));
  return f.state.screen === 'error' ? t('image.lock.unfinished', { the: d.the }) : t('image.lock.written', { name: f.recipe.name, the: d.the });
}

/**
 * The rail with the way back to each done step (docs/design/kiln/navigation.md): the device picker, the choice and the
 * download, while nothing runs and nothing is written. Behind a write a step is locked, and `imageLock` says why.
 */
export function imageNav(f: ImageSession, s: ImageState): RailStep[] {
  const d = f.frame;
  const steps = imageRail(s, d, f.recipe.community, f.inPlace);
  const idle = f.idle() && !s.resumed;
  if (s.screen === 'undo') {
    // the way back's own rail: from its fastboot step, back to the restore point
    return steps.map((x, i) => (i === 0 && x.mark === 'done' && idle && s.undo?.at === 'fastboot' ? { ...x, go: { run: () => void f.startUndo() } } : x));
  }
  const written = f.written() !== 'none';
  const before = ['image', 'download', 'keep', 'fastboot', 'confirm'].includes(s.screen) && !(f.inPlace && s.round === 2);
  const go = (name: string): RailStep['go'] => {
    if (!idle || written || !before) return undefined;
    if (name === d.short) return { href: '/' };
    if (name === t('image.rail.choose') && !s.link && s.screen !== 'choose') return { run: () => f.backToChoice() };
    if ((name === t('image.rail.download') || name === t('image.rail.prepare')) && ['keep', 'fastboot', 'confirm'].includes(s.screen)) return { run: () => f.retry() };
    return undefined;
  };
  // a write that stopped, on a device still in fastboot: its download is one step back (the error's Back to download)
  const redo = s.screen === 'error' && idle && !f.inPlace && !s.wifiOnFailed && f.tryAgainLands() !== 'image';
  return steps.map((x) => {
    if (x.mark !== 'done') return x;
    const to = s.screen === 'choose' && x.name === d.short && idle ? { href: '/' }
      : redo && x.name === t('image.rail.download') ? { run: () => f.retry() }
      : go(x.name);
    return to ? { ...x, go: to } : written ? { ...x, lock: true } : x;
  });
}

/** What the resume screen says the device has now, by the mark it opened on. */
function resumeNow(f: ImageSession, s: ImageState, d = f.frame): { t: string; d: string } {
  const the = d.the;
  switch (s.resumed) {
    case 'staged': return { t: t('image.lock.helper', { the }), d: cap(t('image.resume.staged', { the })) };
    case 'received': return f.written() === 'system'
      ? { t: t('image.resume.partly.title'), d: t('image.resume.partly.body') }
      : { t: t('image.received.title', { the }), d: cap(t('image.resume.received', { the })) };
    case 'flashed': return { t: t('image.lock.written', { name: f.recipe.name, the }), d: t('image.resume.flashed') };
    default: return { t: t('image.resume.unfinished.title', { the }), d: t('image.resume.unfinished.body', { the }) };
  }
}

/**
 * Where an install stopped, when this page load opens on an earlier one's mark: what's done, what the device has now,
 * and Continue, with the ways out beside it. Continue lands on the same step the mark resumed on before.
 */
export function ImageResume({ f, s, d = f.frame }: P) {
  const t = useKilnT();
  const tx = useText();
  const rail = imageRail({ ...s, resumed: undefined }, d, f.recipe.community, f.inPlace);
  const done = rail.slice(1).filter((x) => x.mark === 'done').map((x) => x.name);
  const next = rail.find((x) => x.mark !== 'done')?.name;
  const now = resumeNow(f, s, d);
  const restore = f.inPlace && (s.resumed === 'flashed' || f.written() === 'system');
  return (
    <section className="card" aria-labelledby="h">
      <h2 id="h">{t('image.resume.title')}</h2>
      <p className="lede">{t('image.resume.lede', { name: f.recipe.name })}</p>
      <Progress rows={rowsAt([...done, ...(next ? [next] : [])].map((x) => ({ id: x, label: x })), done.length, 'turn')} label={t('image.resume.progress')} />
      <Note tone={s.resumed === 'received' && f.written() === 'system' ? 'turn' : 'info'} title={tx(now.t)} icon={<ClockGlyph />}>{tx(now.d)}</Note>
      <Foot back={null}>
        <span className="links">
          {f.canStartOver() && f.frame.imageFlow.inPlace?.words['inPlace.startOver'] && <button type="button" className="btn ghost" onClick={() => f.askStartOver()}>{t('image.startOver')}</button>}
          {restore && <button type="button" className="btn ghost" onClick={() => void f.startUndo()}>{t('image.restoreOriginal')}</button>}
        </span>
        <button type="button" className="btn ember" onClick={() => f.continueResume()}>{t('common.continue')}</button>
      </Foot>
    </section>
  );
}
