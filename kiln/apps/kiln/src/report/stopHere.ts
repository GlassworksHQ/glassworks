// The stop on this screen, for the one report form: "Report a problem" opens with what Kiln knows of it, wherever that
// button is. A screen has one while it's mounted (CheckDetails.tsx).
import { useEffect, useRef } from 'react';
import type { Subject } from './ReportForm';

type Read = () => Subject;
const stops: { current: Read | undefined }[] = [];

export function useStopHere(read: Read | undefined) {
  const latest = useRef(read);
  useEffect(() => { latest.current = read; });
  useEffect(() => {
    stops.push(latest);
    return () => { stops.splice(stops.indexOf(latest), 1); };
  }, []);
}
/** What is known of it now, read as the form opens. */
export const stopHere = (): Subject | undefined => stops.filter((stop) => stop.current).at(-1)?.current?.();
