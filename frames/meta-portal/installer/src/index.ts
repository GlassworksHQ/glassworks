// Meta Portal family installer recipe: thin wrapper around @glassworks/generic-android-installer
// for corded Portal models (8" Mini atlas, 10" omni/aloha, Portal+ cipher/ohana) and battery-powered
// Portal Go (terry, Android 10) on arm64-v8a. Portal TV (ripley) remains excluded.
// No root, no package disabling, no camera grant, no Home chooser fallback, and Meta's Home is saved before
// changing it and restored first on Undo.
import type { PanelShell } from '@glassworks/adb';
import { Steps, dropAdmin, isInstalled, limitReads, mustAnswer } from '@glassworks/app-adb';
import { APPS, currentHome, installGeneric, otherEnabledHome, planInstall } from '@glassworks/generic-android-installer';
import { OwnFrameRefused, Refused, type UsbDebugSteps, type UsbIdentified, type UsbInstallOptions, type UsbInstalled, type UsbPlan, type UsbUndoResult } from '@glassworks/kiln-core';

export type PortalFrameId = 'meta-portal' | 'meta-portal-plus' | 'meta-portal-go';

const META_PORTAL_SETUP = {
  title: 'Meta Horizon Developers: Set up Portal for Android app development',
  href: 'https://developers.meta.com/vr/documentation/android-apps/portal-setup/',
};

/** Allowed `ro.product.model` patterns per Meta Portal family frame (never Portal TV). */
export const PORTAL_MODEL_RE = /^(?:Portal|Portal\s+Mini)$/i;
export const PORTAL_PLUS_MODEL_RE = /^Portal(?:\s+Plus|\+)$/i;
export const PORTAL_GO_MODEL_RE = /^(?:Portal|Portal\s+Go)$/i;

/** Supported Meta Portal codenames (`ro.product.device`), grouped by their Kiln frame. */
export const PORTAL_DEVICES: Readonly<Record<string, { label: string; frame: PortalFrameId; minSdk: number; maxSdk: number; modelRe: RegExp }>> = {
  atlas: { label: 'Meta Portal Mini (8", 2nd gen)', frame: 'meta-portal', minSdk: 29, maxSdk: 29, modelRe: PORTAL_MODEL_RE },
  omni: { label: 'Meta Portal 10" (2nd gen, WD50JM)', frame: 'meta-portal', minSdk: 29, maxSdk: 29, modelRe: PORTAL_MODEL_RE },
  aloha: { label: 'Meta Portal (1st gen)', frame: 'meta-portal', minSdk: 28, maxSdk: 29, modelRe: PORTAL_MODEL_RE },
  cipher: { label: 'Meta Portal+ (14", 2nd gen)', frame: 'meta-portal-plus', minSdk: 29, maxSdk: 29, modelRe: PORTAL_PLUS_MODEL_RE },
  ohana: { label: 'Meta Portal+ (15.6", 1st gen)', frame: 'meta-portal-plus', minSdk: 28, maxSdk: 29, modelRe: PORTAL_PLUS_MODEL_RE },
  terry: { label: 'Meta Portal Go (10", battery)', frame: 'meta-portal-go', minSdk: 29, maxSdk: 29, modelRe: PORTAL_GO_MODEL_RE },
};

const PORTAL_FRAME_META: Readonly<Record<PortalFrameId, { name: string; route: string }>> = {
  'meta-portal': { name: 'Meta Portal', route: '/meta-portal' },
  'meta-portal-plus': { name: 'Meta Portal+', route: '/meta-portal-plus' },
  'meta-portal-go': { name: 'Meta Portal Go', route: '/meta-portal-go' },
};

export const PORTAL_ABI = 'arm64-v8a';
export const PREV_HOME_KEY = 'glassworks_prev_home';
export const RESOLVER_ACTIVITY = 'android/com.android.internal.app.ResolverActivity';

const COMPONENT_RE = /^[\w.]+\/[\w.$]+$/;
const defaultSleep = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));
const firstLine = (s: string) => s.trim().split(/\r?\n/).find((l) => l.trim().length > 0)?.trim() ?? '';

