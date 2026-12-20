'use client';
import { useEffect, useRef, useState } from 'react';
import { LABELS, mount, type Player, type PlayerWords, type RecoveryData } from './player';
import { useText } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';

export function Recovery({ data }: { data: RecoveryData }) {
  const t = useKilnT();
  const tx = useText();
  const svg = useRef<SVGSVGElement>(null);
  const player = useRef<Player | null>(null);
  const [beat, setBeat] = useState(0);
  const [playing, setPlaying] = useState(false);
  useEffect(() => {
    const element = svg.current;
    if (!element) return;
    const words: PlayerWords = {
      wiring: t('recovery.uart.wiring'), vcc: t('recovery.uart.vcc'),
      uartTitle: (label, voltage) => t('recovery.uart.title', { label, voltage }),
    };
    const p = mount(element, data, (i) => { if (i >= 0) setBeat(i); }, words);
    player.current = p;
    const motion = matchMedia('(prefers-reduced-motion: reduce)');
    const update = () => {
      if (motion.matches) {
        p.stop();
        p.seek(data.steps.length - 1);
      } else p.play();
      setPlaying(!motion.matches);
    };
    update();
    motion.addEventListener('change', update);
    return () => {
      motion.removeEventListener('change', update);
      p.stop();
      player.current = null;
    };
  }, [data, t]);
  // a frame's own labels are its words; Kiln's are made texts (player.ts)
  const label = (st: RecoveryData['steps'][number]) => data.labels?.[st] ?? tx(LABELS[st]!);
  const labels = data.steps.map(label);
  const wiring = data.uart ? ` ${t('recovery.uart.label', { label: data.uart.label, voltage: data.uart.voltage, what: data.uart.what })}` : '';
  function toggle() {
    if (playing) player.current?.stop();
    else player.current?.play();
    setPlaying(!playing);
  }
  return (
    <div className="recview">
      <svg ref={svg} role="img" aria-label={t('recovery.label', { name: data.name, steps: labels.join(', '), button: data.button?.what ?? '' }) + wiring} />
      <div className="guide-controls" role="group" aria-label={t('recovery.controls')}>
        <div className="guide-track">
          {labels.map((label, i) => (
            <button key={i} type="button" aria-label={t('recovery.show', { label })} title={label}
              aria-current={beat === i ? 'step' : undefined} onClick={() => { player.current?.seek(i); }} />
          ))}
        </div>
        <button type="button" className="guide-toggle" onClick={toggle} aria-label={playing ? t('recovery.pause') : t('recovery.play')}>
          <svg width="16" height="16" viewBox="0 0 16 16" fill="currentColor" aria-hidden="true">
            <path d={playing ? 'M3 2h3v12H3zM10 2h3v12h-3z' : 'M3 1l11 7-11 7z'} />
          </svg>
        </button>
        <span>{labels[beat]}</span>
        <button type="button" className="guide-toggle" aria-label={t('recovery.replay')} onClick={() => {
          player.current?.play();
          player.current?.seek(0);
          setPlaying(true);
        }}>
          <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
            <path d="M3 4v6h6M3 10a9 9 0 1 1 2 8" />
          </svg>
        </button>
      </div>
    </div>
  );
}
