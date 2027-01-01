'use client';
// An in-place install: the device restarts into a small setup helper (the agent), Kiln copies from it what the install
// changes (the bundle: from a saved copy, over the local network, over Bluetooth or as a file the person picks), and
// before anything is written Kiln keeps a restore point in this browser. The screens never say "bundle" or "agent":
// people see the parts of their device's system that Kiln copies, and a setup helper. Same design as ImageScreens (docs/design/kiln): one idea per screen, one ember button, a way
// out on every screen. Nothing here names a frame: what the device is called and what only it needs said come in
// `words`, from the frame's data.
import { useState, type ReactNode } from 'react';
import { FilePick } from '../components/FilePick';
import { Foot } from '../components/Nav';
import { BrowserAsk, Hands, Instructions, Note, Problem, Progress, Wait, rowsAt } from '../components/Kit';
import { cap, useText } from '../i18n/I18n';
import { kilnText as t, useKilnT } from '../i18n/kiln';
import { rich } from '../i18n/rich';

/**
 * Copy a frame may supply (installer.json `words`). Every key is optional: the screens fall back to plain, neutral
 * words. `the` is how a sentence names the device ("the panel"); `coverNote` is anything the person must keep doing
 * through the install (a cover left off, a cable left in).
 */
export interface InPlaceWords {
  the?: string;
  title?: string;
  bootHint?: string;
  coverNote?: string;
  changes?: string;
  restoreTitle?: string;
  restoreLede?: string;
  /** How long the device takes to start its setup helper ("1–2 minutes"). */
  agentTime?: string;
  [key: string]: string | undefined;
}

export type ReceiveStage = 'waiting-boot' | 'ready' | 'connecting' | 'cache-hit' | 'transferring' | 'lna-denied' | 'wifi-unreachable' | 'file-fallback' | 'verifying' | 'unverified' | 'error';
export type ReceiveChannel = 'cache' | 'lan' | 'ble' | 'file';

export interface ReceiveProgress {
  receivedBytes: number;
  totalBytes: number;
  bytesPerSecond: number;
  etaSeconds: number | null;
  /** Which pass over missing pieces this is: 0 or absent on the first send. */
  resendPass?: number;
}

export interface ReceiveScreenProps {
  stage: ReceiveStage;
  channel: ReceiveChannel | null;
  bluetoothAvailable: boolean;
  progress: ReceiveProgress | null;
  /** The setup agent's own page, where the bundle can be downloaded by hand. */
  agentPageUrl: string | null;
  /** `agentPageUrl` is the device's address from before its restart: the agent may have another now. */
  agentPageGuessed?: boolean;
  /** The agent's HTTP port, for the download by hand when Kiln doesn't know its address. */
  agentPort?: number;
  /** Why Kiln moved to another channel (local network to Bluetooth, say): said calmly, not as an error. */
  fallbackReason: string | null;
  errorMessage: string | null;
  words: InPlaceWords;
  onConnectBluetooth(): void;
  onRetryLan?: () => void;
  onPickFile(file: File): void;
  onCancel?: () => void;
  onRetry?: () => void;
  /** Continue anyway, on the signature warning. */
  onContinueUnverified?: () => void;
  /**
   * The device's own Wi-Fi network, when it opens one: the screen asks the person to join it, and Continue fetches the
   * bundle over it (`onContinueWifi`). Bluetooth is then the other way, chosen, never switched to on its own.
   */
  network?: string | null;
  /** The agent answers on that network: this computer joined it. */
  joined?: boolean;
  /** Why the last try over that network failed. */
  wifiFailed?: 'lna-denied' | 'unreachable';
  onContinueWifi?: () => void;
  /** The by-hand screen (download from the agent's page, then pick the file). */
  onByHand?: () => void;
  /** The technical log, last inside the card. */
  log?: ReactNode;
}

const WifiGlyph = ({ size = 22 }: { size?: number }) => (
  <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" aria-hidden="true">
    <path d="M2 8.8a15 15 0 0 1 20 0" /><path d="M5 12.4a10 10 0 0 1 14 0" /><path d="M8.5 15.9a5 5 0 0 1 7 0" /><circle cx="12" cy="19.5" r="1" fill="currentColor" />
  </svg>
);
const BluetoothGlyph = () => (
  <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d="M7 7l10 10-5 5V2l5 5L7 17" /></svg>
);


