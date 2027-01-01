// Undo's radio step when the frame agent has stopped trying: only then does Kiln say to restart the panel. Each frame names
// its agent's own reasons, and its tests hold them to the script.
import type { PanelShell } from '@glassworks/adb';
import { describe, expect, it } from 'vitest';
import { RadioNeedsRestart, Steps, restoreRadioOff, type RestoreRadioOptions } from '../src/index';

const GAVE_UP = 'giving up after repeated failures';
const STOPPED = ['no answer from the radio', 'recovery failed, keep power connected and check Gecko'];
const GECKO = 'error off: recovery failed, keep power connected and check Gecko';

/** A panel whose agent answers the status `said` gives for each read, the last one from then on. */
function panel(mode: string, said: string[], fw = '') {
  const cmds: string[] = [];
  let reads = 0;
  const shell = { run: async (cmd: string) => {
    cmds.push(cmd);
    const out = cmd === 'getprop persist.glassworks.radio_mode' ? mode
      : cmd === 'getprop sys.glassworks.radio.status' ? said[Math.min(reads++, said.length - 1)]!
        : cmd === 'getprop sys.glassworks.radio.fw' ? fw
          : cmd === 'getprop sys.glassworks.radio.fw_targets' ? 'stock:abcdef123456:0024'
            : cmd === 'getprop init.svc.glassworks_agent' ? 'running' : '';
    return { out, code: 0 };
  } } as unknown as PanelShell;
  const writes = () => cmds.filter((c) => !c.startsWith('getprop '));
  return { shell, cmds, writes, reads: () => reads };
}
async function undo(p: ReturnType<typeof panel>, opts: RestoreRadioOptions = { stoppedFor: STOPPED }) {
  let slept = 0;
  const error = await restoreRadioOff(p.shell, new Steps(p.shell, () => {}), async (ms) => { slept += ms; }, opts).then(() => undefined, (e: Error) => e);
  return { error, slept };
}

describe('the radio firmware did not go back', () => {
  it('a second Undo says to restart the panel, soon, and asks the radio nothing', async () => {
    const p = panel('off', [GECKO]);
    const { error, slept } = await undo(p);
    expect(error).toBeInstanceOf(RadioNeedsRestart);
    expect(error?.message).toContain('Restart your panel, then try Undo again.');
    expect(slept).toBe(15_000);
    expect(p.writes()).toEqual(['setprop persist.glassworks.radio_mode off']); // no change of mode, no restart of the agent
  });

  it('the first Undo says it as soon as the agent stops', async () => {
    const { error } = await undo(panel('thread', ['ok thread: REST :8081 (leader)', 'applying off: entering Gecko', GECKO]));
    expect(error).toBeInstanceOf(RadioNeedsRestart);
  });

  it('never while the agent works on it, nor for an error it keeps working on or Kiln does not know', async () => {
    const applying = await undo(panel('off', ['applying off: uploading ncp, keep power connected']));
    expect(applying.slept).toBe(90_000);
    for (const why of ['UART busy', 'switch failed, the original firmware is back', 'something new']) {
      const again = await undo(panel('off', [`error off: ${why}`]));
      const first = await undo(panel('thread', ['ok thread', `error off: ${why}`]));
      for (const { error } of [applying, again, first]) {
        expect(error).toBeDefined();
        expect(error).not.toBeInstanceOf(RadioNeedsRestart);
        expect(error?.message).toContain('Keep power connected and retry Undo.');
      }
    }
  });

  it("an old error from before the panel's restart gives way to a radio that is back", async () => {
    expect((await undo(panel('off', [GECKO, GECKO, GECKO, 'ok off']))).error).toBeUndefined();
  });

  it('an error in another mode is not the answer to switching it off', async () => {
    const { error } = await undo(panel('thread', [GECKO.replace('off', 'thread'), GECKO.replace('off', 'thread'), 'applying off', 'ok off']));
    expect(error).toBeUndefined();
  });

  it('an agent that gave up takes no request, in any mode, so Kiln sends none', async () => {
    const p = panel('thread', [`error thread: ${GAVE_UP}`], 'ok silabs-rcp-4.5: APP 4.5.0');
    const { error, slept } = await undo(p, { restartAgent: true, stockFirmware: { appPackage: 'dev.example.app', gaveUp: GAVE_UP } });
    expect(error).toBeInstanceOf(RadioNeedsRestart);
    expect(slept).toBe(0);
    expect(p.writes()).toEqual(['setprop persist.glassworks.radio_mode off']);
  });

  it('a radio held off after an interrupted flash still takes the request', async () => {
    const p = panel('off', ['error off: radio firmware missing after an interrupted flash: flash stock'], 'error stock: interrupted flash');
    await undo(p, { restartAgent: true, stockFirmware: { appPackage: 'dev.example.app', gaveUp: GAVE_UP, fwTimeoutMs: 2_000 } });
    expect(p.writes().some((c) => c.includes('fw-request'))).toBe(true);
  });

  it('a frame that names no reasons reads as before', async () => {
    const { error, slept } = await undo(panel('off', [GECKO]), {});
    expect(error?.message).toContain('Keep power connected and retry Undo.');
    expect(slept).toBe(90_000);
  });
});
