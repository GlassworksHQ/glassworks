'use client';
// Shared Uplight stage for Kiln's wizard screens: one fixed lit-line y across every wizard screen,
// illuminating the glass stack, recovery board, waking panel, or exact picker hardware body above it,
// with a reserved row beneath the line so controls never move the lamp.
import { platePath } from '@glassworks/brand';
import type { FrameDesign } from '@glassworks/frame-card';
import type { CSSProperties, ReactNode } from 'react';
import { FRAMES, RENDERS } from '../frames/catalog';
import { useKilnT } from '../i18n/kiln';
import { useRecovery } from '../recovery/Recovery';
import type { RecoveryData, RecoveryPose } from '../recovery/player';
import type { DeviceStageSpec } from '../wizard/truth';
import { COMPACT_STAGE, poseFromModel, type StageBounds } from './deviceMorph';
import m from './DeviceMorphStage.module.css';
import { GlassworksMark } from './Mark';
import { usePhone } from './Shell';
import s from './UplightStage.module.css';

const PLATE_BOTTOM = platePath(60, 58, 60, 9);
const PLATE_MID = platePath(60, 31, 60, 9);
const PLATE_TOP = platePath(60, 4, 60, 9);
const PLATE_ASIDE = platePath(60, 20, 60, 9);

/** Generous desktop stage bounds for wizard previews (Wrong device & USB-only method) at ~420–450 px width. */
const WIZARD_DEVICE_STAGE: StageBounds = {
  wideMaxW: 440,
  stdMaxW: 390,
  tallMaxH: 340,
  uprightMaxH: 300,
  squareMaxH: 270,
  landMaxH: 276,
  slitMin: 160,
  slitMax: 320,
};

export interface LampSpec {
  /** Lamp height / intensity in 0..1. */
  height?: number;
  /** Sky-to-violet (Glassworks awake on Done) instead of Kiln ember. */
  cool?: boolean;
  /** Unlit lamp (errors, stopped, wrong device). */
  off?: boolean;
  /** Optional custom lit-line width in px (matches real device width on hardware previews). */
  slitWidth?: number;
}

function lampStyleOf(lamp: LampSpec): CSSProperties {
  const h = Math.max(0, Math.min(1, lamp.height ?? 0.6));
  const style: Record<string, string> = { '--h': h.toFixed(3) };
  if (lamp.slitWidth !== undefined) style['--sl'] = `${lamp.slitWidth}px`;
  return style as CSSProperties;
}

export function UplightStageFrame({
  lamp = {},
  compact = true,
  below,
  children,
}: {
  lamp?: LampSpec;
  compact?: boolean;
  below?: ReactNode;
  children: ReactNode;
}) {
  return (
    <div className={`${s.stage} ${compact ? s.stageCompact : ''}`}>
      <div className={s.above}>
        <div className={s.hairline} aria-hidden="true" />
        <div className={s.lampWrap} aria-hidden="true">
          <div
            className={`uplight-lamp ${s.lampPos}${lamp.cool ? ' cool' : ''}${lamp.off ? ' off' : ''}`}
            style={lampStyleOf(lamp)}
          />
        </div>
        <div className={s.content}>{children}</div>
      </div>
      <div className={s.below}>{below}</div>
    </div>
  );
}

export interface StackStageProps {
  lamp?: LampSpec;
  /** Bottom, middle, top ember fill opacity (0..1). */
  ember?: readonly [number, number, number];
  /** Top plate lit in cool sky-to-violet (100% install or Undo before restore). */
  coolTop?: boolean;
  /** Silver original plate returning inside the stack (Undo restoring / done). */
  originalInStack?: { at: 'mid' | 'bottom'; label?: string };
  /** Silver plate floating aside (`kept`: confirmed backup; `missing`: no usable backup yet). */
  aside?: 'kept' | 'missing' | 'none';
  /** Custom label for `aside="kept"` (e.g. "Your backup" when metadata cannot prove factory original). */
  asideLabel?: string;
}

