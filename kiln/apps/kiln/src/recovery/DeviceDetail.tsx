import { DeviceModel } from '@glassworks/frame-card';
import { useImperativeHandle, useState, type Ref } from 'react';
import type { GuideStep, RecoveryData } from '@glassworks/kiln-core';
import { FRAMES, RENDERS } from '../frames/catalog';
import { useKilnT } from '../i18n/kiln';
import s from './DeviceDetail.module.css';

function UsbPicker({ name }: { name: string }) {
  const t = useKilnT();
  return (
    <div className={s.laptop}>
      <div className={s.browser}>
        <div className={s.chooser}>
          <b>USB</b>
          <div className={s.choice}>
            <svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
              <path d="M12 20V5m0 12-6-4V9m6 4 6-4V6" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinejoin="round" />
              <path d="M12 1 8.8 6h6.4ZM16 4h4v4h-4z" />
              <circle cx="6" cy="9" r="2" /><circle cx="12" cy="20" r="2.7" />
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

function Corner({ data, settings }: { data: RecoveryData; settings: string }) {
  return (
    <div className={s.screen}>
      <img className={s.dashboard} src={RENDERS[data.frame]} alt="" />
      <div className={s.gesture}><span className={s.touch} />×5</div>
      <div className={s.drawer}>
        <b>{data.screen?.short}</b>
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

/** Keep the moving view local to the model. The guide's one clock drives the turn and the tools. */
export function DeviceDetail({ data, step, id, turn }: {
  data: RecoveryData; step: GuideStep; id: string; turn?: Ref<(amount: number) => void>;
}) {
  const [amount, setAmount] = useState(0);
  useImperativeHandle(turn, () => setAmount, []);
  const screen = data.screen;
  const design = FRAMES.find(f => f.id === data.frame);
  const picker = step === 'pick' ? <UsbPicker name={screen?.short ?? data.name} /> : null;
  if (!design || !screen || (picker && !turn)) return picker;
  const at = data.port?.edge === 'back' ? data.port.at : undefined;
  // Look past the kickstand on the left, or around the speaker on the right.
  const yaw = at === 'speaker' ? 141 : -142;
  const pitch = at === 'pedestal' ? -5 : -13;
  const view = { rx: -5 + (pitch + 5) * amount, ry: -15 + (yaw + 15) * amount };
  // The player binds the cable to the rear SVG once. Keep it mounted behind the computer step.
  const device = (
    <DeviceModel id={id} model={design.model} label={data.name} view={view} aspect={640 / 400}
      rear={turn && <>
        <svg className={s.hardware} data-case="" />
        <svg className={s.lead} data-lead="" viewBox="0 -60 320 120"><use /></svg>
      </>}>
      {step === 'corner' && <Corner data={data} settings={screen.undoSettings} />}
      {(step === 'menu' || step === 'cover' || step === 'plug') && <Menu settings={screen.settings} page={screen.page} tap={screen.tap} />}
      {(step === 'trust' || step === 'allow') && <TrustPrompt allow={step === 'allow'} />}
    </DeviceModel>
  );
  return <>{device}{picker}</>;
}
