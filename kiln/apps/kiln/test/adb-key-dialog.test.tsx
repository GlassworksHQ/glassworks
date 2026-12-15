// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import { MemoryKeyStorage, loadOrCreateAdbKey, pemToPkcs8 } from '@glassworks/adb';
import { AdbKeyControl } from '../src/components/AdbKeyDialog';

afterEach(cleanup);

function blobText(blob: Blob): Promise<string> {
  return new Promise((resolve, reject) => {
    const r = new FileReader();
    r.onload = () => resolve(String(r.result));
    r.onerror = () => reject(r.error);
    r.readAsText(blob);
  });
}

describe('AdbKeyControl', () => {
  it('shows empty state without creating a key until asked, then creates and exports adbkey.pub and adbkey', async () => {
    const storage = new MemoryKeyStorage();
    const downloads: { name: string; blob: Blob }[] = [];
    const copied: string[] = [];

    render(
      <AdbKeyControl
        storage={storage}
        download={(name, blob) => downloads.push({ name, blob })}
        copyText={async (v) => { copied.push(v); return true; }}
      />,
    );

    fireEvent.click(screen.getByRole('button', { name: 'ADB key' }));
    await screen.findByText(/hasn't created an ADB key yet/);
    expect(await storage.load()).toBeUndefined();

    fireEvent.click(screen.getByRole('button', { name: 'Create ADB key' }));
    await screen.findByRole('button', { name: 'Download adbkey.pub' });
    const pkcs8 = (await storage.load())!;
    expect(pkcs8).toBeInstanceOf(Uint8Array);

    // Private key material is never rendered into the DOM.
    expect(document.body.textContent).not.toContain('BEGIN PRIVATE KEY');

    fireEvent.click(screen.getByRole('button', { name: 'Copy public key' }));
    await waitFor(() => expect(copied).toHaveLength(1));
    expect(copied[0]).toMatch(/^QAAAA[A-Za-z0-9+/=]+ kiln@glassworks$/);

    fireEvent.click(screen.getByRole('button', { name: 'Download adbkey.pub' }));
    fireEvent.click(screen.getByRole('button', { name: 'Download adbkey' }));
    expect(downloads.map((d) => d.name)).toEqual(['adbkey.pub', 'adbkey']);

    expect(await blobText(downloads[0]!.blob)).toBe(`${copied[0]}\n`);
    const pem = await blobText(downloads[1]!.blob);
    const label = 'PRIVATE KEY';
    expect(pem.startsWith(`-----BEGIN ${label}-----\n`)).toBe(true);
    expect(pem.endsWith(`\n-----END ${label}-----\n`)).toBe(true);
    expect(pemToPkcs8(pem)).toEqual(pkcs8);
  });

  it('immediately shows copy and download actions when a browser key already exists', async () => {
    const storage = new MemoryKeyStorage();
    const existing = await loadOrCreateAdbKey(storage);
    const downloads: { name: string; blob: Blob }[] = [];

    render(
      <AdbKeyControl
        storage={storage}
        download={(name, blob) => downloads.push({ name, blob })}
      />,
    );

    fireEvent.click(screen.getByRole('button', { name: 'ADB key' }));
    await screen.findByText(existing.publicKey);
    expect(document.body.textContent).not.toContain('BEGIN PRIVATE KEY');

    fireEvent.click(screen.getByRole('button', { name: 'Download adbkey' }));
    expect(downloads).toHaveLength(1);
    expect(downloads[0]!.name).toBe('adbkey');
    expect(pemToPkcs8(await blobText(downloads[0]!.blob))).toEqual(await storage.load());
  });
});