const DownloadGlyph = () => (
  <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d="M12 4v11M7 10l5 5 5-5M5 20h14" /></svg>
);

/** The device's own network, by name: the one thing the person needs to join it. */
function NetworkTile({ name, on }: { name: string; on: boolean }) {
  const t = useKilnT();
  return (
    <div className={`net${on ? ' on' : ''}`}>
      <span className="ico"><WifiGlyph /></span>
      <span className="grow"><span className="lab">{on ? t('inPlace.net.joined') : t('inPlace.net.toJoin')}</span><span className="name">{name}</span><span className="sub">{t('inPlace.net.noPassword')}</span></span>
    </div>
  );
}

/** Joining the device's own Wi-Fi, then Continue: the transfer's first screen on a device that opens one. */
function JoinWifi(p: ReceiveScreenProps & { network: string }) {
  const t = useKilnT();
  const the = theOf(p.words);
  const waiting = p.stage === 'waiting-boot' && !p.joined;
  const connecting = p.stage === 'connecting';
  return (
    <section className="card" aria-labelledby="h">
      <h1 id="h">{p.joined ? t('inPlace.join.on', { the }) : t('inPlace.join.title', { the })}</h1>
      <p className="lede">{cap(t('inPlace.join.lede', { the }))}</p>
      {waiting && <Wait what={t('inPlace.join.waiting')} typical={p.words.agentTime ? t('inPlace.join.appear', { time: p.words.agentTime }) : undefined} note={t('inPlace.darkScreen')} />}
      <Instructions label={t('inPlace.join.steps')} steps={[
        <>{t('inPlace.join.step1')}</>,
        <>{t('inPlace.join.step2')}<NetworkTile name={p.network} on={!!p.joined} /></>,
        <>{t('inPlace.join.step3')}</>,
      ]} />
      {!p.joined && <p className="small">{t('inPlace.join.noInternet')}</p>}
      {connecting
        ? <p className="status work" role="status">{t('inPlace.connecting')}</p>
        : p.joined
          ? <p className="live ok" role="status"><span className="tick" aria-hidden="true">✓</span>{t('inPlace.join.answered', { the })}</p>
          : !waiting && <p className="live" role="status"><span className="pulse" />{t('inPlace.join.waitingDots')}</p>}
      {p.words.coverNote && <Note tone="turn" title={t('image.fastboot.coverOff')}>{p.words.coverNote}</Note>}
      <Foot>
        <span className="links">
          {p.onCancel && <button type="button" className="btn ghost" onClick={p.onCancel}>{t('inPlace.stop')}</button>}
          {p.bluetoothAvailable && !connecting && <button type="button" className="btn ghost" onClick={() => p.onConnectBluetooth()}>{t('inPlace.useBluetooth')}</button>}
          {/* no Bluetooth here: the helper's own page is the other way, without waiting for Continue to fail first */}
          {!p.bluetoothAvailable && !connecting && p.agentPageUrl && p.onByHand && <button type="button" className="btn ghost" onClick={() => p.onByHand?.()}>{t('inPlace.byHandInstead')}</button>}
        </span>
        {!connecting && <button type="button" className={`btn ${p.joined ? 'ember pulsing' : 'ghost'}`} onClick={() => p.onContinueWifi?.()}>{t('common.continue')}</button>}
      </Foot>
      {p.log}
    </section>
  );
}

