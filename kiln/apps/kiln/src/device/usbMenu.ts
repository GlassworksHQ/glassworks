// Where USB debugging is, in the person's language. A frame's steps (UsbDebugSteps) come from its maker's own page, in
// English. Android's own menu names are translated in the catalog exactly as Android's Settings app has them (AOSP). A path with a name only the maker uses stays English as a
// whole, since Kiln doesn't know what the device calls it, and `english` says so on the page.
import type { UsbDebugSteps } from '@glassworks/kiln-core';
import { useMemo } from 'react';
import en from '../i18n/catalogs/kiln/en.json';
import { useLanguage } from '../i18n/I18n';
import { useKilnT } from '../i18n/kiln';
import { usbDebugPageOf } from './UsbGuide';

const MENU = ['settings', 'system', 'advanced', 'developer', 'aboutTablet', 'aboutPhone', 'build', 'usbDebugging'] as const;
const NOTES = ['generic', 'samsungUnlock', 'samsungDebug', 'amazonUnlock', 'amazonDebug', 'fireUnlock', 'fireDebug', 'calendarUnlock', 'calendarDebug'] as const;
const WHEN = ['android9', 'android8', 'android7', 'fireOs', 'android15'] as const;

const menu = new Map<string, (typeof MENU)[number]>(MENU.map((k) => [en[`usb.menu.${k}`], k]));
const notes = new Map<string, (typeof NOTES)[number]>(NOTES.map((k) => [en[`usb.note.${k}`], k]));
const when = new Map<string, (typeof WHEN)[number]>(WHEN.map((k) => [en[`usb.when.${k}`], k]));

/** What usbMenu.test.ts checks every frame's steps against, so new English in them can't go unnoticed. */
export const knows = { menu: (s: string) => menu.has(s), note: (s: string) => notes.has(s), when: (s: string) => when.has(s) };

type T = (key: string) => string;

const names = (t: T, path: readonly string[]): string[] | undefined => {
  const keys = path.map((p) => menu.get(p));
  return keys.every((k) => k !== undefined) ? keys.map((k) => t(`usb.menu.${k}`)) : undefined;
};

/** [steps] as a page shows them: each debugging `path` is the page the switch is on, and `turnOn` the switch's name. */
export function usbSteps(steps: UsbDebugSteps, t: T) {
  const note = (s?: string) => { const k = s === undefined ? undefined : notes.get(s); return k ? t(`usb.note.${k}`) : s; };
  const unlock = names(t, [...steps.unlock.path, steps.unlock.tap]);
  const places = steps.debugging.map((p) => ({ p, own: names(t, p.path) }));
  const last = (path?: readonly string[]) => path?.at(-1) ?? '';
  const first = places[0];
  return {
    unlock: { path: unlock?.slice(0, -1) ?? steps.unlock.path, tap: unlock?.at(-1) ?? steps.unlock.tap, note: note(steps.unlock.note) },
    debugging: places.map(({ p, own }) => {
      const k = p.when === undefined ? undefined : when.get(p.when);
      const page = usbDebugPageOf(p);
      return { path: own?.slice(0, page.length) ?? page, when: k ? t(`usb.when.${k}`) : p.when, note: note(p.note) };
    }),
    turnOn: last(first?.own ?? first?.p.path),
    /** some names stay English: Kiln only knows the maker's own from its English page */
    english: !unlock || places.some(({ own }) => !own),
    sources: steps.sources,
  };
}

/** Why Kiln couldn't tell the brand, as its frame says it in English. */
export function brandWhy(t: (key: string, args?: Record<string, string>) => string, why: string): string {
  if (why === en['usb.brand.silent']) return t('usb.brand.silent');
  const chip = /^It reports (.+), the maker of its chip, not its brand\.$/.exec(why)?.[1];
  if (chip) return t('usb.brand.chip', { chip });
  const name = /^Kiln doesn't know "(.*)"\.$/.exec(why)?.[1];
  return name === undefined ? why : t('usb.brand.unknown', { name });
}

export function useUsbSteps(): (steps: UsbDebugSteps) => ReturnType<typeof usbSteps> {
  const t = useKilnT();
  const { lang } = useLanguage();
  return useMemo(() => (steps) => { const s = usbSteps(steps, t); return { ...s, english: s.english && lang !== 'en' }; }, [t, lang]);
}
