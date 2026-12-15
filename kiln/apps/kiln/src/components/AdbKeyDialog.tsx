'use client';
// Download or copy this browser's ADB key (adbkey.pub and PKCS#8 PEM adbkey) from IndexedDB.
// Private key material is never rendered into the DOM or logged — only exported as a file download on explicit click.
import * as Dialog from '@radix-ui/react-dialog';
import { useEffect, useState } from 'react';
import { exportAdbKey, loadOrCreateAdbKey, type ExportedAdbKey, type KeyStorage } from '@glassworks/adb';
import { copy } from './copy';
import s from './AdbKeyDialog.module.css';

function saveBlob(name: string, blob: Blob) {
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = name;
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 60_000);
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
      setView(key ? { kind: 'ready', key } : { kind: 'error', message: 'Key was created but could not be read back.' });
    } catch (e: unknown) {
      setView({ kind: 'error', message: e instanceof Error ? e.message : String(e) });
    } finally {
      setCreating(false);
    }
  }

  async function onCopy(pub: string) {
    if (await copyText(pub)) {
      setCopied(true);
      setTimeout(() => setCopied(false), 2000);
    }
  }

  return (
    <>
      <Dialog.Title asChild><h3>Browser ADB key</h3></Dialog.Title>
      <Dialog.Description>
        Kiln keeps one RSA key in this browser&apos;s storage so panels you set up trust this browser over ADB.
      </Dialog.Description>

      {view.kind === 'loading' && <p className="small">Reading key from this browser…</p>}

      {view.kind === 'error' && (
        <p className="small" role="alert">Couldn&apos;t read this browser&apos;s ADB key ({view.message}).</p>
      )}

      {view.kind === 'empty' && (
        <>
          <p className={s.warn}>
            This browser hasn&apos;t created an ADB key yet. Kiln creates one automatically the first time you set up a panel, or you can create one now to save a copy.
          </p>
          <div className={s.foot}>
            <button type="button" className="btn ember" disabled={creating} onClick={() => void onCreate()}>
              {creating ? 'Creating…' : 'Create ADB key'}
            </button>
            <Dialog.Close className="link">Close</Dialog.Close>
          </div>
        </>
      )}

      {view.kind === 'ready' && (
        <>
          <div className={s.section}>
            <span className={s.sectionTitle}>Public key (adbkey.pub)</span>
            <pre className={s.pubBox}>{view.key.publicKey}</pre>
            <div className={s.actions}>
              <button type="button" className="btn ghost sm" onClick={() => void onCopy(view.key.publicKey)}>
                {copied ? 'Copied' : 'Copy public key'}
              </button>
              <button
                type="button"
                className="btn ghost sm"
                onClick={() => download('adbkey.pub', new Blob([`${view.key.publicKey}\n`], { type: 'text/plain' }))}
              >
                Download adbkey.pub
              </button>
            </div>
          </div>

          <div className={s.section}>
            <span className={s.sectionTitle}>Private key (adbkey)</span>
            <p className={s.warn}>
              Keep <code>adbkey</code> private — anyone with this file can connect over ADB to panels authorized by this browser. Place it at <code>~/.android/adbkey</code> or point <code>ADB_VENDOR_KEYS</code> at it to use command-line <code>adb</code> with the same key.
            </p>
            <div className={s.actions}>
              <button
                type="button"
                className="btn ghost sm"
                onClick={() => download('adbkey', new Blob([view.key.privateKeyPem], { type: 'application/x-pem-file' }))}
              >
                Download adbkey
              </button>
            </div>
          </div>

          <div className={s.foot}>
            <Dialog.Close className="btn ghost sm">Close</Dialog.Close>
          </div>
        </>
      )}

      {(view.kind === 'loading' || view.kind === 'error') && (
        <div className={s.foot}>
          <Dialog.Close className="btn ghost sm">Close</Dialog.Close>
        </div>
      )}
    </>
  );
}

/** Quiet "ADB key" link and the dialog it opens to copy or download this browser's `adbkey.pub` and `adbkey`. */
export function AdbKeyControl(props: AdbKeyControlProps) {
  const [open, setOpen] = useState(false);
  return (
    <Dialog.Root open={open} onOpenChange={setOpen}>
      <Dialog.Trigger className={`link ${s.trigger}`}><KeyGlyph />ADB key</Dialog.Trigger>
      <Dialog.Portal>
        <Dialog.Overlay className="overlay" />
        <Dialog.Content className="sheet report">
          {open && <AdbKeySheet {...props} />}
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}
