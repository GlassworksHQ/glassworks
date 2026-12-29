// Device output is untrusted. Keep only the public build format, documented
// flags and capability names. Never export policy dumps, app lists or events.
function fingerprint(value) {
  if (value.length > 200) return;
  const groups = value.split(':');
  if (groups.length !== 3) return;
  const [hardware, build, signing] = groups.map((group) => group.split('/'));
  if (hardware.length !== 3 || build.length !== 3 || signing.length !== 2) return;
  if (![...hardware, ...build].every((part) => /^[a-zA-Z0-9._-]{1,48}$/.test(part) && !/[a-f0-9]{16}/i.test(part)))
    return;
  if (
    !['user', 'userdebug', 'eng'].includes(signing[0]) ||
    !['release-keys', 'test-keys', 'dev-keys'].includes(signing[1])
  )
    return;
  return value;
}

function ownership(value) {
  const lines = value.split('\n').map((line) => line.trim());
  const owner = lines.findIndex((line) => /^Device Owner:/i.test(line));
  if (owner < 0)
    return lines.some((line) => /^Current Device Policy Manager state/i.test(line))
      ? 'No device owner listed'
      : undefined;
  if (/^Device Owner:\s*(?:none|null)$/i.test(lines[owner])) return 'None';
  for (const line of lines.slice(owner, owner + 8)) {
    if (/^Profile Owner/i.test(line)) break;
    const pkg = /ComponentInfo\{([\w.]+)\//.exec(line)?.[1] ?? /^package=([\w.]+)$/.exec(line)?.[1];
    if (pkg)
      return pkg.toLowerCase().split('.').includes('ecoflow') ? 'EcoFlow package listed' : 'Another package listed';
  }
  return 'Owner section present, package unknown';
}

function packages(value) {
  const names = value.split('\n').filter((line) => /^package:[\w.]+\r?$/.test(line));
  if (!names.length && value) return;
  const vendor = names.filter((line) => line.slice(8).toLowerCase().split('.').includes('ecoflow'));
  return names.length + ' listed' + (vendor.length ? ' including ' + vendor.length + ' EcoFlow' : '');
}

const sensors = new Map([
  ['ambient_temperature', 'Ambient temperature'],
  ['relative_humidity', 'Relative humidity'],
  ['proximity', 'Proximity'],
  ['light', 'Ambient light'],
]);
function sensorTypes(value) {
  // Restrict matches to the sensor catalog. Event and client sections may
  // mention sensors that do not belong to this device.
  const list = value.split(/^[ \t]*Sensor List:[ \t]*\r?$/im)[1];
  if (!list) return;
  const catalog = list.split(
    /^[ \t]*(?:Fusion States|Recent Sensor events|Active sensors|Sensor Privacy|Active connections|Sensor Device|Previous Registrations)/im,
  )[0];
  const types = new Set(Array.from(catalog.matchAll(/\bandroid\.sensor\.([a-z_]+)\b/g), (m) => m[1]));
  if (!types.size) return;
  return (
    [...sensors]
      .filter(([type]) => types.has(type))
      .map(([, label]) => label)
      .join(', ') || 'None of the four types listed'
  );
}

const partitions = new Set([
  'boot',
  'recovery',
  'vbmeta',
  'system',
  'vendor',
  'userdata',
  'super',
  'vendor_boot',
  'dtbo',
  'misc',
  'init_boot',
  'metadata',
  'product',
]);
function partitionNames(value) {
  const names = new Set();
  for (const line of value.split('\n')) {
    const name = line.split(' -> ')[0].trim().split(/\s+/).at(-1);
    if (partitions.has(name.replace(/_[ab]$/, ''))) names.add(name);
  }
  return [...names].sort().join(', ');
}
const bit = (value) => (value === '1' ? 'Yes' : value === '0' ? 'No' : undefined);
export const details = {
  'adb-boot': [
    [
      'Verified boot',
      'getprop ro.boot.verifiedbootstate',
      (v) => ['green', 'yellow', 'orange', 'red'].includes(v) && v,
    ],
    ['Flash locked', 'getprop ro.boot.flash.locked', bit],
    ['ADB authentication required', 'getprop ro.adb.secure', bit],
    ['Build fingerprint', 'getprop ro.build.fingerprint', fingerprint],
  ],
  'adb-policy': [['Device owner', 'dumpsys device_policy', ownership]],
  'adb-apps': [['Third-party apps', 'pm list packages -3', packages]],
  'adb-sensors': [['Standard sensors', 'dumpsys sensorservice', sensorTypes]],
  'adb-partitions': [['Recognized partitions', 'ls -l /dev/block/by-name', partitionNames]],
};
