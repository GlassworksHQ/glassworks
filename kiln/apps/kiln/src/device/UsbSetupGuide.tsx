import { DeviceModel } from '@glassworks/frame-card';
import type { UsbFrame } from '@glassworks/kiln-core';
import { useCallback, useId, useRef, useState, type CSSProperties } from 'react';
import { GuideControls } from '../components/GuideControls';
import { UplightStageFrame } from '../components/UplightStage';
import { FRAMES, RENDERS } from '../frames/catalog';
import { cap } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';
import { RearUsb } from './RearUsb';
import s from './UsbSetupGuide.module.css';

type Scene = 'corner' | 'menu' | 'cover' | 'cable' | 'pick' | 'trust' | 'allow';
type Mode = 'install' | 'undo' | 'named' | 'debug' | 'allow';
type Beat = { scene: Scene; title: string; detail?: string };
const seconds: Record<Scene, number> = { corner: 6, menu: 6, cover: 4.8, cable: 4.4, pick: 5, trust: 3, allow: 3 };

function UsbPicker({ name }: { name: string }) {
  const t = useKilnT();
  return (
    <div className={s.laptop}>
      <div className={s.browser}>
        <div className={s.chooser}>
          <b>USB</b>
          <div className={s.choice}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
              <path d="M12 20V3l-2 3h4l-2-3M12 16l-5-4V9m5 4 5-4V7" />
              <circle cx="12" cy="20" r="1.6" /><circle cx="7" cy="9" r="1" /><path d="M16 7h2V5h-2z" />
            </svg>
            {name}
          </div>
          <div className={s.connect}>{t('common.connect')}</div>
          <svg className={s.cursor} viewBox="0 0 20 24" stroke="var(--night)" strokeWidth="1.5" fill="var(--s-fg)" strokeLinejoin="round">
            <path d="M2 2v19l5-5 3.4 6 3.6-2-3.4-6H18Z" />
          </svg>
        </div>
      </div>
    </div>
  );
}

function Corner({ dev, settings }: { dev: UsbFrame; settings: string }) {
  return (
    <div className={s.screen}>
      <img className={s.dashboard} src={RENDERS[dev.id]} alt="" />
      <div className={s.gesture}><span className={s.touch} />×5</div>
      <div className={s.drawer}>
        <b>{dev.short}</b>
        <i /><i />
        <div>{settings}<span className={s.chevron} /><span className={s.touch} /></div>
      </div>
    </div>
  );
}

/** The labels are the ones to look for on the device. A tap is visible even on firmware
 * where the switch looks exactly the same before and after it is pressed. */
function Menu({ settings, page, tap }: { settings: string; page: string; tap: string }) {
  return (
    <div className={s.screen}>
      <b className={s.heading}>{settings}</b>
      <div className={s.sidebar}>
        <i /><i /><i /><i /><i />
        <b>{page}<span className={s.touch} /></b>
      </div>
      <div className={s.setting}>
        <i />
        <div>{tap}<span className={s.chevron} /><span className={s.touch} /></div>
        <i />
      </div>
    </div>
  );
}

function TrustPrompt({ allow }: { allow: boolean }) {
  const t = useKilnT();
  return (
    <div className={s.screen}>
      <div className={s.dialog}>
        <b>{t('usb.allow.mock.title')}</b>
        <span>{t('usb.allow.mock.fingerprint')}</span>
        <div className={s.trust}>
          <i>{allow ? '✓' : <span className={s.touch} />}</i>
          {t('usb.allow.mock.always')}
        </div>
        <div className={s.actions}>
          {t('usb.allow.mock.cancel')}
          <b>{t('usb.allow.mock.allow')}{allow && <span className={s.touch} />}</b>
        </div>
      </div>
    </div>
  );
}

/** One timeline for the written steps and the player. CSS owns the clock, so pausing
 * also freezes a tap, the camera or a cable mid-move. It never drives the USB session. */
