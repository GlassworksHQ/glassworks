'use client';

import * as Dialog from '@radix-ui/react-dialog';
import { usePathname } from 'next/navigation';
import { useEffect, useState } from 'react';
import { redact } from '../../../../../tools/remote-bench/policy.mjs';
import { frameSegment, stripBase } from '../basePath';
import sheet from '../components/DialogSheet.module.css';
import { kilnText as t, useKilnT } from '../i18n/kiln';
import { shareable } from './gatherLink';
import { progress, watchProgress, type LocalFailure, type Progress } from './progress';
import './beta.css';

// Use hex escapes for quotes inside regexes so static string scanners do not misparse them.
const HOME_PATH = /(?:\/Users\/|\/home\/|\/Volumes\/|[A-Za-z]:\\Users\\)[^\n\x22\x27\x60<>|,;:)\]]+/g;
const WIFI_PAREN = /(\bWi-Fi\s*)\([^)\n]+\)/gi;
const WIFI_QUOTED = /(\bWi-Fi\s*)[\x22\x27][^\n\x22\x27]+[\x22\x27]/gi;
const WIFI_TO_APP = /(\bWi-Fi\s+)[^\n:]+?(\s+to the new app\b)/gi;
const WIFI_COLON = /(\bWi-Fi\s+)[^\n:]+:/gi;
const WIFI_PHRASE = /\b(connected to Wi-Fi|joined Wi-Fi|joining Wi-Fi|join Wi-Fi|joined|joining|didn[\x27\u2019]t join)\s+[^\n;)\]]+/gi;
const BARE_ID = /\b(serial number|serialno|serial|pan id|panid|eui64|bssid|mac|imei|imsi)[:=]?\s+[a-z0-9:_-]{4,}/gi;
const LOCAL_HOST = /\b[a-z0-9][a-z0-9-]*\.local\b/gi;
const SENSITIVE_LINE = /\b(?:password|passphrase|passcode|psk|wpa_passphrase|dataset|network[_ ]?key|token|cookie|secret|api[_-]?key|authorization|bearer|androidboot\.)\b/i;
const CLOCK = /^\d\d:\d\d:\d\d /;

export function cleanBetaText(text: string): string {
  return redact(text)
    .replace(WIFI_PAREN, '$1([redacted])')
    .replace(WIFI_QUOTED, '$1"[redacted]"')
    .replace(WIFI_TO_APP, '$1[redacted]$2')
    .replace(WIFI_COLON, '$1[redacted]:')
    .replace(WIFI_PHRASE, '$1 [redacted]')
    .replace(BARE_ID, '$1 [redacted]')
    .replace(LOCAL_HOST, '[host]')
    .replace(HOME_PATH, '[path]')
    .trim();
}

function cleanLogLine(entry: string): string | undefined {
  if (SENSITIVE_LINE.test(entry)) return undefined;
  const cleaned = cleanBetaText(entry);
  return cleaned || undefined;
}

export function betaInfo(build: string) {
  const match = /^([1-9]\d{0,8}):([a-f0-9]{40}):([a-z0-9][a-z0-9.-]{0,80})$/.exec(build);
  const [, pr, revision, frame] = match ?? [];
  if (pr && revision && frame) return { pr, revision, frame };
}

export interface BetaCapture {
  events: string[];
  failure?: LocalFailure;
  lastState?: string;
  recentLog: string[];
}

function sameFailure(a?: LocalFailure, b?: LocalFailure): boolean {
  if (a === b) return true;
  if (!a || !b) return false;
  return a.title === b.title && a.detail === b.detail && a.raw === b.raw && a.check === b.check && a.wrote === b.wrote;
}

