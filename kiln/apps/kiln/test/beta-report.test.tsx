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
  const welcome = screen.getByRole('dialog');
  expect(welcome.textContent).toContain('PR #17');
  expect(within(welcome).getByRole('link', { name: 'Back to main Kiln' }).getAttribute('href')).toBe('/example-panel');

  fireEvent.click(within(welcome).getByRole('button', { name: 'Start and record test' }));
  expect(screen.queryByRole('dialog')).toBeNull();

  view.rerender(
    <Flow
      phase="error"
      state="Stopped"
      lines={[
        '12:00:00 boot saved, 32 MiB',
        '12:00:02 File /Users/alex/backup.zip token=supersecret123',
        '12:00:03 panel connected to Wi-Fi HomeNet-5G',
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
  expect(result).not.toContain('HomeNet-5G');
  expect(within(dialog).getByRole('link', { name: 'Save test report' }).getAttribute('href')).toBe(
    'data:text/plain;charset=utf-8,' + encodeURIComponent(result),
  );

  fireEvent.click(within(dialog).getByRole('button', { name: 'Discard' }));
  expect(screen.queryByRole('dialog')).toBeNull();
  expect(network).not.toHaveBeenCalled();
});

it('shows the latest error (not a stale earlier one) when opening Test report without recording', () => {
  history.replaceState(null, '', '/example-panel');
  const view = render(<Flow phase="backup" />);
  fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Continue without recording' }));

  view.rerender(
    <Flow
      phase="error"
      state="Stopped"
      lines={['12:00:05 First failure']}
      failure={{ title: 'First error', raw: 'FIRST ERROR', wrote: false }}
    />,
  );
  fireEvent.click(screen.getByRole('button', { name: 'Test report' }));
  expect((within(screen.getByRole('dialog')).getByRole('textbox') as HTMLTextAreaElement).value).toContain('FIRST ERROR');
  fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Close' }));

  view.rerender(
    <Flow
      phase="error"
      state="Stopped"
      lines={['12:01:05 Second failure']}
      failure={{ title: 'Second error', raw: 'SECOND ERROR', wrote: false }}
    />,
  );
  fireEvent.click(screen.getByRole('button', { name: 'Test report' }));
  const text = (within(screen.getByRole('dialog')).getByRole('textbox') as HTMLTextAreaElement).value;
  expect(text).toContain('SECOND ERROR');
  expect(text).not.toContain('FIRST ERROR');
});

it('keeps recording new lines past a 400-line capped log buffer', () => {
  history.replaceState(null, '', '/example-panel');
  const initialLog = Array.from({ length: 400 }, (_, i) => `12:00:00 step line ${i}`);
  const view = render(<Flow phase="flash" lines={initialLog} />);
  fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Start and record test' }));

  const shiftedLog = [...initialLog.slice(1), '12:01:00 step line 400'];
  view.rerender(<Flow phase="flash" lines={shiftedLog} />);

  fireEvent.click(screen.getByRole('button', { name: 'Stop and review' }));
  const text = (within(screen.getByRole('dialog')).getByRole('textbox') as HTMLTextAreaElement).value;
  expect(text).toContain('step line 400');
});

it('redacts Wi-Fi SSIDs, serials, EUI64, .local hosts, and paths with spaces while preserving error wording', () => {
  expect(cleanBetaText('panel connected to Wi-Fi HomeNet-5G')).toBe('panel connected to Wi-Fi [redacted]');
  expect(cleanBetaText('connected to Wi-Fi St. Mary Home')).toBe('connected to Wi-Fi [redacted]');
  expect(cleanBetaText('Wi-Fi FakeNet to the new app')).toBe('Wi-Fi [redacted] to the new app');
  expect(cleanBetaText('Wi-Fi FakeNet: sent to the new app, connected')).toBe('Wi-Fi [redacted]: sent to the new app, connected');
  expect(cleanBetaText("disabled: it saved the panel's Wi-Fi (Home & Garden)")).toBe(
    "disabled: it saved the panel's Wi-Fi ([redacted])",
  );
  expect(cleanBetaText("still on hotspot so it didn't join HomeNet")).toBe("still on hotspot so it didn't join [redacted]");
  expect(cleanBetaText('serial 0123456789ABCDEF serial number ABC123456 PAN ID 0x1a2b eui64 0011223344556677')).toBe(
    'serial [redacted] serial number [redacted] PAN ID [redacted] eui64 [redacted]',
  );
  expect(cleanBetaText('connecting to panel-office.local')).toBe('connecting to [host]');
  expect(cleanBetaText('saved at /Users/John Smith/backup.zip')).toBe('saved at [path]');
  expect(cleanBetaText('saved at /Volumes/USB Drive/boot.img')).toBe('saved at [path]');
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
