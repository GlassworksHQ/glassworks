// A frame's step routes under its own, with what each page is called, in the language of [t]. Plain data and no React:
// the server names the pages with it (app/[frame]/frames.ts), and the browser the tab (stepTitles.ts).
import type { INSTALLERS } from '@glassworks/frames/catalog';

type Installer = (typeof INSTALLERS)[string];
type T = (key: string) => string;

/** The standard flow's routes (wizard/routes.ts), every frame's after its install. */
export const standardTitles = (t: T): Record<string, string> => ({
  'set-up': t('wizard.rail.setUp'), 'set-up/wifi': t('wizard.rail.sub.wifi'), 'set-up/home-assistant': t('wizard.rail.sub.home-assistant'),
  'set-up/shards': t('wizard.rail.sub.shards'), 'set-up/panes': t('wizard.rail.sub.panes'), 'set-up/radio': t('wizard.rail.sub.radio'),
  done: t('wizard.rail.done'), resume: t('picker.finishSetUp'),
});

/**
 * Undo's routes, for a frame whose way back restores its backup (installer.json `wayBack.how`: restore-backup), or a
 * flow's way back writes its restore point over the blocks it changed (a flow's `wayBack.how`: restore-blocks).
 */
const undoTitles = (t: T): Record<string, string> => ({
  undo: t('done.undo'), 'undo/connect': t('tab.undo.connect'), 'undo/restore': t('tab.undo.restore'), 'undo/done': t('tab.undo.done'),
});

/**
 * Each flow step's `route` (installer.json), the standard flow's, and undo's when its way back is a restore. A frame can't
 * leave the standard flow's out: its routes are every frame's.
 */
export function routeTitles(i: Installer, t: T): Record<string, string> {
  const own: Record<string, string> = {};
  for (const flow of Object.values(i.flows ?? {})) {
    for (const s of flow.steps) if (s.route) own[s.route] = s.title ?? s.id;
  }
  // an install from the device's own browser, when the frame declares one (installer.json `onDevice`)
  if (i.onDevice) own[i.onDevice.route] = i.onDevice.title;
  const backup = i.wayBack?.how === 'restore-backup';
  const restores = backup || Object.values(i.flows ?? {}).some((f) => f.wayBack?.how === 'restore-blocks');
  // The wizard's Undo only (restore-backup): the step that gives the device back to its own apps before recovery mode.
  return { ...own, ...standardTitles(t), ...(restores ? undoTitles(t) : {}), ...(backup ? { 'undo/remove': t('tab.undo.remove') } : {}) };
}
