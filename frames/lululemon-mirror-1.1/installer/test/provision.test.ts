// Undo's Remove Glassworks over adb: the Mirror's apps back on first, then Glassworks gone, turned off, or said to be on.
import { describe, expect, it } from 'vitest';
import type { PanelShell } from '@glassworks/adb';
import { MIRROR11_APP, VENDOR_APPS } from '../src/app';
import { unprovision } from '../src/provision';

const PKG = MIRROR11_APP.package;
function mirror(answers: Record<string, { out: string; code: number }>) {
  const cmds: string[] = [];
  const p: PanelShell = { push: async () => {}, run: async (cmd) => { cmds.push(cmd); return answers[cmd] ?? { out: '', code: 0 }; } };
  return { p, cmds };
}
const run = (p: PanelShell) => unprovision(p, () => {}, async () => {});

describe('Mirror 1.1 unprovision', () => {
  it('turns every Mirror app back on, then removes Glassworks', async () => {
    const { p, cmds } = mirror({ [`pm uninstall ${PKG}`]: { out: 'Success\n', code: 0 } });
    expect((await run(p)).app).toBe('removed');
    for (const v of VENDOR_APPS) expect(cmds.indexOf(`pm enable ${v}`)).toBeLessThan(cmds.indexOf(`pm uninstall ${PKG}`));
    expect(cmds.filter((c) => c.startsWith('pm enable'))).toHaveLength(VENDOR_APPS.length);
  });

  it('a second try after a lost connection finds it already gone', async () => {
    const { p } = mirror({ [`pm uninstall ${PKG}`]: { out: 'Failure [DELETE_FAILED_INTERNAL_ERROR]\n', code: 1 }, [`pm path ${PKG}`]: { out: '', code: 1 } });
    expect((await run(p)).app).toBe('removed');
  });

  it.each([
    ['Android says so', { [`pm disable-user --user 0 ${PKG}`]: { out: `Package ${PKG} new state: disabled-user\n`, code: 0 } }],
    ['it is on the list of disabled apps', { [`pm list packages -d ${PKG}`]: { out: `package:${PKG}\n`, code: 0 } }],
  ])('says turned off only when it is: %s', async (_how, more) => {
    const { p } = mirror({ [`pm uninstall ${PKG}`]: { out: 'Failure\n', code: 1 }, [`pm path ${PKG}`]: { out: `package:/data/app/${PKG}/base.apk\n`, code: 0 }, ...more });
    expect((await run(p)).app).toBe('disabled');
  });

  it('when neither removing nor turning it off works, says it is still on', async () => {
    const { p } = mirror({
      [`pm uninstall ${PKG}`]: { out: 'Failure\n', code: 1 }, [`pm path ${PKG}`]: { out: `package:/data/app/${PKG}/base.apk\n`, code: 0 },
      [`pm disable-user --user 0 ${PKG}`]: { out: 'Error: failed\n', code: 1 },
    });
    expect(await run(p)).toEqual({ app: 'running', note: 'Glassworks could not be removed or turned off.' });
  });

  it('a connection lost while it looks is an error, not "removed"', async () => {
    const { p } = mirror({ [`pm uninstall ${PKG}`]: { out: '', code: -1 }, [`pm path ${PKG}`]: { out: '', code: -1 } });
    await expect(run(p)).rejects.toThrow('the connection ended');
  });
});
