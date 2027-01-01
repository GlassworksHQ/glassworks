/** The larger network around an IPv6 one, a /48. Providers give one customer up to that many networks. None for IPv4. */
export const around = (sender) => (sender.endsWith('::/64') ? sender.split(':').slice(0, 3).join(':') + '::/48' : undefined);

/**
 * Who sends, for the limits: an address, or with IPv6 the network it is in (a /64). A single computer has all the
 * addresses of that one.
 */
export function network(address) {
  if (!address?.includes(':')) return address || 'unknown';
  if (address.includes('.')) return address.slice(address.lastIndexOf(':') + 1);
  const [start, end] = address.toLowerCase().split('::').map((part) => (part ? part.split(':') : []));
  const groups = end ? [...start, ...Array(Math.max(0, 8 - start.length - end.length)).fill('0'), ...end] : start;
  return groups.slice(0, 4).map((group) => group.replace(/^0+(?=.)/, '')).join(':') + '::/64';
}
