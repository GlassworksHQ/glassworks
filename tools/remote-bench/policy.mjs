// The same closed set on both sides. A label or a negative regex can never authorize a shell.
export const transports = ['serial', 'fastboot', 'adb', 'fel', 'rockusb'];
export const grantMs = 10 * 60_000;
const probes = {
  adb: /^getprop (?:ro\.product\.(?:device|model)|ro\.build\.version\.(?:sdk|release)|sys\.boot_completed)$/,
  fastboot: /^getvar (?:product|version|current-slot|slot-count|partition-size:[a-z0-9_]+)$/,
  fel: /^version$/,
  rockusb: /^(?:info|gpt)$/,
};
export function canAutoApprove(p) {
  return (
    p.kind === 'command' &&
    p.impact === 'read-only' &&
    Object.hasOwn(probes, p.transport) &&
    p.commands.length > 0 &&
    p.commands.every(cmd => probes[p.transport].test(cmd))
  );
}

// Applied before transmission, and again to text displayed or exported by the observer.
export function redact(text) {
  return text
    .replace(
      /((?:androidboot\.)?(?:serial(?:no|number|#)?|btmacaddr|vbmeta\.(?:device|digest)|(?:b?ssid|password|psk|token|api[_-]?key|authorization|panid|eui64|dataset))["'\]\s]*[:=]\s*).*$/gim,
      '$1[redacted]',
    )
    .replace(/\b[\da-f]{8}-(?:[\da-f]{4}-){3}[\da-f]{12}\b/gi, '[GUID-redacted]')
    .replace(/\b(?:[\da-f]{2}[:-]){5,7}[\da-f]{2}\b/gi, '[MAC-redacted]')
    .replace(/\b[\da-f]{32,}\b/gi, '[redacted]')
    .replace(/\b(?:\d{1,3}\.){3}\d{1,3}\b/g, '[address]');
}

// Kiln keeps control of the install. Support requests are reviewed individually, even for
// commands the standalone bench would allow automatically. Never accept shell composition.
export function kilnDiagnostic(transport, commands) {
  if (!Array.isArray(commands) || !commands.length || commands.length > 16) return false;
  const allowed = {
    adb: /^(?:getprop (?:sys\.(?:boot_completed|boot.reason)|init\.svc\.[\w.-]+|ro\.(?:boot\.(?:bootreason|slot_suffix|verifiedbootstate)|build\.version\.(?:sdk|release)|product\.(?:model|device)))|uptime|id|getenforce|uname(?: -[rms])?|cat \/proc\/(?:uptime|version|meminfo)|dmesg|logcat -d(?: -b (?:system|crash|main|kernel))?(?: -t [1-9]\d{0,2})?)$/,
    fastboot: probes.fastboot,
    fel: probes.fel,
    rockusb: probes.rockusb,
  };
  return Object.hasOwn(allowed, transport) && commands.every(cmd => typeof cmd === 'string' && allowed[transport].test(cmd));
}
