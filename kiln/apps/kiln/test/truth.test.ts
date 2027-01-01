// Table-driven truth tests across every wizard frame kind: FEL, XL (loader without checkpoint),
// RockUSB with checkpoint (X1i), X2i, NSPanel 120, VTH5341G-W (MaskROM), Mirror 1.1 (UART), and USB/image frame (no flash frame).
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { translator, type Catalog } from '@glassworks/i18n';
import { BackupRefused, PendingReset, StorageNotErased, WipeFailed, WipeRefused, WritesRefused } from '@glassworks/kiln-core';
import { kilnFrame as dahuaFrame } from '@glassworks/dahua-vth5341g-installer/kiln';
import { kilnFrame as mirror11Frame } from '@glassworks/lululemon-mirror-1.1-installer/kiln';
import { GLASS_PANES_IMAGE, GLASSWORKS_IMAGE, GLASSWORKS_IN_PLACE } from '@glassworks/lululemon-mirror-installer';
import { kilnFrame as x1iFrame } from '@glassworks/shelly-wall-display-x1i-installer/kiln';
import { kilnFrame as x2iFrame } from '@glassworks/shelly-wall-display-x2i-installer/kiln';
import { kilnFrame as xlFrame } from '@glassworks/shelly-wall-display-xl-installer/kiln';
import { kilnFrame as ns120Frame } from '@glassworks/sonoff-nspanel-pro-120-installer/kiln';
import deCat from '../src/i18n/catalogs/kiln/de.json';
import enCat from '../src/i18n/catalogs/kiln/en.json';
import esCat from '../src/i18n/catalogs/kiln/es.json';
import frCat from '../src/i18n/catalogs/kiln/fr.json';
import itCat from '../src/i18n/catalogs/kiln/it.json';
import nlCat from '../src/i18n/catalogs/kiln/nl.json';
import plCat from '../src/i18n/catalogs/kiln/pl.json';
import ptBrCat from '../src/i18n/catalogs/kiln/pt-BR.json';
import svCat from '../src/i18n/catalogs/kiln/sv.json';
import { kilnText } from '../src/i18n/kiln';
import { ENGLISH, madeFrom, upperFirst } from '../src/i18n/made';
import { explain, type Written } from '../src/wizard/explain';
import { firingSteps, initial, milestones, reduce, type Action, type Changed, type Flow, type WizardState } from '../src/wizard/state';
import { appStageTruth, backupHint, backupTruth, canProveOriginal, choiceTruth, doneTitle, failureAdvice, firingSafetyNote, imageStageTruth, onDeviceStageTruth, undoTruth, usbStageTruth, type ClientOs, type TruthFrame } from '../src/wizard/truth';
import { frame as s1PlusFrame } from './s1-frame';

const run = (s: WizardState, ...as: Action[]) => as.reduce(reduce, s);
const t = ((key: Parameters<typeof kilnText>[0], args?: Parameters<typeof kilnText>[1]) => kilnText(key, args)) as Parameters<typeof firingSafetyNote>[2];
const tx = <T extends string | undefined>(s: T): T => s;

const xlNoCheckpointFrame: TruthFrame = {
  ...xlFrame,
  recipe: { ...xlFrame.recipe, fel: { ...xlFrame.recipe.fel, checkpoint: undefined } },
};

const FRAMES: { label: string; frame?: TruthFrame; writesLoader: boolean; checkpoint: boolean; uart: boolean; provesOriginal: boolean }[] = [
  { label: 'FEL (S1 Plus)', frame: s1PlusFrame, writesLoader: false, checkpoint: false, uart: false, provesOriginal: true },
  { label: 'RockUSB checkpoint (XL)', frame: xlFrame, writesLoader: true, checkpoint: true, uart: false, provesOriginal: true },
  { label: 'RockUSB no-checkpoint (synthetic)', frame: xlNoCheckpointFrame, writesLoader: true, checkpoint: false, uart: false, provesOriginal: true },
  { label: 'RockUSB checkpoint (X1i)', frame: x1iFrame, writesLoader: true, checkpoint: true, uart: false, provesOriginal: true },
  { label: 'RockUSB multi-method (X2i)', frame: x2iFrame, writesLoader: true, checkpoint: true, uart: false, provesOriginal: true },
  { label: 'RockUSB bridge (NSPanel 120)', frame: ns120Frame, writesLoader: true, checkpoint: true, uart: false, provesOriginal: true },
  { label: 'RockUSB through MaskROM (VTH5341G-W)', frame: dahuaFrame, writesLoader: false, checkpoint: false, uart: false, provesOriginal: true },
  { label: 'UART (Mirror 1.1)', frame: mirror11Frame, writesLoader: false, checkpoint: false, uart: true, provesOriginal: false },
  { label: 'USB / no flash frame (Mirror)', frame: undefined, writesLoader: false, checkpoint: false, uart: false, provesOriginal: true },
];

describe('truth.ts: backup status and safety line across every frame kind', () => {
  it.each(FRAMES)('$label: never claims backup saved or "before writing anything" untruthfully', ({ frame, writesLoader, checkpoint, provesOriginal }) => {
    expect(canProveOriginal(frame)).toBe(provesOriginal);
    if (!frame) return;

    // At 2% loader phase
    const atLoader = run(
      initial(),
      { type: 'start', flow: 'install', now: 0 },
      { type: 'progress', p: { overall: 0.02, phase: writesLoader ? 'flash' : 'boot', phasePct: 0.5, title: 'Loader', sub: '' } },
    );
    const loaderTruth = backupTruth(atLoader, frame);
    expect(loaderTruth.status).toBe(writesLoader && checkpoint ? 'loader-only' : 'none');
    expect(loaderTruth.hasFullBackup).toBe(false);
    const loaderNote = firingSafetyNote(atLoader, frame, t);
    expect(loaderNote.text).not.toContain('Your backup is saved');
    if (writesLoader) {
      expect(loaderNote.text).not.toContain('before writing anything');
      if (!checkpoint) expect(loaderNote.text).not.toContain('loader');
    }

    // At 7% backup phase (temporary loader already written on RockUSB frames, first backup partition reading)
    const atSeven = run(
      atLoader,
      { type: 'progress', p: { overall: 0.07, phase: 'backup', phasePct: 0.1, title: 'Backing up', sub: '' } },
    );
    const sevenTruth = backupTruth(atSeven, frame);
    expect(sevenTruth.status).toBe('in-progress');
    expect(sevenTruth.hasFullBackup).toBe(false);
    const sevenNote = firingSafetyNote(atSeven, frame, t);
    expect(sevenNote.text).not.toContain('Your backup is saved');
    if (writesLoader) {
      expect(sevenNote.text).not.toContain('before writing anything');
      if (checkpoint) expect(sevenNote.text).toContain('saved and checked a copy of your startup software');
      else expect(sevenNote.text).toContain('temporary installer is running');
    }
    // milestones() at 7% must say Saving (not past-tense Saved)
    const ms = milestones(atSeven, frame.short, writesLoader);
    expect(ms.at(-1)).toEqual({ text: 'Saving and checking your backup', done: false });

    // Checkpoint metadata alone is never 'saved'
    const withCp = reduce(atLoader, {
      type: 'backup',
      backup: { id: 'cp-1', created: '', checkpoint: true, bootWasPatched: false, files: [{ part: 'uboot', size: 1024, sha256: 'a' }] },
    });
    expect(backupTruth(withCp, frame).status).toBe('loader-only');
    expect(backupTruth(withCp, frame).hasFullBackup).toBe(false);

    // Confirmed full unpatched backup flips status to 'saved' and milestones to done
    const withFull = reduce(atSeven, {
      type: 'backup',
      backup: { id: 'full-1', created: '', bootWasPatched: false, files: [{ part: 'boot', size: 1024, sha256: 'b' }] },
    });
    const fullTruth = backupTruth(withFull, frame);
    expect(fullTruth.status).toBe('saved');
    expect(fullTruth.hasFullBackup).toBe(true);
    expect(fullTruth.isProvedOriginal).toBe(provesOriginal);
    expect(firingSafetyNote(withFull, frame, t).text).toContain('Your backup is saved');
    expect(milestones(withFull, frame.short, writesLoader).at(-1)).toEqual({ text: 'Saved and checked your backup', done: true });
  });

  it('Mirror 1.1 backupHint never claims original software, while boot-restoring frames keep original wording', () => {
    const origBackup = { name: 'b.zip', info: '2 partitions · 64 MiB', hint: kilnText('done.backup.original') };
    const demoBackup = { name: 'b.zip', info: '2 partitions · 64 MiB', hint: kilnText('backup.demoHint') };
    expect(backupHint(origBackup, false, t, tx)).toBe('Your backup is saved. Keep a copy somewhere safe in case you want to go back.');
    expect(backupHint(demoBackup, false, t, tx)).toBe('Your backup is saved. Keep a copy somewhere safe in case you want to go back.');
    expect(backupHint(origBackup, false, t, tx)).not.toMatch(/original/i);
    expect(backupHint(origBackup, true, t, tx)).toContain('Your original software is backed up');
  });

  it('Undo undoVerifying is true only during verify phase without an open reconnect prompt', () => {
    const boot = run(initial('undo'), { type: 'start', flow: 'undo', now: 0 }, { type: 'progress', p: { overall: 0.03, phase: 'boot', phasePct: 0.5, title: 'Loader', sub: '' } });
    expect(backupTruth(boot, s1PlusFrame).undoVerifying).toBe(false);
    const flashing = reduce(boot, { type: 'progress', p: { overall: 0.4, phase: 'flash', phasePct: 0.5, title: 'Writing', sub: '' } });
    expect(backupTruth(flashing, s1PlusFrame).undoVerifying).toBe(false);
    const verifying = reduce(flashing, { type: 'progress', p: { overall: 0.7, phase: 'verify', phasePct: 0.5, title: 'Verifying', sub: '' } });
    expect(backupTruth(verifying, s1PlusFrame).undoVerifying).toBe(true);
    const asking = reduce(verifying, { type: 'ask', kind: 'fastboot' });
    expect(backupTruth(asking, s1PlusFrame).undoVerifying).toBe(false);
  });
});

