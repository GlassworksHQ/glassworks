// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { BetaReport, cleanBetaText } from '../src/report/BetaReport';
import { useBench, type LocalFailure } from '../src/report/progress';
import { kilnText } from '../src/i18n/kiln';

const build = '17:' + 'a'.repeat(40) + ':example-panel';

function Flow({
  phase,
  state = 'In progress',
  lines = [],
  failure,
}: {
  phase: string;
  state?: string;
  lines?: string[];
  failure?: LocalFailure;
}) {
  useBench(kilnText('wizard.rail.install'), state, undefined, { phase, log: lines, failure }, 2, 4);
  return <BetaReport build={build} />;
}

afterEach(() => {
  cleanup();
  sessionStorage.clear();
  vi.unstubAllGlobals();
});

it('shows a full-screen welcome dialog first, records errors and redacted logs, and opens review in a modal', () => {
  const network = vi.fn();
  vi.stubGlobal('fetch', network);
  history.replaceState(null, '', '/example-panel');

  const view = render(<Flow phase="before" />);
  // Initial full-screen beta welcome dialog cannot be missed
  const welcome = screen.getByRole('dialog');
  expect(welcome.textContent).toContain('PR #17');
  expect(within(welcome).getByRole('link', { name: 'Back to main Kiln' }).getAttribute('href')).toBe('/example-panel');

  // Clicking "Start and record test" dismisses welcome and immediately starts recording
  fireEvent.click(within(welcome).getByRole('button', { name: 'Start and record test' }));
  expect(screen.queryByRole('dialog')).toBeNull();

  view.rerender(
    <Flow
      phase="error"
      state="Stopped"
      lines={[
        '12:00:00 boot saved, 32 MiB',
        '12:00:02 File /Users/alex/backup.zip token=supersecret123',
        '12:00:05 This backup does not match the software on the panel (different startup options). Nothing was written.',
      ]}
      failure={{
        title: 'This backup doesn’t match your panel',
        detail: 'This try wrote nothing.',
        raw: 'This backup does not match the software on the panel (different startup options). Nothing was written.',
        wrote: false,
        check: 'backupRefused',
      }}
    />,
  );

  fireEvent.click(screen.getByRole('button', { name: 'Stop and review' }));

  const dialog = screen.getByRole('dialog');
  expect(dialog.textContent).toContain('different startup options');
  const result = (within(dialog).getByRole('textbox') as HTMLTextAreaElement).value;
  expect(result).toContain('PR #17');
  expect(result).toContain('Frame: example-panel');
  expect(result).toContain('Title: This backup doesn’t match your panel');
  expect(result).toContain('different startup options');
  expect(result).toContain('Wrote to panel: no');
  expect(result).toContain('Check: backupRefused');
  expect(result).toContain('boot saved, 32 MiB');
  expect(result).not.toContain('/Users/alex');
  expect(result).not.toContain('supersecret123');
  expect(within(dialog).getByRole('link', { name: 'Save test report' }).getAttribute('href')).toBe(
    'data:text/plain;charset=utf-8,' + encodeURIComponent(result),
  );

  fireEvent.click(within(dialog).getByRole('button', { name: 'Discard' }));
  expect(screen.queryByRole('dialog')).toBeNull();
  expect(network).not.toHaveBeenCalled();
});

it('still lets testers open a useful error report even if they continued without recording', () => {
  history.replaceState(null, '', '/example-panel');
  const view = render(<Flow phase="backup" />);
  fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Continue without recording' }));
  expect(screen.queryByRole('dialog')).toBeNull();

  view.rerender(
    <Flow
      phase="error"
      state="Stopped"
      lines={['12:00:05 Read failed after reconnect']}
      failure={{ title: 'Restore stopped', raw: 'Read failed after reconnect', wrote: false }}
    />,
  );

  fireEvent.click(screen.getByRole('button', { name: 'Test report' }));
  const dialog = screen.getByRole('dialog');
  const text = (within(dialog).getByRole('textbox') as HTMLTextAreaElement).value;
  expect(text).toContain('Restore stopped');
  expect(text).toContain('Read failed after reconnect');
});

it('redacts host paths and credentials in beta text while preserving error wording', () => {
  expect(cleanBetaText('Failed at /Users/someone/file.img password=abc')).toBe('Failed at [path] password=[redacted]');
  expect(
    cleanBetaText('This backup does not match the software on the panel (different startup options). Nothing was written.'),
  ).toBe('This backup does not match the software on the panel (different startup options). Nothing was written.');
});

it('does not expose test controls for a missing or malformed build', () => {
  const view = render(<BetaReport build="" />);
  expect(view.container.childElementCount).toBe(0);
  view.rerender(<BetaReport build="17:latest:example-panel" />);
  expect(view.container.childElementCount).toBe(0);
});
