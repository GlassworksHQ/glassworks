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
    // What Wi-Fi, Thread and app logs print without a tidy key=value. Every repeat is
    // bounded and nothing overlaps: people and panels send long, strange lines.
    .replace(
      /\b(b?ssid|essid|wpa_passphrase|network name)([ \t]{0,8}[:=]?[ \t]{0,8})(["'])[^\n]{0,160}\3/gi,
      '$1$2$3[redacted]$3',
    )
    .replace(/\b((?:B|E)?SSID)[ \t]{1,8}(?!(?:is|was|are|has|and|or|the|for|in|of|to|not|on|list|scan)\b)[^\s"'[][^\n]{0,80}/g, '$1 [redacted]')
    .replace(
      /\b(wpa_passphrase|passphrase|ext(?:ended)?[ _]?pan[ _]?id|network[ _]?key|pskc)(["'\] \t]{0,8}[:=][ \t]{0,8})[^\s[][^\n]*/gi,
      '$1$2[redacted]',
    )
    .replace(
      // eslint-disable-next-line security/detect-unsafe-regex -- bounded gaps and one open hex run: linear, timed in device.test.mjs
      /\b(ext(?:ended)?[ _]?pan[ _]?id|network[ _]?key|pskc|(?:mac|ether|hwaddr)(?:[ _]?addr(?:ess)?)?)([ \t]{1,8})[\da-f]{12,}\b/gi,
      '$1$2[redacted]',
    )
    .replace(/(?<![\w-])eyJ[\w-]{8,}\.[\w-]{8,}\.[\w-]*/g, '[token-redacted]')
    .replace(/\b(Bearer[ \t]{1,8})[\w.~+/=-]{8,}/gi, '$1[redacted]')
    // eslint-disable-next-line security/detect-unsafe-regex -- fixed counts only
    .replace(/(?<!blob:)\b[\da-f]{8}-(?:[\da-f]{4}-){3}[\da-f]{12}\b/gi, '[GUID-redacted]')
    // eslint-disable-next-line security/detect-unsafe-regex -- fixed counts only
    .replace(/\b(?:[\da-f]{2}[:-]){5,7}[\da-f]{2}\b/gi, '[MAC-redacted]')
    .replace(/(?<!sha256:)\b[\da-f]{32,}\b/gi, '[redacted]')
    // eslint-disable-next-line security/detect-unsafe-regex -- fixed counts only
    .replace(/\b(?:\d{1,3}\.){3}\d{1,3}\b/g, '[address]')
    // eslint-disable-next-line security/detect-unsafe-regex -- bounded groups, starting only at the head of a run: linear, timed in device.test.mjs
    .replace(/(?<![\da-f:])[\da-f]{0,4}(?::[\da-f]{0,4}){2,7}(?![\w:])/gi, ipv6)
    // eslint-disable-next-line security/detect-unsafe-regex -- bounded groups and a bounded lookbehind: linear, timed in device.test.mjs
    .replace(/(?<=\b[a-z]{0,12}[g-z_]\w{0,12}:)[\da-f]{1,4}(?::[\da-f]{0,4}){2,7}(?![\w:])/gi, ipv6);
}
// Times, C++ scopes and MACs share the shape. An address has eight groups, or a gap and real digits.
function ipv6(text) {
  const groups = text.split(':').length;
  const digits = text.replaceAll(':', '').length;
  return groups === 8 || (text.includes('::') && digits >= 5) ? '[address]' : text;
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
  return (
    Object.hasOwn(allowed, transport) && commands.every(cmd => typeof cmd === 'string' && allowed[transport].test(cmd))
  );
}

// Gather diagnostics mode. Apply this at proposal, claim and in
// the owner browser. Never authorize a shell based on the sender's impact label.
export function hostedDiagnostic(p) {
  if (p?.kind !== 'command' || p.impact !== 'read-only' || !Array.isArray(p.commands)) return false;
  const { transport, commands } = p;
  // eslint-disable-next-line no-control-regex -- refuses any control character in a command
  if (commands.some(c => typeof c !== 'string' || /[\x00-\x1f\x7f]/.test(c))) return false;
  if (kilnDiagnostic(transport, commands)) return true;
  if (commands.length > 1 && commands.length <= 8)
    return commands.every(cmd => /^(?:read|pull)-blob /.test(cmd) && hostedDiagnostic({ ...p, commands: [cmd] }));
  if (commands.length !== 1) return false;
  const cmd = commands[0];
  if (transport === 'serial') return /^(?:version|help|bdinfo|mmc info)$/.test(cmd);
  if (transport === 'fastboot') return /^read-blob (?:boot|init_boot|vendor_boot|recovery)(?:_[ab])?$/.test(cmd);
  if (transport === 'adb')
    return /^pull-blob \/dev\/block\/by-name\/(?:boot|init_boot|vendor_boot|recovery)(?:_[ab])?(?: 67108864)?$/.test(
      cmd,
    );
  if (transport === 'rockusb') {
    const match = /^read-blob (0x[\da-f]+|\d+) (0x[\da-f]+|\d+)$/i.exec(cmd);
    return (
      !!match && Number(match[2]) > 0 && Number(match[2]) <= 131072 && Number(match[1]) + Number(match[2]) <= 2 ** 32
    );
  }
  return false;
}
