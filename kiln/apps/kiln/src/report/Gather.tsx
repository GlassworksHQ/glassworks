'use client';

// The local demo's checks, on a simulated panel (Share.tsx offers them there, and only there): Kiln in production has no
// part in this file. gather/README.md.
import { useEffect, useRef, useState } from 'react';
import { frameSegment, stripBase } from '../basePath';
import { kilnText, useKilnT } from '../i18n/kiln';
import { kilnDiagnostic, redact } from '../../../../../tools/remote-bench/policy.mjs';
import { registry } from '../wizard/registry';
import { status } from '../wizard/routes';
import { progress, watchProgress, type Snapshot } from './progress';

type Check = {
  id: string;
  requestedBy?: 'agent' | 'maintainer';
  reason?: string;
  check: string; // 'startup' or 'screen', but it arrives from the room
  running: boolean;
};
const command = 'getprop sys.boot_completed';

function simulator() {
  const entry = registry.get();
  const path = stripBase(location.pathname);
  if (
    !entry?.demo ||
    !entry.session.simulated ||
    !(path === entry.base || path.startsWith(entry.base + '/'))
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
  update: (check?: Check) => void,
  setStatus: (s: string) => void,
) {
  const original = simulator();
  const ws = new WebSocket('ws://127.0.0.1:8792/events', ['gather', key]);
  const controller = new AbortController();
  // A call, so TypeScript doesn't assume an earlier check still holds after other code has run.
  const closed = () => controller.signal.aborted;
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
    if (!session || session !== original || s.frame !== frameSegment(location.pathname)) {
      setStatus(kilnText('gather.ended'));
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
      support: true,
      busy,
      adb: !!session.diagnosticShell,
    });
    if (packet !== sent && ws.readyState === WebSocket.OPEN) {
      ws.send(packet);
      sent = packet;
    }
  }
  ws.onopen = () => {
    if (controller.signal.aborted) return;
    setStatus(kilnText('gather.sharing'));
    const now = () => {
      const snapshot = progress()?.snapshot;
      if (snapshot) publish(snapshot);
    };
    const remove = watchProgress(now);
    now();
    if (closed()) {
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
    if (controller.signal.aborted) return;
    const data = JSON.parse(event.data);
    if (data.error) {
      approved = undefined;
      setStatus(kilnText('bench.req.unconfirmed'));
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
    if (!closed() && ws.readyState === WebSocket.OPEN)
      ws.send(JSON.stringify({ op: 'result', id: grant.id, started }));
  };
  ws.onclose = () => {
    if (!controller.signal.aborted) {
      update(undefined);
      setStatus(kilnText('gather.ended'));
    }
    close();
  };
  return {
    close,
    respond(id: string, accept: boolean, text: string) {
      if (ws.readyState !== WebSocket.OPEN || pending?.id !== id || pending.running || approved) return;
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
        setStatus(kilnText('bench.req.waitStep'));
        return;
      }
      approved = { id, session, step: last.step };
      ws.send(JSON.stringify({ op: 'approve', id }));
    },
  };
}

export default function Gather({ credential }: { credential: string }) {
  const t = useKilnT();
  const connection = useRef<ReturnType<typeof attach> | undefined>(undefined);
  const [check, setCheck] = useState<Check>();
  const [reply, setReply] = useState('');
  useEffect(() => {
    setReply('');
  }, [check?.id]);
  const [label, setLabel] = useState(t('gather.connecting'));
  const [ended, setEnded] = useState(false);
  const leave = () => {
    connection.current?.close();
    setEnded(true);
  };
  useEffect(() => {
    // a tick later, so an effect React runs twice (development) doesn't spend the link on the first
    const first = setTimeout(() => { connection.current = attach(credential, setCheck, setLabel); });
    addEventListener('pagehide', leave);
    return () => {
      clearTimeout(first);
      removeEventListener('pagehide', leave);
      connection.current?.close();
    };
  }, [credential]);
  if (ended) return null;
  const respond = (accept: boolean) => {
    if (check) connection.current?.respond(check.id, accept, accept ? reply : '');
    setReply('');
  };
  return (
    <aside className="bench-sharing gather-sharing" aria-label={t('gather.name')}>
      <span role="status">{label}</span>
      {check && !check.running && (
        <>
          <span>
            {t('bench.req.review')}{check.requestedBy === 'agent' ? ' · AI' : ''}. {check.reason}
          </span>
          {check.check === 'startup' ? (
            <span>
              {t('bench.req.readOnly', { transport: 'ADB' })} <code>{command}</code>
            </span>
          ) : (
            <label>
              {t('bench.req.optionalReply')} <input value={reply} maxLength={500} onChange={(e) => { setReply(e.target.value); }} />
            </label>
          )}
          <button className="link" onClick={() => { respond(true); }}>
            {check.check === 'startup' ? t('bench.req.approve') : t('bench.req.reply')}
          </button>
          <button className="link" onClick={() => { respond(false); }}>
            {t('bench.req.decline')}
          </button>
        </>
      )}
      <button className="btn ghost sm" onClick={leave}>{t('bench.stop')}</button>
    </aside>
  );
}
