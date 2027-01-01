'use client';
// Windows' one-time USB setup as one step of a list, with its exact clicks, for a frame whose recovery mode always needs
// it (installer.json `winUsb`): before Connect, and the first thing to try after an empty list. Chrome on Windows leaves
// a device without a driver out of its list, so nothing on that screen can say it once the list is open.
import type { WinUsb } from '@glassworks/kiln-core';
import { rich as bold } from '../device/rich';
import { useKilnT } from '../i18n/kiln';
import { rich } from '../i18n/rich';
import { useSetupT } from '../i18n/setup';
import x from './WindowsUsb.module.css';

/** Zadig's own site, always: Kiln never hosts the program. */
export const ZADIG = 'https://zadig.akeo.ie/';

/**
 * Zadig has no translations, so its own words (Options, Install Driver…) stay English in every catalog. `afterEmpty`: the
 * person has just tried to connect and the list was empty, so its title doesn't say "before you connect".
 */
export function WindowsUsb({ setup, the, guide, afterEmpty }: { setup: WinUsb; the: string; guide?: string; afterEmpty?: boolean }) {
  const t = useKilnT();
  const st = useSetupT();
  return (
    <>
      <b className={x.title}>{afterEmpty ? t('winUsb.titleEmpty') : t('winUsb.title')}</b> {t('winUsb.once', { the })}
      <ol className={x.clicks}>
        <li>{rich(t, 'winUsb.open', { zadig: <a className="link" href={ZADIG} target="_blank" rel="noopener">{t('winUsb.zadig')}</a> }, { the })}</li>
        <li>{bold(t('winUsb.list'))}</li>
        <li>
          {bold(t('winUsb.pick', { id: `\`${setup.id}\`` }))}
          <strong className={x.only}>{t('winUsb.only')}</strong>
        </li>
        <li>{bold(t('winUsb.install'))}</li>
        <li>{setup.after === 'replug' ? t('winUsb.replug') : t('winUsb.recover', { the })}</li>
      </ol>
      <span className={x.missing}>
        {t('winUsb.missing', { the })}
        {guide && <>{' '}<a className="link" href={guide} target="_blank" rel="noopener">{st('kit.driver.guide')}</a></>}
      </span>
    </>
  );
}
