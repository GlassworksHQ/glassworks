// Development and preview only: the report form at one stage, on any screen that has it. `&report=form` opens "Tell us how
// it goes" as the person would and `&report=preview` fills in their part first, for example
// /android?demo=done-untested&report=preview. `&problem=` does the same for "Report a problem", on any step. Sending works
// with a local Gather (gather/README.md).
const demoOn = () => process.env.NODE_ENV === 'development' || process.env.NEXT_PUBLIC_KILN_DEMO === '1';
const notes = {
  report: 'The dashboard, Home Assistant adding it, and the screen turning off at night all work.',
  problem: 'Kiln asked me to plug the panel in again, but it was already plugged in.\n\n1. Chose the panel\n2. Pressed Connect\n3. Picked it in the browser’s list',
};

/** The stage the address asks for, in a build with demos; undefined otherwise. */
export function reportDemo(kind: keyof typeof notes, search = typeof location === 'undefined' ? '' : location.search, on = demoOn()):
  { start: 'form' | 'preview'; note?: string } | undefined {
  const start = on ? new URLSearchParams(search).get(kind) : undefined;
  if (start === 'form') return { start };
  return start === 'preview' ? { start, note: notes[kind] } : undefined;
}
