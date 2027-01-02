// A device that Kiln has to catch on its serial console as it starts: what Kiln hears meanwhile, and why it gave up.
// Only the kind and counts ever leave the loader. Start text can hold serial numbers and addresses, so what was received
// never goes into an error, the log or the statistics.

/**
 * `nothing`: no text yet. `unreadable`: bytes that aren't text. `talking`: the device is starting, readably. `started`: it
 * went past the point where Kiln can stop it. `passed`: it did so more than once although Kiln heard its bootloader, so it
 * most likely doesn't hear Kiln.
 */
export type Heard = 'nothing' | 'unreadable' | 'talking' | 'started' | 'passed';

/** `held`: the browser couldn't open the port. `gone`: the adapter left USB. The rest: what was heard last. */
export type SerialStopWhy = Exclude<Heard, 'talking'> | 'held' | 'gone';

/** One fixed sentence each, so the statistics tell the causes apart. */
const SAID: Record<SerialStopWhy, string> = {
  nothing: 'Serial console: nothing was received from the device. Check the picked port, the power, and the wire from the device\'s TX to the adapter\'s RX.',
  unreadable: 'Serial console: only unreadable bytes were received. Check GND, the adapter\'s voltage and loose wires.',
  started: 'Serial console: the device had already started past its bootloader. Switch it off and on while Kiln waits.',
  passed: 'Serial console: the device\'s bootloader was heard but never stopped for Enter. Check the wire from the adapter\'s TX to the device\'s RX.',
  held: 'Serial console: the browser could not open the serial port. Another program may be using it.',
  gone: 'Serial console: the serial adapter was disconnected.',
};

/** The serial console stopped before Kiln wrote anything to the device's storage. */
export class SerialStopped extends Error {
  override name = 'SerialStopped';
  constructor(readonly why: SerialStopWhy, options?: ErrorOptions) { super(SAID[why], options); }
}

/** What giving up now comes down to: a device that talks but never gave its prompt doesn't hear Kiln. */
export const stopWhy = (h: Heard): SerialStopWhy => (h === 'talking' ? 'passed' : h);
