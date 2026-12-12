// Only Kiln needs every frame. The panel's own /setup page loads just the generic panel noun.
import { INSTALLERS } from '@glassworks/frames/catalog';
import { frameWordsIn, nounOf } from '@glassworks/frames/words';
import type { Noun } from '@glassworks/i18n';
import type { FrameNames } from './I18n';

export async function loadFrameNames(lang: string): Promise<FrameNames> {
  const the = new Map<string, Noun>();
  const short = new Map<string, Noun>();
  await Promise.all(Object.entries(INSTALLERS).map(async ([id, installer]) => {
    const en = installer.words ?? installer.device;
    const patch = await frameWordsIn(id, lang);
    const section = patch?.words ?? patch?.device;
    if (!en || !section) return;
    // Frames sharing a noun agree on its forms (packages/frames/test/words.test.ts).
    the.set(en.the, nounOf(en.the, section));
    if (typeof section.short === 'string' && section.short.trim()) short.set(en.short, { text: section.short, en: en.short });
  }));
  return { the, short };
}
