// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { BetaReport } from '../src/report/BetaReport';
import { useBench } from '../src/report/progress';
import { kilnText } from '../src/i18n/kiln';

const build = '17:' + 'a'.repeat(40) + ':example-panel';
function Flow({ phase, lines = [] }: { phase: string; lines?: string[] }) {
  useBench(kilnText('wizard.rail.install'), 'In progress', undefined, { phase, log: lines }, 2, 4);
  return <BetaReport build={build} />;
}

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

it('collects only after consent, for the pinned frame, and ends with a reviewable local report', () => {
  const network = vi.fn();
  vi.stubGlobal('fetch', network);
  history.replaceState(null, '', '/example-panel');
  const view = render(<Flow phase="before" />);
  view.rerender(<Flow phase="backup" lines={['12:00:00 boot saved, 32 MiB', 'private detail']} />);
  expect(screen.queryByRole('textbox')).toBeNull();
  fireEvent.click(screen.getByText('Record test'));
  view.rerender(<Flow phase="patch" />);
  history.replaceState(null, '', '/unrelated');
  view.rerender(<Flow phase="other" />);
  fireEvent.click(screen.getByText('Stop and review'));
  history.replaceState(null, '', '/example-panel');
  view.rerender(<Flow phase="after" />);
  const result = (screen.getByRole('textbox') as HTMLTextAreaElement).value;
  expect(result).toContain('PR #17');
  expect(result).toContain('boot saved, 32 MiB');
  expect(result).toContain('patch');
  expect(result).not.toMatch(/before|private|12:00:00|other|after/);
  expect(screen.getByRole('link').getAttribute('href')).toBe('data:text/plain;charset=utf-8,' + encodeURIComponent(result));
  fireEvent.click(screen.getByText('Discard'));
  expect(screen.queryByRole('textbox')).toBeNull();
  expect(network).not.toHaveBeenCalled();
});

it('does not expose test controls for a missing or malformed build', () => {
  const view = render(<BetaReport build="" />);
  expect(view.container.childElementCount).toBe(0);
  view.rerender(<BetaReport build="17:latest:example-panel" />);
  expect(view.container.childElementCount).toBe(0);
});
