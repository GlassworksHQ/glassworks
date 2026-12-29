// Frame-neutral cross-frame detection over an open ADB connection.
// All frame-specific rules live in @glassworks/frames/catalog (detectFrameFromIdentity).
import type { PanelShell } from '@glassworks/adb';
import { detectFrameFromIdentity, type DetectedFrame } from '@glassworks/frames/catalog';
import { kilnText as t } from '../i18n/kiln';

/**
 * Checks whether the connected device belongs to a different dedicated frame than `expectedFrameId`.
 * Returns the detected frame when mismatched, or undefined when it matches or cannot be identified.
 * An interrupted probe must stop setup. Empty properties are normal on stock devices.
 */
export async function detectWrongFrame(
  panel: PanelShell,
  expectedFrameId: string,
  signal: AbortSignal = AbortSignal.timeout(8_000),
): Promise<DetectedFrame | undefined> {
  const read = async (cmd: string) => {
    signal.throwIfAborted();
    const r = await panel.run(cmd, signal);
    signal.throwIfAborted();
    if (r.code !== 0) throw new Error(t('detect.unverified'));
    return r.out.trim();
  };

  const frameId = await read('getprop ro.glassworks.frame.id');
  const byProp = frameId ? detectFrameFromIdentity({ frameId }) : undefined;
  if (byProp) return byProp.id === expectedFrameId ? undefined : byProp;

  const hardware = await read('getprop ro.hardware');
  const productVersion = await read('getprop ro.product.version');
  const device = await read('getprop ro.product.device');
  const model = await read('getprop ro.product.model');
  const packages = (await read('pm list packages')).split(/\r?\n/).map(l => l.trim().replace(/^package:/, ''));
  const found = detectFrameFromIdentity({ hardware, productVersion, device, model, packages });
  return found && found.id !== expectedFrameId ? found : undefined;
}
