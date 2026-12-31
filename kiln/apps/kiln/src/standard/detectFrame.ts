// Frame-neutral cross-frame detection over an open ADB connection.
// All frame-specific rules live in @glassworks/frames/catalog (detectFrameFromIdentity).
import type { PanelShell } from '@glassworks/adb';
import { detectFrameFromIdentity, type DetectedFrame } from '@glassworks/frames/catalog';
import { kilnText as t } from '../i18n/kiln';

/** Another frame than `expectedFrameId`, or undefined when it matches or can't be named ([identifyFrame]). */
export async function detectWrongFrame(panel: PanelShell, expectedFrameId: string, signal?: AbortSignal): Promise<DetectedFrame | undefined> {
  const found = await identifyFrame(panel, signal);
  return found && found.id !== expectedFrameId ? found : undefined;
}

/**
 * The dedicated frame the connected device says it is. Undefined when it can't be named: a stock device, most often.
 * An interrupted probe must stop setup. Empty properties are normal on stock devices.
 */
export async function identifyFrame(
  panel: PanelShell,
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
  if (byProp) return byProp;

  const hardware = await read('getprop ro.hardware');
  const productVersion = await read('getprop ro.product.version');
  const device = await read('getprop ro.product.device');
  const model = await read('getprop ro.product.model');
  const packages = (await read('pm list packages')).split(/\r?\n/).map(l => l.trim().replace(/^package:/, ''));
  return detectFrameFromIdentity({ hardware, productVersion, device, model, packages });
}
