// The frames Kiln lists, from the frames registry (packages/frames): each frame's design data, read without its code.
import { ships, type FrameDesign } from '@glassworks/frame-card';
import { kilnRoute } from '@glassworks/frames/catalog';

export { CLARITY, FRAMES, MEASURED, RENDERS, VITRO_CLARITY, VITRO_MEASURED, installsAs, kilnRoute } from '@glassworks/frames/catalog';
export type { FrameClarity } from '@glassworks/frames/catalog';

/** The frames Kiln offers in the picker: a shipping status (alpha or later), a `kiln` route, and not a tested device (Generic Android stands for them). */
export function offered<T extends Pick<FrameDesign, 'id' | 'kind' | 'base' | 'status' | 'kiln'>>(
  frames: readonly T[],
): T[] {
  return frames.filter((f) => f.kind !== 'tested' && ships(f.status) && Boolean(kilnRoute(f)));
}