function cleanFailure(f: LocalFailure): LocalFailure {
  return {
    ...(f.title ? { title: cleanBetaText(f.title) } : {}),
    ...(f.detail ? { detail: cleanBetaText(f.detail) } : {}),
    ...(f.raw ? { raw: cleanBetaText(f.raw) } : {}),
    ...(f.wrote !== undefined ? { wrote: f.wrote } : {}),
    ...(f.check ? { check: f.check } : {}),
    ...(f.during ? { during: f.during } : {}),
    ...(f.loader ? { loader: f.loader } : {}),
    ...(f.status !== undefined ? { status: f.status } : {}),
    ...(f.asset ? { asset: f.asset } : {}),
  };
}

function cleanRecentLog(rawLog: readonly string[]): string[] {
  const out: string[] = [];
  for (const line of rawLog.slice(-40)) {
    const cleaned = cleanLogLine(line);
    if (cleaned) out.push(cleaned);
  }
  return out;
}

function resolveMainPath(pathname: string | null): string {
  if (pathname && pathname.startsWith('/')) return stripBase(pathname);
  if (typeof location === 'undefined') return '/';
  const stripped = stripBase(location.pathname);
  return stripped.startsWith('/') ? stripped : '/';
}

function resolveFrame(pathname: string | null, fallback: string): string {
  const main = resolveMainPath(pathname);
  return main.split('/')[1] || fallback;
}

function failureLines(f: LocalFailure): string[] {
  const out: string[] = [];
  if (f.title) out.push(`Title: ${f.title}`);
  if (f.detail && f.detail !== f.title) out.push(`Message: ${f.detail}`);
  if (f.raw && f.raw !== f.detail && f.raw !== f.title) out.push(`Detail: ${f.raw}`);
  if (f.wrote !== undefined) out.push(t('beta.field.wrote', { answer: f.wrote ? 'yes' : 'no' }));
  if (f.check) out.push(`Check: ${f.check}`);
  if (f.during && f.during !== f.check) out.push(`During: ${f.during}`);
  if (f.loader) out.push(`Loader: ${f.loader}`);
  if (f.status !== undefined) out.push(`HTTP: ${f.status}`);
  if (f.asset) out.push(`Asset: ${f.asset}`);
  return out;
}

export function formatBetaReport(
  info: { pr: string; revision: string; frame: string },
  heading: string,
  capture: BetaCapture,
  frame = info.frame,
): string {
  const sections: string[] = [];
  const head = [heading, `Frame: ${frame}`, `Revision: ${info.revision}`];
  if (capture.lastState) head.push(`State: ${capture.lastState}`);
  sections.push(head.join('\n'));

  if (capture.failure) {
    const lines = failureLines(capture.failure);
    if (lines.length) sections.push([t('beta.section.error'), ...lines].join('\n'));
  }

  if (capture.events.length) {
    sections.push([t('beta.section.timeline'), ...capture.events].join('\n'));
  }

  if (capture.recentLog.length) {
    sections.push([t('beta.section.log'), ...capture.recentLog].join('\n'));
  }

  return sections.join('\n\n');
}

function formatStateLabel(raw: Progress, demo: string): string {
  const current = shareable(raw.snapshot.frame);
  const parts = current
    ? [raw.snapshot.demo ? demo : '', current.at ? `${current.at}/${current.total}` : '', current.step, current.phase, current.state]
    : [
        raw.snapshot.demo ? demo : '',
        raw.snapshot.at && raw.snapshot.total ? `${raw.snapshot.at}/${raw.snapshot.total}` : '',
        raw.snapshot.step,
        raw.snapshot.phase,
        raw.snapshot.state,
      ];
  return parts
    .filter(Boolean)
    .map((part) => cleanBetaText(String(part)))
    .filter(Boolean)
    .join(' · ');
}

function snapshotNow(current: Progress | undefined, demo: string): BetaCapture {
  if (!current) return { events: [], recentLog: [] };
  const label = formatStateLabel(current, demo);
  return {
    events: [],
    failure: current.failure ? cleanFailure(current.failure) : undefined,
    lastState: label || undefined,
    recentLog: cleanRecentLog(current.rawLog),
  };
}

