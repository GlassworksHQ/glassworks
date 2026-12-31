// Only Kiln needs every frame. The panel's own /setup page loads just the generic panel noun.
import { INSTALLERS } from '@glassworks/frames/catalog';
import type { FrameDesign } from '@glassworks/frame-card';
import { useMemo } from 'react';
import { useEveryFrameWords, useFrameWords } from './I18n';
import { FRAME_WORDS, frameWordsIn, nounOf, overlay, type FrameWordsIn } from '@glassworks/frames/words';
import type { Noun } from '@glassworks/i18n';
import type { FrameNames } from './I18n';

/** Each sentence of [english] with [own]'s at the same place. One word ("On") could be anybody's, so it isn't one. */
function sentences(english: unknown, own: unknown, into: Map<string, string>) {
  if (typeof english === 'string') {
    if (typeof own === 'string' && own.trim() && english.includes(' ') && !into.has(english)) into.set(english, own);
  } else if (english && own && typeof english === 'object' && typeof own === 'object') {
    for (const [k, v] of Object.entries(english)) sentences(v, (own as Record<string, unknown>)[k], into);
  }
}

export async function loadFrameNames(lang: string): Promise<FrameNames> {
  const frames = new Map<string, FrameWordsIn>();
  const the = new Map<string, Noun>();
  const short = new Map<string, Noun>();
  const said = new Map<string, string>();
  // a tested device has no installer of its own, only its picker text
  await Promise.all([...new Set([...Object.keys(INSTALLERS), ...Object.keys(FRAME_WORDS)])].map(async (id) => {
    const installer = Object.hasOwn(INSTALLERS, id) ? INSTALLERS[id] : undefined;
    const en = installer?.words ?? installer?.device;
    const patch = await frameWordsIn(id, lang);
    if (patch) frames.set(id, patch);
    const section = patch?.words ?? patch?.device;
    if (!en || !section) return;
    // Frames sharing a noun agree on its forms (packages/frames/test/words.test.ts).
    const noun = nounOf(en.the, section);
    the.set(en.the, noun);
    // some sentences name the model instead, "the Wall Display X1i": the same noun says it elsewhere
    const model = `the ${en.short}`;
    if (!the.has(model)) the.set(model, { ...noun, en: model });
    sentences((en as { undo?: unknown }).undo, section.undo, said);
    if (typeof section.short === 'string' && section.short.trim()) short.set(en.short, { text: section.short, en: en.short });
  }));
  return { the, short, frames, said };
}

/** A display copy for the flow. Keep the session, recipe and hardware identifiers untouched. The English
 * the/short are lookup keys for the Nouns above, including when a catalog falls back to English. */
export function displayFrame<T>(from: T, patch?: FrameWordsIn): T {
  // the recovery drawing's labels come from recovery.json, which the engine reads as the frame's `recovery`
  const recovery = patch?.recovery && (from as { recovery?: unknown }).recovery;
  const frame = recovery ? { ...from, recovery: overlay(recovery, patch.recovery) } : from;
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

/** The frames as the picker shows them: their one-line summary, and the legacy build's line, in the person's language. */
export function useDesigns(frames: readonly FrameDesign[]): readonly FrameDesign[] {
  const words = useEveryFrameWords();
  return useMemo(() => (words ? frames.map((f) => {
    const own = words.get(f.id)?.frame;
    return own ? { ...f, summary: own.summary ?? f.summary, ...(f.legacy && { legacy: own.legacy ?? f.legacy }) } : f;
  }) : frames), [frames, words]);
}

export function useInstaller(id: string) {
  const patch = useFrameWords(id);
  return useMemo(() => overlay(INSTALLERS[id], patch), [id, patch]);
}
