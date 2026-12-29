'use client';
import { useKilnT } from '../i18n/kiln';
import Link from 'next/link';
import { useEffect, useState } from 'react';
import type { Installer } from '@glassworks/frames/catalog';
import { download, loadRelease, type Release } from '../device/onDevice/model';
import s from './ApkDownload.module.css';

export const APK_BUILDS = [
  { line: 'generic', abi: 'arm64-v8a', android: 'Android 8+', bits: 64 },
  { line: 'generic', abi: 'armeabi-v7a', android: 'Android 8+', bits: 32 },
  { line: 'legacy', abi: 'arm64-v8a', android: 'Android 6–7', bits: 64 },
  { line: 'legacy', abi: 'armeabi-v7a', android: 'Android 6–7', bits: 32 },
] as const;

const builds = APK_BUILDS;

export function ApkDownload({ lines, load = loadRelease, primary = true, detectHref, buildIndex, onBuildChange }: {
  primary?: boolean;
  detectHref?: string;
  lines: NonNullable<Installer['onDevice']>['lines'];
  load?: (line: string) => Promise<Release>;
  buildIndex?: number;
  onBuildChange?: (index: number) => void;
}) {
  const t = useKilnT();
  const [internalIndex, setInternalIndex] = useState(0);
  const index = buildIndex ?? internalIndex;
  const setIndex = (next: number) => {
    if (onBuildChange) onBuildChange(next);
    else setInternalIndex(next);
  };
  const [attempt, setAttempt] = useState(0);
  const [result, setResult] = useState<{ line: string; release: Release }>();
  const build = builds[index] ?? builds[0];
  const line = lines[build.line];
  useEffect(() => {
    let active = true;
    void load(line).then((release) => { if (active) setResult({ line, release }); });
    return () => { active = false; };
  }, [line, load, attempt]);
  const release = result?.line === line ? result.release : undefined;
  const action = primary ? 'btn ember' : 'btn ghost';
  const file = release && download(release, build.abi);
  return (
    <div className={s.download}>
      <div className={s.title}>
        <strong>{t('apk.android')}</strong>
        <span aria-live="polite">{file ? t('apk.version', { version: file.version }) : !release ? t('apk.checking') :
          release.state === 'error' ? t('apk.failed') : t('apk.unavailable')}</span>
        {file && release?.state === 'out' && release.beta && <span className="small">{t('release.beta')}</span>}
        {detectHref && <Link href={detectHref} className="link">{t('apk.detect')}</Link>}
      </div>
      <select aria-label={t('apk.select')} value={index} onChange={(e) => { setIndex(Number(e.target.value)); }}>
        {builds.map((b, i) => <option value={i} key={b.line + b.abi}>{t('apk.build', { android: b.android, bits: b.bits })}</option>)}
      </select>
      {file ? (
        <a className={action} href={file.href} download={file.name}>
          <svg aria-hidden="true" width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
            <path d="M12 3v12m-5-5 5 5 5-5M4 16v4h16v-4" />
          </svg>
          {t('apk.download')}
        </a>
      ) : (
        <button type="button" className={action} disabled={!release} onClick={() => { setResult(undefined); setAttempt((v) => v + 1); }}>
          {release ? t('apk.retry') : t('apk.download')}
        </button>
      )}
    </div>
  );
}
