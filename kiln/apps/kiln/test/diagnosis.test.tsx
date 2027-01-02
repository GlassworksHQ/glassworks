// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { BootImageRefused } from '@glassworks/bootpatch/diagnostics';
import { AssetError, StartupUnconfirmed, type InstallStop } from '@glassworks/kiln-core';
import { wizardDiagnostic } from '../src/report/sessionDiagnostic';
import { ReportProblem } from '../src/report/ReportButtons';
import { diagnosisReport, type Diagnosis } from '../src/wizard/diagnosis';
import { explain } from '../src/wizard/explain';
import { Failure } from '../src/wizard/screens';
import { initial, type Failure as FailureState } from '../src/wizard/state';
import { englishKilnT, failureAdvice } from '../src/wizard/truth';
import { demoSession } from '../src/wizard/demo';
import { demoFrame } from './s1-frame';

globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
afterEach(() => { cleanup(); vi.restoreAllMocks(); vi.unstubAllGlobals(); });

const tail = new BootImageRefused('private error text', { kind: 'bootTail', version: 2, pageSize: 2048, region: 'afterBlocks' });
const stopped = (error: unknown, stop: InstallStop) => explain(error, 2, stop.loader === 'restored' ? 'putBack' : 'none', false, undefined, 1, stop);
const advice = (failure: FailureState) => failureAdvice({ ...initial(), failure }, 'other', demoFrame.frame, englishKilnT, (s) => s);

function show(failure: FailureState) {
  const session = demoSession(demoFrame, 'connect');
  const state = { ...initial(), screen: 'error' as const, failure, log: ['private log text'] };
  // The page's own "Report a problem" is the Shell's.
  render(<><Failure s={state} session={session} frame={demoFrame.frame} /><ReportProblem where={() => ''} browser={() => ''} /></>);
  return { session, state };
}

