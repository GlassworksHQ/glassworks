// What a failure means for the person at the panel: what happened, whether anything was written, and
// the one most likely fix. Prefer the failed check to a guess based on an error's wording.
import { BackupRefused, BootMismatchError, BootUnreadableError, LayoutMismatch, LoaderStopped, PendingReset, SerialStopped, StorageNotErased, WipeFailed, WipeRefused, WritesRefused, type InstallStop } from '@glassworks/kiln-core';
import { kilnText as t } from '../i18n/kiln';
import { nothingPicked, wentAway } from '../device/adbAsk';
import { KeyBlocked } from '../device/usbKey';
import { NotAnswering } from '../setup/notAnswering';
import { diagnose, diagnosisAdvice } from './diagnosis';
import type { Changed, Failure } from './state';
import { otherChip } from './wrongChip';

interface Rule {
  test: (e: unknown, msg: string) => boolean;
  title: string;
  /** the most likely fix, in one sentence */
  fix: string;
}

const named = (name: string) => (e: unknown) => e instanceof DOMException && e.name === name;
const lostTransfer = named('NetworkError');

/**
 * WebUSB refusing a device the browser listed: `denied`, this computer didn't let the browser open it (Chrome's
 * SecurityError "Access denied": on Linux a missing udev rule, on Windows the wrong driver); `claimed`, it opened but
 * another program holds its interface (Chrome's NetworkError "Unable to claim interface": often adb, or on Windows the
 * wrong driver). Neither is a disconnect.
 */
export type UsbRefusal = 'denied' | 'claimed';

export function usbRefusal(e: unknown): UsbRefusal | undefined {
  const m = e instanceof Error ? e.message : String(e);
  if (named('SecurityError')(e) || /access denied/i.test(m)) return 'denied';
  if (/unable to claim interface/i.test(m)) return 'claimed';
  return undefined;
}

/** This computer's system, for a frame's one-time USB setup: Windows, Linux, or another that needs none (macOS, Android). */
export function hostOs(): 'win' | 'linux' | 'other' {
  const ua = typeof navigator === 'undefined' ? '' : navigator.userAgent;
  return /Android/.test(ua) ? 'other' : /Windows/.test(ua) ? 'win' : /Linux/.test(ua) ? 'linux' : 'other';
}

/**
 * A refusal in calm words, for a device screen's connect error (`the`: the frame's `the`). `shown`: the screen shows the
 * frame's one-time USB setup for this computer above it (installer.json `device.drivers`, on Windows or Linux). It says
 * only that this connection wrote nothing: an earlier step of the same install (a stage, a partial restore) may have.
 */
export function usbRefusalText(r: UsbRefusal, the: string, shown = false): string {
  return r === 'denied'
    ? (shown ? t('explain.usb.deniedShown', { the }) : t('explain.usb.denied', { the }))
    : t('explain.usb.claimed', { the });
}

