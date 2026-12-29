import { deviceResults, newDevice } from './new-device.mjs';

// Reviewed commands only. Links select an immutable revision, never an operation or parameter.
export const checks = [
  {
    id: 'sonoff-layout-v1',
    frame: 'sonoff-nspanel-pro-120',
    name: 'SONOFF NSPanel Pro 120',
    issue: 2410,
    title: 'Check the storage layout',
    usb: 'Loader',
    tool: 'rkdeveloptool',
    description:
      'Compare the final partition with the original reference layout to investigate a stopped install. This cannot establish whether a device is safe to flash.',
    requires:
      'Use a panel already in RockUSB Loader mode. Release its USB connection in Kiln first. This reads the chip type, flash size and partition table only.',
    commands: ['rkdeveloptool rci', 'rkdeveloptool rfi', 'rkdeveloptool ppt'],
  },
  {
    id: 'shelly-startup-v1',
    frame: 'shelly-wall-display-xl',
    name: 'Shelly Wall Display XL',
    issue: 2291,
    title: 'Check Android setup at startup',
    usb: 'ADB',
    tool: 'adb',
    description:
      'Check whether setup completed and the Android provisioning package is present. These findings alone cannot establish which app owns the device.',
    requires:
      'Use an existing ADB connection. Choose the device as soon as it appears. A short startup window may yield partial results. Do not enable debugging or reset the device for this check.',
    commands: ['settings get secure user_setup_complete', 'pm list packages com.android.provision'],
  },
  {
    id: 'android-startup-v1',
    name: 'Android',
    title: 'Check Android startup',
    usb: 'ADB',
    tool: 'adb',
    description: 'Read the Android API level and whether Android has finished starting.',
    requires: 'Only use a device where ADB is already enabled. Skip this check if it is unavailable.',
    commands: ['getprop ro.build.version.sdk', 'getprop sys.boot_completed'],
  },
  newDevice,
];
export function commands(check) {
  return check.commands.map((command) => (check.tool === 'adb' ? 'adb shell ' + command : command)).join('\n');
}
export function androidResults(check, outputs) {
  if (check.reads) return deviceResults(check, outputs);
  const [first, second] = outputs.map((value) => value?.trim());
  if (check.id === 'shelly-startup-v1')
    return [
      ['Setup complete', first === '1' ? 'Yes' : first === '0' ? 'No' : first === 'null' ? 'Unset' : 'Unknown'],
      [
        'Provision package',
        second?.split('\n').includes('package:com.android.provision')
          ? 'Found'
          : second === ''
            ? 'Not found'
            : 'Unknown',
      ],
    ];
  return [
    ['Android API', /^\d{1,3}$/.test(first) ? first : 'Unknown'],
    ['Startup complete', second === '1' ? 'Yes' : second === '0' ? 'No' : 'Unknown'],
  ];
}
export function layoutResults(parts, capacity) {
  const matches = parts.filter((p) => p.name === 'userdata');
  const u = matches[0];
  if (
    matches.length !== 1 ||
    !Number.isSafeInteger(u.startLba) ||
    !Number.isSafeInteger(u.sectors) ||
    u.sectors <= 0 ||
    u.startLba < 0
  )
    throw Error('Invalid layout');
  const result = [
    ['userdata start', String(u.startLba)],
    ['userdata sectors', String(u.sectors)],
    ['Original size', u.sectors === 7288768 ? 'Matches' : 'Different'],
    ['Original start', u.startLba === 7981056 ? 'Matches' : 'Different'],
  ];
  if (capacity && Number.isSafeInteger(capacity)) result.push(['Total sectors', String(capacity)]);
  return result;
}
export function report(check, rows, source) {
  return [
    '### Gather · ' + check.name,
    '',
    'Check `' + check.id + '` · ' + source,
    '',
    ...rows.map(([k, v]) => '- ' + k + ' — ' + v),
    '',
    'No storage writes requested.',
  ].join('\n');
}
