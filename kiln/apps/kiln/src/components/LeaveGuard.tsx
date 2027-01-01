'use client';
// While a frame's session writes to the panel (the wizard's, or another frame's kept beside it) or puts the app on it, leaving or
// reloading the page asks first, and the screen stays awake. It asks too, without keeping the screen on, while an install waits for
// the panel to be picked: the app isn't on it yet. It sits in the root layout and reads the registry, so it holds on every route:
// the session keeps writing when someone goes to the picker (wizard/registry.ts).
import { useEffect, useState, useSyncExternalStore } from 'react';
import { registry } from '../wizard/registry';
import { busyWriting, installingApp, waitingForPick, type WizardState } from '../wizard/state';

const NONE: readonly never[] = [];
const working = (s: WizardState) => busyWriting(s) || installingApp(s);

/** `working`: writing, or putting the app on. `waiting`: an install that still needs the panel picked. */
export function useUnfinished(): 'working' | 'waiting' | undefined {
  const entry = useSyncExternalStore(registry.subscribe, registry.get, () => undefined);
  const others = useSyncExternalStore(registry.subscribe, registry.activities, () => NONE);
  const [unfinished, setUnfinished] = useState<'working' | 'waiting'>();
  useEffect(() => {
    const check = () => {
      // a closed session holds no device any more, whatever its last state says
      const s = entry?.session.isClosed ? undefined : entry?.session.store.state;
      setUnfinished((s && working(s)) || others.some((a) => a.writing()) ? 'working' : s && waitingForPick(s) ? 'waiting' : undefined);
    };
    check();
    const offs = [...(entry ? [entry.session.store.subscribe(check)] : []), ...others.map((a) => a.subscribe(check))];
    return () => { for (const off of offs) off(); };
  }, [entry, others]);
  return unfinished;
}

export function LeaveGuard() {
  const unfinished = useUnfinished();
  const ask = !!unfinished, awake = unfinished === 'working';
  useEffect(() => {
    if (!ask) return;
    // closing says nothing to the store: a session switched away from is seen here
    const warn = (e: BeforeUnloadEvent) => { if (!registry.get()?.session.isClosed || registry.activities().some((a) => a.writing())) e.preventDefault(); };
    addEventListener('beforeunload', warn);
    return () => { removeEventListener('beforeunload', warn); };
  }, [ask]);
  useEffect(() => {
    if (!awake) return;
    let lock: WakeLockSentinel | undefined;
    let asking = false;
    let gone = false;
    // One request at a time: two quick returns to the tab would otherwise take two locks and drop one unreleased.
    const acquire = () => {
      if (asking || !navigator.wakeLock) return;
      asking = true;
      navigator.wakeLock.request('screen').then((l) => { if (gone) void l.release(); else lock = l; }, () => {}).finally(() => { asking = false; });
    };
    // The browser lets go of the lock when the tab is hidden; take it again on the way back.
    const back = () => { if (document.visibilityState === 'visible' && (!lock || lock.released)) acquire(); };
    acquire();
    document.addEventListener('visibilitychange', back);
    return () => {
      gone = true;
      document.removeEventListener('visibilitychange', back);
      void lock?.release();
    };
  }, [awake]);
  return null;
}
