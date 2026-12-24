// @vitest-environment jsdom
// @vitest-environment-options {"url":"http://127.0.0.1:5174/"}
// Opt-in integration with the local workerd instance. No browser or physical USB device needed.
import { createRequire } from 'node:module';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import { kilnText } from '../src/i18n/kiln';
import { GatherInvite } from '../src/report/GatherInvite';
import { useBench } from '../src/report/progress';
import { registry } from '../src/wizard/registry';
import { demoSession } from '../src/wizard/demo';
import { demoFrame } from './s1-frame';

function Flow() {
  useBench(kilnText('wizard.rail.sub.set-up'), 'Your turn');
  return <GatherInvite />;
}

it.skipIf(process.env.GATHER_LIVE_TEST !== '1')(
  'connects two participants and the Kiln simulator through the local Worker',
  async () => {
    const origin = 'http://127.0.0.1:8792';
    const active: WebSocket[] = [];
    const session = demoSession(demoFrame, 'app');
    try {
      vi.stubEnv('NEXT_PUBLIC_KILN_BENCH', '1');
      registry.set({ base: '/aqara-s1-plus', name: 'Aqara S1 Plus', demo: 'app', session });
      await session.route('resume');
      const run = vi.spyOn(session.diagnosticShell!, 'run');
      // nosemgrep: typescript.react.security.react-insecure-request.react-insecure-request -- the local Worker on 127.0.0.1
      const res = await fetch(origin + '/rooms', {
        method: 'POST',
        headers: { Origin: origin, 'Content-Type': 'application/json' },
        body: '{}',
      });
      expect(res.status).toBe(201);
      const { key } = await res.json();
      // jsdom uses the document origin for WebSockets. The maintainer and owner are on Gather.
      const {
        JSDOM,
      }: { JSDOM: new (html: string, options: { url: string }) => { window: Window & typeof globalThis } } =
        createRequire(import.meta.url)('jsdom');
      const gather = new JSDOM('', { url: origin });
      const enter = (credential: string) => {
        const socket = new gather.window.WebSocket(origin.replace('http:', 'ws:') + '/events', ['gather', credential]);
        active.push(socket);
        const view = { invite: '', kiln: '', result: '', support: false, sharing: undefined as boolean | undefined, step: '', events: 0 };
        socket.onmessage = (e: MessageEvent) => {
          const packet = JSON.parse(e.data);
          view.invite = packet.invite;
          view.kiln = packet.kiln;
          view.support = packet.progress?.support;
          view.sharing = packet.kilnSharing?.sharing;
          view.step = packet.progress?.step;
          view.events = packet.events?.length;
          view.result = packet.events?.at(-1)?.output;
        };
        return { view, send: (op: string, check?: string) => socket.send(JSON.stringify({ op, check })) };
      };
      const maintainer = enter(key);
      await waitFor(() => expect(!!maintainer.view.invite).toBe(true));
      const owner = enter(maintainer.view.invite);
      await waitFor(() => expect(active[1]?.readyState).toBe(1));
      owner.send('join');
      await waitFor(() => expect(!!owner.view.kiln).toBe(true));
      history.replaceState(null, '', owner.view.kiln);
      render(<Flow />);
      fireEvent.click(await screen.findByText('Share and review requests'));
      await waitFor(() => expect(maintainer.view.support).toBe(true));
      maintainer.send('request', 'startup');
      const approve = await screen.findByText('Approve and run');
      expect(run).not.toHaveBeenCalled();
      fireEvent.click(approve);
      await waitFor(() => expect(maintainer.view.result).toBe('Android started'));
      expect(run).toHaveBeenCalledOnce();
      fireEvent.click(screen.getByText('Stop sharing'));
      await waitFor(() => expect(!!maintainer.view.support).toBe(false));

      // Then progress alone, by the messages production Kiln uses, through a reload of the tab.
      await waitFor(() => expect(owner.view.kiln).toBeTruthy());
      cleanup();
      history.replaceState(null, '', owner.view.kiln);
      const page = render(<Flow />);
      fireEvent.click(await screen.findByText('Share progress'));
      await screen.findByText('Sharing progress with Gather');
      await waitFor(() => expect([maintainer.view.sharing, maintainer.view.step]).toEqual([true, 'App']));
      const { events } = maintainer.view;
      window.dispatchEvent(new Event('pagehide'));
      await waitFor(() => expect(maintainer.view.sharing).toBe(false));
      page.unmount();
      render(<Flow />);
      await screen.findByText('Sharing progress with Gather');
      await waitFor(() => expect(maintainer.view.sharing).toBe(true));
      expect(maintainer.view.events).toBe(events);
      maintainer.send('request', 'startup');
      fireEvent.click(screen.getByText('Stop sharing'));
      await waitFor(() => expect(maintainer.view.sharing).toBeUndefined());
      expect(run).toHaveBeenCalledOnce();
      maintainer.send('end');
      await waitFor(() => expect(active[0]?.readyState).toBe(3));
      gather.window.close();
    } finally {
      cleanup();
      for (const socket of active) socket.close();
      session.close();
      registry.clear();
      vi.unstubAllEnvs();
      vi.restoreAllMocks();
      history.replaceState(null, '', '/');
    }
  },
  15000,
);
