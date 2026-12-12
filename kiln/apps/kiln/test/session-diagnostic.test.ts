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
    expect(code && DIAGNOSTICS[code]).toBe('The image download failed before Kiln could verify the file.');
    await image.download();
    expect(imageDiagnostic(image.state)).toBe('verified');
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
