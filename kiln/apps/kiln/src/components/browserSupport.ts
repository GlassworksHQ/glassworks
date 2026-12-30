'use client';
// Feature-based browser capability checks for Kiln (never sniffing browser names).
// Checks WebUSB (plus Web Serial when a frame's current route needs `transport: "serial"`),
// secure context (HTTPS/localhost), and phone-sized touch form factor so browsers without the
// required APIs open the reading guide, while phone-sized touch handhelds with WebUSB visiting
// computer-targeted panels default to the guide with a one-click "Open the installer" override
// (never interrupting a touch laptop, Chromebook in tablet mode, or an active session).
import { INSTALLERS } from '@glassworks/frames/catalog';
import { useEffect, useState, useSyncExternalStore } from 'react';
import { stripBase } from '../basePath';

const DEMO_ON = () => process.env.NODE_ENV === 'development' || process.env.NEXT_PUBLIC_KILN_DEMO === '1';

const SETUP_SUBPATH = /^\/(set-up(\/|$)|done(\/|$)|resume(\/|$))/;

/** True when `path` is a post-install set-up route (which only talks to Glassworks over WebUSB ADB). */
function isSetUpPath(frameId: string, path?: string): boolean {
  if (!path) return false;
  const route = INSTALLERS[frameId]?.route;
  if (!route) return false;
  const clean = stripBase(path);
  if (!clean.startsWith(route)) return false;
  return SETUP_SUBPATH.test(clean.slice(route.length));
}

/** True when the frame's current route needs Web Serial (`transport: "serial"`). Post-install `/set-up` only needs ADB. */
export function frameNeedsSerial(frameId: string, path?: string): boolean {
  if (isSetUpPath(frameId, path)) return false;
  const flows = INSTALLERS[frameId]?.flows;
  if (!flows) return false;
  return Object.values(flows).some((flow) => flow.steps.some((step) => step.transport === 'serial'));
}

/** True when the frame declares an on-device APK install path (`onDevice` in installer.json). */
export function frameHasOnDevice(frameId: string): boolean {
  return Boolean(INSTALLERS[frameId]?.onDevice);
}

export interface InstallSupport {
  /** Browser has every hardware API this frame needs (WebUSB, plus Web Serial if declared for this route) over HTTPS. */
  canInstall: boolean;
  /** Page is loaded in a secure context (HTTPS or localhost). */
  secure: boolean;
  /** Frame needs Web Serial on this route and this browser lacks `navigator.serial`. */
  missingSerial: boolean;
  /** Touch handheld form factor (for Share/QR/phone phrasing and computer-panel default). */
  handheld: boolean;
  /** Native Web Share API is available. */
  canShare: boolean;
  /** Browser can run WebUSB, but a phone-sized touch handheld on a computer-targeted panel defaults to the guide. */
  preferGuide: boolean;
}

const TOUCH_ONLY_MQ = '(pointer: coarse) and (hover: none)';
const PHONE_TOUCH_MQ = '(pointer: coarse) and (hover: none) and (max-width: 760px)';

export function detectInstallSupport(frameId: string, path?: string): InstallSupport {
  const currentPath = path ?? (typeof window !== 'undefined' ? window.location.pathname : undefined);
  const params = typeof window !== 'undefined' ? new URLSearchParams(window.location.search) : null;
  const demo = DEMO_ON();
  const browserOverride = demo ? params?.get('browser') : null;
  const formOverride = demo ? params?.get('form') : null;

  const secure = typeof window !== 'undefined' ? Boolean(window.isSecureContext) : true;
  const hasUsb = typeof navigator !== 'undefined' && 'usb' in navigator && browserOverride !== 'no-usb';
  const needsSerial = frameNeedsSerial(frameId, currentPath);
  const hasSerial = !needsSerial || (typeof navigator !== 'undefined' && 'serial' in navigator && browserOverride !== 'no-serial' && browserOverride !== 'no-usb');
  const missingSerial = needsSerial && !hasSerial;
  const canInstall = secure && hasUsb && hasSerial;

  const hasMq = typeof window !== 'undefined' && typeof window.matchMedia === 'function';
  const touchOnly = hasMq ? window.matchMedia(TOUCH_ONLY_MQ).matches : false;
  const phoneTouch = hasMq ? window.matchMedia(PHONE_TOUCH_MQ).matches : false;

  // Touch laptops and Chromebooks in tablet mode match (pointer: coarse) and (hover: none) at >760 px;
  // they can install normally, so never hijack them with `preferGuide`. Tablets without WebUSB (e.g. iPad)
  // still get handheld wording, Share, and QR because `!canInstall`.
  const handheld = formOverride === 'phone'
    ? true
    : formOverride === 'desktop'
      ? false
      : (!canInstall ? touchOnly : phoneTouch);
  const canShare = formOverride === 'phone'
    ? true
    : formOverride === 'desktop'
      ? false
      : typeof navigator !== 'undefined' && typeof navigator.share === 'function';

  const preferPhoneGuide = formOverride === 'phone'
    ? true
    : formOverride === 'desktop'
      ? false
      : phoneTouch;
  const preferGuide = canInstall && preferPhoneGuide && !frameHasOnDevice(frameId);

  return { canInstall, secure, missingSerial, handheld, canShare, preferGuide };
}

/** Decided once per visit for a frame + route requirement (never flips mid-install on resize or keyboard detach). */
export function useInstallSupport(frameId: string, path?: string): InstallSupport | undefined {
  const needsSerial = frameNeedsSerial(frameId, path);
  const [support, setSupport] = useState<InstallSupport>();
  useEffect(() => {
    setSupport(detectInstallSupport(frameId, path));
    // Re-evaluate only when the frame or its serial requirement changes (e.g. navigating to /set-up),
    // never on live media-query changes while an install is open.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [frameId, needsSerial]);
  return support;
}

// ---- Shared one-click "Open the installer" override per visit -----------------------------------
const openedFrames = new Set<string>();
const openedListeners = new Set<() => void>();

export function markInstallerOpened(frameId: string): void {
  if (openedFrames.has(frameId)) return;
  openedFrames.add(frameId);
  for (const listener of openedListeners) listener();
}

export function isInstallerOpened(frameId: string): boolean {
  return openedFrames.has(frameId);
}

export function useInstallerOpened(frameId: string): boolean {
  return useSyncExternalStore(
    (listener) => {
      openedListeners.add(listener);
      return () => { openedListeners.delete(listener); };
    },
    () => openedFrames.has(frameId),
    () => false,
  );
}

/** Tests only. */
export function resetInstallerOpened(): void {
  openedFrames.clear();
  for (const listener of openedListeners) listener();
}
