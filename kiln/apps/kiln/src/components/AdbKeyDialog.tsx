'use client';
// Download or copy this browser's ADB key (adbkey.pub and PKCS#8 PEM adbkey) from IndexedDB.
// Private key material is never rendered into the DOM or logged — only exported as a file download on explicit click.
import * as Dialog from '@radix-ui/react-dialog';
import { useEffect, useState } from 'react';
import { exportAdbKey, loadOrCreateAdbKey, type ExportedAdbKey, type KeyStorage } from '@glassworks/adb';
import { copy } from './copy';
import { useKilnT } from '../i18n/kiln';
import { rich } from '../i18n/rich';
import d from './DialogSheet.module.css';
import s from './AdbKeyDialog.module.css';

function saveBlob(name: string, blob: Blob) {
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = name;
  a.click();
  setTimeout(() => { URL.revokeObjectURL(url); }, 60_000);
}

const KeyGlyph = () => (
  <svg viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" strokeWidth={1.6} strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
    <circle cx="8" cy="15" r="4" />
    <path d="M11 12l8-8M16 7l3 3M13.5 9.5l2.5 2.5" />
  </svg>
);

export interface AdbKeyControlProps {
  storage?: KeyStorage;
  download?: (name: string, blob: Blob) => void;
  copyText?: (value: string) => Promise<boolean>;
}

type View =
  | { kind: 'loading' }
  | { kind: 'empty' }
  | { kind: 'ready'; key: ExportedAdbKey }
  | { kind: 'error'; message: string };

function AdbKeySheet({ storage, download = saveBlob, copyText = copy }: AdbKeyControlProps) {
  const t = useKilnT();
  const [view, setView] = useState<View>({ kind: 'loading' });
  const [copied, setCopied] = useState(false);
  const [creating, setCreating] = useState(false);

  useEffect(() => {
    let live = true;
    void exportAdbKey(storage).then(
      (key) => { if (live) setView(key ? { kind: 'ready', key } : { kind: 'empty' }); },
      (e: unknown) => { if (live) setView({ kind: 'error', message: e instanceof Error ? e.message : String(e) }); },
    );
    return () => { live = false; };
  }, [storage]);

  async function onCreate() {
    setCreating(true);
    try {
      await loadOrCreateAdbKey(storage);
      const key = await exportAdbKey(storage);
      setView(key ? { kind: 'ready', key } : { kind: 'error', message: t('adbKey.unreadable') });
    } catch (e: unknown) {
      setView({ kind: 'error', message: e instanceof Error ? e.message : String(e) });
    } finally {
      setCreating(false);
    }
  }

  async function onCopy(pub: string) {
    if (await copyText(pub)) {
      setCopied(true);
      setTimeout(() => { setCopied(false); }, 2000);
    }
  }

  return (
    <>
      <Dialog.Title asChild><h3>{t('adbKey.title')}</h3></Dialog.Title>
      <Dialog.Description>{t('adbKey.lede')}</Dialog.Description>

      {view.kind === 'loading' && <p className="small">{t('adbKey.reading')}</p>}

      {view.kind === 'error' && (
        <p className="small" role="alert">{t('adbKey.error', { message: view.message })}</p>
      )}

      {view.kind === 'empty' && (
        <>
          <p className={s.warn}>{t('adbKey.empty')}</p>
          <div className={s.foot}>
            <button type="button" className="btn ember" disabled={creating} onClick={() => void onCreate()}>
              {creating ? t('adbKey.creating') : t('adbKey.create')}
            </button>
            <Dialog.Close className="link">{t('common.close')}</Dialog.Close>
          </div>
        </>
      )}

      {view.kind === 'ready' && (
        <>
          <div className={s.section}>
            <span className={s.sectionTitle}>{t('adbKey.public', { file: 'adbkey.pub' })}</span>
            <pre className={s.pubBox}>{view.key.publicKey}</pre>
            <div className={s.actions}>
              <button type="button" className="btn ghost sm" onClick={() => void onCopy(view.key.publicKey)}>
                {copied ? t('adbKey.copied') : t('adbKey.copy')}
              </button>
              <button
                type="button"
                className="btn ghost sm"
                onClick={() => { download('adbkey.pub', new Blob([`${view.key.publicKey}\n`], { type: 'text/plain' })); }}
              >
                {t('adbKey.download', { file: 'adbkey.pub' })}
              </button>
            </div>
          </div>

          <div className={s.section}>
            <span className={s.sectionTitle}>{t('adbKey.private', { file: 'adbkey' })}</span>
            <p className={s.warn}>{rich(t, 'adbKey.keepPrivate', { file: <code>adbkey</code> })}</p>
            <div className={s.actions}>
              <button
                type="button"
                className="btn ghost sm"
                onClick={() => { download('adbkey', new Blob([view.key.privateKeyPem], { type: 'application/x-pem-file' })); }}
              >
                {t('adbKey.download', { file: 'adbkey' })}
              </button>
            </div>
          </div>

          <div className={s.foot}>
            <Dialog.Close className="btn ghost sm">{t('common.close')}</Dialog.Close>
          </div>
        </>
      )}

      {(view.kind === 'loading' || view.kind === 'error') && (
        <div className={s.foot}>
          <Dialog.Close className="btn ghost sm">{t('common.close')}</Dialog.Close>
        </div>
      )}
    </>
  );
}

/** Quiet "ADB key" link and the dialog it opens to copy or download this browser's `adbkey.pub` and `adbkey`. */
export function AdbKeyControl(props: AdbKeyControlProps) {
  const t = useKilnT();
  const [open, setOpen] = useState(false);
  return (
    <Dialog.Root open={open} onOpenChange={setOpen}>
      <Dialog.Trigger className={`link ${s.trigger}`}><KeyGlyph />{t('adbKey.link')}</Dialog.Trigger>
      <Dialog.Portal>
        <Dialog.Overlay className="overlay" />
        <Dialog.Content className={`sheet report ${d.sheet}`}>
          {open && <AdbKeySheet {...props} />}
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}
