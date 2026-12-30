// The computer's system as one word, for the anonymous counts and a private report. The browser's own words stay here.
import type { ClientSystem } from '../../../../../gather/worker/public/install-stats.mjs';

export function clientSystem(ua = typeof navigator === 'undefined' ? '' : navigator.userAgent): ClientSystem {
  if (/CrOS/.test(ua)) return 'chromeos';
  if (/Windows/.test(ua)) return 'windows';
  if (/Android/.test(ua)) return 'android';
  if (/Linux/.test(ua)) return 'linux';
  if (/Mac OS X|Macintosh/.test(ua)) return 'macos';
  return 'other';
}
