// Two CSS rules the screens rely on. jsdom has no layout, so these read the rules; the screenshots
// check them in Chrome.
import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';

const css = readFileSync(new URL('../src/app/globals.css', import.meta.url), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
/** The declarations of every rule whose selector is exactly `selector`. */
const rules = (selector: string) => [...css.matchAll(/(?<=^|\})\s*([^{}]+?)\s*\{([^}]*)\}/g)]
  .filter((m) => m[1] === selector)
  .map((m) => Object.fromEntries(m[2]!.split(';').map((d) => d.split(':').map((x) => x.trim())).filter(([k]) => k)));

it('the sheet (your turn, the photo) is no taller than the viewport, and scrolls', () => {
  const sheet = rules('.sheet');
  expect(sheet).toHaveLength(1); // one rule, so nothing later undoes it
  expect(sheet[0]).toMatchObject({ position: 'fixed', 'max-height': 'calc(100dvh - 32px)', 'overflow-y': 'auto' });
});

it('a disabled link looks off, as a disabled button does', () => {
  const link = rules('.link:disabled');
  expect(link).toHaveLength(1);
  expect(link[0]).toMatchObject({ opacity: rules('.btn:disabled')[0]!.opacity, cursor: 'default', 'text-decoration': 'none' });
  expect(css.indexOf('.link:disabled')).toBeGreaterThan(css.indexOf('.link:hover')); // after hover, so hovering doesn't underline it
});

it('the ember fill is for buttons only, and covers the button to its border', () => {
  const filled = [...css.matchAll(/(?<=^|\})\s*([^{}]+?)\s*\{([^}]*--ember-gradient[^}]*)\}/g)];
  expect(filled.map((m) => m[1])).toEqual(['.btn.ember']); // not the recovery player's current step
  // the default padding-box origin repeats the gradient under the 1px transparent border: a sliver of
  // the far colour at each end of the pill
  expect(rules('.btn.ember')[0]!.background).toMatch(/border-box/);
});

it('stage captions wrap so localized labels stay inside narrow viewports', () => {
  const stageCss = readFileSync(new URL('../src/components/UplightStage.module.css', import.meta.url), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
  const stageRules = (selector: string) => [...stageCss.matchAll(/(?<=^|\})\s*([^{}]+?)\s*\{([^}]*)\}/g)]
    .filter((m) => m[1] === selector)
    .map((m) => Object.fromEntries(m[2]!.split(';').map((d) => d.split(':').map((x) => x.trim())).filter(([k]) => k)));

  const asideSpan = stageRules('.aside span');
  expect(asideSpan.length).toBeGreaterThan(0);
  for (const r of asideSpan) expect(r['white-space']).not.toBe('nowrap');
  expect(asideSpan[0]!['white-space']).toBe('normal');

  const towerLabel = stageRules('.towerLabel');
  expect(towerLabel.length).toBeGreaterThan(0);
  for (const r of towerLabel) expect(r['white-space']).not.toBe('nowrap');
  expect(towerLabel[0]!['white-space']).toBe('normal');
  expect(towerLabel[0]!['max-width']).toBeTruthy();
});

it('small touch controls expand their hit area to at least 44px without growing the drawn control', () => {
  const readCss = (rel: string) => readFileSync(new URL(rel, import.meta.url), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
  expect(readCss('../src/wizard/screens.module.css')).toMatch(/\.ticksWrap :global\(\.inum\)::after[\s\S]*?44px/);
  expect(readCss('../src/components/UplightShell.module.css')).toMatch(/\.phoneStepBtn::after[\s\S]*?44px/);
  expect(readCss('../src/components/AdbKeyDialog.module.css')).toMatch(/\.trigger::after[\s\S]*?44px/);
  expect(readCss('../src/components/AndroidLanding.module.css')).toMatch(/\.quietLink::after[\s\S]*?44px/);
  expect(readCss('../src/components/ReadingGuide.module.css')).toMatch(/\.qrToggle::after[\s\S]*?44px/);
  expect(readCss('../src/app/globals.css')).toMatch(/\.lang-pick\s*\{[^}]*min-height:\s*44px/);
});

it('the report form and "Report a problem" have a finger\'s 44px on a phone', () => {
  const read = (rel: string) => readFileSync(new URL(rel, import.meta.url), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
  const report = read('../src/report/report.css');
  const phone = /@media \(max-width: 860px\) \{([\s\S]*?)\n\}/.exec(report)![1]!;
  expect(phone).toMatch(/\.link\.report-problem,\s*\.sheet\.report :is\(\.link, \.btn\.back\):not\(p \*\),\s*\.report-worked label \{ min-height: 44px; \}/);
  expect(read('../src/report/handoff.module.css')).toMatch(/\.page :global\(\.link\):not\(p \*\) \{[^}]*min-height: 44px/);
  expect(read('../src/components/AdbKeyDialog.module.css')).toMatch(/max-width: 860px\) \{\s*\.trigger \{ min-height: 44px; \}/);
});

it('Show and Hide in a password field are as tall as the field, and clear of what is typed', () => {
  expect(rules('.pw .eye')).toEqual([expect.objectContaining({ position: 'absolute', top: '0', bottom: '0', right: '0' })]);
  expect(Number.parseInt(rules('.pw .input')[0]!['padding-right']!)).toBeGreaterThanOrEqual(90);
  // the set-up page gives its fields a padding of its own
  expect(readFileSync(new URL('../lan/lan.css', import.meta.url), 'utf8')).toMatch(/\.main \.pw \.input \{ padding-right: 92px; \}/);
});

it('Done card action buttons stretch consistently on phones', () => {
  const installedCss = readFileSync(new URL('../src/wizard/Installed.module.css', import.meta.url), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
  expect(installedCss).toMatch(/\.more\s*>\s*:global\(\.btn\)\s*\{\s*width:\s*100%;?\s*\}/);
});

it('the ADB key link’s larger tap area stays under the controls beside it', () => {
  const css = readFileSync(new URL('../src/components/AdbKeyDialog.module.css', import.meta.url), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
  expect(css).toMatch(/:has\(~ \.trigger\),\s*\.trigger ~ \* \{ position: relative; z-index: 1; \}/);
  expect(css).toMatch(/:has\(> \.trigger\) \{ isolation: isolate; \}/);
});
