'use client';
// A frame in Kiln's picker: the shared card (@glassworks/frame-card) as a radio item. Picking it is
// what Continue installs; a frame Kiln can't install yet is shown but can't be picked. A stable frame shows no status
// pill: only a frame that isn't there yet says its stage (Beta, Alpha, Under development, Planned). When Clarity has
// measured the frame, its derived grade appears as a subtle chip on the card.
import { FrameCardBody, STAGE_TEXT, frameCardClass, ships, useTilt, type FrameDesign } from '@glassworks/frame-card';
import * as RadioGroup from '@radix-ui/react-radio-group';
import { useId } from 'react';
import { CLARITY, RENDERS, kilnRoute } from '../frames/catalog';
import s from './FrameCard.module.css';

export function FrameCard({ f, onActivate }: { f: FrameDesign; onActivate?: () => void }) {
  const tilt = useTilt<HTMLButtonElement>();
  const installable = ships(f.status) && !!kilnRoute(f);
  const clarity = CLARITY[f.id];
  const id = useId();
  const stage = f.status === 'stable' ? '' : `, ${STAGE_TEXT[f.status]}`;
  return (
    <RadioGroup.Item
      {...tilt}
      value={f.id}
      disabled={!installable}
      onClick={installable ? onActivate : undefined}
      className={`glass ${frameCardClass} ${s.pick}`}
      aria-label={`${f.name}${stage}${installable ? '' : ', not installable from Kiln yet'}`}
      aria-describedby={`${id}-summary${f.tested ? ` ${id}-tested` : ''}${f.legacy ? ` ${id}-legacy` : ''} ${id}-tags`}
    >
      <FrameCardBody f={f} idPrefix={id} screen={RENDERS[f.id]} pill={f.status !== 'stable'} />
      {clarity && (
        <span className={s.clarityLine}>
          <span className={`${s.clarityChip} ${s[`c_${clarity.band}`]}`}>
            <span className={s.cDot} aria-hidden="true" />
            {clarity.name} <b>{clarity.grade}</b>
          </span>
        </span>
      )}
    </RadioGroup.Item>
  );
}
