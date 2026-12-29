// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { failureFacts, InstallMeasurement, shareInstalls, sharesInstalls } from '../src/report/installs';
import { initial } from '../src/wizard/state';
import { explain } from '../src/wizard/explain';

const send = vi.fn(async (_url: string, _init: RequestInit) => new Response(null, { status: 204 }));
beforeEach(() => {
  localStorage.clear();
  vi.stubGlobal('location', { origin: 'https://kiln.glassworks.dev', search: '' });
  vi.stubGlobal('fetch', send);
  send.mockClear();
});
afterEach(() => {
  localStorage.clear();
  vi.unstubAllGlobals();
});
describe('optional install counts', () => {
  it('is off initially, ignores simulated attempts and never starts after an opt-in halfway through', async () => {
    expect(sharesInstalls()).toBe(false);
    const attempt = new InstallMeasurement();
    attempt.begin('aqara-s1-plus');
    const run = vi.fn();
    await attempt.readAndroid({ run });
    expect(run).not.toHaveBeenCalled();
    shareInstalls(true);
    attempt.success();
    attempt.begin('aqara-s1-plus', true);
    attempt.success();
    attempt.begin('aqara-s1-plus');
    shareInstalls(false);
    attempt.fail('flash');
    await Promise.resolve();
    expect(send).not.toHaveBeenCalled();
  });
  it('sends one anonymous success and only the observed Android major version', async () => {
    shareInstalls(true);
    const attempt = new InstallMeasurement();
    attempt.begin('sonoff-nspanel-pro-gen2');
    const run = vi.fn().mockResolvedValue({ code: 0, out: '11.0.2\n' });
    await attempt.readAndroid({ run });
    attempt.success();
    attempt.success();
    attempt.fail('flash');
    await Promise.resolve();
    expect(send).toHaveBeenCalledOnce();
    const [url, init] = send.mock.calls[0]!;
    expect(url).toBe('https://gather.glassworks.dev/kiln-stats');
    expect(init).toMatchObject({ credentials: 'omit', referrerPolicy: 'no-referrer', redirect: 'error' });
    expect(init.headers).toEqual({ 'Content-Type': 'application/json' });
    expect(JSON.parse(String(init.body))).toEqual({
      result: 'success',
      frame: 'sonoff-nspanel-pro-gen2',
      android: 11,
      duration: 0,
    });
  });
  it('reports the check and milestone without raw errors, user fields, technical log or timing', async () => {
    shareInstalls(true);
    const s = initial();
    s.putBack = true;
    s.log = ['private text'];
    s.failure = explain(new Error('private text'), 2, 'putBack', false, undefined, 1, {
      check: 'bootInspect',
      loader: 'restored',
    });
    s.progress.phase = 'backup';
    const { phase, code, last } = failureFacts(s);
    const a = new InstallMeasurement();
    a.begin('aqara-s1-plus');
    a.fail(phase, code, last);
    await Promise.resolve();
    expect(JSON.parse(String(send.mock.calls[0]![1].body))).toEqual({
      frame: 'aqara-s1-plus',
      result: 'failure',
      phase: 'backup',
      reason: 'bootInspect',
      last: 'restored',
    });
  });
});
