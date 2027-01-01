// Kiln says "restart your panel" only for the reasons after which the agent holds still. That a restart with the mode off
// makes it try again is proved on the script itself (tools/root/test/radio-cases.sh, with the 120's and Gen 2's image source).
import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';
import { RadioStop } from '@glassworks/app-adb';
import { RADIO_STOPPED, unprovision } from '../src/provision';
import { SimPanel } from './fakes';

const modes = readFileSync(new URL('../../tools/root/glassworks_modes.sh', import.meta.url), 'utf8');
const body = /^zr_switch\(\) \{\n([\s\S]*?)^\}/m.exec(modes)?.[1] ?? '';

it('every reason zr_switch stops with is either one that asks for a restart, or one that needs none', () => {
  const none = [
    'missing or incorrect $1 image', 'interrupted switch, recovery failed', 'interrupted switch, SONOFF restored', // not on the way to stock
    'mode changed before writing', // the new mode tries by itself
    'switch failed, SONOFF firmware restored', // stock is back: the next look says "ok off"
  ];
  const said = [...body.matchAll(/WHY="([^"]+)"/g)].map((m) => m[1]);
  const fromRecover = /WHY="(switch failed, previous radio firmware running)"/.exec(modes)?.[1];
  expect([...RADIO_STOPPED, ...none].sort()).toEqual([...new Set([...said, fromRecover])].sort());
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