/** Continue found nothing on the device's own Wi-Fi: Bluetooth, or another try once this computer is on it. */
function WifiUnreachable(p: ReceiveScreenProps & { network: string }) {
  const t = useKilnT();
  const the = theOf(p.words);
  const denied = p.wifiFailed === 'lna-denied';
  return (
    <section className="card" aria-labelledby="h">
      <h1 id="h">{denied ? t('inPlace.lna.title') : t('inPlace.wifi.unreachable', { the })}</h1>
      <Note tone="ok">{cap(t('inPlace.wifi.safe', { the }))}</Note>
      <p className="lede">
        {denied ? t('inPlace.wifi.denied') : rich(t, 'inPlace.wifi.check', { network: <b>{p.network}</b> })}
      </p>
      <div className="choices">
        <div className="route">
          <span className="ico"><BluetoothGlyph /></span>
          <span className="grow"><span className="t">Bluetooth</span><span className="d">{p.bluetoothAvailable ? t('inPlace.wifi.bluetooth', { the }) : t('inPlace.noBluetooth.short')}</span></span>
          <button type="button" className={`btn sm ${p.bluetoothAvailable ? 'ember' : 'ghost'}`} disabled={!p.bluetoothAvailable} onClick={() => p.onConnectBluetooth()}>{t('inPlace.wifi.useBluetooth')}</button>
        </div>
        <div className="route">
          <span className="ico"><WifiGlyph size={18} /></span>
          <span className="grow"><span className="t">{t('inPlace.wifi.wifi')}</span><span className="d">{denied ? t('inPlace.wifi.afterAllow') : t('inPlace.wifi.afterJoin', { network: p.network })}</span></span>
          <button type="button" className="btn ghost sm" onClick={() => p.onContinueWifi?.()}>{t('common.tryAgain')}</button>
        </div>
      </div>
      <Foot>
        <span className="links">
          {p.onCancel && <button type="button" className="btn ghost" onClick={p.onCancel}>{t('inPlace.stop')}</button>}
          <button type="button" className="btn ghost" onClick={() => p.onByHand?.()}>{t('inPlace.byHandInstead')}</button>
        </span>
      </Foot>
      {p.log}
    </section>
  );
}

/** How each channel reads on its chip, with how long a transfer usually takes on it. */
export const CHANNELS: Record<ReceiveChannel, { label: string; typical?: string }> = {
  cache: { label: t('inPlace.channel.cache') },
  lan: { label: t('inPlace.channel.lan'), typical: t('inPlace.channel.lan.typical') },
  ble: { label: 'Bluetooth', typical: t('inPlace.channel.ble.typical') },
  file: { label: t('inPlace.channel.file') },
};

const MB = 1024 * 1024;
/** Bytes as megabytes, one decimal under 10 MB. */
export const fmtMb = (n: number) => { const v = n / MB; return `${v < 10 ? v.toFixed(1) : Math.round(v)} MB`; };
/** A speed: KB/s under a megabyte a second, MB/s from there. */
export const fmtSpeed = (bps: number) => (bps >= MB ? `${(bps / MB).toFixed(1)} MB/s` : `${Math.max(0, Math.round(bps / 1024))} KB/s`);
/** Time left, the way a person says it: "~2s left", "~4 min left". */
export function fmtEta(s: number | null): string | null {
  if (s == null || !Number.isFinite(s) || s < 0) return null;
  if (s < 60) return `~${Math.max(1, Math.round(s))}s left`;
  return `~${Math.round(s / 60)} min left`;
}
/** Time left as the transfer's headline: "About 4 minutes left", "A few seconds left". */
export function etaWords(s: number | null): string | null {
  if (s == null || !Number.isFinite(s) || s < 0) return null;
  if (s < 20) return t('inPlace.eta.seconds');
  if (s < 90) return t('inPlace.eta.minute');
  return t('inPlace.eta.minutes', { n: Math.round(s / 60) });
}

const theOf = (w: InPlaceWords) => w.the ?? 'the device';

/** The downloaded file, picked the way ImageScreens picks an APK. */
function FilePicker({ onPickFile, label }: { onPickFile(file: File): void; label?: string }) {
  const t = useKilnT();
  return (
    <div className="fields">
      <FilePick
        label={label ?? t('inPlace.file.label')}
        accept=".bin,application/octet-stream"
        onFile={onPickFile}
      />
    </div>
  );
}

/**
 * By hand: download the file from the helper's own page, then pick it here. Without its address (no Bluetooth to ask,
 * no network of the device's own), the person finds it in their router; a guessed one says it may have changed.
 */
