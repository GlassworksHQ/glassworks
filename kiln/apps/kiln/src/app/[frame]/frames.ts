// Which frame a route is for, from the frames registry's catalog: only frames on Kiln's engine (ENGINE). And each
// frame's step routes, from its data: every frame has the same kind of page (issue 621).
import { ENGINE, FRAMES, INSTALLERS } from '@glassworks/frames/catalog';
import en from '../../i18n/catalogs/kiln/en.json';
import { routeTitles, standardTitles } from '../../wizard/routeTitles';
import { notFound } from 'next/navigation';

export type FrameParams = { params: Promise<{ frame: string }> };

/** Every frame's route segment, for generateStaticParams. */
export const segments = () => ENGINE.map((id) => ({ frame: INSTALLERS[id]!.route.slice(1) }));

/** The frame at a route segment: its id, route, and name as its frame.json gives it. */
export function frameAt(segment: string): { id: string; route: string; name: string } {
  const id = ENGINE.find((f) => INSTALLERS[f]!.route === `/${segment}`);
  if (!id) notFound();
  const i = INSTALLERS[id]!;
  return { id, route: i.route, name: FRAMES.find((f) => f.id === id)?.name ?? id };
}

/** What each page is called, in English: the browser puts the person's language in the tab (wizard/stepTitles.ts). */
const english = (key: string) => (en as Record<string, string>)[key] ?? key;

/** The standard flow's routes, every frame's after its install, and their titles' first part. */
export const STANDARD_ROUTES: Readonly<Record<string, string>> = standardTitles(english);

/** A frame's step routes under its own and their titles (wizard/routeTitles.ts). */
export function routesOf(id: string): Record<string, string> {
  const installer = INSTALLERS[id];
  if (!installer) notFound();
  return routeTitles(installer, english);
}
