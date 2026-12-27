// Table-driven truth tests across every wizard frame kind: FEL, XL (loader without checkpoint),
// RockUSB with checkpoint (X1i), X2i, NSPanel 120, Mirror 1.1 (UART), and USB/image frame (no flash frame).
import { describe, expect, it } from 'vitest';
import { kilnFrame as mirror11Frame } from '@glassworks/lululemon-mirror-1.1-installer/kiln';
import { kilnFrame as x1iFrame } from '@glassworks/shelly-wall-display-x1i-installer/kiln';
import { kilnFrame as x2iFrame } from '@glassworks/shelly-wall-display-x2i-installer/kiln';
import { kilnFrame as xlFrame } from '@glassworks/shelly-wall-display-xl-installer/kiln';
import { kilnFrame as ns120Frame } from '@glassworks/sonoff-nspanel-pro-120-installer/kiln';
import { kilnText } from '../src/i18n/kiln';
import { explain } from '../src/wizard/explain';
import { initial, milestones, reduce, type Action, type WizardState } from '../src/wizard/state';
import { backupHint, backupTruth, canProveOriginal, failureAdvice, firingSafetyNote, type TruthFrame } from '../src/wizard/truth';
import { frame as s1PlusFrame } from './s1-frame';

const run = (s: WizardState, ...as: Action[]) => as.reduce(reduce, s);
const t = ((key: Parameters<typeof kilnText>[0], args?: Parameters<typeof kilnText>[1]) => kilnText(key, args)) as Parameters<typeof firingSafetyNote>[2];
const tx = <T extends string | undefined>(s: T): T => s;

const FRAMES: { label: string; frame?: TruthFrame; writesLoader: boolean; checkpoint: boolean; uart: boolean; provesOriginal: boolean }[] = [
  { label: 'FEL (S1 Plus)', frame: s1PlusFrame, writesLoader: false, checkpoint: false, uart: false, provesOriginal: true },
  { label: 'RockUSB no-checkpoint (XL)', frame: xlFrame, writesLoader: true, checkpoint: false, uart: false, provesOriginal: true },
  { label: 'RockUSB checkpoint (X1i)', frame: x1iFrame, writesLoader: true, checkpoint: true, uart: false, provesOriginal: true },
  { label: 'RockUSB multi-method (X2i)', frame: x2iFrame, writesLoader: true, checkpoint: true, uart: false, provesOriginal: true },
  { label: 'RockUSB bridge (NSPanel 120)', frame: ns120Frame, writesLoader: true, checkpoint: true, uart: false, provesOriginal: true },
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
      expect(loaderNote.text).not.toContain('before it writes anything');
      if (!checkpoint) expect(loaderNote.text).not.toContain('loader backup');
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
      expect(sevenNote.text).not.toContain('before it writes anything');
      if (checkpoint) expect(sevenNote.text).toContain('verified the loader backup');
      else expect(sevenNote.text).toContain('started the temporary installer');
    }
    // milestones() at 7% must say Backing up (not past-tense Backed up)
    const ms = milestones(atSeven, frame.short, writesLoader);
    expect(ms.at(-1)).toEqual({ text: 'Backing up and verifying the copy', done: false });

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
    expect(milestones(withFull, frame.short, writesLoader).at(-1)).toEqual({ text: 'Backed up and verified the copy', done: true });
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
    expect(noUndo.fix).toContain('No full backup was saved from this attempt');
    expect(noUndo.announceBody).toContain('Part of the new software may have been written.');
    expect(noUndo.announceBody).toContain('Try again');
    expect(noUndo.tips.some(([b]) => b.includes('No backup from this attempt yet'))).toBe(true);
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
    expect(adv.fix).toContain('serial terminal');
    expect(adv.fix).not.toMatch(/WinUSB|Zadig/i);
    expect(adv.announceBody).toContain('serial terminal');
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
      expect(adv.fix).toContain('No full backup was saved from this attempt. Use Undo only if you have a backup from an earlier install.');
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
    expect(adv.fix).toContain('one-time USB driver setup below');
  });
});