// built when asked for, so each text is made (made.ts) when a screen may show it
const rules = (): Rule[] => [
  { test: (e) => e instanceof KeyBlocked, title: t('explain.keyBlocked.title'), fix: t('explain.keyBlocked.fix') },
  // another partition table than the frame's, before any write: only we can add that version
  { test: (e) => e instanceof LayoutMismatch, title: t('explain.layout.title'), fix: t('explain.layout.fix', { report: t('problem.title') }, ['report']) },
  // the connect step's reads, before any write: what to do comes first, and the frame's own steps follow (Failure)
  { test: (e) => e instanceof LoaderStopped && e.why === 'android', title: t('explain.inAndroid.title'), fix: t('explain.inAndroid.fix') },
  { test: (e) => e instanceof LoaderStopped && e.possibleMaskrom, title: t('explain.maskrom.title'), fix: t('explain.maskrom.fix') },
  { test: (e) => e instanceof LoaderStopped && (e.why === 'warm' || e.why === 'notPicked'), title: t('explain.loaderStopped.title'), fix: t('explain.coldStart.fix') },
  { test: (e) => e instanceof LoaderStopped, title: t('explain.loaderStopped.title'), fix: t('explain.loaderStopped.fix') },
  // the wait at a serial console, before anything is read or written (kiln-core serial.ts)
  ...(['nothing', 'unreadable', 'started', 'passed', 'gone'] as const).map((why) => (
    { test: (e: unknown) => e instanceof SerialStopped && e.why === why, title: t(`explain.serial.${why}.title`), fix: t(`explain.serial.${why}.fix`) })),
  { test: (e) => e instanceof SerialStopped, title: t('explain.serial.held.title'), fix: t('explain.denied.fixSerial') },
  // undo's factory reset (kiln-core wipe.ts), first: their messages carry the device's own words, which other rules match
  { test: (e) => e instanceof WipeRefused, title: t('explain.wipeRefused.title'), fix: t('explain.wipeRefused.fix') },
  { test: (e) => e instanceof WipeFailed, title: t('explain.wipeFailed.title'), fix: t('explain.wipeFailed.fix') },
  // undo's erase of the app storage: nothing is restored yet, and another run starts over with it
  { test: (e) => e instanceof StorageNotErased && e.started, title: t('explain.storage.title'), fix: t('explain.storage.fix') },
  { test: (e) => e instanceof StorageNotErased && e.why === 'copy', title: t('explain.storageCopy.title'), fix: t('explain.storageCopy.fix') },
  { test: (e) => e instanceof StorageNotErased && e.why === 'flush', title: t('explain.storageRefused.title'), fix: t('explain.storageRefused.fixFlush') },
  { test: (e) => e instanceof StorageNotErased, title: t('explain.storageRefused.title'), fix: t('explain.storageRefused.fix') },
  // an install the device refused, right before its first write or (`wrote`) before a later one
  { test: (e) => e instanceof WritesRefused && e.wrote && e.why === 'flush', title: t('explain.writesStopped.title'), fix: t('explain.writesStopped.fixFlush') },
  { test: (e) => e instanceof WritesRefused && e.wrote, title: t('explain.writesStopped.title'), fix: t('explain.writesRefused.fix') },
  { test: (e) => e instanceof WritesRefused && e.why === 'flush', title: t('explain.writesRefused.title'), fix: t('explain.storageRefused.fixFlush') },
  { test: (e) => e instanceof WritesRefused, title: t('explain.writesRefused.title'), fix: t('explain.writesRefused.fix') },
  // undo's checkRestorable and recovery-mode boot comparison, before any write; the reason is in `raw`, under More help
  { test: (e) => e instanceof BootMismatchError, title: t('explain.bootMismatch.title'), fix: t('explain.bootMismatch.fix') },
  { test: (e) => e instanceof BootUnreadableError, title: t('explain.bootUnreadable.title'), fix: t('explain.bootUnreadable.fix') },
  { test: (e) => e instanceof BackupRefused, title: t('explain.backupRefused.title'), fix: t('explain.backupRefused.fix') },
  // the browser listed the panel but couldn't open it, or something else holds it: before the disconnect rule, which
  // a NetworkError would otherwise match
  { test: (e) => usbRefusal(e) === 'denied', title: t('explain.denied.title'), fix: t('explain.denied.fix') },
  { test: (e) => usbRefusal(e) === 'claimed', title: t('explain.claimed.title'), fix: t('explain.claimed.fix') },
  // a device that left USB has the closed list's error name: it was there, so recovery mode isn't the answer
  { test: (e) => wentAway(e), title: t('explain.disconnected.title'), fix: t('explain.disconnected.fix') },
  { test: named('NotFoundError'), title: t('explain.notFound.title'), fix: t('explain.notFound.fix') },
  { test: (_, m) => /secure boot is enabled/.test(m), title: t('explain.secureBoot.title'), fix: t('explain.secureBoot.fix') },
  { test: (_, m) => /does not look like/.test(m), title: t('explain.unknownPanel.title'), fix: t('explain.unknownPanel.fix') },
  { test: (_, m) => /two reads of .* differ/.test(m), title: t('explain.unsteady.title'), fix: t('explain.unsteady.fix') },
  // the app from its release: its own errors are matched on the English its code throws (wizard/assets.ts, release/apk.ts)
  { test: (_, m) => /release to install yet/.test(m), title: t('explain.noRelease.title'), fix: t('explain.noRelease.fix') },
  { test: (_, m) => /^Couldn't (check for releases|download|verify the release)|^The release checksum|didn't match the published release/.test(m),
    title: t('explain.download.title'), fix: t('explain.download.fix') },
  // `\bstall`, a stalled transfer: not the one in "installed", which an app that only isn't answering says too
  { test: (e, m) => lostTransfer(e) || /disconnect|transfer|LIBUSB|\bstall|connection ended|No device selected|device was lost/i.test(m),
    title: t('explain.disconnected.title'), fix: t('explain.disconnected.fix') },
  { test: (_, m) => /SHA-256|installer files are missing|could not download|not in the manifest|HTTP \d/.test(m),
    title: t('explain.download.title'), fix: t('explain.download.fix') },
  { test: (_, m) => /did not finish starting/.test(m), title: t('explain.slowStart.title'), fix: t('explain.slowStart.fix') },
  { test: (_, m) => /adb kill-server|another program holds/.test(m), title: t('explain.claimed.title'), fix: t('explain.otherProgram.fix') },
];

