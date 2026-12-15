'use client';
// Modal prompt shown on any Kiln frame page when ADB detects a different dedicated frame than the one selected.
import * as Dialog from '@radix-ui/react-dialog';
import Link from 'next/link';
import type { DetectedFrame } from '@glassworks/frames/catalog';
import { useKilnT } from '../i18n/kiln';

export function WrongFrameDialog({
  detected,
  expectedName,
  onSwitch,
  onDismiss,
}: {
  detected?: DetectedFrame;
  expectedName: string;
  onSwitch: () => void;
  onDismiss: () => void;
}) {
  const t = useKilnT();
  const target = detected ? (detected.hasGlassworks ? `${detected.route}/set-up` : detected.route) : '/';
  return (
    <Dialog.Root open={!!detected} onOpenChange={(open) => { if (!open) onDismiss(); }}>
      <Dialog.Portal>
        <Dialog.Overlay className="overlay" />
        <Dialog.Content className="sheet dialog">
          {detected && (
            <>
              <Dialog.Title asChild><h3>{t('wrongFrame.title')}</h3></Dialog.Title>
              <Dialog.Description>
                {t('wrongFrame.body', { expected: expectedName, detected: detected.name })}
              </Dialog.Description>
              <div className="dlg-foot">
                <button type="button" className="btn ghost" onClick={onDismiss}>{t('usb.allow.mock.cancel')}</button>
                <Link className="btn ember" href={target} onClick={onSwitch}>
                  {t('wrongFrame.switch', { name: detected.name })}
                </Link>
              </div>
            </>
          )}
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}
