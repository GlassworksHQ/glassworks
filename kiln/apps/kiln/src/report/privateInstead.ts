// From a public report to the private one (CheckDetails.tsx), where the screen has it: after a stop, with Gather on.
// The private report says it's there while it's mounted; a public form links to it, for a reply by email.
import { useEffect, useRef, useSyncExternalStore } from 'react';

/** What goes along: the address, where an email is used for the reply, and what the person wrote. */
export interface Draft { contact: string; note: string }
interface Offer { ready: () => boolean; open: (draft: Draft) => void }

const offers: Offer[] = [];
const listeners = new Set<() => void>();
const changed = () => { for (const f of listeners) f(); };
const subscribe = (f: () => void) => { listeners.add(f); return () => { listeners.delete(f); }; };
const current = () => offers.filter((o) => o.ready()).at(-1)?.open;
const none = () => undefined;

/** This screen's private report can be opened with a draft while `ready` says so (one already sent can't take it). */
export function useOfferPrivate(ready: () => boolean, open: (draft: Draft) => void) {
  const latest = useRef({ ready, open });
  useEffect(() => { latest.current = { ready, open }; });
  useEffect(() => {
    // one `open` for as long as it's offered: useSyncExternalStore compares it
    const offer: Offer = { ready: () => latest.current.ready(), open: (draft) => { latest.current.open(draft); } };
    offers.push(offer);
    changed();
    return () => { offers.splice(offers.indexOf(offer), 1); changed(); };
  }, []);
}

/**
 * For a public report's dialog: `go` closes it and opens the private one with the draft; undefined where there is none.
 * The private one opens only once this one has let go of the focus, so spread `onCloseAutoFocus` on its Dialog.Content.
 */
export function usePrivateInstead(close: () => void) {
  const open = useSyncExternalStore(subscribe, current, none);
  const next = useRef<(() => void) | undefined>(undefined);
  return {
    go: open && ((draft: Draft) => { next.current = () => { open(draft); }; close(); }),
    onCloseAutoFocus: (e: Event) => {
      const run = next.current;
      if (!run) return;
      next.current = undefined;
      e.preventDefault();
      run();
    },
  };
}
