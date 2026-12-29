// Development and preview only (<route>/<onDevice route>?demo=…): a browser from the frame's detection fixtures (its
// UsbSim `browsers`), and a release line that is out, not out yet, or unreachable, so each screen can be seen without
// the device.
import type { BrowserFacts, OnDevice, OnDeviceRole, UsbOnDevice } from '@glassworks/kiln-core';
import type { Line, Release, TabletScreen } from './model';

/** `browser`: the role of the browser the demo shows, which the frame's sim maps to one of its fixtures (UsbSim `browsers`). */
interface Demo { browser: OnDeviceRole; screen?: TabletScreen; release?: 'out' | 'beta' | 'none' | 'error' | 'loading' }

export const ON_DEVICE_DEMOS = {
  pixel: { browser: 'known' },
  beta: { browser: 'known', release: 'beta' },
  galaxy: { browser: 'branded' },
  phone: { browser: 'phone' },
  unknown: { browser: 'unknown' },
  nougat: { browser: 'legacy' },
  'old-chrome': { browser: 'either' },
  lollipop: { browser: 'too-old' },
  computer: { browser: 'computer' },
  get: { browser: 'known', screen: 'get' },
  'get-beta': { browser: 'known', screen: 'get', release: 'beta' },
  'get-unsure': { browser: 'unknown', screen: 'get' },
  'get-32bit': { browser: 'bits32', screen: 'get' },
  'get-legacy': { browser: 'legacy', screen: 'get' },
  'get-either': { browser: 'either', screen: 'get' },
  'get-none': { browser: 'known', screen: 'get', release: 'none' },
  'get-error': { browser: 'known', screen: 'get', release: 'error' },
  'get-loading': { browser: 'known', screen: 'get', release: 'loading' },
  setup: { browser: 'known', screen: 'setup' },
  kiln: { browser: 'known', screen: 'kiln' },
  'kiln-galaxy': { browser: 'branded', screen: 'kiln' },
  'kiln-unknown': { browser: 'unknown', screen: 'kiln' },
} satisfies Record<string, Demo>;

export type OnDeviceDemo = keyof typeof ON_DEVICE_DEMOS;

const out = (line: Line, beta = false): Release => {
  const version = beta ? '1.3.0-beta.1' : '1.0.0';
  return {
    state: 'out', tag: `${line}-v${version}`, version,
    assets: ['arm64-v8a', 'armeabi-v7a'].map((abi) => `glassworks-${line}-${abi}-${version}.apk`),
    ...(beta ? { beta: true } : {}),
  };
};

export function onDeviceDemo(od: Pick<UsbOnDevice, 'identify'>, browsers: Partial<Record<OnDeviceRole, BrowserFacts>>, name: string): { on: OnDevice; screen?: TabletScreen; load: (line: Line) => Promise<Release> } | undefined {
  if (!Object.hasOwn(ON_DEVICE_DEMOS, name)) return undefined;
  const d: Demo = ON_DEVICE_DEMOS[name as OnDeviceDemo];
  const facts = browsers[d.browser];
  if (!facts) return undefined;
  const release = d.release ?? 'out';
  return {
    on: od.identify(facts),
    ...(d.screen ? { screen: d.screen } : {}),
    load: (line) => (release === 'loading' ? new Promise<Release>(() => {})
      : Promise.resolve(release === 'out' ? out(line) : release === 'beta' ? out(line, true) : release === 'none' ? { state: 'none' } : { state: 'error', why: 'GitHub answered 502' })),
  };
}