export function useUsbSetupGuide(dev: UsbFrame, mode?: Mode, { off, reveal }: { off?: boolean; reveal?: () => void } = {}) {
  const t = useKilnT();
  const id = useId();
  const stage = useRef<HTMLDivElement>(null);
  // The phone reading guide has a player in each chapter. Wait for the reader to reach it.
  const observe = useCallback((node: HTMLDivElement | null) => {
    stage.current = node;
    if (!node || typeof IntersectionObserver !== 'function') return;
    const observer = new IntersectionObserver(([entry]) => {
      node.toggleAttribute('data-offscreen', !entry?.isIntersecting);
    });
    observer.observe(node);
    return () => {
      observer.disconnect();
      stage.current = null;
    };
  }, []);
  const start = { mode, index: 0, run: 0, playing: true, delay: 0 };
  const [cue, setCue] = useState(start);
  const prepared = dev.prepared;
  const guide = prepared?.walkthrough;
  if (guide && cue.mode !== mode) setCue(start);
  if (!mode || !prepared || !guide) return;
  const design = FRAMES.find((f) => f.id === dev.id);
  if (!design) return;
  const view = { rx: -5, ry: -15 };
  const lamp = off ? { off: true } : { height: 0.72 };
  if (mode === 'named') {
    return {
      illustration: (
        <UplightStageFrame fit lamp={lamp}>
          <div className={s.stage}>
            <div className={s.preview}>
              <DeviceModel id={id} model={design.model} label={dev.name} view={view} aspect={1.36} screen={RENDERS[dev.id]} />
            </div>
          </div>
        </UplightStageFrame>
      ),
    };
  }
  const { path, tap } = dev.identifyPicked().steps.unlock;
  const [settings, page] = path;
  if (!settings || !page) return;
  const steps: Beat[] = [];
  if (mode === 'debug') {
    steps.push(
      { scene: 'pick', title: t('ask.choose', { the: dev.the }), detail: t('usb.prepared.pickAgain') },
      { scene: 'allow', title: t('usb.allow.title', { the: dev.the }), detail: cap(t('usb.allow.lede', { the: dev.the })) },
    );
  } else if (mode === 'allow') {
    steps.push({ scene: 'trust', title: t('usb.allow.mock.always') }, { scene: 'allow', title: t('usb.allow.mock.allow') });
  } else {
    if (mode === 'undo') steps.push({ scene: 'corner', title: guide.corner, detail: guide.cornerDetail });
    steps.push({ scene: 'menu', title: [...path, tap].join(' → '), detail: mode === 'undo' ? prepared.undoIntro : prepared.intro });
    if (guide.handleCover) steps.push({ scene: 'cover', ...guide.handleCover });
    steps.push({ scene: 'cable', ...guide.cable });
  }
  const index = cue.mode === mode ? cue.index : 0;
  const beat = steps[index];
  if (!beat) return;
  const { scene, title } = beat;
  function seek(next: number, playing = cue.playing) {
    const target = steps[next]?.scene;
    if (!target) return;
    // While paused, show the action itself. The five corner taps precede the drawer.
    const delay = playing ? 0 : -seconds[target] * (target === 'corner' ? 0.25 : 0.55);
    setCue({ mode, index: next, run: cue.run + 1, playing, delay });
  }

  const instructions = mode !== 'allow' && (
    <>
      <ol className={s.steps}>
        {steps.map((step, i) => (
          <li key={step.scene}>
            <button type="button" aria-label={t('recovery.show', { label: step.title })} aria-controls={id} aria-describedby={`${id}-${step.scene}`}
              aria-current={index === i ? 'step' : undefined}
              onClick={() => {
                seek(i);
                if (!stage.current) reveal?.();
                else if (stage.current.getBoundingClientRect().top < 0) stage.current.scrollIntoView({ block: 'center' });
              }}>
              <span className={s.number} aria-hidden="true">{i + 1}</span>
              <span><b>{step.title}</b><small id={`${id}-${step.scene}`}>{step.detail}</small></span>
            </button>
          </li>
        ))}
      </ol>
      {mode === 'undo' && <p className="small">{guide.offline}</p>}
    </>
  );
  const controls = (
    <div className={s.controls}>
      <GuideControls labels={steps.map(step => step.title)} beat={index} playing={cue.playing}
        onSeek={seek} onToggle={() => { setCue({ ...cue, playing: !cue.playing }); }} onReplay={() => { seek(0, true); }} />
    </div>
  );
  const illustration = (
    <UplightStageFrame fit lamp={lamp} below={controls}>
      <div ref={observe} id={id} className={s.stage} role="img" aria-label={title}>
        <div key={`${mode}-${cue.run}`} className={s.scene} data-scene={scene} aria-hidden="true"
          style={{ '--duration': `${seconds[scene]}s`, '--delay': `${cue.delay}s`, '--play': cue.playing ? 'running' : 'paused' } as CSSProperties}
          onAnimationEnd={event => {
            if (event.target === event.currentTarget && cue.playing) seek((index + 1) % steps.length);
          }}>
          {scene === 'pick' ? <UsbPicker name={dev.short} />
            : scene === 'cover' || scene === 'cable'
              ? <RearUsb covered={!!guide.handleCover} pedestal={design.model.parts?.some(p => p.kind === 'pedestal')} lifting={scene === 'cover'} />
              : <DeviceModel id={id} model={design.model} label={dev.name} view={view} aspect={1.36}>
                {scene === 'corner' && <Corner dev={dev} settings={guide.undoSettings} />}
                {scene === 'menu' && <Menu settings={settings} page={page} tap={tap} />}
                {(scene === 'trust' || scene === 'allow') && <TrustPrompt allow={scene === 'allow'} />}
              </DeviceModel>}
        </div>
      </div>
    </UplightStageFrame>
  );
  return { illustration, instructions };
}
