'use client';
import Link from 'next/link';
import { useEffect, useState } from 'react';
import type { Installer } from '@glassworks/frames/catalog';
import { download, loadRelease, type Release } from '../device/onDevice/model';
import s from './ApkDownload.module.css';

const builds = [
  { line: 'generic', abi: 'arm64-v8a', label: 'Android 8+ · 64-bit' },
  { line: 'generic', abi: 'armeabi-v7a', label: 'Android 8+ · 32-bit' },
  { line: 'legacy', abi: 'arm64-v8a', label: 'Android 6–7 · 64-bit' },
  { line: 'legacy', abi: 'armeabi-v7a', label: 'Android 6–7 · 32-bit' },
] as const;

export function ApkDownload({ lines, load = loadRelease, primary = true, detectHref }: {
  primary?: boolean;
  detectHref?: string;
  lines: NonNullable<Installer['onDevice']>['lines'];
  load?: (line: string) => Promise<Release>;
}) {
  const [index, setIndex] = useState(0);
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
        <strong>Glassworks for Android</strong>
        <span aria-live="polite">{file ? `v${file.version} · No USB needed` : !release ? 'Checking release…' :
          release.state === 'error' ? 'Couldn’t load release' : 'Build unavailable'}</span>
        {detectHref && <Link href={detectHref} className="link">Check this device →</Link>}
      </div>
      <select aria-label="Android APK build" value={index} onChange={(e) => { setIndex(Number(e.target.value)); }}>
        {builds.map((b, i) => <option value={i} key={b.label}>{b.label}</option>)}
      </select>
      {file ? (
        <a className={action} href={file.href} download={file.name}>
          <svg aria-hidden="true" width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
            <path d="M12 3v12m-5-5 5 5 5-5M4 16v4h16v-4" />
          </svg>
          Download APK
        </a>
      ) : (
        <button type="button" className={action} disabled={!release} onClick={() => { setResult(undefined); setAttempt((v) => v + 1); }}>
          {release ? 'Check again' : 'Download APK'}
        </button>
      )}
    </div>
  );
}
