'use client';
// What an Android phone or tablet sees first on Kiln: active session / last failure first when present,
// then the right APK build via the frames registry's onDevice identify/abiFor/buildFor (waits for detection,
// manual selection always wins, alternate build stays reachable after Get, Continue goes straight to setup steps),
// and the wall panel route below.
import { INSTALLERS } from '@glassworks/frames/catalog';
import { KILN } from '@glassworks/frames/kiln';
import type { BrowserFacts, OnDevice } from '@glassworks/kiln-core';
import Link from 'next/link';
import { useEffect, useRef, useState } from 'react';
import { withBase } from '../basePath';
import { readFacts } from '../device/onDevice/facts';
import { abiFor, buildFor, download, loadRelease, type Release } from '../device/onDevice/model';
import { FRAMES } from '../frames/catalog';
import { useKilnT } from '../i18n/kiln';
import { countApkDownload } from '../report/installs';
import { StatsChoice } from '../report/StatsChoice';
import { useRunning } from '../wizard/useRunning';
import { APK_BUILDS } from './ApkDownload';
import { copy } from './copy';
import { LanguagePicker } from './LanguagePicker';
import { LastRun } from './LastRun';
import { GlassworksMark, Mark } from './Mark';
import s from './AndroidLanding.module.css';

const APP_ENTRY = Object.entries(INSTALLERS).find(([, i]) => i.onDevice);
const APP_ID = APP_ENTRY?.[0];
const APP_INSTALLER = APP_ENTRY?.[1];

async function loadIdentifier(): Promise<((f: BrowserFacts) => OnDevice) | undefined> {
  const loadEntry = APP_ID ? KILN[APP_ID] : undefined;
  if (!loadEntry) return undefined;
  const entry = await loadEntry();
  return entry.kind === 'usb' ? entry.frame.onDevice?.identify : undefined;
}

function buildIndexFromOnDevice(on: OnDevice, facts: BrowserFacts): { index: number; sure: boolean; tooOld: boolean } {
  if (on.app === 'too-old') return { index: 0, sure: true, tooOld: true };
  const lineKey = buildFor(on);
  let { abi, sure } = abiFor(on, FRAMES);
  if (!sure) {
    const ua = facts.userAgent;
    if (/\b(armv7l?|armeabi|armhf|i686|x86)\b/i.test(ua) && !/\b(aarch64|arm64|armv8|x86_64|amd64)\b/i.test(ua)) {
      abi = 'armeabi-v7a';
      sure = true;
    }
  }
  const idx = APK_BUILDS.findIndex((b) => b.line === lineKey && b.abi === abi);
  return { index: idx >= 0 ? idx : 0, sure, tooOld: false };
}

