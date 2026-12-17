// The HA release each device screen is drawn against (#2882). A case can name the release its references were captured
// with (`"ha": "2026.11"`; capture.mjs --ha); the host compare draws it against that release's references, and the
// device run against that release's fake. The fake serves one release, fixed when it starts (frontend_pin.py reads
// GW_VITRO_PARITY_HA), so the run draws the default release's screens first, then each other release's, and before a
// screen of another release starts the fake again on the same port (the emulator's reverse port and the plan's
// origin stay), serving that one, and checks that it does.
//
// Touches: the fake HA's python3 process (lib/fake.mjs), stopped and started through [switchRelease]'s callers.

/**
 * [screens] in the order the run draws them: [defaultRelease]'s first, then each other release's in the order one of
 * its screens first comes, each release's screens in their own order. [releaseOf] is a screen's release.
 */
export function byRelease(screens, releaseOf, defaultRelease) {
  const order = [defaultRelease];
  for (const s of screens) if (!order.includes(releaseOf(s))) order.push(releaseOf(s));
  return order.flatMap((r) => screens.filter((s) => releaseOf(s) === r));
}

/**
 * The fake serving [release]: [fake] when it does (its `release`), else [fake] stopped and [start](release)'s, given
 * the run's home by [setup](fake), whose reply must say it serves [release] (fakehome.py's `/vitro-parity/home`). A
 * fake that serves another is stopped and the switch fails: the screen would be drawn against the wrong HA.
 */
export async function switchRelease(fake, release, { start, setup, log = () => {} }) {
  if (fake.release === release) return fake;
  await fake.stop();
  const next = await start(release);
  let reply;
  try {
    reply = await setup(next);
  } catch (e) {
    await next.stop();
    throw e;
  }
  if (reply?.release !== release) {
    await next.stop();
    throw new Error(`the fake HA serves HA ${reply?.release}, not ${release}`);
  }
  log(`the fake HA now serves HA ${release} (${reply.ha})`);
  return next;
}

/**
 * The frontend build HA's index ([html], its `/`) names: the hash of its `/frontend_latest/app.<hash>.js`, which Vitro's
 * strings come from (HaFrontend reads the same), or null. After a switch the device run waits until Vitro's strings
 * are that build's, not the cached ones of the release before (DeviceParityRun, FrontendStringsGate).
 */
export function frontendAppOf(html) {
  return /\/frontend_latest\/app\.([0-9a-f]+)\.js/.exec(html)?.[1] ?? null;
}
