// @vitest-environment jsdom
// The panel's own setup page, at its end: the same quiet ask to star Glassworks as Kiln's Done after an install.
import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import { LanPage } from '../src/lan/LanPage';
import { FULL_RAIL, type LanSession, type LanState } from '../src/lan/lanSession';

afterEach(() => cleanup());

const lan = (state: LanState) => ({ subscribe: () => () => {}, get: () => state }) as unknown as LanSession;

describe('the panel\'s setup page, done', () => {
  it('ends on the star line, linking to the repository in a new tab', () => {
    render(<LanPage lan={lan({ view: { at: 'done' }, rail: FULL_RAIL })} />);
    expect(screen.getByRole('heading').textContent).toBe('You\'re all set');
    const a = screen.getByRole('link', { name: 'Star it on GitHub' });
    expect(a.getAttribute('href')).toBe('https://github.com/GlassworksHQ/glassworks');
    expect(a.getAttribute('target')).toBe('_blank');
    expect(a.closest('p')!.textContent).toBe('Enjoying Glassworks? Star it on GitHub to help others find it.');
  });

  it('asks nowhere before the end', () => {
    render(<LanPage lan={lan({ view: { at: 'connecting' }, rail: FULL_RAIL })} />);
    expect(screen.queryByRole('link', { name: 'Star it on GitHub' })).toBeNull();
  });
});
