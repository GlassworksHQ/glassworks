// The address someone types for their Home Assistant, and where it may answer: the panel's own rule
// (core/pocket/setup/TypedAddress.kt), so its field and this page take the same things. Keep both in sync:
// test/address.test.ts runs the cases of TypedAddressTest.kt.

const HOME_NAMES = ['.local', '.lan', '.home', '.home.arpa', '.internal', '.localdomain', '.fritz.box'];
const HA_PORT = 8123;

/** `scheme` is empty for an address typed without one; the rest is what stands before and after the first `/`, `?` or `#`. */
function split(typed: string): { scheme: string; authority: string; rest: string } | undefined {
  const text = typed.trim();
  if (/[\s"'<>\\^`{|}]/.test(text)) return undefined; // nothing a URL can't hold: java.net.URI refuses these too
  const scheme = /^https?:\/\//i.exec(text)?.at(0) ?? '';
  const server = text.slice(scheme.length);
  const end = server.search(/[/?#]/);
  return end < 0 ? { scheme, authority: server, rest: '' } : { scheme, authority: server.slice(0, end), rest: server.slice(end) };
}

/** What's left of an address with more behind it than a server's has, as it was typed; undefined for one that has nothing to cut. */
export function serverPart(typed: string): string | undefined {
  const at = split(typed);
  if (!at || !at.rest || at.rest === '/') return undefined;
  const host = at.authority.slice(at.authority.lastIndexOf('@') + 1);
  if (!host || (!at.scheme && host.endsWith(':'))) return undefined; // another scheme, such as ftp://
  return at.scheme + host;
}

/** The eight numbers of an IPv6 address in brackets, or undefined when it isn't one. */
function ipv6(host: string): number[] | undefined {
  let text: string;
  try { text = new URL(`http://${host}`).hostname.slice(1, -1); } catch { return undefined; }
  const read = (s: string) => s.split(':').filter(Boolean).map((x) => parseInt(x, 16));
  const gap = text.indexOf('::');
  if (gap < 0) return read(text);
  const a = read(text.slice(0, gap));
  const b = read(text.slice(gap + 2));
  return [...a, ...Array<number>(8 - a.length - b.length).fill(0), ...b];
}

/** The four numbers of an IPv4 address, which may be over 255, or undefined when it doesn't look like one. */
function ipv4(host: string): number[] | undefined {
  const parts = host.split('.');
  return parts.length === 4 && parts.every((p) => /^\d{1,3}$/.test(p)) ? parts.map(Number) : undefined;
}

/** One part of a name: letters, digits and hyphens, with no hyphen at either end. */
const isLabel = (l: string) => /^[a-z\d-]+$/.test(l) && !l.startsWith('-') && !l.endsWith('-');

/** A host java.net.URI reads: an IPv4 or IPv6 address, or a name whose last part starts with a letter. */
function isHost(host: string): boolean {
  if (host.startsWith('[')) return host.endsWith(']') && !host.includes('%') && ipv6(host) !== undefined;
  const ip = ipv4(host);
  if (ip) return ip.every((n) => n <= 255);
  const labels = host.replace(/\.$/, '').split('.');
  return labels.every(isLabel) && /^[a-z]/.test(labels.at(-1) ?? '');
}

const atHomeV4 = ([a = 0, b = 0]: readonly number[]) =>
  a === 127 || a === 10 || (a === 169 && b === 254) || (a === 192 && b === 168) || (a === 172 && b >= 16 && b <= 31) ||
  (a === 100 && b >= 64 && b <= 127); // carrier-grade NAT's range, which Tailscale uses too

/** A name or an address that only means something on the home's own network, or on a VPN into it. */
export function atHome(host: string): boolean {
  const ip = ipv4(host);
  if (ip) return ip.every((n) => n <= 255) && atHomeV4(ip);
  if (host.startsWith('[')) {
    const v6 = ipv6(host);
    if (!v6) return false;
    const [first = 0] = v6;
    const [mapped, high = 0] = v6.slice(5);
    if (v6.slice(0, 5).every((n) => n === 0) && mapped === 0xffff) return atHomeV4([high >> 8, high & 0xff]);
    return (v6.slice(0, 7).every((n) => n === 0) && v6[7] === 1) || // this device
      (first & 0xff80) === 0xfe80 || // link-local and the old site-local
      (first & 0xfe00) === 0xfc00; // unique local
  }
  return !host.includes('.') || HOME_NAMES.some((end) => host.toLowerCase().endsWith(end));
}

/**
 * The addresses to try for [typed], in order, or none when it can't be one. Home Assistant's own port, 8123, is tried where
 * none was given. A bare name or address out on the internet is tried over https alone: over plain http anyone on the way
 * could read the password, so that takes typing "http://".
 */
export function candidates(typed: string): string[] {
  const at = split(typed);
  if (!at) return [];
  const bare = !at.scheme;
  const user = at.authority.lastIndexOf('@');
  if (bare && user >= 0) return [];
  const server = at.authority.slice(user + 1);
  const end = server.startsWith('[') ? server.indexOf(']') + 1 : server.search(/:|$/); // an IPv6 address has colons of its own
  const host = server.slice(0, end).toLowerCase();
  const tail = server.slice(end); // the port with its colon, or nothing
  const port = Number(tail.slice(1)); // 0 without one
  if (!isHost(host) || (tail && (!/^:\d+$/.test(tail) || port < 1 || port > 65535))) return [];
  const url = (scheme: string, p: number) => `${scheme}://${host}${p && p !== (scheme === 'http' ? 80 : 443) ? `:${p}` : ''}`;
  const scheme = at.scheme.slice(0, -3).toLowerCase();
  const all = !bare ? [url(scheme, port), ...(port ? [] : [url(scheme, HA_PORT)])]
    : atHome(host) ? (port ? [url('http', port), url('https', port)] : [url('http', HA_PORT), url('https', HA_PORT), url('http', 0)])
    : port ? [url('https', port)] : [url('https', 0), url('https', HA_PORT)];
  return [...new Set(all)];
}
