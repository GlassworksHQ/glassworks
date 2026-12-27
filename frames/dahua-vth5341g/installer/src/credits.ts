import type { Phase, StepCredits } from '@glassworks/kiln-core';

export const credits = {
  boot: ['rkbin'],
  patch: ['magisk'],
} as const satisfies StepCredits<Phase>;
