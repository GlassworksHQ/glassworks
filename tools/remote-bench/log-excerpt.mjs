// Private failure reports only. Each rejected line is dropped in full, before the owner sees the
// candidate excerpt. A filter cannot recognize every personal detail, so review is still required.
import { redact } from './policy.mjs';

const maxLines = 12;
const maxBytes = 1600;
const bytes = (text) => new TextEncoder().encode(text).length;
const privateWords = new Set([
  'ssid',
  'bssid',
  'essid',
  'wifi',
  'network',
  'pass',
  'password',
  'passphrase',
  'passcode',
  'psk',
  'pin',
  'token',
  'key',
  'auth',
  'authorization',
  'bearer',
  'credential',
  'secret',
  'cookie',
  'serial',
  'serialno',
  'serialnumber',
  'uuid',
  'guid',
  'eui64',
  'panid',
  'dataset',
  'checksum',
  'digest',
  'fingerprint',
  'host',
  'hostname',
  'username',
  'account',
  'email',
  'address',
  'mac',
  'imei',
  'imsi',
  'androidboot',
  'deviceid',
  'apikey',
]);
function sensitive(line) {
  const tokens = line.toLowerCase().split(/[^a-z0-9]+/);
  if (tokens.some((word) => privateWords.has(word) || /^sha\d*$/.test(word))) return true;
  return /(?:device[_ -]id|wi-fi|vbmeta\.|-----BEGIN|@|[\\/]|\.local\b|[a-z0-9_-]{32}|\d{8}|[a-f0-9]{12})/i.test(line);
}
const safeLine = (line) =>
  !!line &&
  line.length <= 200 &&
  line === line.trim() &&
  !/[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]/u.test(line) &&
  !sensitive(line) &&
  redact(line) === line;

export function logExcerpt(log) {
  const selected = [];
  let size = 0;
  // Limit work even if a device supplied a very large reply. Omit multi-line entries so
  // a continuation cannot survive without the line that says what it contains.
  for (const raw of log.slice(-40).reverse()) {
    if (typeof raw !== 'string' || raw.length > 220) continue;
    const line = raw.trim().replace(/^\d\d:\d\d:\d\d +/, '');
    if (!safeLine(line)) continue;
    const added = bytes(line) + Number(selected.length > 0);
    if (size + added > maxBytes) break;
    selected.push(line);
    size += added;
    if (selected.length >= maxLines) break;
  }
  return selected.reverse();
}

// Never accept a raw log, auto-correct a submitted excerpt or store a different string from the preview.
export function reviewedLog(excerpt) {
  if (
    !excerpt ||
    typeof excerpt !== 'object' ||
    Array.isArray(excerpt) ||
    Object.keys(excerpt).length !== 2 ||
    excerpt.reviewed !== true ||
    typeof excerpt.text !== 'string' ||
    bytes(excerpt.text) > maxBytes
  )
    return false;
  const lines = excerpt.text.split('\n');
  return lines.length <= maxLines && lines.every(safeLine);
}
