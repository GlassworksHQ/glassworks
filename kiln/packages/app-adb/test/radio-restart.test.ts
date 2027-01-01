// Undo's radio step. The agent writes the radio's firmware by itself, also right after a start, so Kiln may only say to
// restart the panel when the agent is known to have stopped. Each frame names its agent's own reasons, and its tests hold
// them to the script.
import type { PanelShell } from '@glassworks/adb';
import { describe, expect, it } from 'vitest';
import { RadioStop, Steps, restoreRadioOff, type RestoreRadioOptions } from '../src/index';

const GAVE_UP = 'giving up after repeated failures';
const STOPPED = ['no answer from the radio', 'recovery failed, keep power connected and check Gecko'];
const GECKO = 'error off: recovery failed, keep power connected and check Gecko';
const APP = 'dev.example.app';
const STOCK = { appPackage: APP, gaveUp: [GAVE_UP, 'unknown mode'] };

interface Says {
  mode?: string; status?: string; fw?: string; targets?: string;
  /** The panel won't take the request over adb. */
  refuses?: string; booted?: string; agent?: string; writer?: string;
  /** What the boot image's loader set: empty on the original boot image. */
  frame?: string;
  /** `pm list packages -e`: Glassworks there and on, unless this says otherwise. */
  app?: 'there' | 'gone' | 'fails';
  /** The connection is gone from here on. */
  lost?: string;
}
/** A panel by the clock: what it says from each second on. Time passes only while Kiln waits. */
async function undo(timeline: Record<number, Says>, opts: RestoreRadioOptions = { stoppedFor: STOPPED, app: APP }) {
  let ms = 0;
  let set: string | undefined;
  const cmds: string[] = [];
  const now = (): Says => Object.assign({ booted: '1', agent: 'running', frame: 'a-frame' }, ...Object.entries(timeline).filter(([s]) => Number(s) * 1000 <= ms).map(([, x]) => x));
  const shell = { run: async (cmd: string) => {
    cmds.push(cmd);
    const x = now();
    if (x.lost) throw new Error(x.lost);
    if (x.refuses && cmd.startsWith('su -c ')) return { out: 'su: not allowed', code: 1 };
    if (cmd === 'setprop persist.glassworks.radio_mode off') set = 'off';
    if (cmd === `pm list packages -e ${APP}`) {
      if (x.app === 'fails') return { out: 'cmd: Can\'t find service: package', code: 20 };
      return { out: `package:${APP}.other\n${x.app === 'gone' ? '' : `package:${APP}\n`}`, code: 0 };
    }
    const out = ({
      'getprop persist.glassworks.radio_mode': set ?? x.mode, 'getprop sys.glassworks.radio.status': x.status, 'getprop sys.glassworks.radio.fw': x.fw,
      'getprop sys.glassworks.radio.fw_targets': x.targets ?? 'stock:abcdef123456:0024', 'getprop init.svc.glassworks_agent': x.agent,
      'getprop sys.boot_completed': x.booted, 'getprop sys.writer': x.writer, 'getprop ro.glassworks.frame.id': x.frame,
    } as Record<string, string | undefined>)[cmd] ?? '';
    return { out: `${out}\n`, code: 0 };
  } } as unknown as PanelShell;
  let radio: string | undefined;
  const error = await restoreRadioOff(shell, new Steps(shell, () => {}), async (d) => { ms += d; }, opts).then((x) => { radio = x; return undefined; }, (e: Error) => e);
  const stop = error instanceof RadioStop ? error : undefined;
  return { error, radio, advice: stop?.advice, mayWrite: stop?.mayWrite, seconds: ms / 1000, writes: cmds.filter((c) => !/^(getprop|pm list) /.test(c)) };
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
    expect(r).toMatchObject({ error: undefined, radio: 'restored', seconds: 95, writes: [OFF] });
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

  it.each(['stopped', ''])('an agent that does not run 90 s after Android is up comes back with a restart (init says "%s")', async (agent) => {
    expect(await undo({ 0: { ...starting, booted: '1', agent } })).toMatchObject({ advice: 'restart', mayWrite: false, seconds: 90 });
    const slow = await undo({ 0: { ...starting, agent }, 30: { booted: '1' } });
    expect(slow).toMatchObject({ advice: 'restart', seconds: 120 });
    expect(slow.error?.message).toContain(`(Android up, agent ${agent || 'never started'})`);
  });

  it('a slow start takes nothing from the time the agent gets', async () => {
    expect(await undo({ 0: starting, 88: { booted: '1' }, 100: { agent: 'running', status: 'ok off' } })).toMatchObject({ error: undefined, seconds: 100 });
  });

  it("a radio that was never switched doesn't wait, but for Android", async () => {
    expect(await undo({ 0: { booted: '1', agent: '' } })).toMatchObject({ error: undefined, seconds: 0, writes: [] });
    expect(await undo({ 0: { mode: 'off', status: 'ok off' } })).toMatchObject({ error: undefined, seconds: 0, writes: [] });
  });
});