export function AndroidLanding({
  onBrowseAll,
  initialGot = false,
  load = loadRelease,
  read = readFacts,
  identify,
}: {
  onBrowseAll: () => void;
  initialGot?: boolean;
  load?: (line: string) => Promise<Release>;
  read?: () => Promise<BrowserFacts>;
  identify?: (f: BrowserFacts) => OnDevice;
}) {
  const t = useKilnT();
  const [got, setGot] = useState(initialGot);
  const [sent, setSent] = useState<'idle' | 'copied' | 'shared'>('idle');
  const [buildIndex, setBuildIndex] = useState(0);
  const [detecting, setDetecting] = useState(true);
  const [abiSure, setAbiSure] = useState(false);
  const [detectedRelease, setDetectedRelease] = useState<string>();
  const [tooOld, setTooOld] = useState<{ form: 'phone' | 'tablet'; release?: string } | null>(null);
  const [attempt, setAttempt] = useState(0);
  const [result, setResult] = useState<{ line: string; release: Release }>();
  const manualRef = useRef(false);
  const copyTimerRef = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);

  const running = useRunning();

  const lines = APP_INSTALLER?.onDevice?.lines;
  const onDeviceRoute = APP_INSTALLER?.onDevice ? `${APP_INSTALLER.route}/${APP_INSTALLER.onDevice.route}` : '/';
  const setupHref = `${onDeviceRoute}?step=setup`;
  const build = APK_BUILDS[buildIndex] ?? APK_BUILDS[0];
  const line = lines?.[build.line];

  useEffect(() => {
    let active = true;
    const live = () => active;
    void (async () => {
      try {
        const [facts, idFn] = await Promise.all([read(), identify ? Promise.resolve(identify) : loadIdentifier()]);
        if (!live()) return;
        if (idFn) {
          const on = idFn(facts);
          setDetectedRelease(on.release);
          const detected = buildIndexFromOnDevice(on, facts);
          if (detected.tooOld) {
            setTooOld({ form: on.form, release: on.release });
          } else {
            setTooOld(null);
            if (!manualRef.current) {
              setBuildIndex(detected.index);
              setAbiSure(detected.sure);
            }
          }
        }
      } catch {
        // Fall back to default selection with manual picker enabled.
      } finally {
        if (live()) setDetecting(false);
      }
    })();
    return () => { active = false; };
  }, [read, identify]);

  useEffect(() => {
    if (!line || detecting || tooOld) return;
    let active = true;
    void load(line).then((r) => { if (active) setResult({ line, release: r }); });
    return () => { active = false; };
  }, [line, load, attempt, detecting, tooOld]);

  useEffect(() => () => {
    if (copyTimerRef.current !== undefined) clearTimeout(copyTimerRef.current);
  }, []);

  const release = !detecting && result && result.line === line ? result.release : undefined;
  const file = release ? download(release, build.abi) : undefined;
  const unavailable = Boolean(release && !file);

  async function sendLink() {
    const url = typeof window !== 'undefined' ? `${window.location.origin}${withBase('/')}` : 'https://kiln.glassworks.dev';
    if (typeof navigator !== 'undefined' && typeof navigator.share === 'function') {
      try {
        await navigator.share({ title: document.title, url });
        setSent('shared');
        return;
      } catch (err) {
        const name = err && typeof err === 'object' && 'name' in err ? String((err as { name?: unknown }).name ?? '') : '';
        if (name.toLowerCase() === 'aborterror') return;
      }
    }
    if (await copy(url)) {
      if (copyTimerRef.current !== undefined) clearTimeout(copyTimerRef.current);
      setSent('copied');
      copyTimerRef.current = setTimeout(() => {
        setSent('idle');
        copyTimerRef.current = undefined;
      }, 2400);
    }
  }

  return (
    <div className={s.page}>
      <header className={s.top}>
        <Link className="brand" href="/" onClick={(e) => { e.preventDefault(); onBrowseAll(); }} aria-label={t('shell.home')}>
          <Mark width={28} />
          <span>{t('landing.android.brandPrefix')} <b>{t('landing.android.brandName')}</b></span>
        </Link>
        <LanguagePicker />
      </header>

      <main className={s.main}>
        {running && (
          <div className={s.sessionBanner} role="status">
            <span>{t('picker.running.working', { name: running.name })}</span>
            <Link className="link" href={running.href}>{t('picker.running.return')}</Link>
          </div>
        )}
        <LastRun />

        {/* too old: the headline itself says so, never "Get the app right here" above it */}
        <div className={s.head} aria-live="polite">
          <h1>{tooOld ? t('onDevice.tooOld.title') : t('landing.android.title')}</h1>
          <p className={s.lede}>
            {!tooOld
              ? t('landing.android.lede')
              : tooOld.release
                ? t('onDevice.tooOld.lede', { form: tooOld.form, release: tooOld.release })
                : t('onDevice.tooOld.noVersion')}
          </p>
        </div>

        <div className={s.stage} aria-hidden="true">
          <div className={s.hairline} />
          <div className={s.lampWrap}>
            <div className={`uplight-lamp ${tooOld ? 'off ' : ''}${s.lampPos}`} />
          </div>
          <div className={s.phone}>
            <div className={s.phoneScreen}>
              <GlassworksMark width={52} />
            </div>
          </div>
        </div>

        {!tooOld && (
          <div className={s.ctaBlock}>
            {got && file ? (
              <>
                <Link className={`btn ember ${s.ctaBtn}`} href={setupHref}>
                  {t('landing.android.setupSteps')}
                </Link>
                <a
                  className={s.quietLink}
                  href={file.href}
                  download={file.name}
                  onClick={() => { countApkDownload(APP_ID, build.line, build.abi, detectedRelease); }}
                >
                  {t('landing.android.downloadAgain')}
                </a>
              </>
            ) : file ? (
              <a
                className={`btn ember ${s.ctaBtn}`}
                href={file.href}
                download={file.name}
                onClick={() => {
                  countApkDownload(APP_ID, build.line, build.abi, detectedRelease);
                  setGot(true);
                }}
              >
                {t('landing.android.get')}
              </a>
            ) : unavailable ? (
              <button
                type="button"
                className={`btn ember ${s.ctaBtn}`}
                onClick={() => { setResult(undefined); setAttempt((n) => n + 1); }}
              >
                {t('apk.retry')}
              </button>
            ) : (
              <button
                type="button"
                className={`btn ember ${s.ctaBtn}`}
                disabled
              >
                {t('apk.checking')}
              </button>
            )}

            {unavailable && (
              <p className={s.errLine} role="alert">
                {release?.state === 'error' ? t('apk.failed') : t('apk.unavailable')}
              </p>
            )}

            <div className={s.buildRow}>
              <select
                className={s.buildSelect}
                aria-label={t('apk.select')}
                value={buildIndex}
                onChange={(e) => {
                  manualRef.current = true;
                  setBuildIndex(Number(e.target.value));
                  setAbiSure(true);
                }}
              >
                {APK_BUILDS.map((b, i) => (
                  <option key={b.line + b.abi} value={i}>
                    {t('apk.build', { android: b.android, bits: b.bits })}
                  </option>
                ))}
              </select>
              {!abiSure && (
                <Link className={s.quietLink} href={onDeviceRoute}>
                  {t('apk.detect')}
                </Link>
              )}
            </div>

            {!got && file && release?.state === 'out' && release.beta && (
              <p className={s.note}>{t('release.beta')}</p>
            )}

            <p className={s.note}>
              {got && file ? (
                t('landing.android.notifications')
              ) : (
                <>
                  {t('landing.android.pocket')}
                  <br />
                  <Link className={s.quietLink} href={onDeviceRoute}>{t('landing.android.legacy')}</Link>
                </>
              )}
            </p>
          </div>
        )}

        <section className={s.panelCard} aria-labelledby="wall-panel-h">
          <div className={s.panelCardInner}>
            <b id="wall-panel-h">{t('landing.android.panelTitle')}</b>
            <p>{t('landing.android.panelBody')}</p>
            <div className={s.panelActions}>
              <button type="button" className={`btn ghost ${s.panelBtn}`} onClick={() => { void sendLink(); }}>
                {sent === 'copied' ? t('landing.android.linkCopied') : t('landing.android.sendLink')}
              </button>
              <button type="button" className={s.quietLink} onClick={onBrowseAll}>
                {t('landing.android.browseAll')}
              </button>
            </div>
          </div>
        </section>

        <footer className={s.statsFoot}>
          <StatsChoice />
        </footer>
      </main>
    </div>
  );
}
