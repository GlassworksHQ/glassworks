// Frame-neutral cross-frame detection over an open ADB connection.
// All frame-specific rules live in @glassworks/frames/catalog (detectFrameFromIdentity).
import type { PanelShell } from '@glassworks/adb';
import { detectFrameFromIdentity, type DetectedFrame } from '@glassworks/frames/catalog';

/**
 * Checks whether the connected device belongs to a different dedicated frame than `expectedFrameId`.
 * Returns the detected frame when mismatched, or undefined when it matches or cannot be identified.
 * Never throws: read failures fall back cleanly to the frame's own checks.
 */
export async function detectWrongFrame(
  panel: PanelShell,
  expectedFrameId: string,
  signal?: AbortSignal,
  o: { checkPackages?: boolean } = {},
): Promise<DetectedFrame | undefined> {
  const read = async (cmd: string) => {
    try {
      const r = await panel.run(cmd, signal);
      return r.code === 0 ? r.out.trim() : '';
    } catch {
      return '';
    }
  };

  const frameId = await read('getprop ro.glassworks.frame.id');
  const byProp = frameId ? detectFrameFromIdentity({ frameId }) : undefined;
  if (byProp) return byProp.id === expectedFrameId ? undefined : byProp;

  const hardware = await read('getprop ro.hardware');
  const productVersion = await read('getprop ro.product.version');
  const byHw = detectFrameFromIdentity({ hardware, productVersion });
  if (byHw) return byHw.id === expectedFrameId ? undefined : byHw;

  if (o.checkPackages === false) return undefined;
  const pkgOut = await read('pm list packages');
  if (!pkgOut) return undefined;
  const packages = pkgOut.split(/\r?\n/).map((l) => l.trim().replace(/^package:/, '')).filter(Boolean);
  const byPkg = packages.length ? detectFrameFromIdentity({ packages }) : undefined;
  return byPkg && byPkg.id !== expectedFrameId ? byPkg : undefined;
}
