// What a report says of the device, from what Kiln read: the model and its maker, Android and its API level, the ABIs,
// how it was installed, the Glassworks version and how far Kiln got. A whitelist: nothing else of the device goes in,
// never its serial, a MAC, an address, a network, Home Assistant's URL or a key.
import { FRAMES } from '@glassworks/frames/catalog';
import type { OnDevice, UsbFrame } from '@glassworks/kiln-core';
import type { DeviceFacts } from '../../../../../gather/worker/public/kiln-report.mjs';
import type { UsbState } from '../device/usbSession';

/** The model as people say it, with the code Android reports when that adds something ("Galaxy Tab A, SM-T580"). */
function modelLine(name: string | undefined, maker: string | undefined, code: string | undefined): string {
  const made = [maker, code].filter(Boolean).join(' ').trim();
  if (!name) return made;
  return code && !name.toLowerCase().includes(code.toLowerCase()) ? `${name}, ${code}` : name;
}
/** The device in our list that Kiln recognized, when it has an entry of its own there. */
const testedId = (model: { frame?: string } | undefined) => FRAMES.find((f) => f.id === model?.frame && f.kind === 'tested')?.id;

/** From the USB-debugging flow: what adb read, or before that what USB said. */
export function usbDevice(dev: UsbFrame, s: UsbState, stage: DeviceFacts['stage']): DeviceFacts {
  const d = s.plan?.device;
  const known = s.identified?.model;
  return {
    id: testedId(known),
    model: d ? modelLine(known?.name, d.manufacturer, d.model) : known?.name ?? s.usbName,
    android: d && `${d.release || dev.androidName(d.sdk)} (API ${d.sdk})`,
    abi: d?.abis.join(','),
    flow: 'usb',
    stage,
    app: s.release?.state === 'ready' ? s.release.version : undefined,
  };
}

/** From the device's own browser: as far as it lets Kiln read (the model's code, the version and bitness when shown). */
export function onDeviceDevice(on: OnDevice, stage: DeviceFacts['stage'], app?: string): DeviceFacts {
  const { model, brand } = on.identified;
  return {
    id: testedId(model),
    model: model || on.modelCode ? modelLine(model?.name, undefined, on.modelCode) : brand && `${brand.name} ${on.form}`,
    android: on.release,
    abi: on.bits && `${on.bits}-bit`,
    flow: 'browser',
    stage,
    app,
  };
}
