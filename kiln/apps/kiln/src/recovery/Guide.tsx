'use client';
import { useCallback, useId, useRef, useState } from 'react';
import { useText } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';
import { DeviceDetail } from './DeviceDetail';
import { isDetail, LABELS, mount, type MountOptions, type Player, type RecoveryData } from './player';
import s from './DeviceDetail.module.css';

/** The same drawing, step selection and transport can appear beside the instructions
 * on desktop or in the middle of a reading guide on a phone. */
export function useGuide(data?: RecoveryData, { uplight = false, pose = 'play' }: MountOptions = {}) {
  const t = useKilnT();
  const tx = useText();
  const id = useId();
  const element = useRef<SVGSVGElement | HTMLDivElement | null>(null);
  const player = useRef<Player | null>(null);
  const turn = useRef<((amount: number) => void) | null>(null);
  const pending = useRef<number | null>(null);
  const [beat, setBeat] = useState(0);
  const [playing, setPlaying] = useState(false);
  const ref = useCallback((node: SVGSVGElement | HTMLDivElement | null) => {
    if (!node || !data) return;
    element.current = node;
    const p = mount(node, data, i => { if (i >= 0) setBeat(i); }, {
      hold: t('recovery.hold'),
      wiring: t('recovery.uart.wiring'), vcc: t('recovery.uart.vcc'),
      uartTitle: (label, voltage) => t('recovery.uart.title', { label, voltage }),
    }, { uplight, pose, onTurn: amount => turn.current?.(amount) });
    player.current = p;
    const reducedStep = pose === 'play' ? (data.screen ? 0 : data.steps.length - 1) : undefined;
    const motion = reducedStep !== undefined && typeof window.matchMedia === 'function'
      ? window.matchMedia('(prefers-reduced-motion: reduce)') : undefined;
    const update = () => {
      if (reducedStep === undefined) return;
      if (motion?.matches) {
        p.stop();
        p.seek(reducedStep);
      } else p.play();
      setPlaying(!motion?.matches);
    };
    update();
    motion?.addEventListener('change', update);
    if (pending.current !== null) {
      p.seek(pending.current);
      pending.current = null;
    }
    // Keep an offscreen chapter on its first step until the reader reaches it.
    const observer = reducedStep !== undefined && typeof IntersectionObserver === 'function'
      ? new IntersectionObserver(entries => { p.setVisible(entries.at(-1)?.isIntersecting ?? false); }) : undefined;
    observer?.observe(node);
    return () => {
      observer?.disconnect();
      motion?.removeEventListener('change', update);
      p.stop();
      element.current = null;
      player.current = null;
    };
  }, [data, t, uplight, pose]);

  function onSeek(index: number) {
    if (player.current) player.current.seek(index);
    else pending.current = index;
  }
  function onToggle() {
    if (playing) player.current?.stop();
    else player.current?.play();
    setPlaying(!playing);
  }
  function onReplay() {
    player.current?.play();
    player.current?.seek(0);
    setPlaying(true);
  }

  if (!data) return;
  const index = beat < data.steps.length ? beat : 0;
  const step = data.steps[index];
  if (!step) return;
  const labels = data.steps.map(move => {
    const fallback = LABELS[move];
    return data.labels?.[move] ?? (fallback ? tx(fallback) : data.name);
  });
  const wiring = data.uart ? ` ${t('recovery.uart.label', { label: data.uart.label, voltage: data.uart.voltage, what: data.uart.what })}` : '';
  const controls = pose === 'play' && (
    <GuideControls labels={labels} beat={index} playing={playing} onSeek={onSeek} onToggle={onToggle} onReplay={onReplay} />
  );
  const detail = isDetail(step);
  const rear = data.port?.edge === 'back' && data.steps.some(move => move === 'cover' || move === 'plug');
  const drawing = data.steps.some(isDetail) ? (
    <div ref={ref} id={id} className={s.stage} role="img" aria-label={labels[index]}>
      {!rear && data.steps.some(move => !isDetail(move)) && (
        <svg data-case="" data-scene={detail ? undefined : step} style={{ display: detail ? 'none' : 'block' }} aria-hidden="true" />
      )}
      {(detail || rear) && (
        <div className={s.scene} data-scene={step} aria-hidden="true">
          <DeviceDetail data={data} step={step} id={id} turn={rear ? turn : undefined} />
        </div>
      )}
    </div>
  ) : (
    <svg ref={ref} id={id} role="img" aria-label={t('recovery.label', { name: data.name, steps: labels.join(', '), button: data.button?.what ?? '' }) + wiring} />
  );
  return { drawing, controls, id, element, index, seek: onSeek };
}

function GuideControls({ labels, beat, playing, onSeek, onToggle, onReplay }: {
  labels: string[];
  beat: number;
  playing: boolean;
  onSeek: (index: number) => void;
  onToggle: () => void;
  onReplay: () => void;
}) {
  const t = useKilnT();
  return (
    <div className="guide-controls" role="group" aria-label={t('recovery.controls')}>
      <div className="guide-track">
        {labels.map((label, i) => (
          <button key={i} type="button" aria-label={t('recovery.show', { label })} title={label}
            aria-current={beat === i ? 'step' : undefined} onClick={() => { onSeek(i); }} />
        ))}
      </div>
      <button type="button" className="guide-toggle" onClick={onToggle} aria-label={playing ? t('recovery.pause') : t('recovery.play')}>
        <svg width="16" height="16" viewBox="0 0 16 16" fill="currentColor" aria-hidden="true">
          <path d={playing ? 'M3 2h3v12H3zM10 2h3v12h-3z' : 'M3 1l11 7-11 7z'} />
        </svg>
      </button>
      <span>{labels[beat]}</span>
      <button type="button" className="guide-toggle" aria-label={t('recovery.replay')} onClick={onReplay}>
        <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
          <path d="M3 4v6h6M3 10a9 9 0 1 1 2 8" />
        </svg>
      </button>
    </div>
  );
}
