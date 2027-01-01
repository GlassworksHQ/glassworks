// Whether a frame's own install ran on a device: on a frame whose install backs up the boot image and writes ours, set-up
// only goes on then. Without it the app would go onto the maker's software, with no backup to go back to. Read-only.
//
// Only our boot image can leave these marks, and they are gone once the original one is back: the loader's frame id, set
// before Android starts, whatever became of the app; or a service of ours that init started, which init names by itself.
// The app is no mark: it can be there alone. Nor is a saved setting, which stays on the device after Undo.
import type { PanelShell } from '@glassworks/adb';
import { kilnText as t } from '../i18n/kiln';

export const FRAME_ID_PROP = 'ro.glassworks.frame.id';
/**
 * Init has a state for a service only once it started it: the frame agent's, also when its loader couldn't say the frame id.
 * On a frame whose glassworks.rc starts the agent only with the frame id set, it adds nothing to that.
 */
const AGENT_PROP = 'init.svc.glassworks_agent';

/** One read. */
const READ_MS = 8_000;
const LOOK_MS = 1_000;
/** How long Android may take to finish starting, in looks. Our services start only then. */
const STARTING = 90;
/** Looks once it has: a panel picked right at that moment may not have started them yet. */
const STARTED = 4;

/** The device doesn't show that the frame's own install ran on it: nothing goes to it. `app`: our app is on it all the same. */
export class NeedsInstall extends Error {
  constructor(readonly app: boolean) { super('the install didn\'t run on this device, as far as Kiln can tell'); this.name = 'NeedsInstall'; }
}

/**
 * False when nothing shows it, which includes a device that doesn't finish starting. Throws when the device doesn't answer:
 * that says nothing about it. `older`: what the frame's boot images from before the frame id leave instead. `going`: false
 * once nobody waits for the answer.
 */
export async function ownInstallRan(p: Pick<PanelShell, 'run'>, frame: { id: string; older?: readonly string[] }, o: { sleep(ms: number): Promise<void>; going(): boolean }): Promise<boolean> {
  const prop = async (name: string) => {
    const r = await p.run(`getprop ${name}`, AbortSignal.timeout(READ_MS));
    if (r.code !== 0) throw new Error(t('detect.unverified'));
    return r.out.trim();
  };
  const marked = async () => {
    if (await prop(FRAME_ID_PROP) === frame.id) return true;
    for (const name of [AGENT_PROP, ...(frame.older ?? [])]) if (await prop(name)) return true;
    return false;
  };
  for (let looks = 1, started = 0; o.going(); looks++) {
    const up = await prop('sys.boot_completed') === '1'; // before the marks: what starts in between still counts
    if (await marked()) return true;
    if (up) started++;
    if (started >= STARTED || looks >= STARTING) return false;
    await o.sleep(LOOK_MS);
  }
  return false;
}