export function StackStage({ lamp, ember = [1, 0, 0], coolTop = false, originalInStack, aside = 'none', asideLabel }: StackStageProps) {
  const t = useKilnT();
  const plates = [PLATE_BOTTOM, PLATE_MID, PLATE_TOP] as const;
  const showNewLabel = !originalInStack && !coolTop && ember[1] > 0;
  const showAppLabel = !originalInStack && (coolTop || ember[2] > 0);

  return (
    <UplightStageFrame lamp={lamp}>
      <div className={s.towerArea} aria-hidden="true">
        {aside !== 'none' && (
          <div className={`${s.aside} ${aside === 'missing' ? s.miss : ''}`}>
            <svg viewBox="4 14 112 72" aria-hidden="true">
              <path
                d={PLATE_ASIDE}
                fill={aside === 'missing' ? 'none' : 'url(#gw-keep)'}
                stroke="currentColor"
                strokeOpacity={aside === 'missing' ? 0.42 : 0.28}
                strokeDasharray={aside === 'missing' ? '4 3' : undefined}
                strokeWidth="1"
              />
            </svg>
            <span>{aside === 'missing' ? t('stage.noCopyYet') : (asideLabel ?? t('stage.yourOriginal'))}</span>
          </div>
        )}
        <div className={s.towerWrap}>
          <svg className={s.towerSvg} viewBox="4 -4 112 126" aria-hidden="true">
            {plates.map((d, i) => {
              const o = coolTop && !originalInStack ? 0 : (ember[i] ?? 0);
              return (
                <path
                  key={i}
                  d={d}
                  fill="url(#gw-ember)"
                  fillOpacity={o}
                  stroke="currentColor"
                  strokeOpacity={o > 0.95 ? 0 : 0.3 + 0.25 * (1 - o)}
                  strokeWidth="0.85"
                />
              );
            })}
            <path d={PLATE_TOP} fill="url(#gw-lit)" fillOpacity={coolTop ? 1 : 0} />
            {originalInStack && (
              <g className={`${s.origPlate} ${originalInStack.at === 'bottom' ? s.origBottom : ''}`}>
                <path d={PLATE_MID} fill="url(#gw-keep)" fillOpacity={1} stroke="currentColor" strokeOpacity={0.32} strokeWidth="1" />
              </g>
            )}
          </svg>
          <div className={s.towerLabels}>
            {originalInStack ? (
              <span className={`${s.towerLabel} ${s.on}`} style={{ top: originalInStack.at === 'bottom' ? '72%' : '50%' }}>
                {originalInStack.label ?? t('stage.yourOriginal')}
              </span>
            ) : (
              <>
                <span className={`${s.towerLabel} ${showNewLabel ? s.on : ''}`} style={{ top: '50%' }}>
                  {t('stage.newSoftware')}
                </span>
                <span className={`${s.towerLabel} ${showAppLabel ? s.on : ''}`} style={{ top: '28%' }}>
                  Glassworks
                </span>
              </>
            )}
          </div>
        </div>
      </div>
    </UplightStageFrame>
  );
}

interface RecoveryStageOptions {
  lamp?: LampSpec;
  dim?: boolean;
  pose?: RecoveryPose;
}

/** The instruction list can seek the exact player shown on the recovery stage. */
export function useRecoveryStage(data?: RecoveryData, { lamp = { height: 0.56 }, dim = false, pose = 'play' }: RecoveryStageOptions = {}) {
  const guide = useRecovery(data, { uplight: true, pose });
  if (!guide) return;
  const illustration = (
    <div className={`${s.stage} ${s.stageRecovery} ${dim ? s.dim : ''} howto-art`}>
      <div className="recview">
        <div className={`${s.above} ${s.recoveryAbove}`}>
          <div className={s.hairline} aria-hidden="true" />
          <div className={s.lampWrap} aria-hidden="true">
            <div
              className={`uplight-lamp ${s.lampPos}${lamp.cool ? ' cool' : ''}${lamp.off ? ' off' : ''}`}
              style={lampStyleOf(lamp)}
            />
          </div>
          {guide.drawing}
        </div>
        <div className={s.below}>{guide.controls}</div>
      </div>
    </div>
  );
  return { ...guide, illustration };
}

export function RecoveryStage({ data, ...options }: RecoveryStageOptions & { data: RecoveryData }) {
  return useRecoveryStage(data, options)?.illustration;
}

