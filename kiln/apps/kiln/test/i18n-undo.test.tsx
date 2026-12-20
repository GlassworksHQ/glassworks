// @vitest-environment jsdom
// Undo's backup row in German: the session makes "{id} · N files" as a made text, and the screen shows it in the page's
// language, the count in the plural the language needs and the backup's id as it is.
import { cleanup, render, screen } from '@testing-library/react';
import { readFileSync } from 'node:fs';
import { afterEach, beforeAll, describe, expect, it } from 'vitest';
import { s1Plus } from '@glassworks/aqara-s1-plus-installer';
import { backupFile, type BackupMeta } from '@glassworks/kiln-core';
import { frame as s1PlusUi } from './s1-frame';
import { I18nProvider } from '../src/i18n/I18n';
import { Session } from '../src/wizard/session';
import { initial } from '../src/wizard/state';
import { Undo } from '../src/wizard/screens';

beforeAll(() => {
  window.matchMedia = ((q: string) => ({ matches: q.includes('reduce'), media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
});
afterEach(() => cleanup());

const read = (ns: string): Record<string, string> => JSON.parse(readFileSync(`${process.cwd()}/src/i18n/catalogs/${ns}/de.json`, 'utf8'));
const german = { lang: 'de', catalogs: { setup: read('setup'), kiln: read('kiln') } };

async function undoWith(parts: readonly string[]) {
  const files = await Promise.all(parts.map((p, i) => backupFile(p, new Uint8Array(4096).fill(i + 1))));
  const meta: BackupMeta = { id: 's1-backup-20261112-090000', created: '2026-11-12T09:00:00Z', bootWasPatched: false,
    files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })) };
  const session = new Session({
    recipe: s1Plus, frame: s1PlusUi, requestFel: () => new Promise(() => {}),
    asset: async () => new Uint8Array(0), hasAsset: async () => false,
    backups: { save: async () => {}, original: async () => meta, files: async () => files },
    loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
    devices: { knownFastboot: async () => undefined, requestFastboot: () => new Promise(() => {}), knownAdb: async () => undefined, requestAdb: () => new Promise(() => {}) },
    download: () => {},
  }, initial('undo'));
  await session.openUndo();
  render(<I18nProvider loaders={{}} initial={german}><Undo s={session.store.state} session={session} frame={s1PlusUi} /></I18nProvider>);
  return session;
}

describe("Undo's backup row in German", () => {
  it('counts the backup\'s files in German and keeps its id', async () => {
    const s = await undoWith(s1Plus.backup.parts);
    expect(s.store.state.undo.inBrowser).toBe(`s1-backup-20261112-090000 · ${s1Plus.backup.parts.length} files`);
    expect(screen.getByText(`s1-backup-20261112-090000 · ${s1Plus.backup.parts.length} Dateien`)).toBeTruthy();
    s.close();
  });

  it('says one file in the singular', async () => {
    const s = await undoWith([s1Plus.backup.parts[0]!]);
    expect(s.store.state.undo.inBrowser).toBe('s1-backup-20261112-090000 · 1 file');
    expect(screen.getByText('s1-backup-20261112-090000 · 1 Datei')).toBeTruthy();
    s.close();
  });
});
