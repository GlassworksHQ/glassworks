'use client';
import { useEffect, useState } from 'react';
import type { Offers } from '../../../../../gather/worker/public/kiln-report.mjs';
import { nothing, readOffers } from './handoff';

/** What Gather does for a report, for the words around it. Until it answers, nothing is promised. */
export function useOffers(enabled = true): Offers {
  const [offers, setOffers] = useState(nothing);
  useEffect(() => {
    if (!enabled) return;
    const op = new AbortController();
    void readOffers(op.signal).then((got) => {
      if (!op.signal.aborted) setOffers(got);
    });
    return () => {
      op.abort();
    };
  }, [enabled]);
  return offers;
}
