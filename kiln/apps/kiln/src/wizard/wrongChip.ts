// A panel in its Rockchip Loader whose chip isn't the chosen frame's. kiln-core's rockusb.ts refuses it before anything is
// written, and nothing here changes that: this only says which of the maker's other panels it may be, for the person to choose.
import { FRAMES, LOADER_CHIPS } from '@glassworks/frames/catalog';

/** The chip a refused panel named, from rockusb.ts's own sentence. Undefined for any other error, and for a chip that named nothing. */
export function otherChip(raw: string): string | undefined {
  const chip = /\bthe chip says (.+?), not .+\. This isn't the device Kiln expects/.exec(raw)?.[1];
  return chip === 'nothing' ? undefined : chip;
}

export interface WrongPanel {
  /** The maker's one other panel with that chip. Chips are shared between makers, so another maker's is never named. */
  looksLike?: { id: string; name: string };
  /** The maker's panels in Kiln, the chosen one first, to compare when the chip doesn't settle it. */
  compare: readonly string[];
}

export function wrongPanel(chosen: string | undefined, chip: string): WrongPanel {
  const brand = FRAMES.find((f) => f.id === chosen)?.brand;
  const range = brand ? FRAMES.filter((f) => f.brand === brand && Object.hasOwn(LOADER_CHIPS, f.id)) : [];
  const withChip = new Set(Object.entries(LOADER_CHIPS).filter(([, chips]) => chips.includes(chip)).map(([id]) => id));
  const fits = range.filter((f) => f.id !== chosen && withChip.has(f.id));
  const only = fits.length === 1 ? fits.at(0) : undefined;
  if (only) return { looksLike: { id: only.id, name: only.name }, compare: [] };
  const ids = range.map((f) => f.id);
  return { compare: ids.length > 1 ? [...ids.filter((id) => id === chosen), ...ids.filter((id) => id !== chosen)] : [] };
}

/** The picker, with this panel marked. `picker`: an Android browser gets the list too, not its own page (HomeGate). */
export const pickerHref = (id?: string) => `/?picker=1${id ? `&panel=${encodeURIComponent(id)}` : ''}`;