function panelAspect(design?: FrameDesign): 'wide' | 'square' | 'portrait' {
  const body = design?.model?.body;
  if (!body) return 'wide';
  const ratio = body.width / Math.max(1, body.height);
  if (ratio < 0.85) return 'portrait';
  if (ratio <= 1.2) return 'square';
  return 'wide';
}

export function PanelStage({ frameId, awake = false, screen, subtitle, caption, lamp, aside = 'none', asideLabel }: {
  frameId: string;
  /** True on Done / Choice: shows the dashboard render; lamp color stays controlled by `lamp`. */
  awake?: boolean;
  /** Explicit screen state (`awake` dashboard, `welcome` setup screen, or `dark` unlit screen). */
  screen?: 'awake' | 'welcome' | 'dark';
  /** Optional status line on the panel's welcome screen (e.g. "Connected to Home Net"). */
  subtitle?: string;
  /** Optional short cue below the lit line when the real panel is showing its welcome screen. */
  caption?: string;
  lamp?: LampSpec;
  /** Optional floating backup/original plate beside the panel (e.g. image choice). */
  aside?: 'kept' | 'missing' | 'none';
  asideLabel?: string;
}) {
  const t = useKilnT();
  const design = FRAMES.find((f) => f.id === frameId);
  const renderSrc = RENDERS[frameId] ?? Object.values(RENDERS)[0];
  const aspect = panelAspect(design);
  const frameCls = `${s.panelFrame} ${aspect === 'square' ? s.square : aspect === 'portrait' ? s.portrait : ''}`;
  const mode = screen ?? (awake ? 'awake' : 'welcome');

  return (
    <UplightStageFrame
      lamp={lamp ?? { height: 1, cool: mode === 'awake' }}
      below={caption ? <p className={s.panelCaption}>{caption}</p> : undefined}
    >
      <div className={s.panelArea} aria-hidden="true">
        {aside !== 'none' && (
          <div className={`${s.aside} ${aside === 'missing' ? s.miss : ''}`}>
            <svg viewBox="4 14 112 72" aria-hidden="true">
              <path
                d={PLATE_ASIDE}
                fill={aside === 'missing' ? 'none' : 'url(#gw-keep)'}
                stroke="currentColor"
                strokeOpacity={aside === 'missing' ? 0.42 : 0.28}
                strokeDasharray={aside === 'missing' ? '4 3' : undefined}
                strokeWidth="1"
              />
            </svg>
            <span>{asideLabel ?? (aside === 'missing' ? t('stage.notKept') : t('stage.yourOriginal'))}</span>
          </div>
        )}
        <div className={frameCls}>
          <div className={s.panelScreen} data-screen={mode}>
            {mode !== 'dark' && (
              <div className={s.panelWelcome} style={{ opacity: mode === 'welcome' ? 1 : 0 }}>
                <div className={`uplight-lamp cool ${s.panelInnerLamp}`} />
                <span className={s.panelMark}><GlassworksMark width={58} /></span>
                <b>{t('stage.welcome')}</b>
                {subtitle && <span>{subtitle}</span>}
              </div>
            )}
            {mode !== 'dark' && renderSrc && (
              <img className={s.panelRender} src={renderSrc} alt="" style={{ opacity: mode === 'awake' ? 1 : 0 }} />
            )}
          </div>
        </div>
      </div>
    </UplightStageFrame>
  );
}

/**
 * Real-geometry hardware preview standing on the exact same fixed lit line as every other wizard stage.
 * Uses the picker's own `poseFromModel` geometry (bezels, screen ratio, physical side buttons, finish) so
 * Wrong device and USB-only recovery methods show the exact recognizable device with zero SSR/hydration drift.
 */
