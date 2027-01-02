// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest';
import { backupFile, type BackupMeta } from '@glassworks/kiln-core';
import { reportDemoBoot } from '../src/wizard/demo';
import { evidence, inspectEvidence, originalRef, sha256, type BootEvidence } from '../src/report/bootEvidence';
import {
  HandoffError,
  newTicket,
  previewFacts,
  publicPreview,
  remember,
  reportFieldProblems,
  foundText,
  roomLeft,
  roomFor,
  sendOriginal,
  submit,
  tickets,
  type FollowUp,
  type ReportFacts,
} from '../src/report/handoff';
import { installFakeIdb } from '../../../packages/kiln-core/test/fakeIdb';
import { BackupStore } from '@glassworks/kiln-core';
import { reopenOriginal } from '../src/report/bootEvidence';
import type { InstallStop } from '@glassworks/kiln-core';
import { INSTALLERS } from '@glassworks/frames/catalog';
import type { CopyKind } from '../../../../gather/worker/public/kiln-report.mjs';
import type { Diagnosis, StartupScreen } from '../src/wizard/diagnosis';
import { frame } from './s1-frame';

afterEach(() => {
  localStorage.clear();
  vi.unstubAllGlobals();
});

const ask = (kind: FollowUp['kind']): FollowUp => ({ id: crypto.randomUUID(), kind, at: 0 });
const source = (kind: BootEvidence['kind'], boot: Uint8Array = reportDemoBoot()): BootEvidence => ({
  kind,
  read: async () => boot,
});
const facts: ReportFacts = { frame: frame.id, check: 'bootTail', during: 'bootInspect', copy: 'temporary' };
function fakeOrigin() {
  vi.stubGlobal('location', { origin: 'https://kiln.glassworks.dev' });
}
async function fixture() {
  const file = await backupFile('boot', reportDemoBoot());
  const meta: BackupMeta = {
    id: 'test-original',
    created: new Date(0).toISOString(),
    bootWasPatched: false,
    files: [{ part: 'boot', size: file.data.length, sha256: file.sha256 }],
  };
  return { file, meta };
}

