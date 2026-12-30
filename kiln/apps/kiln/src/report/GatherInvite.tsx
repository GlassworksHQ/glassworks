'use client';
// Opens Gather's sharing (Share.tsx) for a Kiln opened from a Gather room, and for nobody else: without a link's
// credential, or a reload of a tab that was already sharing, this renders nothing, loads nothing and asks nothing of
// the network. Whatever goes wrong in there stays in there.
import { Component, lazy, Suspense, useEffect, useState, type ReactNode } from 'react';
import { frameSegment } from '../basePath';
import { takeInvite } from './gatherEarly';
import { takeSaved } from './gatherResume';

const Share = lazy(() => import('./Share'));

export interface Invite {
  url: string;
  key: string;
  /** Kiln's route for the frame, the only one this link shares. */
  frame: string;
  /** This tab already agreed, and is back after a reload. */
  resumed: boolean;
  /** The local demo, with its simulated checks. Never in a production build. */
  demo: boolean;
}

/** The one Gather this Kiln may talk to: the hosted one from the hosted Kiln, the local one from a local demo. */
function gather(): Pick<Invite, 'url' | 'demo'> | undefined {
  if (location.origin === 'https://kiln.glassworks.dev') return { url: 'wss://gather.glassworks.dev/events', demo: false };
  if (process.env.NODE_ENV !== 'production' && location.origin === 'http://127.0.0.1:5174' && new URLSearchParams(location.search).has('demo'))
    return { url: 'ws://127.0.0.1:8792/events', demo: true };
  return undefined;
}

class Contained extends Component<{ children: ReactNode }, { failed: boolean }> {
  override state = { failed: false };
  static getDerivedStateFromError() { return { failed: true }; }
  override render() { return this.state.failed ? null : this.props.children; }
}

export function GatherInvite() {
  const [invite, setInvite] = useState<Invite>();
  useEffect(() => {
    const opened = () => {
      const key = takeInvite();
      if (key === undefined) return false;
      takeSaved(); // a new link always asks again
      const to = gather();
      if (to && /^[a-f0-9]{64}$/.test(key)) setInvite({ ...to, key, frame: frameSegment(location.pathname), resumed: false });
      return true;
    };
    if (!opened()) {
      const saved = takeSaved();
      const to = saved && gather();
      if (saved && to) setInvite({ ...to, ...saved, resumed: true });
    }
    addEventListener('hashchange', opened);
    return () => { removeEventListener('hashchange', opened); };
  }, []);
  if (!invite) return null;
  return <Contained key={invite.key}><Suspense fallback={null}><Share invite={invite} /></Suspense></Contained>;
}
