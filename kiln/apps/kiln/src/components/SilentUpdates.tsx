// The Silent updates block after a tablet's install (issue 422, the maintainer, 2026-11-18): whether the app's updates
// install with nobody at the device, as Kiln read it back. The name, a word in the grants list's colours (y on, n neutral,
// w attention), and one line on what it means (device/updates.ts). The last page has a line of its own (Installed.tsx).
import './SilentUpdates.css';
import { useText } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';

import type { SilentWords } from '@glassworks/kiln-core';

export type { SilentWords };

export function SilentUpdates({ words }: { words: SilentWords | null }) {
  const t = useKilnT();
  const tx = useText();
  if (!words) return null;
  return (
    <div className="su" role="group" aria-label={t('onDevice.setup.updates')}>
      <div className="spread"><span>{t('onDevice.setup.updates')}</span><i className={words.tone}>{tx(words.word)}</i></div>
      <span className="small">{tx(words.line)}</span>
    </div>
  );
}
