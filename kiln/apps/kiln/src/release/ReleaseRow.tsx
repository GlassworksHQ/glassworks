'use client';
// Glassworks' APK from its release (apk.ts), where a page would otherwise ask for a file: looking, downloading,
// checked against the release's SHA-256, or why not. No release is an error, never a file picker.
import { fmtSize } from '@glassworks/kiln-core';
import { useEffect } from 'react';
import { releasePage, type ReleaseApk } from './apk';
import c from './release.module.css';
import { useText } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';
import { rich } from '../i18n/rich';

export interface ReleaseRowProps {
  r: ReleaseApk;
  /** the release line, as the no-release error names it */
  line: string;
  /** what the page installs, as the row names it: "Glassworks for <the device>" */
  what: string;
  /** where nothing was written: "the <device>" */
  device: string;
  /** the downloaded APK failed the page's own checks: the row shows no tick */
  apkError?: string;
  /** starts the download; the row calls it while `r` is waiting, and Try again calls it again */
  load(): void;
}

export function ReleaseRow({ r, line, what, device, apkError, load }: ReleaseRowProps) {
  const t = useKilnT();
  const tx = useText();
  const waiting = r.state === 'waiting';
  useEffect(() => { if (waiting) load(); }, [load, waiting]);
  const again = <button type="button" className="link" onClick={load}>{t('common.tryAgain')}</button>;
  return (
    <div className="well">
      <div className="grow">
        {r.state === 'waiting' || r.state === 'looking' ? <>
          <b>{tx(what)}</b>
          <span className="small" role="status">{t('onDevice.get.checking')}</span>
        </> : r.state === 'downloading' ? <>
          <span className={c.fileHead}><code>{r.name}</code><span className="small">{r.size ? fmtSize(r.size) : ''}</span></span>
          <div className={c.progress} role="status">
            <span className="small">{r.size ? t('release.downloadingOf', { version: r.version, got: fmtSize(r.got), size: fmtSize(r.size) }) : t('release.downloading', { version: r.version, got: fmtSize(r.got) })}</span>
            <div className="bar" role="progressbar" aria-label={t('file.downloadingName', { name: r.name })} aria-valuemin={0} aria-valuemax={100}
              aria-valuenow={r.size ? Math.floor((r.got / r.size) * 100) : undefined}><i style={{ width: `${r.size ? Math.max(2, Math.floor((r.got / r.size) * 100)) : 2}%` }} /></div>
          </div>
        </> : r.state === 'ready' ? <>
          <span className={c.fileHead}><b>{t('onDevice.get.version', { version: r.version })}</b><span className="small">{fmtSize(r.size)}</span></span>
          <span className="small"><a className="link" href={releasePage(r.tag)} target="_blank" rel="noopener"><code>{r.name}</code></a></span>
          {!apkError && <span className="status ok">{t('file.verified')}</span>}
        </> : r.state === 'none' ? <>
          <b>{t('release.none.title', { what: tx(what) })}</b>
          <span className="status err" role="alert">{t('release.none.body', { the: device })}</span>
          <span className="small">{rich(t, 'release.none.again', { again, releases: <a className="link" href="https://github.com/GlassworksHQ/glassworks/releases" target="_blank" rel="noopener">{t('release.none.releases')}</a> })}</span>
        </> : <>
          <b>{t('release.error.title')}</b>
          <span className="status err" role="alert">{t('release.error.body', { why: tx(r.why), the: device })}</span>
          <span className="small">{rich(t, 'release.error.again', { again })}</span>
        </>}
      </div>
    </div>
  );
}
