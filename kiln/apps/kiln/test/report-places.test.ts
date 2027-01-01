// Where Kiln says it was (whereLine in src/report/problem.ts) is a place that Gather knows. It leaves out anything else, so a
// step with a name from elsewhere would be missing in every report.
import { FRAMES, INSTALLERS } from '@glassworks/frames/catalog';
import { expect, it } from 'vitest';
import { placesOf } from '../../../../gather/worker/public/kiln-report.mjs';
import { appSteps } from '../src/device/DevicePage';
import { imageSteps } from '../src/device/ImageScreens';
import { rail } from '../src/device/onDevice/model';
import en from '../src/i18n/catalogs/kiln/en.json';
import { kilnText } from '../src/i18n/kiln';
import { frameName, previewFacts, shortText } from '../src/report/handoff';
import { whereLine } from '../src/report/problem';
import { SET_UP } from '../src/wizard/routes';
import { STEPS } from '../src/wizard/state';

const short = (id: string) => (INSTALLERS[id]?.device ?? INSTALLERS[id]?.words)?.short;
const isPlace = placesOf(en, FRAMES.map((f) => ({ name: f.name, short: short(f.id) })));
const steps = (id: string) => {
  const f = { short: short(id) ?? '' };
  return new Set([
    ...STEPS.install, ...STEPS.undo, ...SET_UP.map((step) => kilnText(`wizard.rail.sub.${step}`)), kilnText('wizard.rail.sub.dashboard'), ...rail('get').map((x) => x.name),
    ...appSteps(f), kilnText('app.rail.undo'), ...imageSteps(f, false), ...imageSteps(f, false, true), kilnText('image.rail.restorePoint'), kilnText('image.rail.restore'),
    kilnText('image.undo.startup.check'), kilnText('shell.done'), 'Download', '',
  ]);
};

it('every step of every device is one, stopped or not', () => {
  const ids = [...Object.keys(INSTALLERS), 'kiln'];
  expect(ids.length).toBeGreaterThan(5);
  for (const id of ids)
    for (const step of steps(id)) for (const stopped of [false, true]) {
      const where = whereLine(frameName(id), step, stopped);
      expect([where, isPlace(shortText('where', where)!)]).toEqual([where, true]);
    }
  expect(isPlace(shortText('where', en['picker.choose'])!)).toBe(true);
});

it('nothing else is sent as one', () => {
  const sent = (where: string) => previewFacts('generic-android', { check: 'problem' }, undefined, undefined, 'x', '', '', undefined, { where })!.facts.where;
  expect(sent('Generic Android · Connect')).toBe('Generic Android · Connect');
  for (const where of ['Call this number', 'Generic Android · Call this number', 'Generic Android · Connect · more', '']) expect(sent(where)).toBeUndefined();
});