function canonicalComponent(c: string): string {
  const slash = c.indexOf('/');
  if (slash < 0) return c;
  const pkg = c.slice(0, slash);
  const cls = c.slice(slash + 1);
  return cls.startsWith('.') ? `${pkg}/${pkg}${cls}` : c;
}

function sameComponent(a: string | undefined, b: string): boolean {
  return !!a && canonicalComponent(a) === canonicalComponent(b);
}

function failureReason(error: unknown): string {
  if (error instanceof Refused) return error.why;
  return error instanceof Error ? error.message : String(error);
}

const GLASSWORKS_PKGS = new Set<string>([...APPS.map((a) => a.package), 'dev.glassworks.play']);

function isGlassworksComponent(c: string): boolean {
  return c.startsWith('dev.glassworks.') || APPS.some((a) => c.startsWith(`${a.package}/`));
}

function isValidHomeComponent(c: string | undefined): c is string {
  // Android can resolve HOME to this temporary Settings screen while the user's launcher is unavailable.
  return !!c && COMPONENT_RE.test(c) && !sameComponent(c, RESOLVER_ACTIVITY) &&
    !sameComponent(c, 'com.android.settings/.FallbackHome') && !isGlassworksComponent(c);
}

async function readProp(shell: PanelShell, name: string): Promise<string> {
  const res = await shell.run(`getprop ${name}`);
  if (res.code !== 0) {
    throw new Refused(`Kiln couldn't read ${name} from this device (${firstLine(res.out) || `exit ${res.code}`}).`);
  }
  return res.out.trim();
}

export interface PortalIdentity {
  device: string;
  model: string;
  sdk: number;
  abis: string[];
  label: string;
  frame: PortalFrameId;
}

/**
 * Strict read-only guard run before any write: accepts only allowlisted Meta Portal
 * codenames matching [target] (`meta-portal`: `atlas`, `omni`, `aloha`; `meta-portal-plus`: `cipher`, `ohana`;
 * `meta-portal-go`: `terry`), matching Portal model names, supported Android API levels (28-29), and `arm64-v8a`.
 * A Portal belonging to a sibling Portal frame throws `OwnFrameRefused`; Portal TV (`ripley`) and any other
 * mismatch throw `Refused`.
 */
export async function assertPortalIdentity(connection: PanelShell, target: PortalFrameId = 'meta-portal'): Promise<PortalIdentity> {
  const shell = limitReads(connection);
  const device = await readProp(shell, 'ro.product.device');
  const model = await readProp(shell, 'ro.product.model');
  const sdkRaw = await readProp(shell, 'ro.build.version.sdk');
  const abilistRaw = await readProp(shell, 'ro.product.cpu.abilist');
  const sdk = Number(sdkRaw) || 0;
  const abis = abilistRaw.split(',').map((a) => a.trim()).filter(Boolean);

  if (device === 'ripley') {
    throw new Refused('This is a Meta Portal TV (ripley, HDMI box without a touchscreen), which this frame does not support.');
  }
  const spec = Object.hasOwn(PORTAL_DEVICES, device) ? PORTAL_DEVICES[device] : undefined;
  if (!spec || !spec.modelRe.test(model)) {
    throw new Refused(
      `This device reports model "${model || '?'}" and device "${device || '?'}", which is not a supported Meta Portal (8" Mini, 10", Portal Go, or Portal+).`,
    );
  }
  if (spec.frame !== target) {
    const other = PORTAL_FRAME_META[spec.frame];
    throw new OwnFrameRefused(
      { frame: spec.frame, name: other.name, route: other.route },
      `This is a ${spec.label}, which installs from ${other.name} (${other.route}).`,
    );
  }
  if (sdk < spec.minSdk || sdk > spec.maxSdk) {
    const want = spec.minSdk === spec.maxSdk ? `API ${spec.minSdk}` : `API ${spec.minSdk}–${spec.maxSdk}`;
    throw new Refused(`${spec.label} expects Android ${want}, and this device reports API ${sdk || '?'}.`);
  }
  if (!abis.includes(PORTAL_ABI)) {
    throw new Refused(`${spec.label} expects ${PORTAL_ABI}, and this device reports ${abis.join(', ') || 'no ABIs'}.`);
  }
  return { device, model, sdk, abis, label: spec.label, frame: spec.frame };
}