/** Find new entries appended to a bounded ring-buffer log (e.g. capped at 400 lines). */
function newLogTail(prev: readonly string[], curr: readonly string[]): readonly string[] {
  if (!curr.length) return [];
  if (!prev.length) return curr;
  // Find the longest suffix of prev that matches a prefix of curr.
  const maxOverlap = Math.min(prev.length, curr.length);
  for (let overlap = maxOverlap; overlap > 0; overlap--) {
    let match = true;
    const prevStart = prev.length - overlap;
    for (let i = 0; i < overlap; i++) {
      if (prev[prevStart + i] !== curr[i]) {
        match = false;
        break;
      }
    }
    if (match) return curr.slice(overlap);
  }
  return curr;
}

// Local-only recorder: captures step timings, milestones, redacted error details, and redacted recent log lines.
// Nothing leaves this browser unless the person copies or saves the reviewed text.
export function recordBeta(fallbackFrame: string, demo: string, changed: (capture: BetaCapture) => void) {
  const started = Date.now();
  const events: string[] = [];
  let previousLabel = '';
  let lastFailure: LocalFailure | undefined;
  let lastRawLog: string[] = [];
  let lastFrame = '';

  const pushEvent = (elapsed: string, line: string) => {
    events.push(elapsed + line);
    if (events.length > 200) events.splice(0, events.length - 200);
  };

  const record = () => {
    const raw = progress();
    if (!raw) return;
    const onFrame = frameSegment(location.pathname) || fallbackFrame;
    if (raw.snapshot.frame && raw.snapshot.frame.toLowerCase() !== 'kiln' && raw.snapshot.frame !== onFrame) return;

    const elapsed = Math.floor((Date.now() - started) / 1000) + 's  ';
    const label = formatStateLabel(raw, demo);
    let dirty = false;

    if (onFrame !== lastFrame) {
      if (lastFrame) pushEvent(elapsed, `Frame: ${onFrame}`);
      lastFrame = onFrame;
      lastRawLog = [];
      dirty = true;
    }

    if (label && previousLabel !== label) {
      pushEvent(elapsed, label);
      previousLabel = label;
      dirty = true;
    }

    const added = newLogTail(lastRawLog, raw.rawLog);
    if (added.length) {
      for (const entry of added) {
        const cleaned = cleanLogLine(entry.replace(CLOCK, ''));
        if (!cleaned) continue;
        pushEvent(elapsed, cleaned);
        dirty = true;
      }
    }
    lastRawLog = [...raw.rawLog];

    const cleanedFailure = raw.failure ? cleanFailure(raw.failure) : undefined;
    if (!sameFailure(lastFailure, cleanedFailure)) {
      lastFailure = cleanedFailure;
      if (cleanedFailure) {
        const summary = cleanedFailure.raw || cleanedFailure.detail || cleanedFailure.title;
        if (summary) pushEvent(elapsed, 'Error: ' + summary);
      }
      dirty = true;
    }

    const recentLog = cleanRecentLog(raw.rawLog);
    if (dirty || lastFailure || recentLog.length) {
      changed({
        events: [...events],
        failure: lastFailure,
        lastState: label || undefined,
        recentLog,
      });
    }
  };

  record();
  return watchProgress(record);
}

function welcomeKey(pr: string, revision: string): string {
  return `kiln:beta-welcome:${pr}:${revision}`;
}

function wasWelcomed(pr: string, revision: string): boolean {
  try {
    return sessionStorage.getItem(welcomeKey(pr, revision)) === '1';
  } catch {
    return false;
  }
}

function markWelcomed(pr: string, revision: string): void {
  try {
    sessionStorage.setItem(welcomeKey(pr, revision), '1');
  } catch {
    /* sessionStorage blocked */
  }
}

function hasPendingGatherInvite(): boolean {
  if (typeof window === 'undefined') return false;
  const w = window as Window & { kilnGather?: string };
  return Boolean(w.kilnGather || location.hash.startsWith('#gather='));
}

