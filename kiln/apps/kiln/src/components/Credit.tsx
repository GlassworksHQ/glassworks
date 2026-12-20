// The outside work a frame's install stands on, from its frame.json `credits` (frames/README.md#credits).
// A step that uses someone's work names them next to it, and the start page and the done screen name
// everything the install used. Links open the person's profile and their project.
import type { FrameCredit } from '@glassworks/frame-card';
import type { StepCredits } from '@glassworks/kiln-core';
import { FRAMES } from '../frames/catalog';
import s from './Credit.module.css';
import { useKilnT } from '../i18n/kiln';
import { rich } from '../i18n/rich';

/**
 * The credits a frame's steps use, each once, in step order; `only` keeps those steps. An id the frame
 * doesn't credit throws (test/frame-credits.test.ts fails first).
 */
export function stepCredits(frameId: string, steps: StepCredits, only?: readonly string[]): FrameCredit[] {
  const all = FRAMES.find((f) => f.id === frameId)?.credits ?? [];
  const ids = [...new Set(Object.entries(steps).filter(([k]) => !only || only.includes(k)).flatMap(([, v]) => v ?? []))];
  return ids.map((id) => {
    const c = all.find((x) => x.id === id);
    if (!c) throw new Error(`${frameId}: no credit "${id}" in its frame.json`);
    return c;
  });
}

const To = ({ l }: { l: { name: string; href: string } }) => <a className="link" href={l.href} target="_blank" rel="noopener">{l.name}</a>;
const Glyph = () => (
  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth={1.6} strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
    <path d="m12 4 8 4-8 4-8-4z" /><path d="m4 12 8 4 8-4" /><path d="m4 16 8 4 8-4" />
  </svg>
);

/**
 * One credit, next to the step that uses it: "Uses Magisk by topjohnwu." With `built` (what the step
 * hands over, only `image` so far, each with its own message): "This image is built by <its maker> as part of <the project>."
 */
export function Credit({ c, built }: { c: FrameCredit; built?: 'image' }) {
  const t = useKilnT();
  return (
    <p className={`small ${s.credit}`}>
      <Glyph />
      <span>{built
        ? rich(t, 'credit.built.image', { who: <To l={c.who} />, project: <To l={c.project} /> })
        : rich(t, 'credit.uses', { project: <To l={c.project} />, who: <To l={c.who} /> })}</span>
    </p>
  );
}

/** Everything an install used, in one line: "Built on sunxi-tools by linux-sunxi and Magisk by topjohnwu." */
export function BuiltOn({ credits }: { credits: readonly FrameCredit[] }) {
  const t = useKilnT();
  if (!credits.length) return null;
  // the list in English's way ("A, B and C"), its joining words the language's
  const list = credits.map((c, i) => (
    <span key={c.id}>{i === 0 ? '' : i === credits.length - 1 ? ` ${t('credit.and')} ` : ', '}{rich(t, 'credit.item', { project: <To l={c.project} />, who: <To l={c.who} /> })}</span>
  ));
  return (
    <p className={`small ${s.credit}`}>
      <Glyph />
      <span>{rich(t, 'credit.builtOn', { list })}</span>
    </p>
  );
}
