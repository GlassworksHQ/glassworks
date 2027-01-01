// Undo's radio step. The agent writes the radio's firmware by itself, also right after a start, so Kiln may only say to
// restart the panel when the agent is known to have stopped. Each frame names its agent's own reasons, and its tests hold
// them to the script.
import type { PanelShell } from '@glassworks/adb';
import { describe, expect, it } from 'vitest';
import { RadioStop, Steps, restoreRadioOff, type RestoreRadioOptions } from '../src/index';

const GAVE_UP = 'giving up after repeated failures';
const STOPPED = ['no answer from the radio', 'recovery failed, keep power connected and check Gecko'];
const GECKO = 'error off: recovery failed, keep power connected and check Gecko';
const STOCK = { appPackage: 'dev.example.app', gaveUp: GAVE_UP };

interface Says {
  mode?: string; status?: string; fw?: string; booted?: string; agent?: string; writer?: string;
  /** The connection is gone from here on. */
  lost?: string;
}
/** A panel by the clock: what it says from each second on. Time passes only while Kiln waits. */
async function undo(timeline: Record<number, Says>, opts: RestoreRadioOptions = { stoppedFor: STOPPED }) {
  let ms = 0;
  let set: string | undefined;
  const cmds: string[] = [];
  const now = (): Says => Object.assign({ booted: '1', agent: 'running' }, ...Object.entries(timeline).filter(([s]) => Number(s) * 1000 <= ms).map(([, x]) => x));
  const shell = { run: async (cmd: string) => {
    cmds.push(cmd);
    const x = now();
    if (x.lost) throw new Error(x.lost);
    if (cmd === 'setprop persist.glassworks.radio_mode off') set = 'off';
    const out = ({
      'getprop persist.glassworks.radio_mode': set ?? x.mode, 'getprop sys.glassworks.radio.status': x.status, 'getprop sys.glassworks.radio.fw': x.fw,
      'getprop sys.glassworks.radio.fw_targets': 'stock:abcdef123456:0024', 'getprop init.svc.glassworks_agent': x.agent,
      'getprop sys.boot_completed': x.booted, 'getprop sys.writer': x.writer,
    } as Record<string, string | undefined>)[cmd] ?? '';
    return { out: `${out}\n`, code: 0 };
  } } as unknown as PanelShell;
  const error = await restoreRadioOff(shell, new Steps(shell, () => {}), async (d) => { ms += d; }, opts).then(() => undefined, (e: Error) => e);
  const stop = error instanceof RadioStop ? error : undefined;
  return { error, advice: stop?.advice, mayWrite: stop?.mayWrite, seconds: ms / 1000, writes: cmds.filter((c) => !c.startsWith('getprop ')) };
}
const OFF = 'setprop persist.glassworks.radio_mode off';

describe('the agent stopped trying', () => {
  it('a second Undo says to restart the panel, and asks the radio nothing', async () => {
    const r = await undo({ 0: { mode: 'off', status: GECKO } });
    expect(r).toMatchObject({ advice: 'restart', mayWrite: false, seconds: 45, writes: [OFF] }); // no change of mode, no restart of the agent
    expect(r.error?.message).toContain('Restart your panel, then try Undo again.');
  });

  it('the first Undo says it as soon as the agent stops', async () => {
    expect(await undo({ 0: { mode: 'thread', status: 'ok thread: REST :8081 (leader)' }, 3: { status: 'applying off: entering Gecko' }, 40: { status: GECKO } }))
      .toMatchObject({ advice: 'restart', seconds: 40 });
  });

  it('an old status stands while a new agent takes its first look: 31 s later it writes, and Kiln waits for it', async () => {
    expect(await undo({ 0: { mode: 'off', status: GECKO }, 31: { status: 'applying off: uploading ncp, keep power connected' }, 70: { status: 'ok off' } }))
      .toMatchObject({ error: undefined, seconds: 70 });
  });

  it('an error in another mode is not the answer to switching it off', async () => {
    expect((await undo({ 0: { mode: 'thread', status: GECKO.replace('off', 'thread') }, 50: { status: 'applying off' }, 60: { status: 'ok off' } })).error).toBeUndefined();
  });
});

describe('Kiln never says to restart while the agent writes, or may', () => {
  it.each(['UART busy', 'switch failed, the original firmware is back', 'something new'])('an error it keeps working on, or Kiln does not know: %s', async (why) => {
    for (const r of [await undo({ 0: { mode: 'off', status: `error off: ${why}` } }), await undo({ 0: { mode: 'thread', status: 'ok thread' }, 2: { status: `error off: ${why}` } })]) {
      expect(r).toMatchObject({ advice: 'wait', mayWrite: true });
      expect(r.error?.message).not.toMatch(/[Rr]estart|cable|[Uu]nplug|[Rr]econnect/);
    }
  });

  it('a frame that names no reasons', async () => {
    expect(await undo({ 0: { mode: 'off', status: GECKO } }, {})).toMatchObject({ advice: 'wait', seconds: 90 });
  });

  it('a write that takes longer than Kiln waits', async () => {
    expect(await undo({ 0: { mode: 'off', status: 'applying off: uploading ncp, keep power connected' } })).toMatchObject({ advice: 'wait', seconds: 90 });
  });

  it.each([['while it waits for the agent', { 0: { mode: 'off', booted: '', agent: '' }, 7: { lost: 'The device was disconnected.' } }],
    ['while the agent writes', { 0: { mode: 'off', status: 'applying off: uploading ncp' }, 7: { lost: 'The device was disconnected.' } }]] as [string, Record<number, Says>][],
  )('the connection is lost %s', async (_, timeline) => {
    const r = await undo(timeline);
    expect(r).toMatchObject({ advice: 'wait', mayWrite: true, seconds: 7 });
    expect(r.error?.message).toBe('The device was disconnected. Leave your panel on and plugged in, then try Undo again in a few minutes. Glassworks may still be putting the original radio firmware back.');
    expect(r.error?.cause).toBeInstanceOf(Error);
  });

  it('a connection that was never there stays the connection error it was', async () => {
    const { error } = await undo({ 0: { lost: 'not connected' } });
    expect(error).not.toBeInstanceOf(RadioStop);
    expect(error?.message).toBe('not connected');
  });
});

