import { NOT_PAIRED, type SetupState } from '@glassworks/setup-channel';
import type { ChannelStream } from '../../src/lan/lanSession';

export const CODE = '482913';

/** prefs.haBase: the saved address's origin, through LocalName.route where Android can't look up `.local` names. */
function haBase(url: string, substitute: string | null): string {
  const u = new URL(url);
  if (substitute && u.protocol === 'http:' && u.hostname.replace(/\.$/, '').endsWith('.local')) u.hostname = new URL(substitute).hostname;
  return u.origin;
}

/** The panel as the page sees it: /setup/pair, /setup/done and the channel, with one browser's pairing. */
export function fakePanel({ open = true, online = undefined as boolean | undefined, radio = true } = {}, shared?: SetupState) {
  const st: SetupState = shared ?? {
    ip: '192.0.2.10',
    online,
    ha: { discovered: 'http://homeassistant.local:8123', url: '', signedIn: false, signinUrl: 'http://192.0.2.10:8099/signin' },
    radio: { mode: 'off', status: 'Off', helper: true, answered: false, options: [{ id: 'off', label: 'Off', detail: '' }, { id: 'zigbee_tcp', label: 'Zigbee coordinator', detail: '' }] },
  };
  if (!radio) delete (st as Partial<SetupState>).radio; // a frame without one (the Mirror) leaves it out
  const panel = {
    st,
    paired: false,
    /** Every channel the page opens fails its first request (it opens, then nothing answers). */
    channelDead: false,
    /** Every request after this many fails, on this channel and any new one. */
    deadAfter: undefined as number | undefined,
    /** The panel refuses to end the session (a network error on /setup/done). */
    doneFails: false,
    /** /setup/done answers this instead of ending the session. */
    doneAnswer: undefined as { status: number; body: Record<string, unknown> } | undefined,
    closedChannels: 0,
    /** Setup steps answered on the panel. Only a write answers one, also a write of the values already there. */
    answered: new Set<string>(),
    /** Android before 12: a `.local` address is used at this address (haUrl), when there is one. Null: names resolve. */
    substitute: null as string | null,
    /** The radio stores a mode before it applies it. This is the status it then fails with. */
    radioError: undefined as string | undefined,
    /** The same for panes.change: it stores the switches, then refuses with this. */
    panesError: undefined as string | undefined,
    /** Runs just before a refused panes.change is answered. */
    beforeRefusal: () => {},
    /** Ops whose next request is never written: the connection was already gone. Runs what happens meanwhile. */
    unsent: new Map<string, () => void>(),
    /** wifi.join refuses with this, as a panel on a network does. */
    joinRefused: undefined as string | undefined,
    /** wifi.join is written, but no reply ever comes: the panel closed its hotspot as it joined. */
    joinDrops: false,
    /** The connection is gone when wifi.join is written: nothing reaches the panel. */
    joinUnsent: false,
    /** The panel closed its hotspot: nothing it gets is answered any more. */
    gone: false,
    /** set_ha answers only once this settles (a slow save). */
    setHaGate: undefined as Promise<void> | undefined,
    /** What wifi.join carried. */
    joined: undefined as { ssid: string; password: string } | undefined,
    sleep: async () => {},
    shown: false,
    calls: [] as string[],
    asked: [] as string[],
    /** Something changed by itself (Home Assistant, the panel's own screen): the panel says so, as it does within 1.5 s. */
    push: () => {},
    /** At the panel end, after applying the request. False loses only its reply. */
    deliver: (_op: string, _ok: boolean) => true,
    async fetch(path: string, init?: { method: 'POST'; body?: string; signal?: AbortSignal }) {
      panel.calls.push(`${init?.method ?? 'GET'} ${path}${init?.body ? ` ${init.body}` : ''}`);
      const reply = (status: number, body: Record<string, unknown>) => ({ status, json: async () => body });
      if (path === '/setup/done') {
        if (panel.doneFails) throw new TypeError('Failed to fetch');
        if (panel.doneAnswer) return reply(panel.doneAnswer.status, panel.doneAnswer.body);
        panel.paired = false;
        return reply(200, { ok: true });
      }
      if (!init) return reply(200, { ok: true, paired: panel.paired, open });
      if (!open) return reply(403, { ok: false, error: 'Home Assistant has added this panel, so pairing over the network is off.' });
      if (!init.body) { panel.shown = true; return reply(200, { ok: true, shown: true }); }
      if (!panel.shown) return reply(409, { ok: false, error: 'That code has run out. Show a new one.' });
      if (init.body !== `code=${CODE}`) return reply(401, { ok: false, error: 'That\'s not the code. 4 tries left.' });
      panel.paired = true;
      panel.shown = false;
      return reply(200, { ok: true, paired: true });
    },
    async openStream(): Promise<ChannelStream> {
      // the channel carries the session the browser had when it opened (as the panel's cookie does)
      const pairedAtOpen = panel.paired;
      let cb: (c: Uint8Array) => void = () => {};
      const push = () => cb(new TextEncoder().encode(`${JSON.stringify({ event: 'state', state: st })}\n`));
      panel.push = push;
      return {
        onData: (f) => { cb = f; },
        close: async () => { panel.closedChannels++; },
        write: async (d) => {
          if (panel.channelDead || (panel.deadAfter !== undefined && panel.asked.length >= panel.deadAfter)) throw new Error('the connection dropped');
          for (const line of new TextDecoder().decode(d).split('\n').filter(Boolean)) {
            const m = JSON.parse(line);
            const meanwhile = panel.unsent.get(m.op);
            if (meanwhile) { panel.unsent.delete(m.op); meanwhile(); throw new Error('the connection dropped'); }
            panel.asked.push(m.op);
            if (panel.gone) continue;
            let r: { ok: boolean; [key: string]: unknown };
            if (m.op !== 'state' && !(pairedAtOpen && panel.paired)) r = { id: m.id, ok: false, error: NOT_PAIRED };
            else if (m.op === 'wifi.scan') r = { id: m.id, ok: true, state: st, networks: [{ ssid: 'Example-Home', rssi: -48, secure: true }] };
            else if (m.op === 'wifi.join') {
              if (panel.joinUnsent) throw new Error('the connection dropped');
              if (panel.joinDrops) { panel.joined = { ssid: m.ssid, password: m.password }; panel.gone = true; continue; }
              if (panel.joinRefused) r = { id: m.id, ok: false, error: panel.joinRefused };
              else { panel.joined = { ssid: m.ssid, password: m.password }; r = { id: m.id, ok: true, state: st }; }
            } else {
              r = { id: m.id, ok: true, state: st };
              if (m.op === 'set_ha') {
                // It replaces the whole urlSetting: a bare address opens the default dashboard.
                st.ha.url = haBase(m.url, panel.substitute);
                if (st.ha.dashboard) st.ha.dashboard = 'Default';
              }
              if (m.op === 'ha.set_dashboard') { st.ha.dashboard = m.dashboard; st.ha.engine = m.engine; panel.answered.add('dashboard'); }
              if (m.op === 'panes.change') {
                for (const p of st.panes ?? []) { if (m.on?.split(',').includes(p.id)) p.on = true; else if (m.off?.split(',').includes(p.id)) p.on = false; }
                if (panel.panesError) { r = { id: m.id, ok: false, error: panel.panesError }; panel.beforeRefusal(); } else panel.answered.add('panes');
              }
              if (m.op === 'radio.answer') st.radio.answered = true;
              if (m.op === 'set_radio') {
                // RadioController stores the mode, then applies it. A stored mode counts as answered, also one that failed.
                st.radio.mode = m.mode;
                st.radio.answered = true;
                st.radio.status = panel.radioError ?? (m.mode === 'off' ? 'Off: radio idle' : `ok ${st.radio.options.find(o => o.id === m.mode)?.label ?? m.mode}`);
                if (panel.radioError) r = { id: m.id, ok: false, error: panel.radioError };
              }
            }
            const answer = () => {
              if (!panel.deliver(m.op, r.ok)) return;
              cb(new TextEncoder().encode(`${JSON.stringify(r)}\n`));
              // A no has no state in it. What changed all the same follows right after, in a message of its own.
              if (!r.ok && m.op === 'set_radio') setTimeout(push, 5);
            };
            if (m.op === 'set_ha' && panel.setHaGate) void panel.setHaGate.then(answer);
            else queueMicrotask(answer);
          }
        },
      };
    },
  };
  return panel;
}
