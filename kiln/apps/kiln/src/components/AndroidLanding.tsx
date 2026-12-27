'use client';
// What an Android phone or tablet sees first on Kiln: active session / last failure first when present,
// then the right APK build for this device (detected via readFacts or selectable), and the wall panel route below.
import { INSTALLERS } from '@glassworks/frames/catalog';
import Link from 'next/link';
import { useEffect, useRef, useState, useSyncExternalStore } from 'react';
import { readFacts } from '../device/onDevice/facts';
import { download, loadRelease, type Release } from '../device/onDevice/model';
import { useKilnT } from '../i18n/kiln';
import { registry } from '../wizard/registry';
import { ROUTES, canonical, status } from '../wizard/routes';
import { APK_BUILDS } from './ApkDownload';
import { copy } from './copy';
import { LanguagePicker } from './LanguagePicker';
import { LastRun } from './LastRun';
import { GlassworksMark, Mark } from './Mark';
import s from './AndroidLanding.module.css';

const APP_INSTALLER = Object.values(INSTALLERS).find((i) => i.onDevice);
const NONE: readonly never[] = [];

function detectBuildIndex(userAgent: string, bitness?: string, platformVersion?: string): { index: number; sure: boolean } {
  const versionMatch = platformVersion
    ? /^(\d+)/.exec(platformVersion)
    : /Android\s+(\d+)/.exec(userAgent);
  const major = versionMatch ? Number(versionMatch[1]) : undefined;
  const legacy = major !== undefined && major >= 6 && major <= 7;
  let bits: 64 | 32 | undefined;
  if (bitness === '64') bits = 64;
  else if (bitness === '32') bits = 32;
  else if (/\b(?:arm64|aarch64|x86_64|wow64)\b/i.test(userAgent)) bits = 64;
  else if (/\b(?:armeabi|armv7|armv8l|i686)\b/i.test(userAgent)) bits = 32;
  const base = legacy ? 2 : 0;
  return { index: base + (bits === 32 ? 1 : 0), sure: bits !== undefined };
}

function activeRunningInstall(): { name: string; href: string } | undefined {
  const entry = registry.get();
  if (entry && status(entry.session.store.state) === 'running') {
    return { name: entry.name, href: entry.base + ROUTES[canonical(entry.session.store.state)] };
  }
  for (const act of registry.activities()) {
    const href = act.running();
    if (href) return { name: act.name, href };
  }
  return undefined;
}

export function AndroidLanding({
  onBrowseAll,
  initialGot = false,
  load = loadRelease,
}: {
  onBrowseAll: () => void;
  initialGot?: boolean;
  load?: (line: string) => Promise<Release>;
}) {
  const t = useKilnT();
  const [got, setGot] = useState(initialGot);
  const [sent, setSent] = useState<'idle' | 'copied' | 'shared'>('idle');
  const [buildIndex, setBuildIndex] = useState(0);
  const [abiSure, setAbiSure] = useState(false);
  const [attempt, setAttempt] = useState(0);
  const [result, setResult] = useState<{ line: string; release: Release }>();
  const copyTimerRef = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);

  const entry = useSyncExternalStore(registry.subscribe, registry.get, () => undefined);
  const activities = useSyncExternalStore(registry.subscribe, registry.activities, () => NONE);
  const entryState = useSyncExternalStore(
    (l) => (entry ? entry.session.store.subscribe(l) : () => {}),
    () => entry?.session.store.state,
    () => undefined,
  );
  useSyncExternalStore(
    (l) => {
      const offs = activities.map((a) => a.subscribe(l));
      return () => { for (const off of offs) off(); };
    },
    () => activities.map((a) => a.running() ?? '').join('|'),
    () => '',
  );
  const running = entryState ? activeRunningInstall() : activeRunningInstall();

  const lines = APP_INSTALLER?.onDevice?.lines;
  const legacyHref = APP_INSTALLER?.onDevice ? `${APP_INSTALLER.route}/${APP_INSTALLER.onDevice.route}` : '/';
  const build = APK_BUILDS[buildIndex] ?? APK_BUILDS[0];
  const line = lines?.[build.line];

  useEffect(() => {
    let active = true;
    void readFacts().then((facts) => {
      if (!active) return;
      const detected = detectBuildIndex(facts.userAgent, facts.hints?.bitness, facts.hints?.platformVersion);
      setBuildIndex(detected.index);
      setAbiSure(detected.sure);
    }).catch(() => {});
    return () => { active = false; };
  }, []);

  useEffect(() => {
    if (!line) return;
    let active = true;
    void load(line).then((r) => { if (active) setResult({ line, release: r }); });
    return () => { active = false; };
  }, [line, load, attempt]);

  useEffect(() => () => {
    if (copyTimerRef.current !== undefined) clearTimeout(copyTimerRef.current);
  }, []);

  const release = result && result.line === line ? result.release : undefined;
  const file = release ? download(release, build.abi) : undefined;
  const unavailable = Boolean(release && !file);

  async function sendLink() {
    const url = typeof window !== 'undefined' ? window.location.origin : 'https://kiln.glassworks.dev';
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

        <div className={s.head}>
          <h1>{t('landing.android.title')}</h1>
          <p className={s.lede}>{t('landing.android.lede')}</p>
        </div>

        <div className={s.stage} aria-hidden="true">
          <div className={s.hairline} />
          <div className={s.lampWrap}>
            <div className={`uplight-lamp ${s.lampPos}`} />
          </div>
          <div className={s.phone}>
            <div className={s.phoneScreen}>
              <GlassworksMark width={52} />
            </div>
          </div>
        </div>

        <div className={s.ctaBlock}>
          {got && file ? (
            <>
              <Link className={`btn ember ${s.ctaBtn}`} href={legacyHref}>
                {t('landing.android.setupSteps')}
              </Link>
              <a className={s.quietLink} href={file.href} download={file.name}>
                {t('landing.android.downloadAgain')}
              </a>
            </>
          ) : file ? (
            <a
              className={`btn ember ${s.ctaBtn}`}
              href={file.href}
              download={file.name}
              onClick={() => { setGot(true); }}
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

          {!got && (
            <div className={s.buildRow}>
              <select
                className={s.buildSelect}
                aria-label={t('apk.select')}
                value={buildIndex}
                onChange={(e) => {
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
                <Link className={s.quietLink} href={legacyHref}>
                  {t('apk.detect')}
                </Link>
              )}
            </div>
          )}

          <p className={s.note}>
            {got && file ? (
              t('landing.android.notifications')
            ) : (
              <>
                {t('landing.android.pocket')}
                <br />
                <Link className={s.quietLink} href={legacyHref}>{t('landing.android.legacy')}</Link>
              </>
            )}
          </p>
        </div>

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
      </main>
    </div>
  );
}
