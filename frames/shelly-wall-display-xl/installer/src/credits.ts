// The outside work the Wall Display XL's install steps rely on, by kiln-core's phase: ids from
// frames/shelly-wall-display-xl/design/frame.json `credits` (frames/README.md#credits).
import type { Phase, StepCredits } from '@glassworks/kiln-core';

export const credits = {
  patch: ['magisk'],
} as const satisfies StepCredits<Phase>;
