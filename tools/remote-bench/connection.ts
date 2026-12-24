import type { TransportId } from './view';

// Follow Kiln's USB refusal categories and the frame installer driver guidance.
// Exception text, device descriptors and identifiers stay in this browser.
export function connectionHelp(transport: TransportId, e: unknown, visible?: string) {
  const agent = navigator.userAgent;
  const os = /Android/.test(agent) ? 'other' : /Windows/.test(agent) ? 'win' : /Linux/.test(agent) ? 'linux' : 'other';
  const serial = transport === 'serial';
  const message = String(e);
  const issue = (code: string, text: string) => ({ trouble: { transport, code, os }, text });
  if (!(serial ? 'serial' in navigator : navigator.usb))
    return issue(
      'unsupported',
      'This browser cannot open ' + (serial ? 'serial ports' : 'USB devices') + '. Use desktop Chrome or Edge.',
    );
  if (/NotFoundError|no (?:device|panel|port) selected|select a rockchip/i.test(message)) {
    if (visible)
      return issue(
        'visible-' + visible,
        'The browser sees ' +
          (
            { adb: 'ADB', fastboot: 'Fastboot', loader: 'Loader', maskrom: 'MaskROM', fel: 'FEL' } as Record<
              string,
              string
            >
          )[visible] +
          '. Switch the panel to the requested mode.',
      );
    return issue('picker', 'No device was selected. Check that the cable carries data.');
  }
  if (serial && /busy|open.*port|already open|NetworkError/i.test(message))
    return issue('busy', 'The serial port is busy. Close the other console using it.');
  if (/claim|busy|another program holds|kill-server/i.test(message))
    return issue(
      'claimed',
      transport === 'adb' && /kill-server|another program holds/i.test(message)
        ? 'Another program holds ADB. Run “adb kill-server” on this computer.'
        : 'Another tab or tool is using the device. Close Kiln or the other connection.',
    );
  if (/SecurityError|NotAllowedError|access denied|permission|unable to open/i.test(message)) {
    if (!serial && os === 'win')
      return issue(
        'driver',
        'Windows is blocking this device. ' +
          (transport === 'adb'
            ? 'Install the Android WinUSB driver.'
            : 'Use Zadig to assign WinUSB to the panel’s USB interface.' +
              (transport === 'rockusb' ? ' This replaces the RKDevTool driver.' : '')),
      );
    if (os === 'linux')
      return issue(
        'udev',
        serial
          ? 'Linux blocked the port. Check your dialout group access.'
          : 'Linux blocked USB access. Add the panel’s udev rule from Kiln’s USB setup.',
      );
    return issue('denied', 'Access was denied. Allow this site to use the device.');
  }
  return issue('failed', 'The connection stopped. Reconnect the data cable.');
}