function ByHand({ p, onPickFile }: { p: Pick<ReceiveScreenProps, 'agentPageUrl' | 'agentPageGuessed' | 'agentPort' | 'words'>; onPickFile(file: File): void }) {
  const t = useKilnT();
  const url = p.agentPageUrl, the = theOf(p.words);
  const sub = url
    ? (p.agentPageGuessed ? t('inPlace.byHand.opensGuessed', { the }) : t('inPlace.byHand.opens'))
    : p.agentPort
      ? t('inPlace.byHand.findPort', { the, port: String(p.agentPort) })
      : t('inPlace.byHand.find', { the });
  return (
    <Instructions label={t('inPlace.byHand.label')} steps={[
      <>
        {url
          ? <a className="link" href={url} target="_blank" rel="noopener noreferrer">{t('inPlace.byHand.open', { the })}</a>
          : t('inPlace.byHand.open', { the })}
        <span className="sub-step">{sub}</span>
      </>,
      <>{t('inPlace.byHand.select')}<FilePicker onPickFile={onPickFile} /></>,
    ]} />
  );
}

/** Stops the transfer in flight; the helper keeps running, so the install goes on from here. */
function Cancel({ onCancel }: { onCancel?: () => void }) {
  const t = useKilnT();
  return onCancel ? <button type="button" className="btn ghost" onClick={onCancel}>{t('inPlace.stopTransfer')}</button> : <span />;
}

function NoBluetooth() {
  const t = useKilnT();
  return <Note tone="info">{t('inPlace.noBluetooth')}</Note>;
}