/** How to turn on ADB on a Meta Portal (metadata for UsbIdentified; Kiln uses `prepared` screens). */
export const PORTAL_STEPS: UsbDebugSteps = {
  unlock: {
    path: ['Settings', 'Debug'],
    tap: 'ADB Enabled',
    note: 'Enter your PIN if asked. The switch looks the same on and off; each tap flips it.',
  },
  debugging: [
    {
      path: ['Settings', 'Debug', 'ADB Enabled'],
      when: 'Meta Portal (Android 9–10)',
      note: 'Stay signed in to your Meta account so the Debug menu stays available. ADB turns off when the Portal restarts.',
    },
  ],
  sources: [META_PORTAL_SETUP],
};

/** Every unit on /meta-portal, /meta-portal-plus, or /meta-portal-go is a Meta Portal; no brand picker needed. */
export function identifyMetaPortal(label = 'Meta Portal', frame: PortalFrameId = 'meta-portal'): UsbIdentified {
  return {
    brand: { id: 'meta', name: 'Meta' },
    model: { name: label, frame },
    steps: PORTAL_STEPS,
    // Unverified on real Glassworks bench hardware.
    tested: false,
    pick: false,
  };
}

/** Read-only install plan with strict Portal model guard before anything is written. */
export async function planMetaPortal(shell: PanelShell, apk: Uint8Array, target: PortalFrameId = 'meta-portal'): Promise<UsbPlan> {
  const portal = await assertPortalIdentity(shell, target);
  const plan = await planInstall(limitReads(shell), apk, { allowOwnFrame: target });
  return { ...plan, identified: identifyMetaPortal(portal.label, target) };
}

async function settingsResolves(shell: PanelShell): Promise<{ ok: true; component: string } | { ok: false; reason: string }> {
  const res = await shell.run('cmd package resolve-activity --brief -a android.settings.SETTINGS');
  const last = res.out.trim().split(/\r?\n/).pop()?.trim() ?? '';
  if (res.code === 0 && COMPONENT_RE.test(last) && !sameComponent(last, RESOLVER_ACTIVITY)) {
    return { ok: true, component: last };
  }
  return { ok: false, reason: firstLine(res.out) || `exit ${res.code}` };
}

type SavedHomeRead = { ok: true; value: string | 'none' } | { ok: false; reason: string };

async function readSavedHome(shell: PanelShell): Promise<SavedHomeRead> {
  const res = await shell.run(`settings get secure ${PREV_HOME_KEY}`);
  if (res.code !== 0) return { ok: false, reason: firstLine(res.out) || `exit ${res.code}` };
  const raw = res.out.trim();
  if (raw === 'null') return { ok: true, value: 'none' };
  if (!isValidHomeComponent(raw)) return { ok: false, reason: `saved home "${raw}" is not a valid stock Home component` };
  return { ok: true, value: raw };
}

/** Installing any new launcher can clear Android's Home preference. Require a way back first. */
async function prepareHomeTakeover(shell: PanelShell, sdk: number, steps: Steps): Promise<string> {
  steps.step('Checking Android Settings');
  const settings = await settingsResolves(shell);
  if (!settings.ok) throw new Refused(`Kiln couldn't open Android Settings (${settings.reason}).`);
  steps.detail(settings.component);

  const saved = await readSavedHome(shell);
  if (!saved.ok) throw new Refused(`Could not read the saved Portal Home screen (${saved.reason}).`);
  if (saved.value !== 'none') {
    steps.step('Keeping saved Meta Home screen');
    steps.detail(saved.value);
    return saved.value;
  }
  const home = await currentHome(shell, sdk);
  if (!isValidHomeComponent(home)) throw new Refused(`Could not identify Meta's current Home screen (${home ?? 'none'}).`);

  steps.step('Saving Meta Home screen');
  const put = await shell.run(`settings put secure ${PREV_HOME_KEY} ${home}`);
  if (put.code !== 0) {
    throw new Error(`Could not save Meta's Home screen (${firstLine(put.out) || `exit ${put.code}`}). Glassworks was not installed.`);
  }
  const verify = await readSavedHome(shell);
  if (!verify.ok || verify.value !== home) {
    throw new Error('Could not verify the saved Meta Home screen. Glassworks was not installed.');
  }
  steps.detail(`${home} (verified, will restore on Undo)`);
  return home;
}

