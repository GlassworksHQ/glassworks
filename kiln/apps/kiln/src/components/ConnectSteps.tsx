import type { ReactNode } from 'react';
import { useKilnT } from '../i18n/kiln';
import x from '../wizard/screens.module.css';
import { Instructions } from './Kit';

/** The checklist records the person's progress independently of animation playback. */
export function ConnectSteps({ steps }: { steps: readonly ReactNode[] }) {
  const t = useKilnT();
  return (
    <div className={x.ticksWrap}>
      <Instructions steps={steps} label={t('connect.steps')} />
    </div>
  );
}

export function ConnectAction({ children, hint }: { children: ReactNode; hint: ReactNode }) {
  return (
    <div className={x.connectActs}>
      {children}
      <span className={x.askInline}>{hint}</span>
    </div>
  );
}