/** Copying what the install needs from the device's setup helper, from the restart to the check. */
export function ReceiveScreen(p: ReceiveScreenProps) {
  const t = useKilnT();
  const tx = useText();
  const { stage, words } = p;
  const the = theOf(words);
  const [manual, setManual] = useState(false);
  const bt = (ember: boolean, label = t('inPlace.connectBluetooth')) => (
    <button type="button" className={`btn ${ember && p.bluetoothAvailable ? 'ember' : 'ghost'}`} disabled={!p.bluetoothAvailable} onClick={() => p.onConnectBluetooth()}>{label}</button>
  );

  if (stage === 'error') {
    return (
      <Problem title={t('inPlace.error.title')} safe={cap(t('inPlace.error.safe', { the }))}
        fix={<><p>{t('inPlace.error.fix')}</p><ByHand p={p} onPickFile={p.onPickFile} /></>}
        details={(p.errorMessage || p.log) && <>{p.errorMessage && <pre className="raw">{p.errorMessage}</pre>}{p.log}</>}>
        <Foot>
          <Cancel onCancel={p.onCancel} />
          {p.onRetry && <button type="button" className="btn ember" onClick={p.onRetry}>{t('common.tryAgain')}</button>}
        </Foot>
      </Problem>
    );
  }

  if (stage === 'unverified') {
    return (
      <section className="card" aria-labelledby="h">
        <h1 id="h">{t('inPlace.unverified.title')}</h1>
        <p className="lede">{t('inPlace.unverified.lede', { the })}</p>
        <Note tone="turn" title={t('inPlace.unverified.warn')}>{cap(t('inPlace.unverified.safe', { the }))}</Note>
        <Foot back={p.onRetry ? { run: p.onRetry } : undefined}>
          {p.onContinueUnverified && <button type="button" className="btn ember" onClick={p.onContinueUnverified}>{t('inPlace.unverified.continue')}</button>}
        </Foot>
        {p.log}
      </section>
    );
  }

  if (stage === 'lna-denied') {
    return (
      <section className="card" aria-labelledby="h">
        <h1 id="h">{t('inPlace.lna.title')}</h1>
        <p className="lede">{t('inPlace.lna.lede')}</p>
        {!p.bluetoothAvailable && <NoBluetooth />}
        <ByHand p={p} onPickFile={p.onPickFile} />
        <Foot>
          <span className="links">
            {p.onCancel && <button type="button" className="btn ghost" onClick={p.onCancel}>{t('inPlace.stop')}</button>}
            {p.onRetryLan && <button type="button" className="btn ghost" onClick={p.onRetryLan}>{t('inPlace.lna.allow')}</button>}
            {p.agentPageUrl && <a className="btn ghost" href={p.agentPageUrl} target="_blank" rel="noopener noreferrer">{t('inPlace.lna.page')}</a>}
          </span>
          {bt(true, t('inPlace.lna.bluetooth'))}
        </Foot>
        {p.log}
      </section>
    );
  }

  if (stage === 'file-fallback') {
    return (
      <section className="card" aria-labelledby="h">
        <h1 id="h">{t('inPlace.file.title')}</h1>
        <p className="lede">{cap(t('inPlace.file.lede', { the }))}</p>
        <ByHand p={p} onPickFile={p.onPickFile} />
        <Foot>
          <Cancel onCancel={p.onCancel} />
          {p.bluetoothAvailable && bt(false, t('inPlace.useBluetooth'))}
        </Foot>
        {p.log}
      </section>
    );
  }

  if (stage === 'verifying') {
    return (
      <section className="card" aria-labelledby="h">
        <h1 id="h">{t('inPlace.verify.title')}</h1>
        <p className="status work" role="status">{t('inPlace.verify.status')}</p>
        <div className="bar wait"><i /></div>
        <p className="small">{t('inPlace.verify.nothing')}</p>
        {p.log}
      </section>
    );
  }

  if (p.network && stage === 'wifi-unreachable') return <WifiUnreachable {...p} network={p.network} />;
  if (p.network && (stage === 'waiting-boot' || stage === 'ready' || (stage === 'connecting' && p.channel === 'lan'))) return <JoinWifi {...p} network={p.network} />;

  if (stage === 'cache-hit') {
    return (
      <section className="card" aria-labelledby="h">
        <h1 id="h">{t('inPlace.verify.title')}</h1>
        <p className="status ok" role="status">{t('inPlace.cache')}</p>
        <div className="bar wait"><i /></div>
        {p.log}
      </section>
    );
  }

  if (stage === 'transferring') {
    const pr = p.progress;
    const frac = pr && pr.totalBytes > 0 ? Math.min(1, pr.receivedBytes / pr.totalBytes) : 0;
    const pct = Math.floor(frac * 100);
    // over the device's own network it is Wi-Fi to the person, not "the local network"
    const ch = p.channel ? (p.channel === 'lan' && p.network ? { ...CHANNELS.lan, label: t('inPlace.wifi.wifi') } : CHANNELS[p.channel]) : null;
    const left = etaWords(pr?.etaSeconds ?? null);
    return (
      <section className="card" aria-labelledby="h">
        <h1 id="h">{t('inPlace.copy.title', { the })}</h1>
        <p className="lede">{t('inPlace.copy.lede', { the })}</p>
        {p.fallbackReason && <Note tone="info">{tx(p.fallbackReason)}</Note>}
        <div className="xfer">
          <div className="xfer-head">
            <span className="xfer-pct">{`${pct}%`}</span>
            <span className="xfer-left">{left ? tx(left) : (ch?.typical ? cap(tx(ch.typical)) : '')}</span>
          </div>
          <div className="meter" role="progressbar" aria-label={t('inPlace.copy.title', { the })} aria-valuemin={0} aria-valuemax={100} aria-valuenow={pct}>
            <i style={{ width: `${Math.max(2, frac * 100)}%` }} />
          </div>
          <div className="xfer-foot">
            {ch && <span className="xfer-ch"><span className="dot" />{tx(ch.label)}</span>}
            {pr && <span className="small">{t('inPlace.copy.bytes', { got: fmtMb(pr.receivedBytes), total: fmtMb(pr.totalBytes), speed: fmtSpeed(pr.bytesPerSecond) })}</span>}
          </div>
        </div>
        {(pr?.resendPass ?? 0) > 0 && <p className="status work" role="status">{t('inPlace.copy.missing')}</p>}
        {p.channel === 'ble' && <Hands the={the}>{t('inPlace.copy.slow', { the })}</Hands>}
        {manual && <ByHand p={p} onPickFile={p.onPickFile} />}
        <Foot>
          <Cancel onCancel={p.onCancel} />
          {p.agentPageUrl && !manual && <button type="button" className="btn ghost" onClick={() => setManual(true)}>{t('inPlace.copy.manual')}</button>}
        </Foot>
        {p.log}
      </section>
    );
  }

  // waiting-boot, ready and connecting: the device is (re)starting into its setup helper, or waiting for a connection
  const waiting = stage === 'waiting-boot';
  const connecting = stage === 'connecting';
  return (
    <section className="card" aria-labelledby="h">
      <h1 id="h">{words.title ?? (waiting ? t('inPlace.wait.title', { the }) : t('image.row.connect', { the }))}</h1>
      {waiting
        ? <p className="lede">{words.bootHint ?? cap(t('inPlace.wait.lede', { the }))}</p>
        : <p className="lede">{cap(t('inPlace.ready.lede', { the }))}</p>}
      {waiting && <Wait what={cap(t('inPlace.wait.restarting', { the }))} typical={words.agentTime} note={t('inPlace.darkScreen')} />}
      {words.coverNote && <Note tone="turn" title={t('image.fastboot.coverOff')}>{words.coverNote}</Note>}
      {connecting && <><p className="status work" role="status">{t('inPlace.connecting')}</p><div className="bar wait"><i /></div></>}
      {!connecting && !waiting && p.bluetoothAvailable && <BrowserAsk short={the} the={the}>{t('inPlace.ready.ask', { the })}</BrowserAsk>}
      {!p.bluetoothAvailable && <><NoBluetooth /><ByHand p={p} onPickFile={p.onPickFile} /></>}
      {p.bluetoothAvailable && manual && <ByHand p={p} onPickFile={p.onPickFile} />}
      <Foot>
        <span className="links">
          {p.onCancel && <button type="button" className="btn ghost" onClick={p.onCancel}>{t('inPlace.stop')}</button>}
          {/* Bluetooth can be there and still find nothing (the device's radio off, the browser not allowed to scan) */}
          {!waiting && p.bluetoothAvailable && !manual && <button type="button" className="btn ghost" onClick={() => setManual(true)}>{t('inPlace.byHandInstead')}</button>}
        </span>
        {!connecting && bt(true)}
      </Foot>
      {p.log}
    </section>
  );
}

