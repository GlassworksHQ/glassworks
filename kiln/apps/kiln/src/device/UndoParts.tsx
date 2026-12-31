'use client';
// What the way back's first screen says about a restore point: what the device has after it, which of several it is, and
// where to turn when none of them works.
import * as RadioGroup from '@radix-ui/react-radio-group';
import { useState } from 'react';
import { Details, Note } from '../components/Kit';
import { cap, useLanguage } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';
import type { ImageSession, ImageState, UndoView } from './imageSession';

/** What the device has after it, when that isn't its whole original system. */
export function UndoKind({ u, the }: { u: UndoView; the: string }) {
  const t = useKilnT();
  if (u.kind === 'partly') return <Note tone="info" title={t('image.undo.partly.title')}>{t('image.undo.partly.body', { the })}</Note>;
  if (u.kind === 'changed') return <Note tone="turn" title={t('image.undo.changed.title')}>{t('image.undo.changed.body', { the })}{u.at === 'start' && <> {t('image.undo.changed.byHand', { the })}</>}</Note>;
  return null;
}

/** What Kiln found, or couldn't look at, that speaks against it or stays after it. */
export function UndoDoubts({ u, the }: { u: UndoView; the: string }) {
  const t = useKilnT();
  const m = u.misfit;
  // USB settles which device it was, where the page offers it (never for a changed restore point)
  const look = m?.elsewhere && u.at === 'start' && u.kind !== 'changed' && <> {t('image.undo.blocked.usb', { the })}</>;
  return (
    <>
      {m?.why === 'unknown' && u.at !== 'start' && u.risk && <Note tone="turn">{m.elsewhere ? t('image.undo.elsewhere.risk', { name: m.name }) : t('image.undo.misfit.risk', { name: m.name, the })}</Note>}
      {m?.why === 'unknown' && (u.at === 'start' || !u.risk) && <Note tone="bad" title={t('image.undo.misfit.title')}>{m.elsewhere ? t('image.undo.elsewhere.body', { name: m.name, the }) : t('image.undo.misfit.body', { name: m.name, the })}{look}</Note>}
      {m?.why === 'unplaced' && <Note tone="turn">{m.elsewhere ? t('image.undo.elsewhere.unplaced', { name: m.name, the }) : t('image.undo.unplaced', { name: m.name, the })}{look}</Note>}
      {u.bare && <Note tone="info">{t('image.undo.bare', { the })}</Note>}
    </>
  );
}

/** Several restore points that differ, by what each brings back and when it was made. None is picked for the person. */
export function UndoChoice({ f, u, the, busy }: { f: ImageSession; u: UndoView; the: string; busy?: boolean }) {
  const t = useKilnT();
  const { lang } = useLanguage();
  const when = (made: string) => {
    const d = new Date(made);
    return Number.isNaN(d.getTime()) ? t('image.undo.option.noDate') : new Intl.DateTimeFormat(lang, { dateStyle: 'medium', timeStyle: 'short' }).format(d);
  };
  const why = u.differ === 'system' ? t('image.undo.ask.system', { the }) : u.differ === 'place' ? t('image.undo.ask.place', { the })
    : u.differ === 'file' ? t('image.undo.ask.file') : t('image.undo.ask.install', { the });
  const usb = u.options?.some((x) => x.kind !== 'changed');
  return (
    <>
      <Note tone="turn" title={t('image.undo.ask.title')}>{why} {u.fitAll ? t('image.undo.ask.fitAll', { the }) : usb && t('image.undo.ask.usb', { the })}</Note>
      <RadioGroup.Root className="brands" value={u.chosen === undefined ? '' : String(u.chosen)} onValueChange={(v) => { f.chooseRestore(Number(v)); }} disabled={busy} aria-label={t('image.undo.ask.title')}>
        {u.options?.map((x, i) => (
          <RadioGroup.Item key={i} value={String(i)} className="brand-pick">
            {x.kind === 'original' ? t('image.undo.option.original') : x.kind === 'partly' ? t('image.undo.partly.title') : t('image.undo.option.changed')}
            <small>{when(x.made)}</small>
          </RadioGroup.Item>
        ))}
      </RadioGroup.Root>
    </>
  );
}

/** The ways out that need no restore point: the log and help, and the install that starts from fastboot. */
export function UndoStuck({ f, s, the }: { f: ImageSession; s: ImageState; the: string }) {
  const t = useKilnT();
  const [copied, setCopied] = useState<boolean>();
  const copy = async () => { try { await navigator.clipboard.writeText(s.log.join('\n')); setCopied(true); } catch { setCopied(false); } };
  return (
    <Details label={cap(t('image.undo.stuck.title', { the }))} hide={cap(t('image.undo.stuck.title', { the }))}>
      <p className="small">{t('image.undo.stuck.body', { the })}</p>
      {f.fullImage && <p className="small">{t('image.undo.stuck.image')}</p>}
      <p>
        <button type="button" className="link" onClick={() => void copy()}>{copied ? t('image.undo.stuck.copied') : t('image.undo.stuck.copy')}</button>{' · '}
        <a href="https://github.com/GlassworksHQ/glassworks/issues" target="_blank" rel="noopener">{t('failure.getHelp')}</a>
        {f.fullImage && <>{' · '}<button type="button" className="link" onClick={() => { f.toFullImage(); }}>{t('image.undo.stuck.toImage')}</button></>}
      </p>
      {copied === false && <pre className="rawlog">{s.log.join('\n')}</pre>}
    </Details>
  );
}
