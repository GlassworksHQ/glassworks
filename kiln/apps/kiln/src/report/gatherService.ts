/** Whether this session can send a report. Kept free of components, so the picker's registry can ask too. */
export function reportsEnabled(session: { simulated?: boolean }) {
  const service = gatherService();
  return !!service && (!session.simulated || service.startsWith('http://127.0.0.1:'));
}

/** Whether a report can go to Gather from this page. A hosted demo's is no real one. */
export function canReport() {
  const service = gatherService();
  return !!service && !(service.startsWith('https:') && new URLSearchParams(location.search).has('demo'));
}

export function gatherService() {
  if (typeof location === 'undefined') return;
  if (location.origin === 'https://kiln.glassworks.dev') return 'https://gather.glassworks.dev';
  if (
    (process.env.NODE_ENV !== 'production' || process.env.NEXT_PUBLIC_KILN_DEMO === '1') &&
    location.origin === 'http://127.0.0.1:5174'
  )
    return 'http://127.0.0.1:8792';
}