/** What an in-place install changes. `cover`: with the cover note, between the two fastboot sessions only (it asks for VOL− once more). */
export function InPlaceNotice({ words, cover = false }: { words: InPlaceWords; cover?: boolean }) {
  const t = useKilnT();
  return (
    <Note tone="info" title={t('inPlace.notice.title')}>
      {words.changes ?? t('inPlace.notice.body')}
      {cover && words.coverNote && <span className="note-more">{words.coverNote}</span>}
    </Note>
  );
}

export interface RestorePointScreenProps {
  status: 'saving' | 'verifying' | 'ready' | 'error';
  /** The restore point's SHA-256, as read back. */
  verifiedDigest: string | null;
  /** The person confirmed the copy is saved on this computer. */
  downloaded: boolean;
  /** The copy was offered as a download this time: the person can now confirm it's saved. */
  offered?: boolean;
  restoreFilename: string;
  errorMessage: string | null;
  /** The browser has no room for it. */
  full?: boolean;
  /** It holds a system an earlier install had changed: whether this browser has the original's too. */
  notOriginal?: 'kept' | 'missing' | 'partly';
  words: InPlaceWords;
  onDownload(): void;
  /** The person says the copy is saved: a browser can't tell the page whether a download landed. */
  onConfirmCopy?: () => void;
  onContinue(): void;
  onRetry?: () => void;
  /** Why the copy didn't download, when it didn't. */
  downloadError?: string | null;
  /** The technical log, last inside the card. */
  log?: ReactNode;
}

/**
 * The restore point: saved in this browser and read back before anything is written, then a copy for this computer.
 * Continue waits for that copy: until it's downloaded, downloading it is the screen's one ember action, and one line by
 * Continue says what it waits for. Once it is (in this run, or before a reload), Continue is the ember button.
 */
