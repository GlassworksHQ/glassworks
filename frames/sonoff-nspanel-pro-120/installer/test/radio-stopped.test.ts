// Kiln says "restart your panel" only for the reasons after which the agent holds still. That a restart with the mode off
// makes it try again is proved on the script itself (tools/root/test/radio-cases.sh, with the 120's and Gen 2's image source).
import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { RadioStop } from '@glassworks/app-adb';
import { NSPANEL_APP as app, STOCK_HOME } from '../src/app';
import { RADIO_STOPPED, unprovision } from '../src/provision';
import { SimPanel } from './fakes';

const modes = readFileSync(new URL('../../tools/root/glassworks_modes.sh', import.meta.url), 'utf8');
const radio = readFileSync(new URL('../../tools/root/glassworks_radio.sh', import.meta.url), 'utf8');
/** What zr_off ends with: reached with the mode off only when SONOFF's firmware is on the radio (radio-cases.sh proves it). */
const fromOff = [...(/^zr_off\(\) \{\n([\s\S]*?)^\}/m.exec(radio)?.[1] ?? '').matchAll(/zr_say error off "([^"]+)"/g)].map((m) => m[1]);
const body = /^zr_switch\(\) \{\n([\s\S]*?)^\}/m.exec(modes)?.[1] ?? '';

it('every reason the scripts stop with is either one that asks for a restart, or one that needs none', () => {
  const none = [
    'missing or incorrect $1 image', 'interrupted switch, recovery failed', 'interrupted switch, SONOFF restored', // not on the way to stock
    'mode changed before writing', // the new mode tries by itself
    'switch failed, SONOFF firmware restored', // stock is back: the next look says "ok off"
  ];
  const said = [...body.matchAll(/WHY="([^"]+)"/g)].map((m) => m[1]);
  const fromRecover = /WHY="(switch failed, previous radio firmware running)"/.exec(modes)?.[1];
  expect([...RADIO_STOPPED, ...none].sort()).toEqual([...new Set([...said, fromRecover, ...fromOff])].sort());
  expect(fromOff).toHaveLength(1);
  expect(modes).toContain('*) ZR_FAILED=$WHY; zr_say error "$ZR_LAST_MODE" "$WHY"; return ;;');
});

it.each(RADIO_STOPPED)('a second Undo after "%s" says to restart the panel, and leaves Glassworks there', async (why) => {
  const p = new SimPanel();
  p.installed = true;
  p.props['persist.glassworks.radio_mode'] = 'off';
  p.props['sys.glassworks.radio.status'] = `error off: ${why}`;
  const run = p.run.bind(p);
  // off again is no change of mode, so the agent does nothing
  p.run = async (cmd: string) => (cmd === 'setprop persist.glassworks.radio_mode off' ? { out: '', code: 0 } : run(cmd));
  const e: unknown = await unprovision(p, () => {}, async () => {}, 5_000, 10).catch((x: unknown) => x);
  expect(e).toBeInstanceOf(RadioStop);
  expect((e as RadioStop).advice).toBe('restart');
  expect(p.installed).toBe(true);
  expect(p.calls.some((c) => /ctl\.(re)?start/.test(c))).toBe(false);
});

describe('a second Undo, with the original boot software back', () => {
  // Stock 3.7.0 doesn't ask for adb keys (ro.adb.secure=0), and Kiln goes no further there; `secure`: one that does.
  const second = async (mode: string, installed: boolean, secure = '1') => {
    const p = new SimPanel();
    Object.assign(p.props, { 'ro.adb.secure': secure, 'ro.glassworks.frame.id': '', 'init.svc.glassworks_agent': '', 'sys.glassworks.agent.version': '', 'persist.glassworks.radio_mode': mode });
    p.installed = installed;
    p.home = STOCK_HOME;
    const run = p.run.bind(p);
    p.run = async (cmd: string) => (cmd === `pm list packages -e ${app.package}` ? { out: installed ? `package:${app.package}\n` : '', code: 0 } : run(cmd));
    let radio: string | undefined;
    return unprovision(p, (_s, _d, completed) => { radio ??= completed; }, async () => {}, 5_000, 10).then((r) => `${r.app}, ${radio}`, (e: RadioStop) => e.advice ?? e.message);
  };

  it('finishes when the first one got as far as removing Glassworks', async () => {
    expect(await second('off', false)).toBe('removed, controller-unconfirmed');
  });

  it('is refused before the radio is looked at, on software that takes any computer over adb', async () => {
    expect(await second('off', false, '0')).toMatch(/authenticated USB debugging/);
  });

  it('asks for Glassworks when the first one skipped that step, or left the radio in a role', async () => {
    expect(await second('off', true)).toBe('reinstall');
    expect(await second('thread', false)).toBe('reinstall');
  });
});