describe('private transfer evidence', () => {
  it('only allows questions on a temporary copy, never the digest, a match oracle or an upload', async () => {
    const s = source('temporary');
    expect((await inspectEvidence(s, ask('blocks')))?.value).toBe('present');
    expect((await inspectEvidence(s, ask('logo')))?.value).toBe('absent');
    for (const kind of ['boot', 'checksum', 'compare'] as const)
      expect(await inspectEvidence(s, ask(kind))).toBeUndefined();
    const bad = source('temporary', new Uint8Array(20));
    expect((await inspectEvidence(bad, ask('blocks')))?.value).toBe('unknown');
    expect((await inspectEvidence(bad, ask('logo')))?.value).toBe('unknown');
  });

  it('does not guess at a malformed or missing block', async () => {
    const boot = reportDemoBoot();
    boot[6144] = 0;
    expect((await inspectEvidence(source('temporary', boot), ask('blocks')))?.value).toBe('absent');
    new DataView(boot.buffer).setUint32(24, boot.length, true);
    expect((await inspectEvidence(source('temporary', boot), ask('blocks')))?.value).toBe('unknown');
    const original = source('verified');
    const reference = await sha256(reportDemoBoot());
    expect(await inspectEvidence(original, { ...ask('compare'), reference })).toEqual({ value: 'same' });
    expect(await inspectEvidence(original, ask('checksum'))).toEqual({ value: reference });
  });

  it('disallows checkpoints, already patched images and duplicate boot entries', async () => {
    const { meta } = await fixture();
    expect(originalRef(frame.id, { ...meta, checkpoint: true })).toBeUndefined();
    expect(originalRef(frame.id, { ...meta, bootWasPatched: true })).toBeUndefined();
    expect(originalRef(frame.id, { ...meta, files: [...meta.files, ...meta.files] })).toBeUndefined();
    expect(originalRef(frame.id, { ...meta, files: [] })).toBeUndefined();
  });

  it('a bookmark only reopens the exact original for that failure, even after a later install', async () => {
    const { restore } = installFakeIdb();
    try {
      const { file, meta } = await fixture();
      const store = new BackupStore(frame.recipe.backup.db);
      const ref = originalRef(frame.id, meta)!;
      const link = reopenOriginal(ref);
      expect(await link.read().catch(() => undefined)).toBeUndefined();
      await store.save(meta, [file]);
      const later = reportDemoBoot();
      later[123] = 9;
      const other = await backupFile('boot', later);
      await store.save(
        {
          ...meta,
          id: 'test-later',
          created: new Date(1000).toISOString(),
          files: [{ part: 'boot', size: later.length, sha256: other.sha256 }],
        },
        [other],
      );
      expect((await inspectEvidence(link, ask('checksum')))?.value).toBe(file.sha256);
      const changed = reopenOriginal({ ...ref, sha256: other.sha256 });
      expect(await changed.read().catch(() => undefined)).toBeUndefined();
    } finally {
      restore();
    }
  });

  it('stops if the attempt changes during a read or a file changes after preview', async () => {
    const { file, meta } = await fixture();
    let current = true;
    const stale = evidence(
      'verified',
      originalRef(frame.id, meta)!,
      async () => {
        current = false;
        return file;
      },
      () => current,
    );
    expect(await inspectEvidence(stale, ask('boot'))).toBeUndefined();
    const send = vi.fn();
    vi.stubGlobal('fetch', send);
    const ticket = await newTicket(facts);
    const original = source('verified', file.data);
    const preview = await inspectEvidence(original, ask('boot'));
    file.data[310] = file.data[310]! ^ 1;
    await expect(
      sendOriginal(ticket, original, crypto.randomUUID(), preview!.value, new AbortController().signal, () => {}),
    ).rejects.toMatchObject({ status: 422 });
    expect(send).not.toHaveBeenCalled();
  });

  it('only submits screened fields and confirms an ambiguous delivery using the same browser credential', async () => {
    fakeOrigin();
    const preview = previewFacts(
      frame.id,
      { ...facts, asset: 'private path' },
      undefined,
      source('temporary'),
      'token=example',
    );
    expect(preview?.facts).toEqual({ ...facts, note: 'token=[redacted]' });
    const ticket = await newTicket(facts);
    const receipt = {
      ...preview,
      note: preview?.facts.note,
      id: ticket.id,
      frame: frame.id,
      items: [],
      expires: ticket.expires,
      created: ticket.expires - 86400000,
    };
    const send = vi.fn().mockRejectedValueOnce(Error('lost response')).mockResolvedValueOnce(Response.json(receipt));
    vi.stubGlobal('fetch', send);
    expect(await submit(ticket, new AbortController().signal, preview!.facts)).toMatchObject({ id: ticket.id });
    expect(send.mock.calls.map((call) => call[1].method)).toEqual(['POST', 'GET']);
    for (const [url, options] of send.mock.calls) {
      expect(url).toBe('https://gather.glassworks.dev/kiln-reports/mine');
      expect(options).toMatchObject({ credentials: 'omit', referrerPolicy: 'no-referrer', redirect: 'error' });
      expect(options.headers.get('authorization')).toBe('bearer ' + ticket.key);
      expect(options.body ?? '').not.toMatch(/private path|token=example|boot\.img|sha256/);
    }
    remember(ticket);
    expect(tickets()).toHaveLength(1);
    remember({ ...ticket, expires: 0 });
    expect(tickets()).toHaveLength(0);
  });

  it('what Kiln found is never cut for the person\'s own words, and says so when it is too long by itself', () => {
    const make = (found: string, own = '') => previewFacts(frame.id, facts, undefined, source('temporary'), own, '', '', undefined, { found })!;
    expect(make('Chip PX30.').facts.note).toBe('Chip PX30.');
    expect(make('Chip PX30.', ' It was on the wall. ').facts.note).toBe('It was on the wall.\n\nWhat Kiln found:\nChip PX30.');
    const found = `Chip PX30. ${'x '.repeat(1500)}end`;
    const both = make(found, 'y'.repeat(4000));
    expect(both.facts.note).toHaveLength(4000);
    expect(both.facts.note!.endsWith(`\n${found}`)).toBe(true);
    expect(both.own.length).toBe(roomFor(found));
    expect(both.own).toMatch(/y\n\(cut\)$/);
    expect(roomFor()).toBe(4000);
    // a part that is longer than a report: cut where everybody can see it, with room left for the person
    const long = make('x '.repeat(4000), 'z'.repeat(4000));
    expect(long.found).toMatch(/ \(cut\)$/);
    expect(long.own).toHaveLength(300);
    expect(long.facts.note).toHaveLength(4000);
    // what the privacy pass makes longer is cut where they see it too, and never in the middle of what it put there or of a character
    for (const own of ['host 1.2.3.4 '.repeat(284), `${'y'.repeat(3690)} 1.2.3.4`, `${'y'.repeat(3640)}\nserialno=1${'\nserialno=2'.repeat(20)}`, '🙂'.repeat(1850)]) {
      const made = make('Chip PX30.', own);
      expect(made, own.slice(0, 20)).toBeDefined();
      expect(made.facts.note!.length).toBeLessThanOrEqual(4000);
      expect(made.facts.note!.endsWith('\nChip PX30.')).toBe(true);
      if (made.own !== own.trim().replaceAll('1.2.3.4', '[address]')) expect(made.own).toMatch(/\n\(cut\)$/);
    }
    expect(roomLeft('host 1.2.3.4', 'Chip PX30.')).toBe(roomFor('Chip PX30.') - 'host [address]'.length);
    // and the same privacy pass as everything else
    expect(foundText('host 192.0.2.7')).toBe('host [address]');
  });

  it('neither the person\'s words nor what Kiln found gets into the public issue', () => {
    for (const d of [{ check: 'layout' }, { check: 'bootTail', during: 'bootPrepare' }, { check: 'problem' }] as Diagnosis[]) {
      const made = previewFacts(frame.id, d, undefined, undefined, 'The blue kettle', 'robin@example.com', '', { reason: 'layout', step: 'read' }, { found: 'Chip PX30. Partitions' })!;
      expect(made.facts.note).toContain('Chip PX30. Partitions');
      const open = publicPreview(made.facts, 'K-7F3R9Q');
      expect(open, d.check).toBeDefined();
      expect(JSON.stringify(open)).not.toMatch(/PX30|Partitions|kettle|What Kiln found|robin/);
    }
  });

  it('agrees with Gather on ordinary writing characters and propagates refused field errors', async () => {
    fakeOrigin();
    // Joined emoji (ZWJ), tab, ZWNJ, and weak direction marks (LRM/RLM/ALM) are accepted; tabs in contact become spaces.
    const okPreview = previewFacts(
      frame.id,
      facts,
      undefined,
      source('temporary'),
      'Tried 🤷‍♂️ and 👩‍💻\tمی‌خواهم\u200e\u200f\u061c',
      'owner\t👩‍💻\u200c\u200e',
    );
    expect(okPreview?.facts.note).toBe('Tried 🤷‍♂️ and 👩‍💻\tمی‌خواهم\u200e\u200f\u061c');
    expect(okPreview?.facts.contact).toBe('owner 👩‍💻\u200c\u200e');
    expect(reportFieldProblems('Tried 🤷‍♂️\tline', 'owner\tname')).toEqual({});

    // Bidi overrides/isolates and other control/format chars are refused and attributed to the exact field.
    expect(reportFieldProblems('bad\u202enote', 'good contact')).toEqual({ note: true });
    expect(reportFieldProblems('good note', 'bad\u2066contact')).toEqual({ contact: true });
    expect(previewFacts(frame.id, facts, undefined, source('temporary'), 'bad\u202enote')).toBeUndefined();
    expect(previewFacts(frame.id, facts, undefined, source('temporary'), '', 'bad\u001bcontact')).toBeUndefined();

    // Allowed marks or tabs that hide something redact() would catch are refused in both preview and field checks.
    for (const masked of [
      '192.\u200d0.2.10',
      '192.\u200c0.2.10',
      '192.\u200e0.2.10',
      '192.\u200f0.2.10',
      '192.\u061c0.2.10',
      '192.\t0.2.10',
      'aa\u200d:bb:cc:dd:ee:ff',
      'eyJ\u200dabcdef1234.abcdef1234.sig',
      'tok\u200den=fictional',
    ]) {
      expect(reportFieldProblems(masked, ''), masked).toEqual({ note: true });
      expect(reportFieldProblems('', masked), masked).toEqual({ contact: true });
      expect(previewFacts(frame.id, facts, undefined, source('temporary'), masked), masked).toBeUndefined();
      expect(previewFacts(frame.id, facts, undefined, source('temporary'), '', masked), masked).toBeUndefined();
    }

    // Real emoji and Persian text next to a normal address still redact the address and stay accepted.
    const mixed = 'Stuck 🤷‍♂️ می‌خواهم 192.0.2.10';
    expect(reportFieldProblems(mixed, '')).toEqual({});
    expect(previewFacts(frame.id, facts, undefined, source('temporary'), mixed)?.facts.note).toBe(
      'Stuck 🤷‍♂️ می‌خواهم [address]',
    );

    // Server 400 with { field } is surfaced on HandoffError.field.
    const ticket = await newTicket(facts);
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce(new Response(JSON.stringify({ field: 'note' }), { status: 400 })),
    );
    await expect(submit(ticket, new AbortController().signal, facts)).rejects.toMatchObject({
      status: 400,
      field: 'note',
    } satisfies Partial<HandoffError>);
  });
});

