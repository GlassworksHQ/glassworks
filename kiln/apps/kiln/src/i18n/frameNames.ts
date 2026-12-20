// Only Kiln needs every frame. The panel's own /setup page loads just the generic panel noun.
import { INSTALLERS } from '@glassworks/frames/catalog';
import { useMemo } from 'react';
import { useFrameWords } from './I18n';
import { frameWordsIn, nounOf, overlay, type FrameWordsIn } from '@glassworks/frames/words';
import type { Noun } from '@glassworks/i18n';
import type { FrameNames } from './I18n';

export async function loadFrameNames(lang: string): Promise<FrameNames> {
  const frames = new Map<string, FrameWordsIn>();
  const the = new Map<string, Noun>();
  const short = new Map<string, Noun>();
  await Promise.all(Object.entries(INSTALLERS).map(async ([id, installer]) => {
    const en = installer.words ?? installer.device;
    const patch = await frameWordsIn(id, lang);
    if (patch) frames.set(id, patch);
    const section = patch?.words ?? patch?.device;
    if (!en || !section) return;
    // Frames sharing a noun agree on its forms (packages/frames/test/words.test.ts).
    the.set(en.the, nounOf(en.the, section));
    if (typeof section.short === 'string' && section.short.trim()) short.set(en.short, { text: section.short, en: en.short });
  }));
  return { the, short, frames };
}

/** A display copy for the flow. Keep the session, recipe and hardware identifiers untouched. The English
 * the/short are lookup keys for the Nouns above, including when a catalog falls back to English. */
export function displayFrame<T>(frame: T, patch?: FrameWordsIn): T {
  const text = patch?.words ?? patch?.device;
  if (!text) return frame;
  const { the: _the, short: _short, ...words } = text;
  const view = overlay(frame, words);
  // A wizard's standard flow takes its connect prompt from asks. The image recipe keeps in-place
  // instructions separately, even though installer.json stores both sets in device.words.
  const connect = (text.asks as Record<string, unknown> | undefined)?.connect;
  if (connect) return overlay(view, { connect });
  if (text.words) return overlay(view, { imageFlow: { inPlace: { words: text.words } } });
  return view;
}

export function useDisplayFrame<T extends { id: string }>(frame: T): T {
  const patch = useFrameWords(frame.id);
  return useMemo(() => displayFrame(frame, patch), [frame, patch]);
}

export function useInstaller(id: string) {
  const patch = useFrameWords(id);
  return useMemo(() => overlay(INSTALLERS[id], patch), [id, patch]);
}
