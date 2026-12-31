import { useId } from 'react';
import type { RecoveryData } from '@glassworks/kiln-core';
import { MATERIAL as M } from './materials';
import s from './DeviceDetail.module.css';

type Location = Extract<RecoveryData['port'], { edge: 'back' }>['at'];

/** Rear landmarks at device scale, with the hands-on work enlarged in the inset.
 * The cable approaches along the socket's normal. Its metal tip disappears as it seats. */
export function RearUsb({ at, lifting }: { at: Location; lifting: boolean }) {
  const covered = at === 'handle';
  const pedestal = at === 'pedestal';
  const id = useId();
  const paint = (name: string) => `url(#${id}-${name})`;
  const [x, y] = covered ? [184, 213] : pedestal ? [183, 356] : [238, 268];
  return (
    <svg viewBox="0 0 600 440" className={s.rear} fill="none" strokeLinejoin="round" strokeLinecap="round">
      <defs>
        <linearGradient id={id + '-case'} x2=".9" y2="1">
          <stop stopColor={M.plugA} /><stop offset=".12" stopColor={M.plugB} />
          <stop offset=".82" stopColor={M.plugC} /><stop offset="1" stopColor={M.caseB} />
        </linearGradient>
        <linearGradient id={id + '-cloth'}>
          <stop stopColor={M.plugB} /><stop offset=".07" stopColor={M.plugA} />
          <stop offset=".45" stopColor={M.slot} /><stop offset=".92" stopColor={M.plugB} />
          <stop offset="1" stopColor={M.plugC} />
        </linearGradient>
        <pattern id={id + '-weave'} width="5" height="5" patternUnits="userSpaceOnUse">
          <path d="M1 1l1 1m1.5 1.5 1 1" stroke="var(--s-fg)" opacity=".21" />
          <path d="M1 3l1 1m1-3 1 1" stroke={M.dark} opacity=".6" />
        </pattern>
        <linearGradient id={id + '-metal'} x1=".75" x2=".25" y2="1">
          <stop stopColor={M.screwEdge} /><stop offset=".24" stopColor="var(--s-fg)" />
          <stop offset=".53" stopColor={M.buttonCap} /><stop offset=".74" stopColor={M.slot} />
          <stop offset="1" stopColor={M.buttonCap} />
        </linearGradient>
        <linearGradient id={id + '-grip'} x1=".75" x2=".25" y2="1">
          <stop stopColor="var(--ember-a)" /><stop offset=".25" stopColor="var(--lamp-pa)" />
          <stop offset=".56" stopColor="var(--lamp-a)" /><stop offset="1" stopColor="var(--lamp-b)" />
        </linearGradient>
        <radialGradient id={id + '-close'}>
          <stop stopColor={M.plugB} /><stop offset="1" stopColor={M.caseB} />
        </radialGradient>
        <clipPath id={id + '-glass'}><circle cx="440" cy="147" r="139" /></clipPath>
      </defs>

      {covered ? (
        <g>
          <path d="M68 153h42m16 0h26" stroke={M.buttonCap} strokeWidth="7" />
          <rect x="14" y="152" width="340" height="236" rx="32" fill={paint('cloth')} stroke={M.screwEdge} />
          <rect x="14" y="152" width="340" height="236" rx="32" fill={paint('weave')} />
          <rect x="120" y="178" width="128" height="40" rx="20" fill={M.caseB} stroke={M.plugB} strokeWidth="3" />
          {lifting && <path className={s.insert} d="M120 198a20 20 0 0 1 20-20h88a20 20 0 0 1 0 40h-88a20 20 0 0 1-20-20 Z M126 195q0-12 14-12h88q14 0 14 12t-16 10q-42-11-84 0-16 2-16-10Z" fill={M.pins} fillRule="evenodd" />}
          <circle cx="184" cy="359" r="12" fill={M.slot} stroke={M.plugB} />
          <path d="M181 355a5.5 5.5 0 1 0 6 0m-3-2v5" stroke={M.buttonCap} strokeWidth="1.6" />
        </g>
      ) : pedestal ? (
        <g>
          <rect x="160" y="104" width="46" height="20" rx="9" fill={paint('case')} stroke={M.plugA} />
          <rect x="13" y="114" width="340" height="222" rx="11" fill={paint('case')} stroke={M.screwEdge} />
          <path d="M16 306h335" stroke={M.caseB} />
          <rect x="70" y="233" width="226" height="155" rx="5" fill={paint('metal')} />
          <rect x="70" y="233" width="226" height="155" rx="5" fill={paint('weave')} opacity=".62" />
          <rect x="173" y="348" width="20" height="32" rx="9" fill={M.sweep} />
          <circle cx="183" cy="370" r="6" fill={M.caseB} />
        </g>
      ) : (
        <g>
          <rect x="13" y="151" width="340" height="237" rx="5" fill={paint('case')} stroke={M.buttonCap} />
          <path d="M13 346l340-138" stroke={M.caseB} strokeWidth="6" />
          <circle cx="183" cy="268" r="68" fill={M.plugB} stroke={M.caseB} />
          <circle cx="183" cy="268" r="68" fill={paint('weave')} />
          <path d="M96 313 29 393" stroke={M.caseB} strokeWidth="20" />
          <path d="M96 313 29 393" stroke={paint('cloth')} strokeWidth="15" />
          <path d="M29 393q-14 18-29 16" stroke={M.plugA} strokeWidth="5" />
        </g>
      )}

      <g transform={`translate(${x} ${y})`}>
        <rect className={lifting ? s.reveal : undefined} x="-7" y="-2.5" width="14" height="5" rx="2.5" fill={M.boardBed} stroke={M.sweep} />
        <circle r="15" fill="var(--lamp-a)" fillOpacity=".2" stroke="var(--ember-a)" strokeWidth="2" />
        <circle className={s.locate} r="15" stroke="var(--ember-a)" strokeWidth="2" />
      </g>
      <path d={`M${x + 15} ${y}h39L350 209`} stroke="var(--ember-a)" strokeWidth="2" />

      <circle cx="440" cy="147" r="144" fill={M.boardBed} stroke="var(--ember-a)" strokeWidth="1.7" />
      <g clipPath={paint('glass')}>
        <circle cx="440" cy="147" r="139" fill={paint('close')} />
        <circle cx="440" cy="147" r="139" fill={paint('weave')} opacity=".67" />
        <g transform={covered ? 'translate(437 144)' : 'translate(400 144)'}>
          {covered && <rect x="-116" y="-60" width="232" height="93" rx="38" fill={M.boardBed} stroke={M.plugB} strokeWidth="4" />}
          <rect x="-53" y="-24" width="106" height="48" rx="19" fill={M.caseB} stroke={M.plugA} />
          <rect x="-38" y="-13" width="76" height="26" rx="13" stroke={paint('metal')} strokeWidth="4" fill={M.dark} />
          <path d="M-24 0h48" stroke={M.buttonCap} strokeWidth="5" />
          {lifting ? (
            <>
              <g className={s.wedge}>
                <path d="M0 24l25 1q6 1 14 6l120 73-24 42L16 52Z" fill={paint('grip')} stroke="var(--ember-a)" />
                <path d="M3 27 23 30 139 108" stroke="var(--lamp-pa)" strokeWidth="3" />
                <path d="M42 58l80 58" stroke="var(--tool-ink)" strokeWidth="4" opacity=".6" />
              </g>
              <g className={s.cap}>
                <path d="M-80-60H80a36 36 0 0 1 36 36V-3a36 36 0 0 1-36 36H-80a36 36 0 0 1-36-36v-21a36 36 0 0 1 36-36Z
                  M-78-51H78q27 0 27 24Q105-6 80-10Q0-31-80-10q-25 4-25-17 0-24 27-24Z"
                  fill={M.pins} fillRule="evenodd" stroke={M.buttonCap} strokeWidth="2" />
                <path d="M-103-18Q-98-7-80-10Q0-31 80-10q18 3 23-8" stroke="var(--s-fg)" strokeWidth="4" />
                <path d="M-99 22Q-95 29-80 29H80q15 0 19-7" stroke={M.buttonCap} strokeWidth="5" />
                <path d="M-24 32h54" stroke="var(--lamp-a)" strokeWidth="4" />
              </g>
            </>
          ) : (
            <g className={s.plug}>
              <g className={s.tip}>
                <path d="M-24-11h48q6 0 10 4l29 23v21H9L-32 8q-9-13 8-19" fill={paint('metal')} stroke={M.screw} />
                <path d="M-10-8 28 19M26-8l32 25" stroke="var(--s-fg)" strokeWidth="2" />
              </g>
              <path d="M13 6h57q9 0 14 6l51 43q14 16-5 28H71q-10 0-18-7L5 34Q-12 16 13 6" fill={paint('grip')} stroke="var(--ember-a)" />
              <rect x="57" y="52" width="84" height="33" rx="16" fill="var(--lamp-b)" />
              <path d="M102 69c65 47 20 104 94 128" stroke={M.boot} strokeWidth="21" />
              <path d="M102 67c65 47 20 104 94 128" stroke={M.buttonCap} strokeWidth="15" />
              <path d="M102 64c65 47 20 104 94 128" stroke={M.sweep} strokeWidth="5" />
              <path d="m100 68 22 18" stroke="var(--lamp-a)" strokeWidth="22" />
              <path d="m94 62 21 17" stroke="var(--ember-a)" strokeWidth="5" />
              <path d="M30 11 76 47h45L78 11" fill="var(--s-fg)" opacity=".16" />
              <path d="m62 18 24 20m-9-1 9 1-2-7M73 27v-7m-6 12h12" stroke="var(--tool-ink)" strokeWidth="3" />
            </g>
          )}
        </g>
      </g>
    </svg>
  );
}