describe('Try again right after the restart, before the agent runs', () => {
  const starting: Says = { mode: 'off', status: '', booted: '', agent: '' };

  it('waits for Android and the agent, then for the firmware the agent puts back by itself', async () => {
    const r = await undo({ 0: starting, 34: { booted: '1' }, 36: { agent: 'running' }, 60: { status: 'applying off: uploading ncp, keep power connected' }, 95: { status: 'ok off' } });
    expect(r).toMatchObject({ error: undefined, seconds: 95, writes: [OFF] });
  });

  it('Android is up, and the agent starts a moment later', async () => {
    expect(await undo({ 0: { ...starting, booted: '1' }, 2: { agent: 'running' }, 5: { status: 'ok off' } })).toMatchObject({ error: undefined, seconds: 5 });
  });

  it('a boot that never completes says to wait for it, never to restart', async () => {
    const r = await undo({ 0: starting });
    expect(r).toMatchObject({ advice: 'booting', mayWrite: true, seconds: 90, writes: [] });
    expect(r.error?.message).toContain('until it has finished starting');
    expect(r.error?.message).not.toMatch(/[Rr]estart|cable|[Uu]nplug/);
  });

  it('an agent that init keeps starting again may run any moment: leave the panel on', async () => {
    expect(await undo({ 0: { ...starting, booted: '1', agent: 'restarting' } })).toMatchObject({ advice: 'booting', mayWrite: true, seconds: 90 });
  });

  it('a stopped agent comes back with a restart; one this boot never had needs Glassworks again', async () => {
    expect(await undo({ 0: { ...starting, booted: '1', agent: 'stopped' } })).toMatchObject({ advice: 'restart', mayWrite: false, seconds: 90 });
    expect(await undo({ 0: { ...starting, booted: '1' } })).toMatchObject({ advice: 'reinstall', mayWrite: false, seconds: 90 });
  });

  it("a radio that was never switched doesn't wait, but for Android", async () => {
    expect(await undo({ 0: { booted: '1', agent: '' } })).toMatchObject({ error: undefined, seconds: 0, writes: [] });
    expect(await undo({ 0: { mode: 'off', status: 'ok off' } })).toMatchObject({ error: undefined, seconds: 0, writes: [] });
  });
});

describe('an agent that flashes on request', () => {
  const opts: RestoreRadioOptions = { restartAgent: true, stockFirmware: STOCK, noRestartWhile: { prop: 'sys.writer', states: ['checking'] } };
  const quit: Says = { mode: 'thread', status: `error thread: ${GAVE_UP}`, fw: 'ok other-rcp: APP 4.5.0' };
  const requested = (w: string[]) => w.some((c) => c.includes('fw-request'));

  it('that gave up takes no request, in any mode, so Kiln sends none', async () => {
    expect(await undo({ 0: quit }, opts)).toMatchObject({ advice: 'restart', seconds: 5, writes: [] });
  });

  it('that gave up before it was started again is asked', async () => {
    const r = await undo({ 0: quit, 3: { status: 'applying thread' }, 6: { fw: 'ok stock: APP 0024', status: 'ok off' } }, opts);
    expect(r.error).toBeUndefined();
    expect(requested(r.writes)).toBe(true);
  });

  it('that gave up while something else on the panel is written: leave it on', async () => {
    expect(await undo({ 0: { ...quit, writer: 'checking' } }, opts)).toMatchObject({ advice: 'wait', mayWrite: true });
  });

  it('with a radio held off after an interrupted flash still takes the request', async () => {
    const r = await undo({ 0: { mode: 'off', status: 'error off: radio firmware missing after an interrupted flash: flash stock', fw: 'error stock: interrupted flash' } }, opts);
    expect(requested(r.writes)).toBe(true);
    expect(r.advice).toBe('wait');
  });

  it("that hasn't said which firmware the radio has is not taken for one with the original", async () => {
    const r = await undo({ 0: { mode: 'off', status: '', fw: '', booted: '', agent: '' }, 20: { booted: '1', agent: 'running', status: 'applying off' }, 22: { fw: 'ok other-rcp: APP 4.5.0' }, 60: { fw: 'ok stock: APP 0024', status: 'ok off' } }, opts);
    expect(r.error).toBeUndefined();
    expect(requested(r.writes)).toBe(true);
    expect(r.writes).not.toContain('setprop ctl.restart glassworks_agent');
  });

  it('that restores an interrupted flash at its start is left to finish: no request on top, no restart', async () => {
    const r = await undo({ 0: { mode: 'off', status: '', fw: '', agent: 'running' }, 1: { status: 'applying off', fw: 'flashing stock: the flash was interrupted' }, 50: { fw: 'error other-rcp: the flash was interrupted; restored stock (APP 0024)', status: 'ok off' } }, opts);
    expect(r).toMatchObject({ error: undefined, seconds: 50, writes: [] });
    expect(await undo({ 0: { mode: 'off', status: 'applying off', fw: 'flashing stock: 10%' } }, opts)).toMatchObject({ advice: 'wait', writes: [] });
  });
});