describe('the boot software is the original again', () => {
  const stock: Says = { frame: '', agent: '', status: '' };

  it('and still starting: Undo goes on once Android is up, without waiting for an agent that never comes', async () => {
    expect(await undo({ 0: { ...stock, booted: '' }, 20: { booted: '1' } })).toMatchObject({ error: undefined, seconds: 25, writes: [] });
    // persist.* is read from storage partway through the start: what it says then counts
    expect(await undo({ 0: { ...stock, booted: '' }, 10: { mode: 'thread' }, 20: { booted: '1' } })).toMatchObject({ advice: 'reinstall', seconds: 25 });
  });

  it('a Glassworks boot image says so before Android is up, so its agent is waited for, however late it comes', async () => {
    expect(await undo({ 0: { booted: '', agent: '' }, 20: { booted: '1' }, 60: { agent: 'running' }, 62: { status: 'applying off: entering Gecko' }, 90: { status: 'ok off' } }))
      .toMatchObject({ error: undefined });
    const r = await undo({ 0: { mode: 'off', booted: '', agent: '' }, 20: { booted: '1' }, 60: { agent: 'running' }, 62: { status: 'applying off: entering Gecko' }, 90: { status: 'ok off' } });
    expect(r).toMatchObject({ error: undefined, seconds: 90, writes: [OFF] });
  });

  it('a loader that failed sets no frame id, but init starts the agent a moment later: waited for too', async () => {
    expect(await undo({ 0: { mode: 'off', frame: '', agent: '', booted: '' }, 20: { booted: '1' }, 23: { agent: 'running' }, 40: { status: 'ok off' } }))
      .toMatchObject({ error: undefined, seconds: 40, writes: [OFF] });
  });

  it('with a role left over from before: the radio needs Glassworks again', async () => {
    const r = await undo({ 0: { ...stock, mode: 'thread', app: 'gone' } });
    expect(r).toMatchObject({ advice: 'reinstall', mayWrite: false, seconds: 5, writes: [] });
    expect(r.error?.message).toContain('Install Glassworks again, then try Undo again.');
  });

  it('with "off" left over and the app gone, Undo goes on, but nothing confirms the radio', async () => {
    expect(await undo({ 0: { ...stock, mode: 'off', app: 'gone' } })).toMatchObject({ error: undefined, radio: 'unconfirmed', seconds: 5, writes: [] });
  });

  it.each(['there', 'fails'] as const)('with "off" left over and the app %s: the radio step may have been skipped, so Glassworks is needed again', async (app) => {
    expect(await undo({ 0: { ...stock, mode: 'off', app } })).toMatchObject({ advice: 'reinstall', mayWrite: false });
  });
});

