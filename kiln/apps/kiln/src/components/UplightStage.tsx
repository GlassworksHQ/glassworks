'use client';
// Shared Uplight stage for Kiln's wizard screens: one lamp standing on the bottom edge (or hairline on phones),
// illuminating the glass stack, recovery board, waking panel, or detected device above it.
import { platePath } from '@glassworks/brand';
import type { FrameDesign } from '@glassworks/frame-card';
import type { CSSProperties, ReactNode } from 'react';
import { FRAMES, RENDERS } from '../frames/catalog';
import { useKilnT } from '../i18n/kiln';
import { Recovery } from '../recovery/Recovery';
import type { RecoveryData, RecoveryPose } from '../recovery/player';
import { DeviceMorphStage } from './DeviceMorphStage';
import { GlassworksMark } from './Mark';
import { usePhone } from './Shell';
import s from './UplightStage.module.css';

const PLATE_BOTTOM = platePath(60, 58, 60, 9);
const PLATE_MID = platePath(60, 31, 60, 9);
const PLATE_TOP = platePath(60, 4, 60, 9);
const PLATE_ASIDE = platePath(60, 20, 60, 9);

export interface LampSpec {
  /** Lamp height / intensity in 0..1. */
  height?: number;
  /** Sky-to-violet (Glassworks awake on Done) instead of Kiln ember. */
  cool?: boolean;
  /** Unlit lamp (errors, stopped, wrong device). */
  off?: boolean;
}

export function UplightStageFrame({ lamp = {}, compact = true, children }: {
  lamp?: LampSpec;
  compact?: boolean;
  children: ReactNode;
}) {
  const h = Math.max(0, Math.min(1, lamp.height ?? 0.6));
  const style = { '--h': h.toFixed(3) } as CSSProperties;
  return (
    <div className={`${s.stage} ${compact ? s.stageCompact : ''}`}>
      <div className={s.hairline} aria-hidden="true" />
      <div className={s.lampWrap} aria-hidden="true">
        <div
          className={`uplight-lamp ${s.lampPos}${lamp.cool ? ' cool' : ''}${lamp.off ? ' off' : ''}`}
          style={style}
        />
      </div>
      <div className={s.content}>{children}</div>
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
  /** Silver "Your original" plate floating aside. */
  aside?: 'kept' | 'missing' | 'none';
}

export function StackStage({ lamp, ember = [1, 0, 0], coolTop = false, originalInStack, aside = 'none' }: StackStageProps) {
  const t = useKilnT();
  const plates = [PLATE_BOTTOM, PLATE_MID, PLATE_TOP] as const;
  const origD = originalInStack?.at === 'bottom' ? PLATE_BOTTOM : PLATE_MID;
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
            <span>{aside === 'missing' ? t('stage.noCopyYet') : t('stage.yourOriginal')}</span>
          </div>
        )}
        <div className={s.towerWrap}>
          <svg className={s.towerSvg} viewBox="4 -4 112 126" aria-hidden="true">
            {plates.map((d, i) => {
              const o = coolTop && !originalInStack ? 0 : ember[i]!;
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
              <path d={origD} fill="url(#gw-keep)" fillOpacity={1} stroke="currentColor" strokeOpacity={0.32} strokeWidth="1" />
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

export function RecoveryStage({ data, lamp = {}, dim = false, pose = 'play' }: {
  data: RecoveryData;
  lamp?: LampSpec;
  dim?: boolean;
  pose?: RecoveryPose;
}) {
  const h = Math.max(0, Math.min(1, lamp.height ?? 0.6));
  const style = { '--h': h.toFixed(3) } as CSSProperties;
  return (
    <div className={`${s.stage} ${s.stageRecovery}`}>
      <div className={`${s.recoveryWrap} ${dim ? s.dim : ''} howto-art`}>
        <Recovery
          data={data}
          uplight
          pose={pose}
          lamp={
            <div className={s.recoveryLampAnchor} aria-hidden="true">
              <div className={s.recoveryHairline} />
              <div
                className={`uplight-lamp ${s.recoveryLampPos}${lamp.cool ? ' cool' : ''}${lamp.off ? ' off' : ''}`}
                style={style}
              />
            </div>
          }
        />
      </div>
    </div>
  );
}

function panelAspect(design?: FrameDesign): 'wide' | 'square' | 'portrait' {
  const body = design?.model?.body;
  if (!body) return 'wide';
  const ratio = body.width / Math.max(1, body.height);
  if (ratio < 0.85) return 'portrait';
  if (ratio <= 1.2) return 'square';
  return 'wide';
}

export function PanelStage({ frameId, awake = false, subtitle, lamp }: {
  frameId: string;
  /** True on Done: shows the dashboard render and cools the lamp to sky-to-violet. */
  awake?: boolean;
  /** Optional status line on the panel's welcome screen (e.g. "Connected to Home Net"). */
  subtitle?: string;
  lamp?: LampSpec;
}) {
  const t = useKilnT();
  const design = FRAMES.find((f) => f.id === frameId);
  const renderSrc = RENDERS[frameId] ?? Object.values(RENDERS)[0];
  const aspect = panelAspect(design);
  const frameCls = `${s.panelFrame} ${aspect === 'square' ? s.square : aspect === 'portrait' ? s.portrait : ''}`;

  return (
    <UplightStageFrame lamp={lamp ?? { height: 1, cool: awake }}>
      <div className={s.panelArea} aria-hidden="true">
        <div className={frameCls}>
          <div className={s.panelScreen}>
            <div className={s.panelWelcome} style={{ opacity: awake ? 0 : 1 }}>
              <div className={`uplight-lamp cool ${s.panelInnerLamp}`} />
              <span className={s.panelMark}><GlassworksMark width={54} /></span>
              <b>{t('stage.welcome')}</b>
              {subtitle && <span>{subtitle}</span>}
            </div>
            {renderSrc && (
              <img className={s.panelRender} src={renderSrc} alt="" style={{ opacity: awake ? 1 : 0 }} />
            )}
          </div>
        </div>
      </div>
    </UplightStageFrame>
  );
}

export function DevicePreviewStage({ frameId, dim = false, off = false, label }: {
  frameId: string;
  dim?: boolean;
  off?: boolean;
  label?: string;
}) {
  const phone = usePhone();
  const design = FRAMES.find((f) => f.id === frameId) ?? FRAMES[0];
  if (off && design) {
    const renderSrc = RENDERS[design.id] ?? Object.values(RENDERS)[0];
    const aspect = panelAspect(design);
    const frameCls = `${s.panelFrame} ${aspect === 'square' ? s.square : aspect === 'portrait' ? s.portrait : ''}`;
    return (
      <UplightStageFrame lamp={{ off: true }}>
        <div className={`${s.panelArea} ${s.panelAreaGrounded} ${dim ? s.deviceDim : ''}`} role="img" aria-label={label ?? design.name}>
          <div className={frameCls}>
            <div className={s.panelScreen}>
              {renderSrc && <img className={s.panelRender} src={renderSrc} alt="" />}
            </div>
          </div>
        </div>
      </UplightStageFrame>
    );
  }
  return (
    <div className={`${s.deviceWrap} ${dim ? s.dim : ''}`}>
      <DeviceMorphStage design={design} compact={phone} label={label} />
    </div>
  );
}