async function restoreMetaHome(shell: PanelShell, sdk: number, home: string, steps: Steps): Promise<string> {
  steps.step('Restoring Meta Home screen');
  const set = await shell.run(`cmd package set-home-activity ${home}`);
  if (set.code !== 0 || !/Success/i.test(set.out)) {
    throw new Error(`Could not restore Meta's Home screen (${firstLine(set.out) || `exit ${set.code}`}). Reconnect and run Undo again.`);
  }
  const active = await currentHome(shell, sdk);
  if (!active || !sameComponent(active, home)) {
    throw new Error(`Restoring Meta's Home screen was not confirmed. Android reports ${active ?? 'no Home screen'}. Reconnect and run Undo again.`);
  }
  steps.detail(`Home screen restored: ${active}`);
  return active;
}

/** All three Portal frames use the same installer. Meta's camera service stays active and the app
 * needs no device admin. Never show Android's Home chooser on a Portal. */
export async function installMetaPortal(connection: PanelShell, o: UsbInstallOptions, target: PortalFrameId = 'meta-portal'): Promise<UsbInstalled> {
  const shell = limitReads(connection);
  const portal = await assertPortalIdentity(shell, target);
  const steps = new Steps(shell, o.onStep);
  const keepGrant = (what: string) => what !== 'camera' && what !== 'device-admin';
  let savedHome: string | undefined;
  let restorationAttempted = false;
  let restored: string | undefined;
  const installed = await installGeneric(shell, {
    ...o,
    allowOwnFrame: target,
    grantAllOnInstall: false,
    skipGrants: ['camera', 'device-admin'],
    extraPermissions: [{ what: 'presence', permission: 'android.permission.READ_LOGS' }],
    beforeInstall: async ({ device }) => {
      if (device.sdk !== portal.sdk) throw new Refused('The Android version changed while checking the Portal. Reconnect and try again.');
      savedHome = await prepareHomeTakeover(shell, portal.sdk, steps);
    },
    onSetHomeFailed: async () => {
      if (!savedHome) throw new Error('No saved Portal Home screen.');
      restorationAttempted = true;
      restored = await restoreMetaHome(shell, portal.sdk, savedHome, steps);
      return 'skip-chooser';
    },
    onPhase: phase => {
      o.onPhase?.(phase.step === 'granted' ? { ...phase, grants: phase.grants.filter((g) => keepGrant(g.what)) } : phase);
    },
  }).catch(async (error: unknown) => {
    // A failed start or grant can leave the chooser active before set-home-activity ever runs.
    if (!savedHome || restorationAttempted) throw error;
    try {
      const active = await currentHome(mustAnswer(shell), portal.sdk);
      if (!active || (!isValidHomeComponent(active) && !isGlassworksComponent(active))) {
        await restoreMetaHome(shell, portal.sdk, savedHome, steps);
      }
    } catch (rollbackError) {
      steps.detail(failureReason(rollbackError));
      throw new Error(`${failureReason(error)} Kiln couldn't confirm Meta Home. Reconnect the Portal and choose “Undo install” in Kiln.`, { cause: error });
    }
    throw error;
  });
  return {
    ...installed,
    home: restored ? { ...installed.home, home: restored } : installed.home,
    plan: { ...installed.plan, identified: identifyMetaPortal(portal.label, target) },
    grants: installed.grants.filter((g) => keepGrant(g.what)),
  };
}

/** Reject a lost connection anywhere in Undo. This also guards every policy read inside dropAdmin:
 * a missing or failed dump cannot confirm the app has released its administrator permission. */
function undoShell(connection: PanelShell): PanelShell {
  const strict = mustAnswer(connection);
  return {
    ...strict,
    async run(cmd, signal) {
      const result = await strict.run(cmd, signal);
      // dumpsys can report a missing service or denied access with exit code zero.
      if (cmd === 'dumpsys device_policy' && (result.code !== 0 || !/^[ \t]*Current Device Policy Manager state:/im.test(result.out))) {
        throw new Error('Could not check device admin on this Portal. Reconnect and try Undo again.');
      }
      return result;
    },
  };
}