const writtenTips = (): [string, string][] => [
  [t('explain.tips.written.recovery.title'), t('explain.tips.written.recovery.body')],
  [t('explain.tips.written.backup.title'), t('explain.tips.written.backup.body')],
];

const cleanTips = (): [string, string][] => [
  [t('explain.tips.clean.cable.title'), t('explain.tips.clean.cable.body')],
  [t('explain.tips.clean.otherProgram.title'), t('explain.tips.clean.otherProgram.body')],
  [t('explain.tips.clean.driver.title'), t('explain.tips.clean.driver.body')],
];

const serialTips = (): [string, string][] => [
  [t('explain.tips.clean.cable.title'), t('explain.tips.clean.cable.body')],
  [t('explain.tips.clean.serial.title'), t('explain.tips.clean.serial.body')],
];

/**
 * What this attempt wrote before it stopped: `verified`, a write was flashed and read back; `maybe`, a
 * write started and didn't finish; `putBack`, what it wrote was put back and read back, so it left the panel
 * as it was (WizardState.putBack); `none`. `installed`: the new software was already in place (the
 * setup step), so nothing more could break. `earlier`: an earlier step may have changed the panel
 * (WizardState.changed), so `none` isn't "nothing was written".
 */
export type Written = 'none' | 'maybe' | 'verified' | 'putBack' | 'kept';

export type FailureStop = InstallStop | { check?: undefined; loader: NonNullable<InstallStop['loader']> };

