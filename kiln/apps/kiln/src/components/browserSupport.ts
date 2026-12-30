'use client';
// Feature-based browser capability checks for Kiln (never sniffing browser names).
// Checks WebUSB (plus Web Serial when a frame declares `transport: "serial"` in installer.json),
// secure context (HTTPS/localhost), and handheld touch form factor (pointer: coarse + narrow screen)
// so browsers without the required APIs open the reading guide and handheld WebUSB devices visiting
// computer-targeted panels default to the guide with a quiet "Open the installer" override.
import { INSTALLERS } from '@glassworks/frames/catalog';
import { useEffect, useState } from 'react';

const DEMO_ON = () => process.env.NODE_ENV === 'development' || process.env.NEXT_PUBLIC_KILN_DEMO === '1';

/** True when any flow step in the frame's installer.json declares Web Serial (`transport: "serial"`). */
export function frameNeedsSerial(frameId: string): boolean {
  const flows = INSTALLERS[frameId]?.flows;
  if (!flows) return false;
  return Object.values(flows).some((flow) => flow.steps.some((step) => step.transport === 'serial'));
}

/** True when the frame declares an on-device APK install path (`onDevice` in installer.json). */
export function frameHasOnDevice(frameId: string): boolean {
  return Boolean(INSTALLERS[frameId]?.onDevice);
}

export interface InstallSupport {
  /** Browser has every hardware API this frame needs (WebUSB, plus Web Serial if declared) over HTTPS. */
  canInstall: boolean;
  /** Page is loaded in a secure context (HTTPS or localhost). */
  secure: boolean;
  /** Frame needs Web Serial and this browser lacks `navigator.serial`. */
  missingSerial: boolean;
  /** Touch handheld form factor (for Share/QR/phone phrasing and computer-panel default). */
  handheld: boolean;
  /** Native Web Share API is available. */
  canShare: boolean;
  /** Browser can run WebUSB, but a handheld touch device on a computer-targeted panel defaults to the guide. */
  preferGuide: boolean;
}

const HANDHELD_MQ = '(pointer: coarse) and (hover: none)';

export function detectInstallSupport(frameId: string): InstallSupport {
  const params = typeof window !== 'undefined' ? new URLSearchParams(window.location.search) : null;
  const demo = DEMO_ON();
  const browserOverride = demo ? params?.get('browser') : null;
  const formOverride = demo ? params?.get('form') : null;

  const secure = typeof window !== 'undefined' ? Boolean(window.isSecureContext) : true;
  const hasUsb = typeof navigator !== 'undefined' && 'usb' in navigator && browserOverride !== 'no-usb';
  const needsSerial = frameNeedsSerial(frameId);
  const hasSerial = !needsSerial || (typeof navigator !== 'undefined' && 'serial' in navigator && browserOverride !== 'no-serial' && browserOverride !== 'no-usb');
  const missingSerial = needsSerial && !hasSerial;
  const canInstall = secure && hasUsb && hasSerial;

  const touchOnly = typeof window !== 'undefined' && typeof window.matchMedia === 'function'
    ? window.matchMedia(HANDHELD_MQ).matches
    : false;
  const handheld = formOverride === 'phone' ? true : formOverride === 'desktop' ? false : touchOnly;
  const canShare = formOverride === 'phone'
    ? true
    : formOverride === 'desktop'
      ? false
      : typeof navigator !== 'undefined' && typeof navigator.share === 'function';

  // On a touch-only handheld device that HAS WebUSB (e.g. Chrome on Android), computer-targeted wall panels
  // default to the reading guide with a quiet "Plugged in over USB? Open the installer" override.
  const preferGuide = canInstall && handheld && !frameHasOnDevice(frameId);

  return { canInstall, secure, missingSerial, handheld, canShare, preferGuide };
}

export function useInstallSupport(frameId: string): InstallSupport | undefined {
  const [support, setSupport] = useState<InstallSupport>();
  useEffect(() => {
    const update = () => { setSupport(detectInstallSupport(frameId)); };
    update();
    if (typeof window.matchMedia !== 'function') return;
    const mq = window.matchMedia(HANDHELD_MQ);
    mq.addEventListener?.('change', update);
    return () => { mq.removeEventListener?.('change', update); };
  }, [frameId]);
  return support;
}
