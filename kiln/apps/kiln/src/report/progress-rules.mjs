// What Kiln may tell a Gather room, and the only thing it can: this closed set. Kiln applies it before sending and
// Gather's Worker (gather/worker/src/kiln.mjs) applies the same file again on arrival. Everything here is a list or a
// narrow pattern, so an address, a serial, a network's name or an error's text has no field that would take it.

/** A complete, known installer message. */
export const milestone = /^(?:boot read twice, hashes match|U-Boot started from RAM; waiting for its fastboot|installer started; waiting for it to reconnect|app downloaded and checked|Loader saved in this browser and verified|rebooting into Android|adb connected; waiting for Android to finish starting|adb stopped answering \(adbd restarted\?\); connecting again|Android isn't ready yet|(?:boot|vbmeta|recovery|misc|dtbo|logo|env|splash|bootloader|vendor_boot)(?:_[ab])? (?:saved, \d+ [KM]iB|flashed and verified|restored and verified))$/;
const clock = /^\d\d:\d\d:\d\d /;
export const isMilestone = (line) => typeof line === 'string' && line.length <= 120 && milestone.test(line.replace(clock, ''));

/** Shell's benchState, in English whatever Kiln's language. */
export const states = ['Your turn', 'In progress', 'Stopped', 'Complete'];
export const maxLines = 20;
/** No dot, colon, slash or at sign: no address, host name, MAC or path fits. */
export const stepName = /^\p{L}[\p{L}\p{N} ,'’&()-]{0,59}$/u;
/** Kiln's own name for what a step is doing: one word, or the connection it asks for. */
export const phaseName = /^(?:Connect )?[a-z][a-zA-Z-]{0,29}$/;
export const frameName = /^[a-z0-9][a-z0-9.-]{0,80}$/;

const within = (value, min, max) => Number.isInteger(value) && value >= min && value <= max;

/**
 * The shareable part of a message, or undefined when any field isn't allowed. A field it doesn't know is dropped, never
 * copied. The optional ones are left out when absent.
 */
export function readProgress(b) {
  if (!b || typeof b !== 'object') return undefined;
  const { frame, step, state, phase, percent, at, total, usb, lines } = b;
  if (typeof frame !== 'string' || !frameName.test(frame)) return undefined;
  if (typeof step !== 'string' || !stepName.test(step) || !states.includes(state)) return undefined;
  if (phase !== undefined && (typeof phase !== 'string' || !phaseName.test(phase))) return undefined;
  if (percent !== undefined && !within(percent, 0, 100)) return undefined;
  if ((at === undefined) !== (total === undefined)) return undefined;
  if (total !== undefined && !(within(total, 1, 40) && within(at, 1, total))) return undefined;
  if (usb !== undefined && usb !== 'attached' && usb !== 'detached') return undefined;
  if (lines !== undefined && !(Array.isArray(lines) && lines.length <= maxLines && lines.every(isMilestone))) return undefined;
  return {
    frame,
    step,
    state,
    ...(phase !== undefined && { phase }),
    ...(percent !== undefined && { percent }),
    ...(total !== undefined && { at, total }),
    ...(usb !== undefined && { usb }),
    ...(lines?.length && { lines: [...lines] }),
  };
}
