'use client';
// Modal prompt shown on any Kiln frame page when ADB detects a different dedicated frame than the one selected.
import * as Dialog from '@radix-ui/react-dialog';
import Link from 'next/link';
import type { DetectedFrame } from '@glassworks/frames/catalog';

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
  const target = detected ? (detected.hasGlassworks ? `${detected.route}/set-up` : detected.route) : '/';
  return (
    <Dialog.Root open={!!detected} onOpenChange={(open) => { if (!open) onDismiss(); }}>
      <Dialog.Portal>
        <Dialog.Overlay className="overlay" />
        <Dialog.Content className="sheet dialog">
          {detected && (
            <>
              <Dialog.Title asChild><h3>Different panel detected</h3></Dialog.Title>
              <Dialog.Description>
                {`You selected ${expectedName}, but Kiln detected ${detected.name}. Nothing was changed. Switch to the matching setup?`}
              </Dialog.Description>
              <div className="dlg-foot">
                <button type="button" className="btn ghost" onClick={onDismiss}>Cancel</button>
                <Link className="btn ember" href={target} onClick={onSwitch}>
                  {`Switch to ${detected.name}`}
                </Link>
              </div>
            </>
          )}
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}
