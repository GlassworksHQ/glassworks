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

/** The frontend build a screen gets when its fake's index couldn't be read: no strings name it, so the screen waits, then
 * is not ready (FrontendStringsGate), never drawn against another release's build. */
export const UNREADABLE_APP = 'unreadable';

/**
 * The run's fake HA across releases (#2882), for device.mjs's `/next`. A switch (lib/fake.mjs: up to minutes, the first
 * start of a release reading its frontend) runs on its own: `/next` answers at once, telling the test to ask again,
 * so no request outlasts the test's read timeout (DeviceParityRun's `http`). The build a screen's strings must come
 * from ([app]) is forgotten with the fake it was read from, and read again until it is known.
 */
export class ReleaseFakes {
  constructor(fake, { start, setup, appOf, app = null, log = () => {} }) {
    Object.assign(this, { fake, start, setup, appOf, app, log });
    this.switching = null;
    this.failure = null;
  }

  /**
   * Settles once no switch is under way: [fake] is then the fake that serves (recovery posts its home to it). Throws
   * when none does: a failed switch stopped the one before, and nothing may post to it.
   */
  async idle() {
    while (this.switching) await this.switching;
    if (!this.fake) throw new Error('no fake HA serves: the last release switch failed');
  }

  /**
   * Teardown: joins a switch under way, then stops whichever fake serves now, the one that switch just started included,
   * so none outlives the run holding its port (#2927 review).
   */
  async stop() {
    while (this.switching) await this.switching;
    const f = this.fake;
    this.fake = null;
    if (f) await f.stop();
  }

  /**
   * `{fake, app}` for a screen of [release] once a fake serves it; null while one starts (the test asks again). A
   * failed start throws, once; the next call starts one again.
   */
  async ready(release) {
    if (this.switching) return null;
    if (this.failure) {
      const e = this.failure;
      this.failure = null;
      throw e;
    }
    // No fake after a failed switch (it stopped the one before): start one, whatever the release.
    if (!this.fake || this.fake.release !== release) {
      this.app = null;
      const from = this.fake ?? { release: null, stop: async () => {} };
      this.switching = switchRelease(from, release, { start: this.start, setup: this.setup, log: this.log })
        .then((next) => { this.fake = next; }, (e) => { this.fake = null; this.failure = e; })
        .finally(() => { this.switching = null; });
      return null;
    }
    if (this.app == null) {
      try {
        this.app = await this.appOf(this.fake);
      } catch (e) {
        this.log(`the fake HA's frontend build couldn't be read (${e.message}): the screen gets none`);
        return { fake: this.fake, app: UNREADABLE_APP };
      }
    }
    return { fake: this.fake, app: this.app };
  }
}
