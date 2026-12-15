'use client';

import { useEffect, useState } from 'react';
import { kilnDiagnostic, redact } from '../../../../../tools/remote-bench/policy.mjs';
import { registry } from '../wizard/registry';
import { status } from '../wizard/routes';

type Snapshot = { frame: string; step: string; state: string; percent?: number };
type Check = {
  id: string;
  requestedBy?: 'agent' | 'maintainer';
  reason?: string;
  check: 'startup' | 'screen';
  running: boolean;
};
type Mode = 'progress' | 'support';
const command = 'getprop sys.boot_completed';

function simulator() {
  const entry = registry.get();
  if (
    !entry?.demo ||
    !entry.session.simulated ||
    !(location.pathname === entry.base || location.pathname.startsWith(entry.base + '/'))
  )
    return;
  return entry.session;
}

function isBusy(session: NonNullable<ReturnType<typeof simulator>>) {
  const s = session.store.get();
  return (
    status(s) === 'running' ||
    (s.screen === 'setup' && s.setup.phase === 'settings' && !!s.setup.installing) ||
    registry.activities().some((activity) => activity.writing() || activity.running())
  );
}

// Only the simulated panel can answer. Never open USB or execute server-supplied commands.
function attach(
  key: string,
  mode: Mode,
  watch: (fn: (s: Snapshot) => void) => () => void,
  update: (check?: Check) => void,
  setStatus: (s: string) => void,
) {
  const original = simulator();
  const ws = new WebSocket('ws://127.0.0.1:8792/events', ['gather', key]);
  const controller = new AbortController();
  const support = mode === 'support';
  let last: Snapshot | undefined;
  let pending: Check | undefined;
  let approved: { id: string; session: ReturnType<typeof simulator>; step: string } | undefined;
  let sent = '';
  let unwatch = () => {};
  function close() {
    controller.abort();
    unwatch();
    ws.close();
  }
  function publish(s: Snapshot) {
    const session = simulator();
    if (!session || session !== original || s.frame !== location.pathname.split('/')[1]) {
      setStatus('Sharing stopped. The demo panel changed.');
      update(undefined);
      close();
      return;
    }
    last = s;
    const busy = isBusy(session);
    const packet = JSON.stringify({
      op: 'progress',
      frame: s.frame,
      step: s.step,
      state: s.state,
      percent: s.percent,
      demo: true,
      support,
      busy,
      adb: support && !!session.diagnosticShell,
    });
    if (packet !== sent && ws.readyState === WebSocket.OPEN) {
      ws.send(packet);
      sent = packet;
    }
  }
  ws.onopen = () => {
    if (controller.signal.aborted) return;
    setStatus(support ? 'Gather · Reviewing requests' : 'Gather · Progress only');
    const remove = watch(publish);
    if (controller.signal.aborted) {
      remove();
      return;
    }
    const changed = () => {
      if (last) publish(last);
    };
    const stopStore = original?.store.subscribe(changed);
    const stopRegistry = registry.subscribe(changed);
    unwatch = () => {
      remove();
      stopRegistry();
      stopStore?.();
    };
  };
  ws.onmessage = async (event) => {
    if (controller.signal.aborted || !support) return;
    const data = JSON.parse(event.data);
    if (data.error) {
      approved = undefined;
      setStatus('Request expired or unavailable.');
      return;
    }
    if ('pending' in data) {
      pending = data.pending ?? undefined;
      if (approved?.id !== pending?.id) approved = undefined;
      update(pending);
      return;
    }
    if (!approved || approved.id !== data.run || pending?.id !== data.run || !pending?.running) return;
    const grant = approved;
    approved = undefined;
    const session = simulator();
    let started = false;
    if (
      session &&
      session === grant.session &&
      grant.step === last?.step &&
      !isBusy(session) &&
      kilnDiagnostic('adb', [command])
    ) {
      try {
        const result = await session.diagnosticShell?.run(
          command,
          AbortSignal.any([controller.signal, AbortSignal.timeout(10000)]),
        );
        started = result?.code === 0 && result.out.trim() === '1';
      } catch {
        /* Never forward a raw exception. */
      }
    }
    if (!controller.signal.aborted && ws.readyState === WebSocket.OPEN)
      ws.send(JSON.stringify({ op: 'result', id: grant.id, started }));
  };
  ws.onclose = () => {
    if (!controller.signal.aborted) {
      update(undefined);
      setStatus('Gather disconnected. Open a fresh link to share again.');
    }
    close();
  };
  return {
    close,
    respond(id: string, accept: boolean, text: string) {
      if (!support || ws.readyState !== WebSocket.OPEN || pending?.id !== id || pending.running || approved) return;
      if (!accept) {
        ws.send(JSON.stringify({ op: 'decline', id }));
        return;
      }
      if (pending.check === 'screen') {
        ws.send(JSON.stringify({ op: 'reply', id, text: redact(text) }));
        return;
      }
      const session = simulator();
      if (pending.check !== 'startup' || !last || !session?.diagnosticShell || isBusy(session)) {
        setStatus('Wait for the demo panel to be ready.');
        return;
      }
      approved = { id, session, step: last.step };
      ws.send(JSON.stringify({ op: 'approve', id }));
    },
  };
}

export default function Gather({ credential, watch }: { credential: string; watch: Parameters<typeof attach>[2] }) {
  const [connection, setConnection] = useState<ReturnType<typeof attach>>();
  const [check, setCheck] = useState<Check>();
  const [reply, setReply] = useState('');
  useEffect(() => setReply(''), [check?.id]);
  const [label, setLabel] = useState('Connecting to Gather…');
  const [ended, setEnded] = useState(false);
  useEffect(() => {
    if (!connection) return;
    const leave = () => {
      connection.close();
      setEnded(true);
    };
    addEventListener('pagehide', leave);
    return () => {
      removeEventListener('pagehide', leave);
      connection.close();
    };
  }, [connection]);
  const join = (mode: Mode) => setConnection(attach(credential, mode, watch, setCheck, setLabel));
  if (ended) return null;
  return (
    <aside className="bench-sharing" aria-label="Gather">
      {!connection ? (
        <>
          <span>
            Gather local demo · Share simulated progress with the maintainer and any approved AI participant? Each check
            needs your approval.
          </span>
          <button className="link" onClick={() => join('support')}>
            Share and review requests
          </button>
          <button className="link" onClick={() => join('progress')}>
            Progress only
          </button>
          <button className="link" onClick={() => setEnded(true)}>
            No thanks
          </button>
        </>
      ) : (
        <>
          <span role="status">{label}</span>
          {check && !check.running && (
            <>
              <span>
                {check.requestedBy === 'agent' ? 'Gather AI' : 'Maintainer'} requested a check. {check.reason}
              </span>
              {check.check === 'startup' ? (
                <span>
                  Check simulated Android startup? Send only the result of <code>{command}</code>.
                </span>
              ) : (
                <label>
                  What is on screen? <input value={reply} maxLength={500} onChange={(e) => setReply(e.target.value)} />
                </label>
              )}
              <button
                className="link"
                onClick={() => {
                  connection.respond(check.id, true, reply);
                  setReply('');
                }}
              >
                {check.check === 'startup' ? 'Approve and run once' : 'Send reply'}
              </button>
              <button
                className="link"
                onClick={() => {
                  connection.respond(check.id, false, '');
                  setReply('');
                }}
              >
                Decline
              </button>
            </>
          )}
          <button
            className="link"
            onClick={() => {
              connection.close();
              setEnded(true);
            }}
          >
            Stop sharing
          </button>
        </>
      )}
    </aside>
  );
}
