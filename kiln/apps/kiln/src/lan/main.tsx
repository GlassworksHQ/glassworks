// The entry of the setup page the panel serves at /setup (#34). Built by lan/vite.config.ts into
// core's assets; see kiln/apps/kiln/README.md (The panel's setup page).
import { panelNoun } from '@glassworks/frames/words';
import { pickLanguage } from '@glassworks/i18n';
import { LAN_CHANNEL_PATH, openWebSocketStream } from '@glassworks/setup-channel';
import { createRoot } from 'react-dom/client';
import { MarkDefs } from '../components/Mark';
import { AVAILABLE } from '../i18n/available';
import { I18nProvider, loadCatalogs } from '../i18n/I18n';
import { loadSetup } from '../i18n/setup';
import { LanPage } from './LanPage';
import { cameBackFromSignIn, LanSession } from './lanSession';

const lan = new LanSession({
  fetch: async (path, init) => {
    const r = await fetch(path, {
      method: init?.method ?? 'GET',
      credentials: 'same-origin',
      headers: init?.body ? { 'content-type': 'application/x-www-form-urlencoded' } : undefined,
      body: init?.body,
      signal: init?.signal,
    });
    return { status: r.status, json: () => r.json() };
  },
  openStream: () => openWebSocketStream(`ws://${location.host}${LAN_CHANNEL_PATH}`),
  navigate: (path) => location.assign(path),
  backFromSignIn: cameBackFromSignIn(location, history),
});

// The phone's language (docs/i18n.md), loaded before the first draw: the page is the panel's, so nothing to remember.
const loaders = {
  setup: loadSetup,
  names: async (lang: string) => {
    const panel = await panelNoun(lang);
    return { the: new Map([[panel.en, panel]]) };
  },
};
const lang = pickLanguage(navigator.languages?.length ? navigator.languages : [navigator.language], AVAILABLE);
const catalogs = await loadCatalogs(lang, loaders);

createRoot(document.getElementById('root')!).render(
  <I18nProvider loaders={loaders} initial={{ lang, catalogs }}><MarkDefs /><LanPage lan={lan} /></I18nProvider>,
);
void lan.start();
