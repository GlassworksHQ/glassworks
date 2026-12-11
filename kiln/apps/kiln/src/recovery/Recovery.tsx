'use client';
// A frame's recovery steps: the player's drawing, and the step chips under it that follow it.
import { useEffect, useRef, useState } from 'react';
import { LABELS, mount, type RecoveryData } from './player';
import { useText } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';

export function Recovery({ data }: { data: RecoveryData }) {
  const svg = useRef<SVGSVGElement>(null);
  const [beat, setBeat] = useState(-1);
  useEffect(() => {
    const p = mount(svg.current!, data, setBeat);
    p.play();
    return () => p.stop();
  }, [data]);
  const t = useKilnT();
  const tx = useText();
  // a frame's own labels are its words; Kiln's are made texts (player.ts)
  const label = (st: RecoveryData['steps'][number]) => data.labels?.[st] ?? tx(LABELS[st]!);
  return (
    <>
      <div className="recview">
        <svg ref={svg} role="img" aria-label={t('recovery.label', { name: data.name, steps: data.steps.map(label).join(', '), button: data.button?.what ?? '' })} />
      </div>
      <ol className="beats" aria-hidden="true">
        {data.steps.map((st, i) => <li key={st} className={i === beat ? 'on' : beat > i ? 'past' : ''}>{i + 1} · {label(st)}</li>)}
      </ol>
    </>
  );
}
