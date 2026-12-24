'use client';
import { useKilnT } from '../i18n/kiln';
import { DeviceModel, STAGE_TEXT, StatusPill, cardTags, ships, testedText, type FrameDesign } from '@glassworks/frame-card';
import * as RadioGroup from '@radix-ui/react-radio-group';
import { useId, type MouseEvent } from 'react';
import { RENDERS, kilnRoute } from '../frames/catalog';
import s from './FrameCard.module.css';

export function FrameCard({ f, onActivate }: { f: FrameDesign; onActivate?: (e: MouseEvent<HTMLButtonElement>) => void }) {
  const t = useKilnT();
  const installable = ships(f.status) && !!kilnRoute(f);
  const id = useId();
  const stage = f.status === 'stable' ? '' : `, ${STAGE_TEXT[f.status]}`;
  const tags = cardTags(f.ratings).map((t) => t.text);
  const tested = f.tested && testedText(f.tested);
  return (
    <RadioGroup.Item
      value={f.id}
      disabled={!installable}
      onClick={installable ? onActivate : undefined}
      className={s.pick}
      aria-label={`${f.name}${stage}${installable ? '' : t('picker.notInstallable')}`}
      aria-describedby={id}
    >
      <div className={s.thumb} aria-hidden="true">
        <DeviceModel id={f.id} model={f.model} label={f.name} screen={RENDERS[f.id]} aspect={1.25} />
      </div>
      <span className={s.copy}>
        <span>{f.name}</span>
        <small>{tested ?? tags.slice(0, 2).join(' · ')}</small>
      </span>
      {stage && <StatusPill stage={f.status} />}
      {installable && <span className={s.radio} aria-hidden="true" />}
      <span id={id} className="visually-hidden">{[f.summary, tested, f.legacy, ...tags].filter(Boolean).join(' ')}</span>
    </RadioGroup.Item>
  );
}
