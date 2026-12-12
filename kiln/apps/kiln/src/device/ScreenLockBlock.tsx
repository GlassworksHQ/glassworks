// Done's screen-lock block (issue 522): a PIN, pattern or password means someone unlocks the device by hand each time
// its screen turns off. Shown only when Kiln read a lock; when it can't tell, Done says nothing. The words are the
// frame's (kiln-core UsbFrame `screenLock`).
import type { UsbInstalled } from '@glassworks/kiln-core';
import { useKilnT } from '../i18n/kiln';

export function ScreenLockBlock({ lock, words }: { lock?: UsbInstalled['screenLock']; words: { line: string; help: string } }) {
  const t = useKilnT();
  if (lock !== 'secure') return null;
  return (
    <div className="su" role="group" aria-label={t('screenLock.title')}>
      <div className="spread"><span>{t('screenLock.title')}</span><i className="w">{t('usb.grant.on')}</i></div>
      <span className="small">{words.line} <a className="link" href={words.help} target="_blank" rel="noreferrer">{t('screenLock.how')}</a></span>
    </div>
  );
}
