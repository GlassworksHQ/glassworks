'use client';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import type { BridgeHeader } from '@glassworks/kiln-core';
import { LABELS, mount, type Player, type PlayerWords, type RecoveryData, type RecoveryPose } from './player';
import { useText } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';

/** Always-visible high-contrast 2D header pinout card so users never bridge power (+5V) or relay pins by mistake. */
function PinoutCard({ header }: { header: BridgeHeader }) {
  const t = useKilnT();
  const cols = Math.max(...header.rows.map((r) => r.length), 1);
  const rows = header.rows.length;
  const avoid = new Set(header.avoid ?? []);
  const [a, b] = header.connect;
  const isTarget = (r: number, c: number) => (r === a[0] && c === a[1]) || (r === b[0] && c === b[1]);
  const cellW = 76;
  const cellH = 44;
  const gapX = 8;
  const gapY = 10;
  const padX = 28;
  const topY = 56;
  const gridW = cols * cellW + (cols - 1) * gapX;
  const gridH = rows * cellH + (rows - 1) * gapY;
  const svgW = gridW + padX * 2;
  const svgH = topY + gridH + (header.warning ? 54 : 24);
  const center = ([r, c]: [number, number]): [number, number] => [
    padX + c * (cellW + gapX) + cellW / 2,
    topY + r * (cellH + gapY) + cellH / 2,
  ];
  const [ax, ay] = center(a);
  const [bx, by] = center(b);
  const arcY = 22;
  // Route each wire cleanly around the outside of the connector shell so it never crosses another pin.
  const exitPath = ([r, c]: [number, number], [px, py]: [number, number]) => {
    if (r === 0) return { start: `${px} ${py - cellH / 2}`, elbow: `${px} ${arcY}` };
    if (c === 0) return { start: `${padX} ${py}`, elbow: `10 ${py} L 10 ${arcY}` };
    if (c === cols - 1) return { start: `${padX + gridW} ${py}`, elbow: `${svgW - 10} ${py} L ${svgW - 10} ${arcY}` };
    return { start: `${px} ${py + cellH / 2}`, elbow: `${px} ${topY + gridH + 14}` };
  };
  const endA = exitPath(a, [ax, ay]);
  const endB = exitPath(b, [bx, by]);
  const wireD = `M ${endA.start} L ${endA.elbow} L ${endB.elbow} L ${endB.start}`;
  const midX = svgW / 2;
  const badgeText = header.resistor ?? '';
  const badgeW = badgeText ? Math.max(72, badgeText.length * 8.5 + 24) : 0;

  return (
    <div className="pinout-card">
      <div className="pinout-head">{header.orientation}</div>
      <svg
        viewBox={`0 0 ${svgW} ${svgH}`}
        role="img"
        aria-label={(badgeText
          ? t('recovery.pinout.resistor', {
            orientation: header.orientation,
            a: header.rows.at(a[0])?.at(a[1]) ?? '',
            b: header.rows.at(b[0])?.at(b[1]) ?? '',
            resistor: badgeText,
          })
          : t('recovery.pinout.label', {
            orientation: header.orientation,
            a: header.rows.at(a[0])?.at(a[1]) ?? '',
            b: header.rows.at(b[0])?.at(b[1]) ?? '',
          })) + (header.warning ? ` ${header.warning}` : '')}
      >
        <rect x={padX - 10} y={topY - 10} width={gridW + 20} height={gridH + 20} rx={12} className="pinout-shell" />
        <path d={wireD} fill="none" strokeLinejoin="round" className="pinout-wire" />
        {badgeText && (
          <g transform={`translate(${midX} ${arcY})`}>
            <rect x={-badgeW / 2} y={-12} width={badgeW} height={24} rx={12} className="pinout-resistor" />
            <text x={0} y={4.5} textAnchor="middle" className="pinout-resistor-text">{badgeText}</text>
          </g>
        )}
        {header.rows.map((row, r) => row.map((label, c) => {
          const x = padX + c * (cellW + gapX);
          const y = topY + r * (cellH + gapY);
          const target = isTarget(r, c);
          const danger = !target && avoid.has(label);
          const muted = !target && !danger && label === 'NC';
          const cls = target ? 'pinout-pin is-target' : danger ? 'pinout-pin is-danger' : muted ? 'pinout-pin is-muted' : 'pinout-pin';
          return (
            <g key={`${r}-${c}`} className={cls}>
              <rect x={x} y={y} width={cellW} height={cellH} rx={8} />
              <circle cx={x + 12} cy={y + cellH / 2} r={3.5} />
              <text x={x + cellW / 2 + 5} y={y + cellH / 2 + 5} textAnchor="middle">{label}</text>
            </g>
          );
        }))}
        {header.warning && (
          <text x={svgW / 2} y={topY + gridH + 34} textAnchor="middle" className="pinout-warn">{header.warning}</text>
        )}
      </svg>
    </div>
  );
}

export function Recovery({
  data,
  uplight = false,
  pose = 'play',
  lamp,
  aboveClass,
  belowClass,
}: {
  data: RecoveryData;
  uplight?: boolean;
  pose?: RecoveryPose;
  /** Optional Uplight lamp rendered inside the fixed-height stage above the reserved controls row. */
  lamp?: ReactNode;
  aboveClass?: string;
  belowClass?: string;
}) {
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
      hold: t('recovery.hold'),
      wiring: t('recovery.uart.wiring'), vcc: t('recovery.uart.vcc'),
      uartTitle: (label, voltage) => t('recovery.uart.title', { label, voltage }),
    };
    const p = mount(element, data, (i) => { if (i >= 0) setBeat(i); }, words, { uplight, pose });
    player.current = p;
    if (pose !== 'play') {
      setPlaying(false);
      return () => {
        p.stop();
        player.current = null;
      };
    }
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
  }, [data, t, uplight, pose]);
  // a frame's own labels are its words; Kiln's are made texts (player.ts)
  const label = (st: RecoveryData['steps'][number]) => data.labels?.[st] ?? tx(LABELS[st]!);
  const labels = data.steps.map(label);
  const wiring = data.uart ? ` ${t('recovery.uart.label', { label: data.uart.label, voltage: data.uart.voltage, what: data.uart.what })}` : '';
  function toggle() {
    if (playing) player.current?.stop();
    else player.current?.play();
    setPlaying(!playing);
  }
  const showControls = pose === 'play';
  const showPinout = (pose === 'play' || pose === 'waiting') && Boolean(data.button?.bridge?.header);
  const controls = showControls || showPinout ? (
    <>
      {showControls && (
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
      )}
      {showPinout && data.button?.bridge?.header && <PinoutCard header={data.button.bridge.header} />}
    </>
  ) : null;

  if (uplight) {
    return (
      <div className="recview">
        <div className={aboveClass}>
          {lamp}
          <svg ref={svg} role="img" aria-label={t('recovery.label', { name: data.name, steps: labels.join(', '), button: data.button?.what ?? '' }) + wiring} />
        </div>
        <div className={belowClass}>{controls}</div>
      </div>
    );
  }

  return (
    <div className="recview">
      <svg ref={svg} role="img" aria-label={t('recovery.label', { name: data.name, steps: labels.join(', '), button: data.button?.what ?? '' }) + wiring} />
      {controls}
    </div>
  );
}
