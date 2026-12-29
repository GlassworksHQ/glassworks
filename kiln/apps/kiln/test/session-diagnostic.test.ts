import { describe, expect, it } from 'vitest';
import { initial } from '../src/wizard/state';
import { appDiagnostic, imageDiagnostic, wizardDiagnostic } from '../src/report/sessionDiagnostic';
import { DIAGNOSTICS } from '../src/report/diagnostics';
import { imageDemo } from '../src/device/imageDemo';
import { mirrorEntry } from './mirror-frame';

describe('diagnostic summaries', () => {
  it('uses the image check result and ignores the raw log and error', async () => {
    const { image } = await imageDemo(mirrorEntry, 'image-download-error', true);
    expect(imageDiagnostic(image.state)).toBe('download');
    const failed = image.state.files.find((f) => f.state === 'error');
    if (!failed) throw new Error('expected a failed download');
    failed.error = 'private error details';
    image.state.log.push('private log details');
    const code = imageDiagnostic(image.state);
    expect(code && DIAGNOSTICS[code]).toBe('The image download stopped before Kiln could check the file.');
    await image.download();
    expect(imageDiagnostic(image.state)).toBe('verified');
  });

  it.each([
    ['image-download', 'downloading'],
    ['image-download-bad', 'mismatch'],
    ['flash-error', 'imageWrite'],
    ['flash-error-first-start', 'firstBoot'],
    ['place-undo-error', 'restore'],
    ['place-undo-restart-error', 'restoreRestart'],
    ['place-undo-startup', undefined],
  ] as const)('summarizes %s without the technical log', async (demo, expected) => {
    const { image } = await imageDemo(mirrorEntry, demo, true);
    expect(imageDiagnostic(image.state)).toBe(expected);
  });

  it('keeps the restore restart summary independent of any device name', () => {
    expect(DIAGNOSTICS.restoreRestart).toBe('The device accepted every write. Kiln couldn’t confirm the restart.');
  });

  it('recognizes USB phases and gives connection and release failures priority', () => {
    const state = { screen: 'working' as const, flow: 'install' as const, log: [], phases: [] };
    expect(appDiagnostic({ ...state, phases: [{ step: 'apk', stage: 'install' }] })).toBe('apkInstall');
    expect(appDiagnostic({ ...state, phases: [{ step: 'grant' }] })).toBe('grants');
    expect(appDiagnostic({ ...state, phases: [{ step: 'start' }] })).toBe('launch');
    expect(appDiagnostic({ ...state, screen: 'find', findError: 'unavailable' })).toBe('connection');
    expect(appDiagnostic({ ...state, release: { state: 'error', why: 'unavailable' } })).toBe('release');
    expect(appDiagnostic({ ...state, screen: 'done' })).toBe('done');
  });

  it.each(['backup', 'patch', 'flash', 'verify'] as const)('keeps the last %s phase on failure', (phase) => {
    const s = initial();
    s.progress.phase = phase;
    s.screen = 'error';
    expect(wizardDiagnostic(s)).toBe(phase);
    s.screen = 'done';
    expect(wizardDiagnostic(s)).toBe('done');
  });

  it('uses only known app phases and never turns arbitrary text into a summary', () => {
    expect(appDiagnostic({ screen: 'working', phases: [{ step: 'apk', stage: 'copy' }], log: [] })).toBe('apkCopy');
    expect(appDiagnostic({ screen: 'error', phases: [{ step: 'private details' }], log: ['details'] })).toBeUndefined();
    expect(appDiagnostic({ screen: 'pick', phases: [], log: [], connectError: 'private details' })).toBe('connection');
  });

  it('offers nothing before work starts and distinguishes verification from setup', () => {
    const s = initial();
    expect(wizardDiagnostic(s)).toBeUndefined();
    s.progress.phase = 'verify';
    s.screen = 'firing';
    expect(wizardDiagnostic(s)).toBe('verify');
    s.screen = 'setup';
    expect(wizardDiagnostic(s)).toBe('setup');
    s.setup = { phase: 'wifi', status: '', joining: { ssid: 'Example-Home', step: 'err' } };
    expect(wizardDiagnostic(s)).toBe('wifi');
  });
});