describe('an agent that flashes on request', () => {
  const opts: RestoreRadioOptions = { restartAgent: true, stockFirmware: STOCK, mayRestart: async (run) => (await run('getprop sys.writer')).out.trim() !== 'checking' };
  const quit: Says = { mode: 'thread', status: `error thread: ${GAVE_UP}`, fw: 'ok other-rcp: APP 4.5.0' };
  const requested = (w: string[]) => w.some((c) => c.includes('fw-request'));

  it('that gave up takes no request, in any mode, so Kiln sends none', async () => {
    expect(await undo({ 0: quit }, opts)).toMatchObject({ advice: 'restart', seconds: 5, writes: [OFF] }); // the next start reads the mode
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

  it('that does not know the mode sleeps before it says anything about the firmware: off first, then the restart', async () => {
    expect(await undo({ 0: { mode: 'zigbee_new', status: 'error zigbee_new: unknown mode', fw: '' } }, opts)).toMatchObject({ advice: 'restart', seconds: 5, writes: [OFF] });
  });

  it('that cannot be handed the request: the same image from Home Assistant', async () => {
    const r = await undo({ 0: { mode: 'off', status: 'ok off', fw: 'ok other-rcp: APP 4.5.0', refuses: '1' } }, opts);
    expect(r).toMatchObject({ advice: 'flash', mayWrite: false });
    expect(r.error?.message).toMatch(/In Home Assistant, choose the original image.*Then try Undo again\.$/);
  });

  it('names its images a moment after the firmware: waited for, then asked', async () => {
    const r = await undo({ 0: { mode: 'off', status: '', fw: '', targets: '' }, 1: { status: 'applying off', fw: 'ok other-rcp: APP 4.5.0' }, 3: { targets: 'stock:abcdef123456:0024' }, 40: { fw: 'ok stock: APP 0024', status: 'ok off' } }, opts);
    expect(r.error).toBeUndefined();
    expect(requested(r.writes)).toBe(true);
  });

  it('with no original image on the panel after all: a factory reset goes on without the radio, and nothing is being written', async () => {
    const r = await undo({ 0: { mode: 'off', status: 'ok off', fw: 'ok other-rcp: APP 4.5.0', targets: 'other-rcp:112233445566:4.5.0' } }, opts);
    expect(r).toMatchObject({ advice: 'noImage', mayWrite: false, seconds: 15, writes: [] });
    expect(r.error?.message).toMatch(/Use a factory reset to go on\..*the radio keeps its current firmware/);
    expect(r.error?.message).not.toMatch(/Home Assistant/); // it has that image from the same place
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

describe('an install on a device whose agent writes its radio', () => {
  const app = { package: APP, activity: `${APP}/.Main` };
  const put = async (radioAgent: boolean, says: Record<string, string>, lost?: string) => {
    const p = { run: async (cmd: string) => {
      if (lost && cmd.startsWith('pm ')) throw new Error(lost);
      return { out: says[cmd] ?? '', code: 0 };
    } } as unknown as PanelShell;
    return new Steps(p, () => {}, radioAgent).ensureOn(app).then(() => '', (e: Error) => e.message);
  };
  const SVC = 'getprop init.svc.glassworks_agent', ID = 'getprop ro.glassworks.frame.id';

  it.each([['runs', { [SVC]: 'running', [ID]: 'a-frame' }], ['is started again', { [SVC]: 'restarting', [ID]: 'a-frame' }], ['has not started yet', { [SVC]: '', [ID]: 'a-frame' }]] as [string, Record<string, string>][],
  )('Android keeps Glassworks off while the agent %s: no restart', async (_, says) => {
    const m = await put(true, says);
    expect(m).toMatch(/^Leave the panel on and plugged in, then try again in a few minutes\. Android keeps Glassworks turned off/);
    expect(m).not.toMatch(/[Rr]estart|cable|[Rr]econnect/);
  });

  it.each([['stopped', { [SVC]: 'stopped', [ID]: 'a-frame' }], ['not in the boot software', { [SVC]: '', [ID]: '' }]] as [string, Record<string, string>][],
  )('with the agent %s, a restart is safe', async (_, says) => {
    expect(await put(true, says)).toMatch(/^Restart the panel, then try again\. Android keeps Glassworks turned off/);
  });

  it('a lost connection says nothing of the cable; other devices read as before', async () => {
    expect(await put(true, {}, 'gone')).toMatch(/^Leave the panel on and plugged in/);
    expect(await put(false, {}, 'gone')).toMatch(/^Check the cable, then try again\./);
    expect(await put(false, { [SVC]: 'running' })).toMatch(/^Restart the panel/);
  });
});
