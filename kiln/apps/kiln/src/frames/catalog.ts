// The frames Kiln lists, from the frames registry (packages/frames): each frame's design data, read without its code.
import { ships, type FrameDesign } from '@glassworks/frame-card';
import { kilnRoute } from '@glassworks/frames/catalog';

export { CLARITY, FRAMES, MEASURED, RENDERS, VITRO_CLARITY, VITRO_MEASURED, installsAs, kilnRoute } from '@glassworks/frames/catalog';
export type { FrameClarity } from '@glassworks/frames/catalog';

/** The frames Kiln offers to the public: a shipping status (alpha or later) and a `kiln` route. */
export function offered<T extends Pick<FrameDesign, 'id' | 'kind' | 'base' | 'status' | 'kiln'>>(
  frames: readonly T[],
): T[] {
  return frames.filter((f) => ships(f.status) && Boolean(kilnRoute(f)));
}