export function BetaReport({ build }: { build: string }) {
  const t = useKilnT();
  const pathname = usePathname();
  const info = betaInfo(build);
  const [welcome, setWelcome] = useState(false);
  const [recording, setRecording] = useState(false);
  const [capture, setCapture] = useState<BetaCapture>({ events: [], recentLog: [] });
  const [review, setReview] = useState(false);
  const [copied, setCopied] = useState(false);
  const [hasLiveDetails, setHasLiveDetails] = useState(false);
  const [demo] = useState(() => t('beta.demo'));
  const pr = info?.pr;
  const revision = info?.revision;
  const frame = info?.frame;

  useEffect(() => {
    if (!pr || !revision) return;
    // Avoid stacking two full-screen dialogs when arriving from a Gather live-sharing invite.
    if (hasPendingGatherInvite()) {
      markWelcomed(pr, revision);
      setWelcome(false);
      return;
    }
    setWelcome(!wasWelcomed(pr, revision));
  }, [pr, revision]);

  useEffect(() => {
    const syncLive = () => {
      const p = progress();
      setHasLiveDetails(Boolean(p && (p.failure || p.rawLog.length > 0)));
    };
    syncLive();
    return watchProgress(syncLive);
  }, []);

  useEffect(() => {
    if (!recording || !frame) return;
    return recordBeta(frame, demo, setCapture);
  }, [recording, frame, demo]);

  useEffect(() => {
    if (!copied) return;
    const timer = setTimeout(() => {
      setCopied(false);
    }, 2000);
    return () => {
      clearTimeout(timer);
    };
  }, [copied]);

  if (!info) return null;

  const shortRev = info.revision.slice(0, 10);
  const heading = t('beta.heading', { pr: info.pr, revision: shortRev });
  const currentFrame = resolveFrame(pathname, info.frame);
  const mainHref = resolveMainPath(pathname);
  const reportText = formatBetaReport(info, heading, capture, currentFrame);
  const failureSummary = capture.failure?.raw || capture.failure?.detail || capture.failure?.title;
  const hasRecorded = capture.events.length > 0 || Boolean(capture.failure) || capture.recentLog.length > 0;

  const dismissWelcome = (startRecording: boolean) => {
    markWelcomed(info.pr, info.revision);
    setWelcome(false);
    if (startRecording) {
      setCapture({ events: [], recentLog: [] });
      setReview(false);
      setRecording(true);
    }
  };

  const openReport = (fromRecording = false) => {
    const live = snapshotNow(progress(), demo);
    setCapture((prev) =>
      fromRecording
        ? {
            events: prev.events,
            failure: live.failure ?? prev.failure,
            lastState: live.lastState ?? prev.lastState,
            recentLog: live.recentLog.length ? live.recentLog : prev.recentLog,
          }
        : {
            events: prev.events,
            failure: live.failure,
            lastState: live.lastState,
            recentLog: live.recentLog,
          },
    );
    setCopied(false);
    setReview(true);
  };

  const toggleRecord = () => {
    if (recording) {
      setRecording(false);
      openReport(true);
    } else {
      setCapture({ events: [], recentLog: [] });
      setReview(false);
      setRecording(true);
    }
  };

  const copyReport = async () => {
    try {
      await navigator.clipboard.writeText(reportText);
      setCopied(true);
    } catch {
      setCopied(false);
    }
  };

  return (
    <>
      <aside className="kiln-beta" aria-label={heading}>
        <div className="kiln-beta-id">
          <span className="kiln-beta-dot" aria-hidden="true" />
          <strong>{t('beta.barTitle', { pr: info.pr })}</strong>
          <code className="kiln-beta-rev">{shortRev}</code>
          {recording && (
            <span className="kiln-beta-rec" role="status">
              <i className="kiln-beta-rec-dot" aria-hidden="true" />
              {t('beta.recording')}
            </span>
          )}
        </div>
        <div className="kiln-beta-actions">
          <button
            type="button"
            className={recording ? 'btn ember sm' : 'btn strong sm'}
            onClick={toggleRecord}
          >
            {recording ? t('beta.stop') : t('beta.record')}
          </button>
          {!recording && (hasRecorded || hasLiveDetails) && (
            <button
              type="button"
              className="btn ghost sm"
              onClick={() => {
                openReport(false);
              }}
            >
              {t('beta.viewReport')}
            </button>
          )}
          <a className="kiln-beta-exit" href={mainHref}>
            {t('beta.exit')}
          </a>
        </div>
      </aside>

      <Dialog.Root open={welcome} onOpenChange={() => {}}>
        <Dialog.Portal>
          <Dialog.Overlay className="overlay kiln-beta-welcome-overlay" />
          <Dialog.Content
            className={`sheet dialog ${sheet.sheet} kiln-beta-welcome`}
            onInteractOutside={(e) => {
              e.preventDefault();
            }}
            onEscapeKeyDown={(e) => {
              e.preventDefault();
            }}
          >
            <p className="kiln-beta-eyebrow">
              <span className="kiln-beta-dot" aria-hidden="true" />
              {t('beta.eyebrow')} · <code>{shortRev}</code>
            </p>
            <Dialog.Title asChild>
              <h3>{t('beta.welcomeTitle', { pr: info.pr })}</h3>
            </Dialog.Title>
            <Dialog.Description>{t('beta.welcomeBody')}</Dialog.Description>
            <div className="kiln-beta-dialog-foot">
              <button
                type="button"
                className="btn ember"
                onClick={() => {
                  dismissWelcome(true);
                }}
              >
                {t('beta.welcomeRecord')}
              </button>
              <button
                type="button"
                className="btn ghost"
                onClick={() => {
                  dismissWelcome(false);
                }}
              >
                {t('beta.welcomeContinue')}
              </button>
              <a className="link" href={mainHref}>
                {t('beta.exit')}
              </a>
            </div>
          </Dialog.Content>
        </Dialog.Portal>
      </Dialog.Root>

      <Dialog.Root open={review} onOpenChange={setReview}>
        <Dialog.Portal>
          <Dialog.Overlay className="overlay kiln-beta-report-overlay" />
          <Dialog.Content className={`sheet dialog ${sheet.sheet} kiln-beta-report-sheet`}>
            <Dialog.Title asChild>
              <h3>{t('beta.reportTitle', { pr: info.pr })}</h3>
            </Dialog.Title>
            <Dialog.Description>{t('beta.reportHint')}</Dialog.Description>
            {failureSummary && (
              <div className="kiln-beta-error-box" role="status">
                <strong>{capture.failure?.title || t('beta.errorCaptured')}</strong>
                <p>{failureSummary}</p>
              </div>
            )}
            <textarea
              className="kiln-beta-textarea"
              aria-label={t('beta.report')}
              readOnly
              rows={12}
              value={reportText}
              onFocus={(e) => {
                e.currentTarget.select();
              }}
            />
            <div className="kiln-beta-dialog-foot">
              <button
                type="button"
                className="btn ember"
                onClick={() => {
                  void copyReport();
                }}
              >
                {copied ? t('beta.copied') : t('beta.copy')}
              </button>
              <a
                className="btn ghost"
                download={'kiln-beta-' + info.pr + '.txt'}
                href={'data:text/plain;charset=utf-8,' + encodeURIComponent(reportText)}
              >
                {t('beta.report')}
              </a>
              <button
                type="button"
                className="link"
                onClick={() => {
                  setReview(false);
                  setCapture({ events: [], recentLog: [] });
                }}
              >
                {t('beta.discard')}
              </button>
              <Dialog.Close className="link">{t('common.close')}</Dialog.Close>
            </div>
          </Dialog.Content>
        </Dialog.Portal>
      </Dialog.Root>
    </>
  );
}
