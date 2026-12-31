// Each frame's declaration for Kiln's engine (its installer package's `kilnFrame`), and beside it, for ?demo=… and tests
// only, its simulated device (`kilnSim`). Loaded on demand: a frame's code reaches the browser only when its page opens.
import type { KilnEntry } from '@glassworks/kiln-core';

/** By frame id; catalog.ts's ENGINE lists the same ids. */
export const KILN: Record<string, () => Promise<KilnEntry>> = {
  'amazon-fire-tablet': () => Promise.all([import('@glassworks/amazon-fire-tablet-installer/kiln'), import('@glassworks/amazon-fire-tablet-installer/sim')])
    .then(([k, s]) => ({ kind: 'usb', frame: k.kilnFrame, sim: s.kilnSim })),
  'apolosign-calendar': () => Promise.all([import('@glassworks/apolosign-calendar-installer/kiln'), import('@glassworks/apolosign-calendar-installer/sim')])
    .then(([k, s]) => ({ kind: 'usb', frame: k.kilnFrame, sim: s.kilnSim })),
  'aqara-s1-plus': () => import('@glassworks/aqara-s1-plus-installer').then((m) => ({ kind: 'wizard', frame: m.kilnFrame, sim: m.kilnSim })),
  'dahua-vth5341g': () => Promise.all([import('@glassworks/dahua-vth5341g-installer/kiln'), import('@glassworks/dahua-vth5341g-installer/sim')])
    .then(([k, s]) => ({ kind: 'wizard', frame: k.kilnFrame, sim: s.kilnSim })),
  'lululemon-mirror': () => Promise.all([import('@glassworks/lululemon-mirror-installer/kiln'), import('@glassworks/lululemon-mirror-installer/sim')])
    .then(([k, s]) => ({ kind: 'device', frame: k.kilnFrame, sim: s.kilnSim })),
  'lululemon-mirror-1.1': () => Promise.all([import('@glassworks/lululemon-mirror-1.1-installer/kiln'), import('@glassworks/lululemon-mirror-1.1-installer/sim')])
    .then(([k, s]) => ({ kind: 'wizard', frame: k.kilnFrame, sim: s.kilnSim })),
  'meta-portal': () => Promise.all([import('@glassworks/meta-portal-installer/kiln'), import('@glassworks/meta-portal-installer/sim')])
    .then(([k, s]) => ({ kind: 'usb', frame: k.kilnFrame, sim: s.kilnSim })),
  'meta-portal-plus': () => Promise.all([import('@glassworks/meta-portal-plus-installer/kiln'), import('@glassworks/meta-portal-plus-installer/sim')])
    .then(([k, s]) => ({ kind: 'usb', frame: k.kilnFrame, sim: s.kilnSim })),
  'meta-portal-go': () => Promise.all([import('@glassworks/meta-portal-go-installer/kiln'), import('@glassworks/meta-portal-go-installer/sim')])
    .then(([k, s]) => ({ kind: 'usb', frame: k.kilnFrame, sim: s.kilnSim })),
  'generic-android': () => Promise.all([import('@glassworks/generic-android-installer/kiln'), import('@glassworks/generic-android-installer/sim')])
    .then(([k, s]) => ({ kind: 'usb', frame: k.kilnFrame, sim: s.kilnSim })),
  'sonoff-nspanel-pro-120': () => Promise.all([import('@glassworks/sonoff-nspanel-pro-120-installer/kiln'), import('@glassworks/sonoff-nspanel-pro-120-installer/sim')])
    .then(([k, s]) => ({ kind: 'wizard', frame: k.kilnFrame, sim: s.kilnSim })),
  'sonoff-nspanel-pro-gen2': () => Promise.all([import('@glassworks/sonoff-nspanel-pro-gen2-installer/kiln'), import('@glassworks/sonoff-nspanel-pro-gen2-installer/sim')])
    .then(([k, s]) => ({ kind: 'wizard', frame: k.kilnFrame, sim: s.kilnSim })),
  'shelly-wall-display-xl': () => Promise.all([import('@glassworks/shelly-wall-display-xl-installer/kiln'), import('@glassworks/shelly-wall-display-xl-installer/sim')])
    .then(([k, s]) => ({ kind: 'wizard', frame: k.kilnFrame, sim: s.kilnSim })),
  'shelly-wall-display-x1i': () => Promise.all([import('@glassworks/shelly-wall-display-x1i-installer/kiln'), import('@glassworks/shelly-wall-display-x1i-installer/sim')])
    .then(([k, s]) => ({ kind: 'wizard', frame: k.kilnFrame, sim: s.kilnSim })),
  'shelly-wall-display-x2i': () => Promise.all([import('@glassworks/shelly-wall-display-x2i-installer/kiln'), import('@glassworks/shelly-wall-display-x2i-installer/sim')])
    .then(([k, s]) => ({ kind: 'wizard', frame: k.kilnFrame, sim: s.kilnSim })),
};
