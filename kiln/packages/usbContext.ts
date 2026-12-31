/// <reference types="w3c-web-usb" preserve="true" />
// A connection or a failed open can be traced to its existing descriptor. No extra USB calls, no
// device properties on the exception or in JSON, and no process-wide "last device" across sessions.
const contexts = new WeakMap<object, { device: USBDevice; operation?: string }>();

export function rememberUsb<T>(target: T, device?: USBDevice, operation?: string): T {
  if (device && target && typeof target === 'object' && !contexts.has(target)) contexts.set(target, { device, operation });
  return target;
}

export const usbContext = (target: unknown) => target && typeof target === 'object' ? contexts.get(target) : undefined;

export async function openingUsb<T>(device: USBDevice, open: () => Promise<T>): Promise<T> {
  try { return rememberUsb(await open(), device); }
  catch (e) { throw rememberUsb(e, device, 'open'); }
}