describe('local diagnosis', () => {
  it('only a typed refusal at the right check can replace Try again', () => {
    const lookalike = new Error('This boot image is unsupported: it has data after its last block that a repack would drop.');
    expect(advice(stopped(lookalike, { check: 'bootInspect' })).primaryAction).toBe('retry');
    expect(advice(stopped(tail, { check: 'backupSave' })).primaryAction).toBe('retry');
    expect(advice(stopped(tail, { check: 'bootInspect' })).primaryAction).toBe('review');
    const interrupted = explain(tail, 2, 'maybe', false, undefined, 1, { check: 'bootPrepare' });
    expect(advice(interrupted).primaryAction).not.toBe('review');
    expect(interrupted.wrote).toBe(true);
    const earlier = explain(tail, 2, 'putBack', false, 'written', 1, { check: 'bootPrepare', loader: 'restored' });
    expect(advice(earlier).primaryAction).not.toBe('review');
    expect(earlier.happened).toContain('earlier try');
  });

  it('keeps recovery first and does not promise a saved backup or a successful restoration', () => {
    const f = stopped(tail, { check: 'bootInspect', loader: 'unconfirmed' });
    expect(f.wrote).toBe(true);
    expect(f.happened).toContain('couldn’t confirm');
    expect(advice(f).primaryAction).not.toBe('review');
    expect(advice(f).fix).not.toContain('your saved backup');
    expect(diagnosisReport(demoFrame.frame.id, f.diagnosis!).body).not.toMatch(/restored and verified|after saving/);
  });

  it('reports the precise guard, using only fixed facts, and sends nothing by itself', () => {
    const f = stopped(tail, { check: 'bootInspect', loader: 'restored' });
    const copied = vi.fn().mockResolvedValue(undefined);
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText: copied } });
    const fetch = vi.fn();
    vi.stubGlobal('fetch', fetch);
    const { session, state } = show(f);
    expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull();
    fireEvent.click(screen.getAllByRole('button', { name: 'Report a problem' })[0]!);
    fireEvent.click(screen.getByRole('button', { name: 'Preview' }));
    const dialog = within(screen.getByRole('dialog'));
    expect(copied).not.toHaveBeenCalled();
    const preview = diagnosisReport(session.standard.id, f.diagnosis!);
    // this page has no Gather, so it is the public one
    expect(dialog.getByRole('heading', { name: 'Everyone can see this' })).toBeTruthy();
    const shown = dialog.getByText('What happened').nextElementSibling?.textContent ?? '';
    expect(shown.startsWith(preview.body)).toBe(true);
    const rest = shown.slice(preview.body.length).trim();
    expect(rest === '' || /^Where in Kiln: [^\n]+$/.test(rest), rest).toBe(true);
    expect(preview.body).toContain('v2 · 2048');
    expect(preview.body).toContain('before saving a backup');
    expect(preview.body).toContain('Two reads');
    expect(preview.body).not.toMatch(/private|\.zip|\.img|4\.10|SHA|firmware/);
    fireEvent.click(dialog.getByRole('button', { name: 'Copy report' }));
    expect(copied).toHaveBeenCalledWith(expect.stringContaining(shown));
    expect(fetch).not.toHaveBeenCalled();
    expect(wizardDiagnostic(state)).toBeUndefined();
    session.close();
  });

  it('never forwards unrecognized model ids, invalid parser values or unrelated owner answers', () => {
    const bad: Diagnosis = { check: 'bootTail', header: { version: 3, pageSize: 77, region: 'afterBlocks' } };
    expect(diagnosisReport('private model', bad, 'logo')).toEqual({
      title: 'Kiln', body: 'The boot image parser found data a repack would discard.',
    });
  });

  it.each([
    ['bootInspect', 'before saving a backup'], ['bootPrepare', 'after saving the backup'],
    ['backupVerify', 'reading it back'], ['backupSave', 'browser storage'],
    ['bootMismatch', 'differed'], ['appDownload', 'the app before installation'],
    ['layout', 'layout check'], ['writePlan', 'list of partitions'],
  ] as const)('uses the operation, not a misleading message, for %s', (check, expected) => {
    const failure = stopped(new Error('device lost during transfer, private data'), { check });
    const preview = diagnosisReport(demoFrame.frame.id, failure.diagnosis!);
    expect(preview.body).toContain(expected);
    expect(preview.body).not.toContain('private');
  });

  it('an asset failure during preparation needs no boot diagnostics', () => {
    const f = stopped(new AssetError('private asset details', 'assetMismatch'), { check: 'bootPrepare', loader: 'restored' });
    expect(f.title).toContain('file didn’t match');
    const report = diagnosisReport(demoFrame.frame.id, f.diagnosis!);
    expect(report.body).toContain('manifest');
    expect(report.body).not.toMatch(/Two reads|preparing the boot|private/);
  });

  it('only includes a download id declared by this frame and a real HTTP error status', () => {
    const report = (asset: string, status: number) => diagnosisReport(demoFrame.frame.id, {
      check: 'assetDownload', asset, status,
    }).body;
    expect(report('magisk', 503)).toContain('Installer file · magisk\nHTTP 503');
    expect(report('manifest.json', 404)).toContain('manifest.json\nHTTP 404');
    expect(report('private path', 200)).not.toMatch(/private|HTTP/);
    expect(report('gen2-rc', 600)).not.toMatch(/gen2|HTTP/);
  });

  it('reports only which known logo is missing, never the resource list', () => {
    const f = stopped(new BootImageRefused('private entry names', { kind: 'missingKernelLogo' }), { check: 'bootPrepare' });
    expect(advice(f).primaryAction).toBe('review');
    const report = diagnosisReport(demoFrame.frame.id, f.diagnosis!);
    expect(report.body).toContain('logo_kernel.bmp');
    expect(report.body).not.toMatch(/private|boot header|\.zip/);
  });

  it('asks one optional question after startup and lets the owner correct or omit the answer', () => {
    const f = explain(new StartupUnconfirmed(), 3, 'verified', true);
    const { session } = show(f);
    const resume = screen.getByRole('button', { name: 'Resume setup' });
    expect(resume.hasAttribute('disabled')).toBe(false);
    fireEvent.click(screen.getByRole('button', { name: 'Startup logo' }));
    expect(screen.getByText(/Give the panel a few minutes, then resume setup/)).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Home screen' }));
    expect(screen.getByText(/Allow USB access/)).toBeTruthy();
    const report = () => { fireEvent.click(screen.getAllByRole('button', { name: 'Report a problem' })[0]!); fireEvent.click(screen.getByRole('button', { name: 'Preview' })); return screen.getByRole('dialog'); };
    const dialog = report();
    expect(dialog.textContent).toContain('owner saw the home screen');
    expect(dialog.textContent).not.toContain('owner saw the startup logo');
    fireEvent.keyDown(dialog, { key: 'Escape' });
    fireEvent.click(screen.getByRole('button', { name: 'Home screen' }));
    expect(screen.getByText(/Optional. You can reconnect/)).toBeTruthy();
    expect(report().textContent).not.toContain('owner saw');
    session.close();
  });
});