export function RestorePointScreen(p: RestorePointScreenProps) {
  const t = useKilnT();
  const tx = useText();
  const { status, words } = p;
  const the = theOf(words);
  if (status === 'error') {
    return (
      <Problem title={t('restorePoint.error.title')} safe={t('restorePoint.error.safe', { the })}
        fix={p.full ? t('restorePoint.error.full') : t('restorePoint.error.fix')}
        details={(p.errorMessage || p.log) && <>{p.errorMessage && <pre className="raw">{p.errorMessage}</pre>}{p.log}</>}>
        <Foot>
          {p.onRetry && <button type="button" className="btn ember" onClick={p.onRetry}>{t('common.tryAgain')}</button>}
        </Foot>
      </Problem>
    );
  }
  const ready = status === 'ready';
  const go = ready && p.downloaded;
  // what Continue waits for, in one line beside it
  const wait = !ready ? t('restorePoint.wait.saving')
    : !p.downloaded ? (p.offered ? t('restorePoint.wait.confirm') : t('restorePoint.wait.copy')) : undefined;
  const digest = p.verifiedDigest;
  const rows = rowsAt([
    { id: 'save', label: t('restorePoint.row.save') },
    { id: 'check', label: t('restorePoint.row.check') },
  ], status === 'saving' ? 0 : status === 'verifying' ? 1 : 2);
  return (
    <section className="card" aria-labelledby="h">
      <h1 id="h">{words.restoreTitle ?? t('restorePoint.title')}</h1>
      <p className="lede">{words.restoreLede ?? t('restorePoint.lede', { the })}</p>
      {!ready && <Progress rows={rows} label={t('restorePoint.progress')} />}
      {ready && <Note tone="ok" title={t('restorePoint.saved.title')} role="status">
        {t('restorePoint.saved.body')}{digest && <> {rich(t, 'keep.fingerprint', { fingerprint: <code title={digest}>{digest.slice(0, 12)}</code> })}</>}
      </Note>}
      {ready && p.notOriginal === 'partly' && <Note tone="info" title={t('image.undo.partly.title')}>{t('restorePoint.notOriginal.partly', { the })}</Note>}
      {ready && p.notOriginal && p.notOriginal !== 'partly' && <Note tone="info" title={t('restorePoint.notOriginal.title')}>{p.notOriginal === 'kept' ? t('restorePoint.notOriginal.kept', { the }) : t('restorePoint.notOriginal.missing', { the })}</Note>}
      {ready && (
        <div className={`keep${p.downloaded ? ' kept' : ''}`}>
          <span className="ico"><DownloadGlyph /></span>
          <span className="grow">
            <b>{p.downloaded ? t('restorePoint.copy.on') : t('restorePoint.copy.keep')}</b>
            <span>{p.downloaded ? t('restorePoint.copy.on.body') : t('restorePoint.copy.keep.body')}</span>
            {p.downloadError && <span className="status err" role="alert">{t('restorePoint.copy.failed', { reason: tx(p.downloadError) })}</span>}
            {p.offered && !p.downloaded && !p.downloadError && (
              <label className="check keep-confirm">
                <input type="checkbox" checked={false} onChange={() => p.onConfirmCopy?.()} />
                <span>{t('restorePoint.copy.confirm')}</span>
              </label>
            )}
          </span>
          <button type="button" className={`btn ${p.downloaded || p.offered ? 'ghost' : 'ember'}`} onClick={() => p.onDownload()}>{p.downloaded ? t('restorePoint.copy.downloaded') : p.offered ? t('restorePoint.copy.again') : t('restorePoint.copy.download')}</button>
        </div>
      )}
      <InPlaceNotice words={words} />
      <Foot>
        {wait && <span className="small foot-why" id="continue-why">{wait}</span>}
        <button type="button" className={`btn ${go ? 'ember' : 'ghost'}`} disabled={!go} aria-describedby={wait ? 'continue-why' : undefined} onClick={() => { if (go) p.onContinue(); }}>{t('common.continue')}</button>
      </Foot>
      {p.log}
    </section>
  );
}
