'use client';
import { useEffect, useState } from 'react';
import { nothing, readOffers, type Promised } from './handoff';

/** What Gather does for a report, for the words around it. Until it answers, nothing is promised. `asked`: it did, or can't. */
export function useOffers(enabled = true): Promised & { asked: boolean } {
  const [offers, setOffers] = useState({ ...nothing, asked: false });
  useEffect(() => {
    if (!enabled) return;
    const op = new AbortController();
    void readOffers(op.signal).then((got) => {
      if (!op.signal.aborted) setOffers({ ...got, asked: true });
    });
    return () => {
      op.abort();
    };
  }, [enabled]);
  return offers;
}
