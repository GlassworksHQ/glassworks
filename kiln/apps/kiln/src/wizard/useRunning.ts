'use client';
// Shared selector for any active Kiln session (running work or in-progress setup) so both the Picker and
// Android landing page surface the exact same return banner.
import { useEffect, useState, useSyncExternalStore } from 'react';
import { registry } from './registry';
import { ROUTES, canonical, status } from './routes';

const NONE: readonly never[] = [];

export function useRunning(): { href: string; name: string } | undefined {
  const entry = useSyncExternalStore(registry.subscribe, registry.get, () => undefined);
  const others = useSyncExternalStore(registry.subscribe, registry.activities, () => NONE);
  const [, tick] = useState(0);
  useEffect(() => {
    const offs = [
      ...(entry ? [entry.session.store.subscribe(() => { tick((n) => n + 1); })] : []),
      ...others.map((a) => a.subscribe(() => { tick((n) => n + 1); })),
    ];
    return () => { for (const off of offs) off(); };
  }, [entry, others]);
  const s = entry?.session.store.state;
  if (entry && s && (status(s) === 'running' || s.screen === 'setup')) {
    return { href: entry.base + ROUTES[canonical(s)], name: entry.name };
  }
  for (const a of others) {
    const href = a.running();
    if (href) return { href, name: a.name };
  }
  return undefined;
}