/** Restore Home before uninstall, then confirm both the package removal and the launcher before
 * deleting the saved value. A disconnected Portal can safely resume Undo with that value intact. */
export async function undoMetaPortal(
  connection: PanelShell,
  o: { onStep?: (step: string, detail?: string) => void; sleep?: (ms: number) => Promise<void> } = {},
  target: PortalFrameId = 'meta-portal',
): Promise<UsbUndoResult> {
  const limited = limitReads(connection);
  const portal = await assertPortalIdentity(limited, target);
  const shell = undoShell(limited);
  const r = new Steps(shell, o.onStep);
  const sleep = o.sleep ?? defaultSleep;
  const sdk = portal.sdk;

  // 1. Read saved Home first (read-only), then check installed apps so missing-backup safety runs before any write.
  const saved = await readSavedHome(shell);
  if (!saved.ok) {
    throw new Error(`Could not read the saved Portal Home screen (${saved.reason}). Nothing was uninstalled.`);
  }
  const installedApps = [];
  for (const app of APPS) {
    if (await isInstalled(shell, app.package)) installedApps.push(app);
  }
  if (saved.value === 'none' && installedApps.length > 0) {
    const other = await otherEnabledHome(shell, GLASSWORKS_PKGS);
    if (other === 'no') {
      throw new Refused(
        'The saved Portal Home screen is missing and Glassworks is the only enabled Home app on this device. Keeping Glassworks installed so it is not left without a home screen.',
      );
    }
    if (other === 'error') {
      const activeHome = await currentHome(shell, sdk);
      if (!isValidHomeComponent(activeHome)) {
        throw new Refused(
          'The saved Portal Home screen is missing and Kiln could not confirm another enabled Home app on this device. Keeping Glassworks installed so it is not left without a home screen.',
        );
      }
    }
  }
  if (saved.value !== 'none') {
    await restoreMetaHome(shell, sdk, saved.value, r);
  }

  // 2 & 3. Drop device admin only if active, uninstall each installed Glassworks app, and confirm it is gone.
  const removed = [];
  for (const app of installedApps) {
    r.step(`Removing ${app.name}`);
    const policy = await shell.run('dumpsys device_policy');
    if (policy.out.includes(`${app.package}/`)) {
      const dropped = await dropAdmin(shell, sleep, app);
      if (!dropped) {
        throw new Error(`${app.name} still holds device admin and could not be removed. Open Glassworks' Device page and choose Remove Glassworks.`);
      }
      r.detail('device admin removed');
    }
    await r.try(`am force-stop ${app.package}`);
    const out = await shell.run(`pm uninstall ${app.package}`);
    if (out.code !== 0 || !/Success/.test(out.out)) {
      throw new Error(`${app.name} could not be uninstalled: ${firstLine(out.out) || `exit ${out.code}`}.`);
    }
    if (await isInstalled(shell, app.package)) {
      throw new Error(`Android reported uninstall success, but ${app.name} (${app.package}) is still installed.`);
    }
    r.detail(`${app.name} uninstalled and confirmed gone`);
    removed.push(app);
  }
  if (!removed.length) r.step('Glassworks is not installed on this Portal.');

  // Removing a launcher can change Android's preferred activity again.
  const finalHome = await currentHome(shell, sdk);
  if (!isValidHomeComponent(finalHome) || (saved.value !== 'none' && !sameComponent(finalHome, saved.value))) {
    throw new Error('Could not confirm the Portal Home screen after Undo. Reconnect and run Undo again.');
  }
  if (saved.value !== 'none') {
    const del = await shell.run(`settings delete secure ${PREV_HOME_KEY}`);
    if (del.code !== 0) {
      throw new Error(`Glassworks was removed, but the saved Home marker could not be cleared (${firstLine(del.out) || `exit ${del.code}`}).`);
    }
    const check = await readSavedHome(shell);
    if (!check.ok || check.value !== 'none') {
      throw new Error(`Glassworks was removed, but clearing the saved Home marker could not be confirmed.`);
    }
  }
  return { removed };
}

/** The outside work each step stands on (kiln-core StepCredits): none, the app and Android's own tools only. */
export const credits = {};
