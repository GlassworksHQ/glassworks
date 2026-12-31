import { DeviceModel } from '@glassworks/frame-card';
import type { GuideStep, RecoveryData, UsbFrame } from '@glassworks/kiln-core';
import { useId, useMemo } from 'react';
import { UplightStageFrame } from '../components/UplightStage';
import { FRAMES, RENDERS } from '../frames/catalog';
import { cap } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';
import { useGuide } from '../recovery/Guide';
import s from './UsbSetupGuide.module.css';

type Mode = 'install' | 'undo' | 'named' | 'debug' | 'allow';
type Instruction = { move: GuideStep; title: string; detail?: string };

/** Build one of the player's ordinary step lists from the current frame's instructions. */
function instructionsFor(dev: UsbFrame, mode: Mode | undefined, t: ReturnType<typeof useKilnT>) {
  const prepared = dev.prepared;
  const guide = prepared?.walkthrough;
  if (!guide || !mode || mode === 'named') return;
  const design = FRAMES.find(f => f.id === dev.id);
  if (!design) return;
  const { path, tap } = dev.identifyPicked().steps.unlock;
  const [settings, page] = path;
  if (!settings || !page) return;
  const steps: Instruction[] = [];
  if (mode === 'debug') {
    steps.push(
      { move: 'pick', title: t('ask.choose', { the: dev.the }), detail: t('usb.prepared.pickAgain') },
      { move: 'allow', title: t('usb.allow.title', { the: dev.the }), detail: cap(t('usb.allow.lede', { the: dev.the })) },
    );
  } else if (mode === 'allow') {
    steps.push({ move: 'trust', title: t('usb.allow.mock.always') }, { move: 'allow', title: t('usb.allow.mock.allow') });
  } else {
    if (mode === 'undo') steps.push({ move: 'corner', title: guide.corner, detail: guide.cornerDetail });
    steps.push({ move: 'menu', title: [...path, tap].join(' → '), detail: mode === 'undo' ? prepared.undoIntro : prepared.intro });
    if (guide.handleCover) steps.push({ move: 'cover', ...guide.handleCover });
    steps.push({ move: 'plug', ...guide.cable });
  }
  const { width, height, depth, radius } = design.model.body;
  const pedestal = design.model.parts?.some(part => part.kind === 'pedestal');
  const data: RecoveryData = {
    frame: dev.id,
    name: dev.name,
    body: { w: width, h: height, thickness: depth, radius },
    port: { edge: 'back', kind: 'usb-c', at: guide.handleCover ? 'handle' : pedestal ? 'pedestal' : 'speaker' },
    screen: { short: dev.short, settings, page, tap, undoSettings: guide.undoSettings },
    steps: steps.map(step => step.move),
    labels: Object.fromEntries(steps.map(step => [step.move, step.title])),
  };
  return { data, steps };
}

export function useUsbSetupGuide(dev: UsbFrame, mode?: Mode, { off, reveal }: { off?: boolean; reveal?: () => void } = {}) {
  const t = useKilnT();
  const previewId = useId();
  const sequence = useMemo(() => instructionsFor(dev, mode, t), [dev, mode, t]);
  const player = useGuide(sequence?.data, { uplight: true });
  const guide = dev.prepared?.walkthrough;
  if (!mode || !guide) return;
  const lamp = off ? { off: true } : { height: 0.72 };
  if (mode === 'named') {
    const design = FRAMES.find(f => f.id === dev.id);
    if (!design) return;
    return {
      illustration: (
        <UplightStageFrame fit lamp={lamp}>
          <div className={s.preview}>
            <DeviceModel id={previewId} model={design.model} label={dev.name} view={{ rx: -5, ry: -15 }} aspect={1.36} screen={RENDERS[dev.id]} />
          </div>
        </UplightStageFrame>
      ),
    };
  }
  if (!sequence || !player) return;
  const { id, index, element: stage } = player;
  const instructions = mode !== 'allow' && (
    <>
      <ol className={s.steps}>
        {sequence.steps.map((step, i) => (
          <li key={step.move}>
            <button type="button" aria-label={t('recovery.show', { label: step.title })} aria-describedby={`${id}-${step.move}`}
              aria-controls={reveal ? undefined : id} aria-current={!reveal && index === i ? 'step' : undefined}
              onClick={() => {
                player.seek(i);
                if (!stage.current) reveal?.();
                else if (stage.current.getBoundingClientRect().top < 0) stage.current.scrollIntoView({ block: 'center' });
              }}>
              <span className={s.number} aria-hidden="true">{i + 1}</span>
              <span><b>{step.title}</b><small id={`${id}-${step.move}`}>{step.detail}</small></span>
            </button>
          </li>
        ))}
      </ol>
      {mode === 'undo' && <p className="small">{guide.offline}</p>}
    </>
  );
  const illustration = (
    <UplightStageFrame fit lamp={lamp} below={<div className={s.controls}>{player.controls}</div>}>
      {player.drawing}
    </UplightStageFrame>
  );
  return { illustration, instructions };
}