describe('truth.ts: failureAdvice across loader writes, serial refusals, and macOS post-write refusals', () => {
  it.each(FRAMES)('$label: failure after loader write before full backup leads with Try again', ({ frame }) => {
    const s = run(
      initial(),
      { type: 'start', flow: 'install', now: 0 },
      { type: 'progress', p: { overall: 0.02, phase: 'flash', phasePct: 1, title: 'Loader', sub: '' } },
      { type: 'progress', p: { overall: 0.07, phase: 'backup', phasePct: 0.1, title: 'Backing up', sub: '' } },
      { type: 'fail', failure: explain(new Error('transfer error'), 2, 'maybe') },
    );
    const noUndo = failureAdvice(s, 'win', frame, t, tx, false);
    expect(noUndo.wroteBeforeBackup).toBe(true);
    expect(noUndo.primaryAction).toBe('retry');
    expect(noUndo.secondaryUndo).toBe(false);
    expect(noUndo.fix).toContain('Try again');
    expect(noUndo.fix).toContain('No full backup was saved yet');
    expect(noUndo.announceBody).toContain('Part of the new software may have been written to your panel.');
    expect(noUndo.announceBody).toContain('Try again');
    expect(noUndo.tips.some(([b]) => b.includes('No full backup from this try yet'))).toBe(true);
    expect(noUndo.tips.some(([, body]) => body.includes('restore your saved backup'))).toBe(false);

    // If user has an earlier backup (canUndo = true), Undo appears only as secondary ghost button
    const withEarlier = failureAdvice(s, 'win', frame, t, tx, true);
    expect(withEarlier.primaryAction).toBe('retry');
    expect(withEarlier.secondaryUndo).toBe(true);
  });

  it('Mirror 1.1 Windows SecurityError uses serial advice in fix and More help, with no contradicting WinUSB driver note', () => {
    const s = run(
      initial(),
      { type: 'fail', failure: explain(new DOMException('Access denied.', 'SecurityError'), 1, 'none') },
    );
    const adv = failureAdvice(s, 'win', mirror11Frame, t, tx);
    expect(adv.driver).toBeUndefined();
    expect(adv.fix).toContain('serial monitor');
    expect(adv.fix).not.toMatch(/WinUSB|Zadig/i);
    expect(adv.announceBody).toContain('serial monitor');
    expect(adv.announceBody).not.toMatch(/WinUSB|Zadig/i);
    expect(adv.tips.some(([title]) => title.includes('Serial port busy'))).toBe(true);
    expect(adv.tips.some(([, body]) => body.includes('do not install WinUSB'))).toBe(true);
  });

  it.each(FRAMES)('$label: macOS SecurityError after an earlier write keeps recovery instructions in fix and announcement', ({ frame }) => {
    const s = run(
      initial(),
      { type: 'backup', backup: { id: 'full-1', created: '', bootWasPatched: false, files: [{ part: 'boot', size: 1024, sha256: 'b' }] } },
      { type: 'start', flow: 'install', now: 0 },
      { type: 'changed', by: 'written' },
      { type: 'fail', failure: explain(new DOMException('Access denied.', 'SecurityError'), 1, 'none', false, 'written') },
    );
    const adv = failureAdvice(s, 'mac', frame, t, tx, true);
    expect(adv.driver).toBeUndefined();
    expect(adv.primaryAction).toBe('undo');
    expect(adv.fix).toContain('recovery mode');
    expect(adv.fix).toContain('Undo');
    expect(adv.announceBody).toContain('earlier try did');
    expect(adv.announceBody).toContain('Undo');
  });

  it.each(['SecurityError', 'NotFoundError'])('%s after a try that wrote only the loader never points to a backup that was not made', (name) => {
    const failure = explain(new DOMException('Refused.', name), 1, 'none', false, 'written');
    const checkpoint = { id: 'cp-1', created: '', checkpoint: true, bootWasPatched: false, files: [{ part: 'uboot', size: 1024, sha256: 'a' }] };
    for (const before of [[], [{ type: 'backup', backup: checkpoint } as Action]]) {
      const s = run(initial(), ...before, { type: 'start', flow: 'install', now: 0 }, { type: 'changed', by: 'written' }, { type: 'fail', failure });
      const adv = failureAdvice(s, 'mac', xlFrame, t, tx, true);
      expect(adv.primaryAction).toBe('retry');
      expect(adv.secondaryUndo).toBe(true);
      expect(adv.fix).toContain('No full backup was saved yet. Use Undo only if you have a backup from an earlier install.');
      expect(adv.announceBody).toContain('earlier try did');
      expect(adv.announceBody).not.toContain('saved backup');
      expect(adv.tips.some(([, body]) => body.includes('saved backup'))).toBe(false);
    }
  });

  it('a frame without a loader write had its full backup before any write, so Undo leads even when this tab has lost it', () => {
    const s = run(initial(), { type: 'start', flow: 'install', now: 0 }, { type: 'changed', by: 'written' },
      { type: 'fail', failure: explain(new DOMException('Refused.', 'SecurityError'), 1, 'none', false, 'written') });
    expect(failureAdvice(s, 'mac', s1PlusFrame, t, tx, true).primaryAction).toBe('undo');
  });

  it('non-serial Windows SecurityError without earlier write keeps the driver note below and standard fix', () => {
    const s = run(
      initial(),
      { type: 'fail', failure: explain(new DOMException('Access denied.', 'SecurityError'), 1, 'none') },
    );
    const adv = failureAdvice(s, 'win', xlFrame, t, tx);
    expect(adv.driver).toBe(xlFrame.drivers.winHelp);
    expect(adv.fix).toContain('one-time USB setup below');
  });

  it('Mirror 1.1 serial port refused on Undo (step 2) uses serial advice with no WinUSB anywhere', () => {
    const s = run(
      initial('undo'),
      { type: 'fail', failure: explain(new DOMException('Access denied.', 'SecurityError'), 2, 'none', false, undefined, 2) },
    );
    const adv = failureAdvice(s, 'win', mirror11Frame, t, tx);
    expect(adv.driver).toBeUndefined();
    expect(adv.fix).toContain('serial monitor');
    expect(adv.fix).not.toMatch(/WinUSB|Zadig/i);
    expect(adv.announceBody).not.toMatch(/WinUSB|Zadig/i);
    expect(adv.tips.some(([title]) => title.includes('Serial port busy'))).toBe(true);
  });

  it('BackupRefused after loader write on Undo always offers Choose another backup first and Restore by hand second; on install advises Try again', () => {
    const undoUnlocked = run(
      initial('undo'),
      { type: 'start', flow: 'undo', now: 0 },
      { type: 'fail', failure: explain(new BackupRefused('missing boot'), 3, 'maybe', false, undefined, 2) },
    );
    const advUnlocked = failureAdvice(undoUnlocked, 'win', xlFrame, t, tx, true);
    expect(advUnlocked.primaryAction).toBe('choose-backup');
    expect(advUnlocked.secondaryByHand).toBe(true);
    expect(advUnlocked.secondaryRetry).toBe(false);
    expect(advUnlocked.fix).toContain('current firmware');
    expect(advUnlocked.fix).not.toContain('use Undo with your saved backup');

    const undoAppsBack = run(
      initial('undo'),
      { type: 'undo', patch: { appsBack: true, ready: true } },
      { type: 'start', flow: 'undo', now: 0 },
      { type: 'fail', failure: explain(new BackupRefused('missing boot'), 3, 'maybe', false, undefined, 2) },
    );
    const advAppsBack = failureAdvice(undoAppsBack, 'win', xlFrame, t, tx, true);
    expect(advAppsBack.primaryAction).toBe('choose-backup');
    expect(advAppsBack.secondaryByHand).toBe(true);
    expect(advAppsBack.secondaryRetry).toBe(false);
    expect(advAppsBack.secondaryUndo).toBe(false);
    expect(advAppsBack.fix).toContain('restore your panel by hand');

    const installCheckpoint = run(
      initial('install'),
      { type: 'start', flow: 'install', now: 0 },
      { type: 'fail', failure: explain(new BackupRefused('bad checkpoint'), 2, 'none') },
    );
    const advInstall = failureAdvice(installCheckpoint, 'win', x1iFrame, t, tx, true);
    expect(advInstall.primaryAction).toBe('retry');
    expect(advInstall.fix).toContain('try again');
    expect(advInstall.fix).not.toContain('current firmware');
  });

  it('a loader copy that fails its check is never blamed on the backup to restore, on Undo either, even with the apps given back', () => {
    const storageFix = "Your browser couldn't store it. Make sure this isn't a private window, and free up some space on this computer. Then put your panel back in recovery mode and try again.";
    const storageReasons = new Set([
      'Cannot verify browser storage. Nothing was written.',
      'Could not save the loader in browser storage. Nothing was written.',
      'The saved loader does not match the panel. Nothing was written.',
    ]);
    for (const reason of LOADER_COPY_REASONS) {
      for (const appsBack of [false, true]) {
        const s = run(
          initial('undo'),
          { type: 'undo', patch: { appsBack, ready: true } },
          { type: 'start', flow: 'undo', now: 0 },
          { type: 'fail', failure: explain(new BackupRefused(reason), 3, 'none', false, undefined, 2) },
        );
        const adv = failureAdvice(s, 'win', xlFrame, t, tx, true);
        expect(adv.title).toBe('Kiln couldn’t save a copy of your panel’s startup software');
        expect(adv.primaryAction).toBe('retry');
        expect(adv.secondaryByHand).toBe(false);
        const expectedFix = storageReasons.has(reason)
          ? storageFix
          : 'Put your panel back in recovery mode and try again.';
        expect(adv.fix).toBe(expectedFix);
        expect(adv.announceBody).toContain(expectedFix);
      }
    }
    // The engine says it in words only: every refusal it raises before the loader's write ends the same way, no other one does.
    const engine = readFileSync(fileURLToPath(new URL('../../../packages/kiln-core/src/flow.ts', import.meta.url)), 'utf8');
    const [before = '', after = ''] = engine.split('await this.recipe.fel.boot(');
    const said = (src: string) => [...src.matchAll(/new BackupRefused\((['"`])(.*?)\1[,)]/g)].map((m) => m[2] ?? '');
    expect(said(before)).toEqual(LOADER_COPY_REASONS.slice(0, 4));
    expect(said(after).length).toBeGreaterThan(2);
    for (const reason of said(after)) expect(LOADER_COPY_REASONS).not.toContain(reason);
    // The frames' own refusals: only a checkpoint's is about the copy, the others are about the backup somebody chose.
    const frames = fileURLToPath(new URL('../../../../frames', import.meta.url));
    const sentences = readdirSync(frames).flatMap((id) => {
      const recipe = join(frames, id, 'installer', 'src', 'recipe.ts');
      return existsSync(recipe) ? said(readFileSync(recipe, 'utf8')).filter((x) => x.endsWith('Nothing was written.')) : [];
    });
    const mirror11 = ['this backup is from a Mirror with other firmware. Nothing was written.', 'this backup\'s ${part} is ${have} bytes, not ${want}. Nothing was written.'];
    expect([...new Set(sentences)].sort()).toEqual([LOADER_COPY_REASONS[4], CHOSEN_LOADER_REFUSED, ...mirror11].sort());
  });

  it('a chosen backup whose loader the panel does not hold is refused as that backup, never retried, and offers Choose another backup first', () => {
    for (const appsBack of [false, true]) {
      const s = run(
        initial('undo'),
        { type: 'undo', patch: { appsBack, ready: true } },
        { type: 'start', flow: 'undo', now: 0 },
        { type: 'fail', failure: explain(new BackupRefused(CHOSEN_LOADER_REFUSED), 3, 'none', false, undefined, 2) },
      );
      const adv = failureAdvice(s, 'win', xlFrame, t, tx, true);
      expect(adv.title).toBe("This backup can't undo the install");
      expect(adv.primaryAction).toBe('choose-backup');
      expect(adv.secondaryByHand).toBe(true);
      expect(adv.secondaryRetry).toBe(false);
    }
  });

  it('a backup taken after an earlier install never counts as the way back', () => {
    const patched = { id: 'b-2', created: '', bootWasPatched: true, files: [{ part: 'boot', size: 1, sha256: 'b' }] };
    const base = initial('install');
    const failure = explain(new Error('transfer error'), 2, 'verified');
    // reinstalled earlier; this time only the loader was written
    const earlier = failureAdvice({ ...base, backup: patched, failure }, 'win', xlFrame, t, tx, true);
    expect(earlier.primaryAction).toBe('retry');
    expect(earlier.secondaryUndo).toBe(true);
    expect(earlier.fix).toContain('No full backup was saved yet');
    // reinstalled now: the copy exists, but it isn't one Undo takes
    const now = failureAdvice({ ...base, backup: patched, backupSavedThisRun: true, failure }, 'win', s1PlusFrame, t, tx, true);
    expect(now.primaryAction).toBe('retry');
    expect(now.secondaryUndo).toBe(true);
    expect(now.fix).toContain('can’t undo the install');
    expect(now.fix).not.toContain('No full backup was saved');
    expect(now.tips.map(([title]) => title)).toContain('This backup can’t be used to restore.');
  });

  it('WipeRefused leads back to choosing Undo depth instead of looping Try again; WipeFailed keeps its own instructions', () => {
    const wipeRef = run(
      initial('undo'),
      { type: 'undo', patch: { depth: 'factory', tried: true, skipped: true } },
      { type: 'start', flow: 'undo', now: 0 },
      { type: 'fail', failure: explain(new WipeRefused('boot-recovery'), 3, 'none', false, undefined, 2) },
    );
    const advRef = failureAdvice(wipeRef, 'win', s1PlusFrame, t, tx, true);
    expect(advRef.primaryAction).toBe('choose-undo');
    expect(advRef.secondaryRetry).toBe(false);
    expect(advRef.fix).toContain('Keep your settings');

    const wipeFail = run(
      initial('undo'),
      { type: 'undo', patch: { depth: 'factory', ready: true } },
      { type: 'start', flow: 'undo', now: 0 },
      { type: 'fail', failure: explain(new WipeFailed('transfer error'), 3, 'verified', false, undefined, 2) },
    );
    const advFail = failureAdvice(wipeFail, 'win', s1PlusFrame, t, tx, true);
    expect(advFail.fix).toContain('same option to finish');
  });

  it('firingSteps uses neutral backup row text when proveOriginal is false (Mirror 1.1)', () => {
    const s = run(initial(), { type: 'start', flow: 'install', now: 0 });
    const m11 = firingSteps(s, mirror11Frame.short, false, canProveOriginal(mirror11Frame));
    expect(m11[2]!.text).toBe('Save a backup of your panel’s software and check it');
    expect(m11[2]!.text).not.toMatch(/original/i);
    const s1 = firingSteps(s, s1PlusFrame.short, false, canProveOriginal(s1PlusFrame));
    expect(s1[2]!.text).toBe('Save a backup of your original software and check it');
  });
});

const CATALOGS: Record<string, Catalog> = {
  en: enCat, de: deCat, es: esCat, fr: frCat, it: itCat, nl: nlCat, pl: plCat, 'pt-BR': ptBrCat, sv: svCat,
};

function makeI18n(lang: string) {
  const cat = CATALOGS[lang]!;
  const tr = translator(lang, cat, enCat);
  const tFn = ((key: string, args?: Parameters<typeof tr.t>[1]) => tr.t(key, args)) as Parameters<typeof failureAdvice>[3];
  const show = (s: string): string => {
    const m = madeFrom(s);
    const english = m && ENGLISH[m.ns];
    if (!m || !english) return s;
    const args = m.args && Object.fromEntries(
      Object.entries(m.args).map(([k, v]) => [k, typeof v === 'string' && m.nested?.includes(k) ? show(v) : v]),
    );
    const out = tr.t(m.key, args);
    return m.cap ? upperFirst(out) : out;
  };
  const txFn = (<T extends string | undefined>(s: T): T => (s === undefined || lang === 'en' ? s : show(s)) as T) as Parameters<typeof failureAdvice>[4];
  return { t: tFn, tx: txFn };
}

/** What kiln-core's bootFromFel says when the copy of the panel's own loader fails its check (in flow.ts order, plus frame recipe). */
const LOADER_COPY_REASONS = [
  'Empty loader backup. Nothing was written.',
  'Cannot verify browser storage. Nothing was written.',
  'Could not save the loader in browser storage. Nothing was written.',
  'The saved loader does not match the panel. Nothing was written.',
  'Incomplete loader read. Nothing was written.',
];
/** What a RockUSB recipe says when the loader in the chosen backup isn't the one this panel holds. */
const CHOSEN_LOADER_REFUSED = 'that loader copy is not the stock loader this device holds in Copy B. Nothing was written.';

describe('truth.ts: exhaustive rule table across every failure × flow × written × earlier × backup × frame × OS × 9 languages (twice)', () => {
  const FAILURE_CASES: { id: string; error: () => unknown; atPick?: boolean; installed?: boolean }[] = [
    { id: 'pendingResetOwn', error: () => new PendingReset('own-wipe', 'boot-recovery', 'The panel still has a waiting factory reset in misc ("boot-recovery"), so Kiln stopped before writing anything.') },
    { id: 'pendingResetOther', error: () => new PendingReset('other', 'bootonce-bootloader', 'The panel has a waiting request in misc ("bootonce-bootloader"), so Kiln stopped before writing anything.') },
    { id: 'pendingResetAsk', error: () => new PendingReset('ask-first', 'bootonce-bootloader', 'A request is waiting in misc: bootonce-bootloader. Nothing was written.') },
    { id: 'storageCopy', error: () => new StorageNotErased('couldn\'t keep a copy of the app storage: QuotaExceededError', false, 'copy') },
    { id: 'storageFlush', error: () => new StorageNotErased('RAM helper op "erase-userdata" failed: err: not started: dd can\'t flush here', false, 'flush') },
    { id: 'writesRefused', error: () => new WritesRefused('RAM helper op "check-install" failed: err: not started: userdata is in use') },
    { id: 'writesFlush', error: () => new WritesRefused('RAM helper op "check-install" failed: err: not started: dd can\'t flush here', 'flush') },
    { id: 'writesStopped', error: () => new WritesRefused('The app storage wasn\'t emptied: err: not started: userdata is in use', undefined, true) },
    { id: 'writesStoppedFlush', error: () => new WritesRefused('The app storage wasn\'t emptied: err: not started: dd can\'t flush here', 'flush', true) },
    { id: 'wipeRefused', error: () => new WipeRefused('boot-recovery') },
    { id: 'wipeFailed', error: () => new WipeFailed('transfer error') },
    { id: 'backupRefused', error: () => new BackupRefused('missing boot') },
    { id: 'chosenLoader', error: () => new BackupRefused(CHOSEN_LOADER_REFUSED) },
    { id: 'loaderCopy', error: () => new BackupRefused('The saved loader does not match the panel. Nothing was written.') },
    { id: 'denied', error: () => new DOMException('Access denied.', 'SecurityError'), atPick: true },
    { id: 'claimed', error: () => new DOMException('Unable to claim interface.', 'NetworkError'), atPick: true },
    { id: 'notFound', error: () => new DOMException('No device selected.', 'NotFoundError'), atPick: true },
    { id: 'nothingPicked', error: () => new DOMException('No device selected.', 'NotFoundError'), installed: true },
    { id: 'secureBoot', error: () => new Error('secure boot is enabled') },
    { id: 'unknownPanel', error: () => new Error('does not look like expected') },
    { id: 'unsteady', error: () => new Error('two reads of boot differ') },
    { id: 'noRelease', error: () => new Error('no release to install yet'), installed: true },
    { id: 'releaseDownload', error: () => new Error("Couldn't download release"), installed: true },
    { id: 'disconnected', error: () => new Error('transfer error: disconnected') },
    { id: 'httpDownload', error: () => new Error('HTTP 503') },
    { id: 'slowStart', error: () => new Error('did not finish starting'), installed: true },
    { id: 'otherProgram', error: () => new Error('another program holds adb'), atPick: true },
    { id: 'unknown', error: () => new Error('unexpected failure') },
  ];
  const FLOWS: Flow[] = ['install', 'undo'];
  const WRITTENS: Written[] = ['none', 'maybe', 'verified'];
  const EARLIERS: (Changed | undefined)[] = [undefined, 'unknown', 'written', 'apps'];
  const BACKUPS = ['none', 'checkpoint', 'full-this-run', 'full-earlier', 'patched-this-run', 'patched-earlier'] as const;
  const OSS: ClientOs[] = ['win', 'linux', 'mac', 'cros', 'other'];
  const LANGS = Object.keys(CATALOGS);
  const EN_I18N = makeI18n('en');
  const I18N = Object.fromEntries(LANGS.map((l) => [l, makeI18n(l)]));

  const CHECKPOINT_BACKUP = { id: 'cp-1', created: '', checkpoint: true, bootWasPatched: false, files: [{ part: 'uboot', size: 1024, sha256: 'a' }] };
  const PATCHED_BACKUP = { id: 'patched-1', created: '', bootWasPatched: true, files: [{ part: 'boot', size: 1024, sha256: 'c' }] };
  const FULL_BACKUP = { id: 'full-1', created: '', bootWasPatched: false, files: [{ part: 'boot', size: 1024, sha256: 'b' }] };

  // One test per failure: each stays quick on a busy machine, and a break names its failure.
  it.each(FAILURE_CASES)('$id: truth, safety, way back, announcement and translations hold in every combination', (fc) => {
    const violations: string[] = [];
    const enNotFoundFix = enCat['explain.notFound.fix'];
    let checked = 0;

    for (const flow of FLOWS) {
      const pickAt = flow === 'undo' ? 2 : 1;
      const at = fc.installed ? 3 : fc.atPick ? pickAt : pickAt + 1;
      for (const written of WRITTENS) {
        for (const earlier of EARLIERS) {
          const failure = explain(fc.error(), at, written, Boolean(fc.installed), earlier, pickAt);
          const earlierOnly = (earlier === 'written' || earlier === 'apps') && written === 'none' && !fc.installed;

          for (const backupKind of BACKUPS) {
            const undoVariants = (fc.id === 'backupRefused' || fc.id === 'chosenLoader' || fc.id === 'loaderCopy') && flow === 'undo' ? [false, true] : [false];
            for (const appsBack of undoVariants) {
              const state: WizardState = {
                ...initial(flow),
                screen: 'error',
                flow,
                changed: earlier,
                wrote: written === 'verified',
                touched: written !== 'none',
                backup: backupKind === 'checkpoint' ? CHECKPOINT_BACKUP : backupKind === 'none' ? undefined
                  : backupKind.startsWith('patched') ? PATCHED_BACKUP : FULL_BACKUP,
                backupSavedThisRun: backupKind.endsWith('this-run'),
                undo: {
                  ...initial(flow).undo,
                  ready: flow === 'undo' && (backupKind === 'full-this-run' || backupKind === 'full-earlier'),
                  appsBack,
                },
                failure,
              };

              for (const fr of FRAMES) {
                const frame = fr.frame;
                const backupKnown = backupKind === 'full-this-run'
                  || backupKind === 'full-earlier'
                  || Boolean(earlierOnly && !fr.writesLoader && !backupKind.startsWith('patched'));
                const isSerialRefusal = Boolean(fr.uart && at === pickAt && (fc.id === 'denied' || fc.id === 'claimed' || fc.id === 'otherProgram'));

                for (const os of OSS) {
                  const enFirst = failureAdvice(state, os, frame, I18N.en!.t, I18N.en!.tx, true);
                  const enSecond = failureAdvice(state, os, frame, I18N.en!.t, I18N.en!.tx, true);
                  const ctx = `${fc.id}|${flow}|w=${written}|e=${earlier ?? 'none'}|b=${backupKind}|appsBack=${appsBack}|${fr.label}|${os}`;

                  // Idempotency in English
                  if (enFirst.fix !== enSecond.fix || enFirst.announceBody !== enSecond.announceBody || enFirst.primaryAction !== enSecond.primaryAction) {
                    violations.push(`[en-idempotency] ${ctx}`);
                  }

                  // Rule: refused backup or reset never leads back to the same choice; on Undo always offers choose-backup first + by-hand second
                  if (fc.id === 'backupRefused' || fc.id === 'chosenLoader') {
                    if (flow === 'undo') {
                      if (enFirst.primaryAction !== 'choose-backup' || !enFirst.secondaryByHand || enFirst.secondaryRetry || enFirst.secondaryUndo) {
                        violations.push(`[backupRefused-undo-loop] ${ctx}: action=${enFirst.primaryAction}`);
                      }
                    } else if (enFirst.primaryAction !== 'retry') {
                      violations.push(`[backupRefused-install-action] ${ctx}: action=${enFirst.primaryAction}`);
                    }
                  }
                  if (fc.id === 'wipeRefused') {
                    if (enFirst.primaryAction !== 'choose-undo' || enFirst.secondaryRetry) {
                      violations.push(`[wipeRefused-loop] ${ctx}: action=${enFirst.primaryAction}`);
                    }
                  }
                  // Rule: where the same try stops at the same place, trying again is never offered
                  if (fc.id === 'pendingResetAsk' || fc.id === 'storageCopy' || fc.id === 'storageFlush' || fc.id === 'writesFlush' || fc.id === 'writesStoppedFlush') {
                    const want = fc.id === 'storageCopy' ? ['undo', enCat['explain.storageCopy.fix']]
                      : ['help', enCat[fc.id === 'storageFlush' || fc.id === 'writesFlush' ? 'explain.storageRefused.fixFlush' : fc.id === 'writesStoppedFlush' ? 'explain.writesStopped.fixFlush' : 'explain.pendingReset.ask.fix']];
                    if (enFirst.primaryAction !== want[0] || enFirst.fix !== want[1] || enFirst.secondaryRetry || enFirst.secondaryUndo || enFirst.secondaryByHand) {
                      violations.push(`[same-stop-again] ${ctx}: action=${enFirst.primaryAction} fix=${enFirst.fix}`);
                    }
                  }
                  // Rule: refused before its first write, the install says to install again, and offers just that first
                  if ((fc.id === 'writesRefused' || fc.id === 'writesStopped') && (enFirst.primaryAction !== 'retry' || enFirst.fix !== enCat['explain.writesRefused.fix'])) {
                    violations.push(`[writes-refused] ${ctx}: action=${enFirst.primaryAction} fix=${enFirst.fix}`);
                  }
                  if (fc.id === 'pendingResetOwn' || fc.id === 'pendingResetOther') {
                    const wantAction = fc.id === 'pendingResetOwn' && frame?.wayBack?.wipe && frame.wayBack.depths.includes('factory') ? 'finish-factory' : 'help';
                    if (enFirst.primaryAction !== wantAction || enFirst.secondaryRetry || enFirst.secondaryUndo || enFirst.secondaryByHand) {
                      violations.push(`[pendingReset-action] ${ctx}: action=${enFirst.primaryAction} want=${wantAction}`);
                    }
                    const allCopy = [enFirst.title, enFirst.happened, enFirst.fix, ...enFirst.tips.flat()].join(' ');
                    if (/put (?:your panel|it) back in recovery|try another cable|plug the cable straight|try again/i.test(allCopy)) {
                      violations.push(`[pendingReset-forbidden] ${ctx}: ${allCopy}`);
                    }
                    const enNoUndo = failureAdvice(state, os, frame, EN_I18N.t, EN_I18N.tx, false);
                    const wantNoUndoFix = fc.id === 'pendingResetOwn'
                      ? enCat['explain.pendingReset.own.fixNoUndo']
                      : enCat['explain.pendingReset.other.fix'];
                    if (enNoUndo.primaryAction !== 'help' || enNoUndo.secondaryRetry || enNoUndo.secondaryUndo || enNoUndo.secondaryByHand || enNoUndo.fix !== wantNoUndoFix) {
                      violations.push(`[pendingReset-noUndo] ${ctx}: action=${enNoUndo.primaryAction} fix=${enNoUndo.fix}`);
                    }
                  }

                  // Rule: where something was written, a way back or clear next step is always on screen
                  if (failure.wrote && (!enFirst.fix.trim() || !enFirst.announceBody.trim())) {
                    violations.push(`[written-no-next-step] ${ctx}`);
                  }

                  // Rule: no advice names an unhedged saved backup when none is known
                  if (!backupKnown) {
                    if (/saved backup|Then use Undo with your backup/i.test(enFirst.fix)) {
                      violations.push(`[unbacked-fix] ${ctx}: ${enFirst.fix}`);
                    }
                    for (const [, tipBody] of enFirst.tips) {
                      if (/restore your saved backup|If a saved backup is still readable/i.test(tipBody)) {
                        violations.push(`[unbacked-tip] ${ctx}: ${tipBody}`);
                      }
                    }
                  }

                  // Rule: no WinUSB where a serial port was refused
                  if (isSerialRefusal) {
                    if (/WinUSB|Zadig/i.test(enFirst.fix) || /WinUSB|Zadig/i.test(enFirst.driver ?? '') || /WinUSB|Zadig/i.test(enFirst.announceBody)) {
                      violations.push(`[serial-winusb] ${ctx}: fix=${enFirst.fix} driver=${enFirst.driver ?? ''}`);
                    }
                    if (enFirst.tips.some(([, body]) => body === enCat['explain.tips.clean.driver.body'])) {
                      violations.push(`[serial-winusb-tip] ${ctx}`);
                    }
                  }

                  // Rule: nothing on this page sends anybody to a guide that isn't one: by hand is the command in More help
                  if ([enFirst.fix, ...enFirst.tips.flat()].some((x) => /restore guide/i.test(x))) {
                    violations.push(`[no-guide] ${ctx}`);
                  }

                  // Rule: a refused loader copy isn't about the backup to restore: try again, in every state
                  if (fc.id === 'loaderCopy' && (enFirst.primaryAction !== 'retry' || enFirst.secondaryByHand || /backup/i.test(enFirst.title) || (flow === 'undo' && /current firmware/i.test(enFirst.fix)))) {
                    violations.push(`[loader-copy] ${ctx}: ${enFirst.title} ${enFirst.primaryAction} ${enFirst.fix}`);
                  }

                  // Rule: an undo that wrote says only that writing began: what is verified may be the temporary loader, already
                  // put back. Everything else keeps explain's own words.
                  const wroteInUndo = flow === 'undo' && !fc.installed && written !== 'none' && fc.id !== 'wipeRefused' && fc.id !== 'wipeFailed' && fc.id !== 'pendingResetOwn' && fc.id !== 'pendingResetOther'
                    && fc.id !== 'pendingResetAsk' && fc.id !== 'storageCopy' && fc.id !== 'storageFlush';
                  const wantHappened = !wroteInUndo ? failure.happened
                    : written === 'verified' ? 'Kiln had already started writing to your panel.' : 'Kiln may have started writing to your panel.';
                  if (enFirst.happened !== wantHappened) {
                    violations.push(`[happened] ${ctx}: ${enFirst.happened}`);
                  }

                  // Rule: screen fix text === announced fix text
                  if (enFirst.connectNotFound) {
                    const usb = os === 'win' && frame?.drivers.winUsb ? 'Set up USB once for Windows. ' : '';
                    const expectedAnnounce = `${enFirst.happened} ${usb}${enFirst.notFoundSteps.step1} ${enFirst.notFoundSteps.step2} ${enFirst.notFoundSteps.step3}`.trim();
                    if (enFirst.announceBody !== expectedAnnounce) {
                      violations.push(`[en-announce-notfound] ${ctx}`);
                    }
                  } else if (failure.happened) {
                    const expectedAnnounce = `${enFirst.happened} ${enFirst.fix}`.trim();
                    if (enFirst.announceBody !== expectedAnnounce) {
                      violations.push(`[en-announce-mismatch] ${ctx}`);
                    }
                  }

                  // Without connection advice nothing depends on the computer's system, so the translations need one system there
                  if (!failure.connectHelp && os !== OSS[0]) {
                    const same = failureAdvice(state, OSS[0]!, frame, I18N.en!.t, I18N.en!.tx, true);
                    if (same.announceBody !== enFirst.announceBody || same.primaryAction !== enFirst.primaryAction || same.driver !== enFirst.driver || same.tips.join() !== enFirst.tips.join()) {
                      violations.push(`[os-dependent] ${ctx}`);
                    }
                    continue;
                  }

                  // Evaluate TWICE in every non-English catalog
                  for (const lang of LANGS.slice(1)) {
                    const { t: lt, tx: ltx } = I18N[lang]!;
                    const first = failureAdvice(state, os, frame, lt, ltx, true);
                    const second = failureAdvice(state, os, frame, lt, ltx, true);
                    checked++;

                    // Second evaluation === first
                    if (
                      first.fix !== second.fix
                      || first.announceBody !== second.announceBody
                      || first.primaryAction !== second.primaryAction
                      || first.tips.length !== second.tips.length
                      || first.tips.some(([a, b], i) => a !== second.tips[i]![0] || b !== second.tips[i]![1])
                    ) {
                      violations.push(`[${lang}-idempotency] ${ctx}`);
                    }

                    // Screen fix === announced fix in every language
                    if (!first.connectNotFound && failure.happened) {
                      const expAnn = `${first.happened} ${first.fix}`.trim();
                      if (first.announceBody !== expAnn) {
                        violations.push(`[${lang}-announce-mismatch] ${ctx}`);
                      }
                    }

                    if (first.happened && first.happened === enFirst.happened) {
                      violations.push(`[${lang}-english-happened] ${ctx}: ${first.happened}`);
                    }

                    // No unbacked saved-backup key in translated catalogs
                    if (!backupKnown) {
                      if (first.fix === lt('explain.fix.undo')) {
                        violations.push(`[${lang}-unbacked-fix] ${ctx}`);
                      }
                      if (first.tips.some(([, body]) => body === lt('explain.tips.written.recovery.body') || body === lt('explain.tips.written.backup.body'))) {
                        violations.push(`[${lang}-unbacked-tip] ${ctx}`);
                      }
                    }

                    // No English sentence leaking into a translated catalog (including nested thenUndo fix!)
                    if (first.fix && first.fix === enFirst.fix) {
                      violations.push(`[${lang}-english-fix] ${ctx}: ${first.fix}`);
                    }
                    if (first.fix.includes(enNotFoundFix)) {
                      violations.push(`[${lang}-english-nested-fix] ${ctx}: ${first.fix}`);
                    }
                    if (!first.connectNotFound && first.announceBody && first.announceBody === enFirst.announceBody) {
                      violations.push(`[${lang}-english-announce] ${ctx}`);
                    }
                    if (first.connectNotFound) {
                      if (first.notFoundSteps.step1 === enFirst.notFoundSteps.step1 || first.notFoundSteps.step2 === enFirst.notFoundSteps.step2) {
                        violations.push(`[${lang}-english-notfound-step] ${ctx}`);
                      }
                    }
                    for (let i = 0; i < first.tips.length; i++) {
                      if (first.tips[i]![0] === enFirst.tips[i]![0] || first.tips[i]![1] === enFirst.tips[i]![1]) {
                        violations.push(`[${lang}-english-tip] ${ctx}: ${first.tips[i]![0]}`);
                      }
                    }
                    if (fc.id === 'pendingResetOwn' || fc.id === 'pendingResetOther') {
                      const noUndo = failureAdvice(state, os, frame, lt, ltx, false);
                      const wantNoUndo = lt(fc.id === 'pendingResetOwn' ? 'explain.pendingReset.own.fixNoUndo' : 'explain.pendingReset.other.fix');
                      if (noUndo.primaryAction !== 'help' || noUndo.fix !== wantNoUndo || noUndo.fix === enCat['explain.pendingReset.own.fixNoUndo'] || noUndo.fix === enCat['explain.pendingReset.other.fix']) {
                        violations.push(`[${lang}-pendingReset-noUndo] ${ctx}: action=${noUndo.primaryAction} fix=${noUndo.fix}`);
                      }
                    }
                  }

                  if (violations.length > 20) break;
                }
                if (violations.length > 20) break;
              }
              if (violations.length > 20) break;
            }
            if (violations.length > 20) break;
          }
          if (violations.length > 20) break;
        }
        if (violations.length > 20) break;
      }
      if (violations.length > 20) break;
    }

    // flows × written × earlier × backups × frames × 8 languages, at the least
    expect(checked).toBeGreaterThanOrEqual(2 * 3 * 4 * BACKUPS.length * FRAMES.length * 8);
    expect(violations).toEqual([]);
  });
});

describe('truth.ts: undoTruth, doneTitle, Mirror 1.1 neutral undo steps, and choiceTruth', () => {
  it.each(FRAMES)('$label: undoTruth reports stageAside, primaryAction, panelAlreadyChanged, and labelAsOriginal accurately', ({ frame, provesOriginal }) => {
    // 1. Clean Undo with no saved backup
    const noBackup = run(initial('undo'), { type: 'go', screen: 'undo', flow: 'undo' });
    const tNone = undoTruth(noBackup, frame);
    expect(tNone.stageAside).toBe('missing');
    expect(tNone.primaryAction).toBe('choose-file');
    expect(tNone.usable).toBe(false);
    expect(tNone.panelAlreadyChanged).toBe(false);
    expect(tNone.labelAsOriginal).toBe(false);

    // 2. Saved browser backup ready on Step 1 (before checkRestorable runs -> never claims original yet)
    const ready = run(noBackup, { type: 'undo', patch: { source: 'browser', ready: true, inBrowser: 'b · 2 files' } });
    const tReady = undoTruth(ready, frame);
    expect(tReady.stageAside).toBe('kept');
    expect(tReady.primaryAction).toBe('continue');
    expect(tReady.usable).toBe(true);
    expect(tReady.labelAsOriginal).toBe(false);

    // 3. Verified backup on Remove Glassworks (Step 2) -> original ONLY on frames that prove original
    const onRemove = run(ready, { type: 'go', screen: 'undo-remove', flow: 'undo' });
    const tRemove = undoTruth(onRemove, frame);
    expect(tRemove.stageAside).toBe('kept');
    expect(tRemove.labelAsOriginal).toBe(provesOriginal);

    // 4. Refused backup unlocked -> stageAside is 'none' (never "No copy yet"), primaryAction is choose-file
    const refused = run(ready, {
      type: 'undo',
      patch: { note: { kind: 'err', title: kilnText('explain.backupRefused.title'), sub: 'Missing boot.' } },
    });
    const tRefused = undoTruth(refused, frame);
    expect(tRefused.refused).toBe(true);
    expect(tRefused.usable).toBe(false);
    expect(tRefused.stageAside).toBe('none');
    expect(tRefused.primaryAction).toBe('choose-file');

    // 5. Refused backup after apps changed -> primaryAction is still choose-file (backup selectable), panelAlreadyChanged is true, eyebrow is 'changed' when appsBack is false
    const appsChangedRefused = run(refused, { type: 'changed', by: 'apps' }, { type: 'undo', patch: { appsBack: false } });
    const tChangedRef = undoTruth(appsChangedRefused, frame);
    expect(tChangedRef.panelAlreadyChanged).toBe(true);
    expect(tChangedRef.primaryAction).toBe('choose-file');
    expect(tChangedRef.appsBack).toBe(false);
    expect(tChangedRef.eyebrow).toBe('changed');

    // 5b. With appsBack true -> eyebrow is 'apps-done'
    const appsDone = run(ready, { type: 'changed', by: 'apps' }, { type: 'undo', patch: { appsBack: true } });
    const tAppsDone = undoTruth(appsDone, frame);
    expect(tAppsDone.panelAlreadyChanged).toBe(true);
    expect(tAppsDone.appsBack).toBe(true);
    expect(tAppsDone.eyebrow).toBe('apps-done');

    // 5e. Checking saved backups -> stageAside is 'none' (never "No copy yet"), primaryAction is 'wait'
    const checkingState = run(noBackup, { type: 'undo', patch: { checking: true, ready: false } });
    const tChecking = undoTruth(checkingState, frame);
    expect(tChecking.stageAside).toBe('none');
    expect(tChecking.primaryAction).toBe('wait');
    expect(tChecking.usable).toBe(false);

    // 5c. Bad file + unreadable browser backup -> fileButtonInNote stays false (card already renders the one file button)
    const badFileAndUnreadable = run(noBackup, {
      type: 'undo',
      patch: {
        source: 'file',
        file: 'broken.zip',
        ready: false,
        note: { kind: 'err', title: kilnText('undo.browserBackup.title'), sub: 'Unreadable' },
      },
    });
    const tBoth = undoTruth(badFileAndUnreadable, frame);
    expect(tBoth.badFile).toBe(true);
    expect(tBoth.unreadable).toBe(true);
    expect(tBoth.fileButtonInNote).toBe(false);

    // 5d. Unreadable browser backup with no file card -> fileButtonInNote is true
    const unreadableOnly = run(noBackup, {
      type: 'undo',
      patch: {
        ready: false,
        note: { kind: 'err', title: kilnText('undo.browserBackup.title'), sub: 'Unreadable' },
      },
    });
    expect(undoTruth(unreadableOnly, frame).fileButtonInNote).toBe(true);

    // 6. Earlier write (e.g. loader-only install tried) -> panelAlreadyChanged is true (never "Nothing written yet")
    const earlierWrite = run(noBackup, { type: 'changed', by: 'written' });
    expect(undoTruth(earlierWrite, frame).panelAlreadyChanged).toBe(true);
    expect(undoTruth(earlierWrite, frame).eyebrow).toBe('changed');
  });

  it('Mirror 1.1 Undo firingSteps, milestones, and doneTitle stay neutral (never say "original")', () => {
    const u = run(
      initial('undo'),
      { type: 'start', flow: 'undo', now: 0 },
      { type: 'progress', p: { overall: 0.5, phase: 'flash', phasePct: 0.5, title: 'Restoring', sub: '' } },
    );
    const m11Steps = firingSteps(u, mirror11Frame.short, false, canProveOriginal(mirror11Frame));
    const m11Log = milestones(u, mirror11Frame.short, false, canProveOriginal(mirror11Frame));
    expect(m11Steps[2]?.text).toBe('Restore your backup and check every part');
    expect(m11Log.at(-1)?.text).toBe('Restoring your backup');
    expect(m11Steps.every((row) => !/original/i.test(row.text))).toBe(true);
    expect(m11Log.every((row) => !/original/i.test(row.text))).toBe(true);

    const s1Steps = firingSteps(u, s1PlusFrame.short, false, canProveOriginal(s1PlusFrame));
    expect(s1Steps[2]?.text).toBe('Restore your original software and check every part');

    const undoDone = { title: kilnText('undo.restored.title') };
    expect(doneTitle(undoDone, false, t, tx)).toBe('Your backup is restored');
    expect(doneTitle(undoDone, true, t, tx)).toBe('Your original software is back');
  });

  it('choiceTruth derives keepsSystem and stageAside from Mirror recipe flags and from recipe', () => {
    expect(choiceTruth(GLASSWORKS_IN_PLACE)).toEqual({ keepsSystem: true, community: false, stageAside: 'kept' });
    expect(choiceTruth(GLASSWORKS_IMAGE)).toEqual({ keepsSystem: false, community: false, stageAside: 'missing' });
    expect(choiceTruth(GLASS_PANES_IMAGE)).toEqual({ keepsSystem: false, community: true, stageAside: 'missing' });

    // Coming from in-place keeps the normal plate behavior
    expect(choiceTruth(GLASSWORKS_IN_PLACE, GLASSWORKS_IN_PLACE).stageAside).toBe('kept');
    expect(choiceTruth(GLASSWORKS_IMAGE, GLASSWORKS_IN_PLACE).stageAside).toBe('missing');

    // Coming from a replace or community image: lululemon's system is already gone -> never show a plate
    expect(choiceTruth(GLASSWORKS_IN_PLACE, GLASSWORKS_IMAGE).stageAside).toBe('none');
    expect(choiceTruth(GLASSWORKS_IMAGE, GLASSWORKS_IMAGE).stageAside).toBe('none');
    expect(choiceTruth(GLASS_PANES_IMAGE, GLASSWORKS_IMAGE).stageAside).toBe('none');
    expect(choiceTruth(GLASSWORKS_IN_PLACE, GLASS_PANES_IMAGE).stageAside).toBe('none');
    expect(choiceTruth(GLASSWORKS_IMAGE, GLASS_PANES_IMAGE).stageAside).toBe('none');
    expect(choiceTruth(GLASS_PANES_IMAGE, GLASS_PANES_IMAGE).stageAside).toBe('none');
  });

  it('a restore point an earlier install had changed is never drawn as "Your original", and none is "missing" while Kiln looks', () => {
    const state = (x: object) => ({ screen: 'restore-point', connecting: false, ...x }) as unknown as Parameters<typeof imageStageTruth>[0];
    const point = (x: object) => state({ restorePoint: { status: 'ready', digest: '', downloaded: true, error: null, filename: '', ...x } });
    expect(imageStageTruth(point({}), GLASSWORKS_IN_PLACE)).toMatchObject({ aside: 'kept', asideLabel: 'original' });
    for (const notOriginal of ['kept', 'missing']) expect(imageStageTruth(point({ notOriginal }), GLASSWORKS_IN_PLACE)).toMatchObject({ aside: 'kept', asideLabel: 'backup' });
    const undo = (u: object) => imageStageTruth(state({ screen: 'undo', undo: { at: 'start', ...u }, restorePoint: { status: 'ready', notOriginal: 'kept' } }), GLASSWORKS_IN_PLACE);
    expect(undo({ source: 'browser' })).toMatchObject({ aside: 'kept', asideLabel: 'original' });
    expect(undo({ source: 'browser', kind: 'changed' })).toMatchObject({ aside: 'kept', asideLabel: 'backup' });
    expect(undo({ at: 'done', kind: 'changed' })).toMatchObject({ undoReturn: 'done', undoLabel: 'backup' });
    expect(imageStageTruth(point({ notOriginal: 'partly' }), GLASSWORKS_IN_PLACE)).toMatchObject({ asideLabel: 'original' });
    expect(undo({ source: 'browser', kind: 'partly' })).toMatchObject({ aside: 'kept', asideLabel: 'original' });
    for (const u of [{ options: [], differ: 'system' }, { checking: true }, { needs: 'first' }]) expect(undo(u)).toMatchObject({ aside: 'none' });
    expect(undo({})).toMatchObject({ aside: 'missing' });
  });

  it('imageStageTruth, appStageTruth, usbStageTruth, and onDeviceStageTruth enforce stage & backup-plate honesty', () => {
    const baseImg = {
      screen: 'confirm' as const,
      round: 1 as const,
      connecting: false,
    };
    // Confirm before restore point is saved -> never claims "Your original"
    // keep: its dashboard until Kiln restarts it, then a dark screen
    for (const key of [undefined, { state: 'reading', at: 0 }, { state: 'reading', at: 1 }, { state: 'unreachable', why: 'no-adb' }] as const) {
      expect(imageStageTruth({ ...baseImg, screen: 'keep', key }, GLASSWORKS_IMAGE)).toMatchObject({ screen: 'awake' });
    }
    for (const key of [{ state: 'reading', at: 2 }, { state: 'held', fingerprint: 'ae21' }, { state: 'none' }, { state: 'unreachable', why: 'old-app', restarted: true }] as const) {
      expect(imageStageTruth({ ...baseImg, screen: 'keep', key }, GLASSWORKS_IMAGE)).toMatchObject({ screen: 'dark', lamp: 'warm' });
    }
    expect(imageStageTruth(baseImg, GLASSWORKS_IN_PLACE)).toEqual({ kind: 'stack', ember: [0, 0, 0], off: false, aside: 'none' });
    // Restore point saving vs ready vs error
    expect(imageStageTruth({ ...baseImg, screen: 'restore-point', restorePoint: { status: 'saving', digest: null, downloaded: false, error: null, filename: 'r.zip' } }, GLASSWORKS_IN_PLACE)).toMatchObject({ kind: 'stack', aside: 'missing', off: false });
    expect(imageStageTruth({ ...baseImg, screen: 'restore-point', restorePoint: { status: 'ready', digest: 'abc', downloaded: false, error: null, filename: 'r.zip' } }, GLASSWORKS_IN_PLACE)).toMatchObject({ kind: 'stack', aside: 'kept', off: false });
    expect(imageStageTruth({ ...baseImg, screen: 'restore-point', restorePoint: { status: 'error', digest: null, downloaded: false, error: 'e', filename: 'r.zip' } }, GLASSWORKS_IN_PLACE)).toMatchObject({ kind: 'stack', aside: 'none', off: true });

    // Point 1: adb first connect after write always shows a dark screen (never Welcome to Glassworks)
    expect(imageStageTruth({ ...baseImg, screen: 'adb' }, GLASSWORKS_IN_PLACE)).toMatchObject({ kind: 'panel', screen: 'dark', lamp: 'warm' });
    expect(imageStageTruth({ ...baseImg, screen: 'adb' }, GLASSWORKS_IMAGE)).toMatchObject({ kind: 'panel', screen: 'dark', lamp: 'warm' });
    expect(imageStageTruth({ ...baseImg, screen: 'adb' }, GLASS_PANES_IMAGE)).toMatchObject({ kind: 'panel', screen: 'dark', lamp: 'warm' });

    // Point 4: community image screens (choose, download, confirm, adb, done) show dark screen, never Glassworks dashboard; working keeps stack empty
    for (const screen of ['choose', 'download', 'confirm', 'adb', 'done'] as const) {
      expect(imageStageTruth({ ...baseImg, screen }, GLASS_PANES_IMAGE)).toMatchObject({ kind: 'panel', screen: 'dark' });
    }
    expect(imageStageTruth({ ...baseImg, screen: 'working', work: { step: 'flash-system', x: 0.5 } }, GLASS_PANES_IMAGE)).toEqual({ kind: 'stack', ember: [0, 0, 0], off: false, aside: 'none' });

    // Point 5: in-place undo refused or start with undo.error never shows "No copy yet"
    expect(imageStageTruth({ ...baseImg, screen: 'undo', undo: { at: 'start', refused: 'bad' } }, GLASSWORKS_IN_PLACE)).toEqual({ kind: 'stack', ember: [0, 0, 0], off: true, aside: 'none' });
    expect(imageStageTruth({ ...baseImg, screen: 'undo', undo: { at: 'start', error: 'read failed' } }, GLASSWORKS_IN_PLACE)).toMatchObject({ kind: 'stack', aside: 'none', off: false });
    expect(imageStageTruth({ ...baseImg, screen: 'undo', undo: { at: 'startup' } }, GLASSWORKS_IN_PLACE)).toMatchObject({ kind: 'panel', screen: 'dark', lamp: 'warm' });
    expect(imageStageTruth({ ...baseImg, screen: 'undo', undo: { at: 'restart-error' } }, GLASSWORKS_IN_PLACE)).toMatchObject({ kind: 'panel', screen: 'dark', lamp: 'off' });
    expect(imageStageTruth({ ...baseImg, screen: 'undo', undo: { at: 'done' } }, GLASSWORKS_IN_PLACE)).toMatchObject({ kind: 'stack', undoReturn: 'done', off: false });

    // Point 6: Mirror keeps panel drawing on image/download/keep/restarted fastboot/adb; by-hand fastboot uses RecoveryStage
    expect(imageStageTruth({ ...baseImg, screen: 'image' }, GLASSWORKS_IN_PLACE)).toMatchObject({ kind: 'panel', screen: 'awake' });
    expect(imageStageTruth({ ...baseImg, screen: 'keep' }, GLASSWORKS_IMAGE)).toMatchObject({ kind: 'panel', screen: 'awake' });
    expect(imageStageTruth({ ...baseImg, screen: 'fastboot', restarted: true }, GLASSWORKS_IMAGE, undefined, true)).toMatchObject({ kind: 'panel', screen: 'dark' });
    expect(imageStageTruth({ ...baseImg, screen: 'fastboot' }, GLASSWORKS_IN_PLACE, undefined, true)).toEqual({ kind: 'recovery', off: false, wait: false });
    expect(imageStageTruth({ ...baseImg, screen: 'fastboot', fastboot: { ok: false, checks: [], userdataBytes: 0, info: [] } }, GLASSWORKS_IN_PLACE, undefined, true)).toMatchObject({ kind: 'panel', screen: 'dark', lamp: 'off' });

    // Points 2 & 3: app-only & USB install lights ONLY top (Glassworks) plate; app-only & USB undo never shows silver plate / "Your original"
    expect(appStageTruth({ screen: 'off', flow: 'install' })).toEqual({ kind: 'panel', screen: 'dark', lamp: 'off', aside: 'none' });
    expect(appStageTruth({ screen: 'working', flow: 'install' })).toEqual({ kind: 'stack', ember: [0, 0, 1], off: false, aside: 'none' });
    expect(appStageTruth({ screen: 'working', flow: 'undo' })).toEqual({ kind: 'stack', ember: [0, 0, 0], off: false, aside: 'none' });
    expect(appStageTruth({ screen: 'done', flow: 'undo' })).toEqual({ kind: 'stack', ember: [0, 0, 0], off: false, aside: 'none' });
    expect(usbStageTruth({ screen: 'working', flow: 'install', granted: { grants: [], silentUpdates: { state: 'allowed', line: '' } } })).toEqual({ kind: 'stack', ember: [0, 0, 1], off: false, aside: 'none' });
    expect(usbStageTruth({ screen: 'working', flow: 'undo' })).toEqual({ kind: 'stack', ember: [0, 0, 0], off: false, aside: 'none' });
    expect(usbStageTruth({ screen: 'done', flow: 'undo' })).toEqual({ kind: 'stack', ember: [0, 0, 0], off: false, aside: 'none' });
    expect(usbStageTruth({ screen: 'done', flow: 'install' })).toEqual({ kind: 'panel', screen: 'awake', lamp: 'cool', aside: 'none' });

    // Point 6: on-device keeps one consistent device drawing and varies only the lamp
    expect(onDeviceStageTruth('device', false)).toEqual({ lamp: 'warm', coolTop: false });
    expect(onDeviceStageTruth('too-old', false)).toEqual({ lamp: 'off', coolTop: false });
    expect(onDeviceStageTruth('setup', false)).toEqual({ lamp: 'cool', coolTop: true });
    expect(onDeviceStageTruth('get', true)).toEqual({ lamp: 'off', coolTop: false });
  });
});
