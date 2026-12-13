// Nothing leaves the tab until the owner has reviewed the request and clicked Share.
import type { PanelShell } from '@glassworks/adb';

export type Attachment = 'screenshot' | 'artifact' | 'pull' | 'image';
export const maxBytes = 256 * 1024 * 1024;
export const warning = 'Check for private details. Files and screenshots are shared without redaction.';
export type Prepared = { blob: Blob; preview?: string };

export function selectedFile(file: File): Prepared {
  if (!file.size || file.size > maxBytes) throw Error('Choose a nonempty file up to 256 MiB.');
  return { blob: file };
}

export async function capture(shell: Pick<PanelShell, 'run' | 'pull'>, path: string | undefined, signal: AbortSignal): Promise<Prepared> {
  if (path !== undefined) {
    if (!shell.pull || !path.startsWith('/')) throw Error('ADB file transfer unavailable.');
    const bytes = await shell.pull(path, { maxBytes, signal });
    signal.throwIfAborted();
    if (!bytes.length || bytes.length > maxBytes) throw Error('File is empty or larger than 256 MiB.');
    return { blob: new Blob([bytes as Uint8Array<ArrayBuffer>]) };
  }
  const { code, out } = await shell.run('screencap -p | base64', signal);
  signal.throwIfAborted();
  const data = out.replace(/\s/g, '');
  if (code || !data.startsWith('iVBORw0KGgo') || data.length > 12 * 1024 * 1024) throw Error('Invalid screenshot.');
  const bytes = Uint8Array.from(atob(data), c => c.charCodeAt(0));
  return { blob: new Blob([bytes]), preview: 'data:image/png;base64,' + data };
}

// Keep each request small enough for Kiln's same-origin proxy. The relay publishes only
// the complete file, with the owner's SHA-256, and never includes bytes in session events.
export async function shareFile(id: string, { blob }: Prepared, send: (packet: object) => Promise<unknown>) {
  const bytes = await new Promise<ArrayBuffer>((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(reader.result as ArrayBuffer);
    reader.onerror = () => reject(Error('Cannot open file.'));
    reader.readAsArrayBuffer(blob);
  });
  const digest = await crypto.subtle.digest('SHA-256', bytes);
  const sha256 = Array.from(new Uint8Array(digest), x => x.toString(16).padStart(2, '0')).join('');
  // Preserve common file extensions without disclosing a local filename.
  const extension = blob instanceof File ? /\.(apk|img|zip|txt|log|json|bin|png|jpg)$/i.exec(blob.name)?.[1]?.toLowerCase() : undefined;
  const chunk = 4 * 1024 * 1024;
  for (let offset = 0; offset < blob.size; offset += chunk) {
    const file = await new Promise<string>((resolve, reject) => {
      const reader = new FileReader();
      reader.onload = () => resolve(String(reader.result).split(',')[1]!);
      reader.onerror = () => reject(Error('Cannot open file.'));
      reader.readAsDataURL(blob.slice(offset, offset + chunk));
    });
    await send({ id, offset, size: blob.size, sha256, file, extension });
  }
}
