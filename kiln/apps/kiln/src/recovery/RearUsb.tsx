import { useId } from 'react';
import type { RecoveryData } from '@glassworks/kiln-core';
import { MATERIAL as M } from './materials';
import { plugDrawing } from './player';
import s from './DeviceDetail.module.css';

type Location = Extract<RecoveryData['port'], { edge: 'back' }>['at'];

/** One solid rubber insert in both views. Only its lower edge yields to the blade. */
function HandleInsert({ id }: { id: string }) {
  return (
    <>
      <radialGradient id={id + '-rubber'} cx=".45" cy=".62" r=".62">
        <stop stopColor={M.pins} /><stop offset=".56" stopColor={M.screw} />
        <stop offset="1" stopColor={M.buttonCap} />
      </radialGradient>
      <mask id={id + '-profile'} maskUnits="userSpaceOnUse" x="-118" y="-62" width="236" height="94">
        <rect x="-116" y="-60" width="232" height="89" rx="36" fill="white" />
        <g transform="translate(0 29)">
          <path className={s.bow} d="M-80 0C-45 0 -24 -1 0 -1S45 0 80 0V1H-80Z" fill="black" />
        </g>
      </mask>
      <rect id={id + '-face'} x="-116" y="-60" width="232" height="89" mask={`url(#${id}-profile)`} />
      <g id={id + '-insert'} className={s.cap}>
        <use href={'#' + id + '-face'} y="4" fill={M.screwEdge} />
        <use href={'#' + id + '-face'} y="-1.5" fill={M.sweep} />
        <use href={'#' + id + '-face'} fill={`url(#${id}-rubber)`} />
      </g>
    </>
  );
}

/** Rear landmarks at device scale, with the hands-on work enlarged in the inset.
 * The cable approaches along the socket's normal. Its metal tip disappears as it seats. */
export function RearUsb({ at, lifting }: { at: Location; lifting: boolean }) {
  const covered = at === 'handle';
  const pedestal = at === 'pedestal';
  const id = useId();
  const connector = plugDrawing(id + '-plug');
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
        {lifting && (
          <>
            <linearGradient id={id + '-steel'} x2="0" y2="1">
              <stop stopColor={M.plugA} /><stop offset=".24" stopColor={M.sweep} />
              <stop offset=".52" stopColor={M.screwEdge} /><stop offset=".84" stopColor={M.plugB} />
              <stop offset="1" stopColor={M.slot} />
            </linearGradient>
            <linearGradient id={id + '-grip'} x2="0" y2="1">
              <stop stopColor="var(--ember-a)" /><stop offset=".25" stopColor="var(--lamp-pa)" />
              <stop offset=".56" stopColor="var(--lamp-a)" /><stop offset="1" stopColor="var(--lamp-b)" />
            </linearGradient>
            <HandleInsert id={id} />
          </>
        )}
        <radialGradient id={id + '-close'}>
          <stop stopColor={M.plugB} /><stop offset="1" stopColor={M.caseB} />
        </radialGradient>
        {!lifting && <g dangerouslySetInnerHTML={{ __html: connector.gradient }} />}
        <clipPath id={id + '-socket'}><rect x="0" y="-70" width="210" height="140" /></clipPath>
        <clipPath id={id + '-glass'}><circle cx="440" cy="147" r="139" /></clipPath>
      </defs>

      {covered ? (
        <g>
          <path d="M68 153h42m16 0h26" stroke={M.buttonCap} strokeWidth="7" />
          <rect x="14" y="152" width="340" height="236" rx="32" fill={paint('cloth')} stroke={M.screwEdge} />
          <rect x="14" y="152" width="340" height="236" rx="32" fill={paint('weave')} />
          <rect x="120" y="178" width="128" height="40" rx="20" fill={M.caseB} stroke={M.plugB} strokeWidth="3" />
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

      <rect className={lifting ? s.reveal : undefined} x={x - 7} y={y - 2.5} width="14" height="5" rx="2.5" fill={M.boardBed} stroke={M.sweep} />
      {lifting && (
        <g className={s.insert} transform="translate(184 204) scale(.55 .43)">
          <use href={'#' + id + '-insert'} />
        </g>
      )}
      <g transform={`translate(${x} ${y})`}>
        <circle r="15" fill="var(--lamp-a)" fillOpacity=".2" stroke="var(--ember-a)" strokeWidth="2" />
        <circle className={s.locate} r="15" stroke="var(--ember-a)" strokeWidth="2" />
      </g>
      <path d={`M${x + 15} ${y}h39L350 209`} stroke="var(--ember-a)" strokeWidth="2" />

      <circle cx="440" cy="147" r="144" fill={M.boardBed} stroke="var(--ember-a)" strokeWidth="1.7" />
      <g clipPath={paint('glass')}>
        <circle cx="440" cy="147" r="139" fill={paint('close')} />
        <circle cx="440" cy="147" r="139" fill={paint('weave')} opacity=".67" />
        <g transform="translate(440 126)">
          {covered && <rect x="-116" y="-60" width="232" height="93" rx="38" fill={M.boardBed} stroke={M.plugB} strokeWidth="4" />}
          <g className={lifting ? s.reveal : undefined}>
            <rect x="-30" y="-14" width="60" height="28" rx="11" fill={M.caseB} stroke={M.plugA} />
            <rect x="-21" y="-7.5" width="42" height="15" rx="7.5" stroke={paint('metal')} strokeWidth="2.5" fill={M.dark} />
            <path d="M-13 0h26" stroke={M.buttonCap} strokeWidth="3" />
          </g>
          {!lifting && <ellipse className={s.socket} rx="36" ry="19" stroke="var(--ember-b)" strokeWidth="1.8" />}
          {lifting ? (
            <>
              <g className={s.driver}>
                <path d="M0-4 14-6 25-4.5H70V4.5H25L14 6 0 4Z" fill={paint('steel')} stroke={M.plugB} />
                <path d="M0-4 14-6 21-3 0 2Z" fill={M.pins} />
                <path d="M0-4V4" stroke={M.sweep} strokeWidth="1.5" />
                <rect x="56" y="-10" width="24" height="20" rx="4" fill={M.caseB} stroke={M.plugB} />
                <path d="M60-6H71M62-9V9M67-9V9" stroke={M.slot} strokeWidth="2" />
                <path d="M72-12Q72-18 78-18H84Q93-12 103-15L148-20V20L103 15Q93 12 84 18H78Q72 18 72 12Z"
                  fill={paint('grip')} stroke="var(--ember-a)" />
                <path d="M81-13V13M104 6L148 8" stroke="var(--tool-ink)" strokeWidth="5" opacity=".6" />
                <path d="M103-9 148-13" stroke="var(--lamp-pa)" strokeWidth="3" />
              </g>
              <use href={'#' + id + '-insert'} />
              <path className={s.edge} d="M-15 32H27" stroke="var(--lamp-a)" strokeWidth="3.5" />
            </>
          ) : (
            // Project the same plug along the socket's axis. Clip at the rim so
            // the metal tongue slides into the socket as it does in the case view.
            <g transform="matrix(.9 2.55 -4.1 0 -3 -9)">
              <path className={s.lead} d="M3 0H58" stroke="var(--ember-a)" strokeWidth=".5" strokeDasharray="1.5 1.5" />
              <g clipPath={paint('socket')}>
                <g className={s.plug} data-plug="" dangerouslySetInnerHTML={{ __html: connector.body }} />
              </g>
            </g>
          )}
        </g>
      </g>
    </svg>
  );
}