// Gather refuses a report with a value it doesn't know, and Kiln then doesn't offer to send it. So everything Kiln can
// say has to be on Gather's list: a new value in one of these types doesn't compile until it is here, and fails until
// it is there.
describe('Gather takes everything Kiln can put into a report', () => {
  const keys = <K extends string>(all: Record<K, true>) => Object.keys(all) as K[];
  const LOADERS = keys<NonNullable<InstallStop['loader']>>({ restored: true, kept: true, unconfirmed: true });
  const DURING = keys<InstallStop['check']>({
    layout: true, backupRead: true, bootMismatch: true, bootInspect: true, backupSave: true, backupVerify: true,
    bootPrepare: true, appDownload: true, writePlan: true, flash: true, verify: true, restart: true,
  });
  const CHECKS = keys<Diagnosis['check']>({
    layout: true, backupRead: true, bootMismatch: true, bootInspect: true, backupSave: true, backupVerify: true,
    bootPrepare: true, appDownload: true, writePlan: true, flash: true, verify: true, restart: true,
    bootTail: true, resourceTail: true, missingLogo: true, missingKernelLogo: true,
    assetDownload: true, assetMismatch: true, noRelease: true, startup: true,
    connectStopped: true, installStopped: true, undoStopped: true, setupStopped: true,
  });
  const COPIES = keys<CopyKind>({ none: true, temporary: true, verified: true });
  const SCREENS = keys<StartupScreen>({ home: true, starting: true, logo: true, blank: true });
  const offered = (d: Diagnosis, copy: CopyKind = 'none', screen?: StartupScreen, id = frame.id) =>
    previewFacts(id, d, screen, copy === 'none' ? undefined : source(copy)) !== undefined;

  it('every check, with every step it can be in, whatever became of the loader and the copy', () => {
    const refused: string[] = [];
    for (const check of CHECKS) for (const during of [undefined, ...DURING]) for (const loader of [undefined, ...LOADERS]) for (const copy of COPIES) {
      if (!offered({ check, during, loader }, copy)) refused.push([check, during, loader, copy].join(' '));
    }
    expect(refused).toEqual([]);
  });

  it('every boot header it reads, every startup answer and every failed download, for every frame', () => {
    const refused: string[] = [];
    for (const check of ['bootTail', 'resourceTail'] as const) for (const version of [0, 1, 2]) for (const pageSize of [2048, 4096, 8192, 16384]) for (const region of ['afterBlocks', 'beforeFooter'] as const) {
      if (!offered({ check, during: 'bootInspect', header: { version, pageSize, region } })) refused.push([check, version, pageSize, region].join(' '));
    }
    for (const screen of SCREENS) if (!offered({ check: 'startup' }, 'none', screen)) refused.push(screen);
    for (const id of Object.keys(INSTALLERS)) for (const status of [undefined, 404, 503]) {
      if (!offered({ check: 'assetDownload', asset: 'manifest.json', status }, 'none', undefined, id)) refused.push(id);
    }
    expect(refused).toEqual([]);
  });
});
