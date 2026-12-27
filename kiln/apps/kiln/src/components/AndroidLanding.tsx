'use client';
// What an Android phone or tablet sees first on Kiln: the app itself, right here, no computer needed,
// with the wall panel route sitting calmly below.
import { INSTALLERS } from '@glassworks/frames/catalog';
import Link from 'next/link';
import { useEffect, useState } from 'react';
import { download, loadRelease, type Release } from '../device/onDevice/model';
import { useKilnT } from '../i18n/kiln';
import { copy } from './copy';
import { LanguagePicker } from './LanguagePicker';
import { GlassworksMark, Mark } from './Mark';
import s from './AndroidLanding.module.css';

const APP_INSTALLER = Object.values(INSTALLERS).find((i) => i.onDevice);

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
  const [attempt, setAttempt] = useState(0);
  const [release, setRelease] = useState<Release>();

  const line = APP_INSTALLER?.onDevice?.lines.generic;
  const legacyHref = APP_INSTALLER?.onDevice ? `${APP_INSTALLER.route}/${APP_INSTALLER.onDevice.route}` : '/';

  useEffect(() => {
    if (!line) return;
    let active = true;
    void load(line).then((r) => { if (active) setRelease(r); });
    return () => { active = false; };
  }, [line, load, attempt]);

  const file = release ? download(release, 'arm64-v8a') ?? download(release) : undefined;

  async function sendLink() {
    const url = typeof window !== 'undefined' ? window.location.origin : 'https://kiln.glassworks.dev';
    if (typeof navigator !== 'undefined' && typeof navigator.share === 'function') {
      try {
        await navigator.share({ title: document.title, url });
        setSent('shared');
        return;
      } catch {
        // User cancelled or share unsupported for this context; fall back to copy.
      }
    }
    if (await copy(url)) {
      setSent('copied');
      setTimeout(() => { setSent('idle'); }, 2400);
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
          {got ? (
            file ? (
              <a className={`btn ember ${s.ctaBtn}`} href={file.href} download={file.name}>
                {t('landing.android.open')}
              </a>
            ) : (
              <Link className={`btn ember ${s.ctaBtn}`} href={legacyHref}>
                {t('landing.android.open')}
              </Link>
            )
          ) : file ? (
            <a
              className={`btn ember ${s.ctaBtn}`}
              href={file.href}
              download={file.name}
              onClick={() => { setGot(true); }}
            >
              {t('landing.android.get')}
            </a>
          ) : release?.state === 'error' ? (
            <button
              type="button"
              className={`btn ember ${s.ctaBtn}`}
              onClick={() => { setRelease(undefined); setAttempt((n) => n + 1); }}
            >
              {t('apk.retry')}
            </button>
          ) : (
            <button
              type="button"
              className={`btn ember ${s.ctaBtn}`}
              disabled={!release}
              onClick={() => { setGot(true); }}
            >
              {t('landing.android.get')}
            </button>
          )}

          {release?.state === 'error' && (
            <p className={s.errLine} role="alert">{t('apk.failed')}</p>
          )}

          <p className={s.note}>
            {got ? (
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