/** `pickAt`: the rail step that opens the recovery-mode device list (Connect on install, Recovery on undo). */
export function explain(
  e: unknown,
  at: number,
  written: Written,
  installed = false,
  earlier?: Changed,
  pickAt = 1,
  stop?: FailureStop,
): Failure {
  const raw = e instanceof Error ? e.message : String(e);
  if (stop?.loader === 'unconfirmed') written = 'maybe';
  const known = earlier === 'written' || earlier === 'apps';
  const none = written === 'none' || written === 'putBack' || written === 'kept';
  const before = none && !installed && known;
  const unsure = none && !installed && earlier === 'unknown';
  const changed = !installed && (!none || known);
  if (e instanceof PendingReset) {
    const own = e.kind === 'own-wipe';
    const first = e.kind === 'clear-first';
    const ask = e.kind === 'ask-first';
    const title = own ? t('explain.pendingReset.own.title') : first ? t('explain.pendingReset.first.title') : ask ? t('explain.pendingReset.ask.title') : t('explain.pendingReset.other.title');
    // what this try wrote is nothing: Kiln looks for a waiting request first. An earlier step may have changed something.
    const so = !known && !unsure ? t('explain.said.unchanged') : unsure ? t('explain.said.unsure')
      : earlier === 'written' ? t('explain.said.earlierWrote') : t('explain.said.earlierApps');
    const waiting = first || ask ? t('explain.pendingReset.first.said') : own ? t('explain.pendingReset.own.said') : t('explain.pendingReset.other.said');
    // `first.said` says itself that this try changed nothing: before it only what an earlier step did
    const said = (first || ask) && !known && !unsure ? waiting : t('explain.pendingReset.said', { so, waiting }, ['so', 'waiting']);
    const fix = own ? t('explain.pendingReset.own.fix') : first ? t('explain.pendingReset.first.fix') : ask ? t('explain.pendingReset.ask.fix') : t('explain.pendingReset.other.fix');
    const tips: [string, string][] = own
      ? [[t('explain.tips.pendingReset.own.title'), t('explain.tips.pendingReset.own.body')]]
      : first || ask ? []
      : [[t('explain.tips.pendingReset.other.title'), t('explain.tips.pendingReset.other.body')]];
    return {
      title,
      body: t('explain.body', { said, fix }, ['said', 'fix']),
      happened: said,
      fix,
      wrote: changed,
      tips,
      raw,
      at,
      pendingReset: { kind: e.kind, command: e.command },
    };
  }
  const interrupted = (e instanceof BootMismatchError || e instanceof BootUnreadableError) && e.interrupted;
  const loaderKept = stop?.loader === 'kept'
    || written === 'kept'
    || ((e instanceof BootMismatchError || e instanceof BootUnreadableError) && e.loaderKept);
  const recoveryOpen = !loaderKept && (
    (e instanceof BootMismatchError && (e.interrupted || e.corrupt))
    || e instanceof BootUnreadableError
  );
  const installStop = stop?.check ? stop : undefined;
  const unconfirmedLoader = stop?.loader === 'unconfirmed';
  const diagnosis = diagnose(e, installStop);
  const precise = diagnosis && !(e instanceof BackupRefused) && !(e instanceof WipeRefused) && !(e instanceof WipeFailed) && !(e instanceof StorageNotErased) && !(e instanceof WritesRefused)
    ? diagnosisAdvice(diagnosis) : undefined;
  // On an installed panel a cancelled picker is the adb one: the recovery-mode advice doesn't apply.
  const bootCheckStop: Failure['bootCheckStop'] = e instanceof BootMismatchError
    ? { kind: 'mismatch', installedSha256: e.installedSha256, summary: e.summary, diffs: e.diffs, ...(interrupted ? { interrupted: true } : {}), ...(loaderKept ? { loaderKept: true } : {}) }
    : e instanceof BootUnreadableError
      ? { kind: 'unreadable', ...(e.installedSha256 !== undefined ? { installedSha256: e.installedSha256 } : {}), ...(interrupted ? { interrupted: true } : {}), ...(loaderKept ? { loaderKept: true } : {}) }
      : undefined;
  // another panel than the chosen one, refused before any write: which one it is comes first, not the chip
  const chip = !changed && !installed && !loaderKept ? otherChip(raw) : undefined;
  const layout = !changed && !installed && !loaderKept && e instanceof LayoutMismatch ? e : undefined;
  const rule = unconfirmedLoader
    ? { title: t('diagnosis.loader.title'), fix: t('explain.fix.undo') }
    : installed && nothingPicked(e)
      ? { title: t('explain.nothingPicked.title'), fix: t('explain.nothingPicked.fix') }
    : e instanceof NotAnswering
      ? { title: t('explain.notAnswering.title', { app: e.app }), fix: t('explain.notAnswering.fix', { app: e.app }) }
    // after an install it may only be restarting, or writing its radio: nothing to pull out or plug in elsewhere
    : installed && (wentAway(e) || lostTransfer(e))
      ? { title: t('explain.disconnected.title'), fix: t('ask.dropped') }
      : precise ?? (chip ? { title: t('wrongPanel.title'), fix: t('wrongPanel.fix') } : rules().find((r) => r.test(e, raw)));
  const fallbackTitle = diagnosis?.check === 'layout' ? t('diagnosis.layout.title')
    : diagnosis?.check === 'backupRead' ? t('diagnosis.backupRead.title')
    : changed ? t('explain.title.writing') : t('explain.title.other');
  const said = stop?.loader === 'unconfirmed' ? t('diagnosis.unconfirmed')
    : stop?.loader === 'kept' ? t('explain.said.installLoaderKept')
    : loaderKept ? t('explain.said.loaderKept')
    : recoveryOpen ? t('explain.said.recoveryOpen')
    : e instanceof WipeRefused ? t('explain.said.wipeRefused')
    : e instanceof WipeFailed ? t('explain.said.wipeFailed')
    : e instanceof StorageNotErased ? (e.started ? t('explain.said.storage') : before && earlier === 'written' ? t('explain.said.earlierWrote') : t('explain.said.storageRefused'))
    : installed ? t('explain.said.installed')
    : written === 'verified' ? t('explain.said.written')
    : written === 'maybe' ? t('explain.said.maybe')
    : before ? (earlier === 'written' ? t('explain.said.earlierWrote') : t('explain.said.earlierApps'))
    : unsure ? t('explain.said.unsure')
    : written === 'putBack' && stop?.loader === 'restored' ? t('diagnosis.restored')
    : written === 'putBack' ? t('explain.said.putBack')
    : layout ? t('explain.said.layout')
    : t('explain.said.nothing');
  // a refused backup or boot comparison stop: the way on is another backup (or bound override), not this one blindly.
  // A closed device list: nothing runs, so the way back starts with recovery mode.
  const ruleFix = rule?.fix ?? '';
  const keptNeedsReconnect = Boolean(
    loaderKept && (stop?.loader === 'kept' || (!bootCheckStop && !(e instanceof BackupRefused) && !(e instanceof WipeRefused))),
  );
  const fix = bootCheckStop?.interrupted
    ? t('explain.bootInterrupted.fix')
    : keptNeedsReconnect
      ? t('explain.fix.loaderKeptReconnect')
      : (before && e instanceof BackupRefused) || bootCheckStop || e instanceof WipeRefused || e instanceof WipeFailed || e instanceof StorageNotErased || e instanceof WritesRefused || e instanceof SerialStopped
        ? ruleFix
        : before && named('NotFoundError')(e) && !wentAway(e) && at === pickAt
          ? t('explain.fix.thenUndo', { fix: ruleFix }, ['fix'])
          : changed
            ? t('explain.fix.undo')
            : rule?.fix ?? (installed ? t('explain.fix.installed') : t('explain.fix.startAgain'));
  // "before writing anything" is about this try: not a title once an earlier one wrote, or may have
  const earlierToo = e instanceof WritesRefused && (before || unsure);
  const connectHelp = !precise && !unconfirmedLoader && !installed && ((named('NotFoundError')(e) && !wentAway(e)) || usbRefusal(e) !== undefined || (e instanceof SerialStopped && e.why === 'held'));
  return {
    ...(diagnosis && { diagnosis }),
    title: bootCheckStop?.interrupted ? t('explain.bootInterrupted.title') : earlierToo ? t('explain.writesStopped.title') : rule?.title ?? fallbackTitle,
    body: t('explain.body', { said, fix }, ['said', 'fix']),
    happened: said,
    fix,
    wrote: changed,
    tips: changed ? writtenTips() : chip || layout || (precise && diagnosis?.check !== 'bootMismatch') ? [] : e instanceof SerialStopped ? serialTips() : cleanTips(),
    raw: rule && (named('NotFoundError')(e) || (installed && nothingPicked(e))) ? '' : raw,
    at,
    ...(connectHelp ? { connectHelp: true } : {}),
    ...(chip ? { otherChip: chip } : {}),
    ...(layout ? { partitions: layout.table } : {}),
    ...(e instanceof LoaderStopped ? { startOver: e.why === 'android' ? 'android' as const : e.possibleMaskrom ? 'maskrom' as const : 'again' as const } : {}),
    ...(e instanceof SerialStopped ? { serial: e.why } : {}),
    ...(loaderKept ? { loaderKept: true } : {}),
    ...(recoveryOpen ? { recoveryOpen: true } : {}),
    ...(bootCheckStop ? { bootCheckStop } : {}),
  };
}