export function DevicePreviewStage({ frameId, dim = false, off = false, label }: {
  frameId: string;
  dim?: boolean;
  off?: boolean;
  label?: string;
}) {
  const phone = usePhone();
  const design = FRAMES.find((f) => f.id === frameId) ?? FRAMES[0];
  if (!design) return null;
  const pose = poseFromModel(design.id, design.model, phone ? COMPACT_STAGE : WIZARD_DEVICE_STAGE);
  const renderSrc = RENDERS[design.id];
  const lamp: LampSpec = off
    ? { off: true, slitWidth: pose.slitWidth }
    : { height: 0.72, slitWidth: pose.slitWidth };

  return (
    <UplightStageFrame lamp={lamp}>
      <div
        className={`${s.deviceArea} ${dim ? s.deviceDim : ''}`}
        role="img"
        aria-label={label ?? design.name}
      >
        <div
          className={`${m.body} ${s.deviceBody}`}
          style={{
            width: `${pose.width}px`,
            height: `${pose.height}px`,
            borderRadius: `${pose.radius}px`,
          }}
          aria-hidden="true"
        >
          <div className={m.silvered} style={{ opacity: pose.silvered }} />
          <div className={m.lightFace} style={{ opacity: pose.faceLight }} />
          <div
            className={`${m.screen} ${pose.silvered > 0.5 ? m.silveredScreen : ''}`}
            style={{
              top: `${pose.bezelTop}px`,
              right: `${pose.bezelRight}px`,
              bottom: `${pose.bezelBottom}px`,
              left: `${pose.bezelLeft}px`,
              borderRadius: `${pose.screenRadius}px`,
            }}
          >
            {renderSrc && (
              <img
                className={m.render}
                src={renderSrc}
                alt=""
                style={{ opacity: pose.silvered > 0.5 ? 0.92 : 1 }}
              />
            )}
          </div>
          {pose.buttons.map((b, i) => (
            <span
              key={i}
              className={m.btnPart}
              style={{
                right: `${b.right}px`,
                top: `${b.topFrac * pose.height}px`,
                height: `${b.heightFrac * pose.height}px`,
                width: `${b.width}px`,
                borderRadius: `${b.radius}px`,
                opacity: pose.buttonPresence,
              }}
            >
              {b.dots.map(([dx, dy], j) => (
                <span key={j} className={m.btnDot} style={{ left: `${dx * 100}%`, top: `${dy * 100}%` }} />
              ))}
            </span>
          ))}
          <div className={m.sheen} />
        </div>
      </div>
    </UplightStageFrame>
  );
}

/** Shared renderer mapping a `DeviceStageSpec` from `wizard/truth.ts` onto the Uplight stage components. */
export function DeviceStage({ spec, frameId, recovery }: {
  spec: DeviceStageSpec;
  frameId: string;
  recovery?: RecoveryData;
}) {
  const t = useKilnT();
  if (spec.kind === 'recovery') {
    if (!recovery) return <DevicePreviewStage frameId={frameId} dim={spec.off} off={spec.off} />;
    return (
      <RecoveryStage
        data={recovery}
        lamp={spec.off ? { off: true } : { height: spec.wait ? 0.55 : 0.72 }}
        dim={spec.off}
        pose={spec.wait ? 'waiting' : spec.off ? 'stopped' : 'play'}
      />
    );
  }
  if (spec.kind === 'panel') {
    const asideLabel = spec.asideLabel === 'not-kept' ? t('stage.notKept') : spec.asideLabel === 'backup' ? t('stage.yourBackup') : t('stage.yourOriginal');
    const lamp: LampSpec = spec.lamp === 'off' ? { off: true } : { height: spec.lamp === 'cool' ? 1 : 0.72, cool: spec.lamp === 'cool' };
    return <PanelStage frameId={frameId} screen={spec.screen} lamp={lamp} aside={spec.aside} asideLabel={asideLabel} />;
  }
  if (spec.kind === 'stack') {
    const labelOf = (x?: 'original' | 'backup') => (x === 'backup' ? t('stage.yourBackup') : t('stage.yourOriginal'));
    return (
      <StackStage
        lamp={spec.off ? { off: true } : { height: spec.undoReturn === 'done' ? 0.85 : 0.72 }}
        ember={spec.ember}
        coolTop={spec.coolTop}
        originalInStack={spec.undoReturn ? { at: spec.undoReturn === 'done' ? 'bottom' : 'mid', label: labelOf(spec.undoLabel) } : undefined}
        aside={spec.aside}
        asideLabel={labelOf(spec.asideLabel)}
      />
    );
  }
  return <DevicePreviewStage frameId={frameId} dim={spec.dim} off={spec.off} />;
}
