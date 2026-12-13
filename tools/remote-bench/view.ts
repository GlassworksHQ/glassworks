import { transports } from './policy.mjs';

export const names = { serial: 'Serial', fastboot: 'Fastboot', adb: 'ADB', fel: 'Allwinner FEL', rockusb: 'RockUSB' };
export type TransportId = keyof typeof names;
export const ids = transports as TransportId[];
export type Progress = { index: number; detail: string; fraction?: number; output?: string };
export interface Proposal {
  id: string;
  kind: 'action' | 'command';
  target?: 'kiln';
  title: string;
  explanation: string;
  transport: TransportId;
  impact: 'read-only' | 'ram-only' | 'write';
  commands: string[];
  waitPrompt?: string;
  timeoutMs?: number;
  paceMs?: number;
  sizes?: number[];
  stale?: boolean;
  backups?: { target: string; size: number }[];
  progress?: Progress;
  status: string;
}
type Flags = Partial<Record<TransportId, boolean>>;
type Entry = {
  state?: string;
  percent?: number;
  at: string;
  kind: string;
  title: string;
  output?: string;
  error?: string;
  reason?: string;
  photo?: string;
  automatic?: boolean;
};
type Kiln = {
  at?: number;
  total?: number;
  frame: string;
  step: string;
  phase: string;
  state: string;
  percent?: number;
  demo: boolean;
  connected: boolean;
};
type Snapshot = {
  owner: {
    kilnRequests: boolean;
    kilnBusy: boolean;
    kilnAdb: boolean;
    transports: Flags;
    available: Flags;
    browserConnected: boolean;
    benchConnected: boolean;
    kiln?: Kiln;
    autoUntil: number;
  };
  scope: TransportId[];
  proposals: Proposal[];
  entries: Entry[];
};
export const $ = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;
export const btn = (id: string) => $<HTMLButtonElement>(id);
export const input = (id: string) => $<HTMLInputElement>(id);
export function el<K extends keyof HTMLElementTagNameMap>(tag: K, value = '', cls = '') {
  const node = document.createElement(tag);
  node.className = cls;
  node.textContent = value;
  return node;
}
export function notice(msg = '') {
  $('notice').hidden = !msg;
  $('notice').textContent = msg;
}
export function online(ok: boolean, msg = ok ? 'Relay online' : 'Reconnecting…') {
  $('relayPill').className = 'pill signal ' + (ok ? 'ok' : 'warn');
  $('relayPill').textContent = msg;
}
export function connections(
  scope: TransportId[],
  connected: Flags,
  available: Flags,
  wanted?: TransportId,
  toggle?: (id: TransportId) => void,
  busy = false,
) {
  const list = $('connections');
  list.replaceChildren();
  for (const id of scope) {
    const row = el('div', '', 'device');
    row.dataset.needed = String(id === wanted);
    row.dataset.connected = String(!!connected[id]);
    const glyph =
      id === 'serial'
        ? '<rect x="3" y="5" width="18" height="14" rx="3"/><path d="m7 10 3 2-3 2m6 0h4"/>'
        : id === 'adb'
          ? '<rect x="6" y="2" width="12" height="20" rx="3"/><path d="M11 18h2"/>'
          : id === 'fastboot'
            ? '<path d="M14 2 4 14h7l-1 8 10-13h-7z"/>'
            : '<rect x="5" y="5" width="14" height="14" rx="2"/><path d="M9 2v3m6-3v3M9 19v3m6-3v3M2 9h3m-3 6h3m14-6h3m-3 6h3M9 9h6v6H9z"/>';
    row.innerHTML = '<svg viewBox="0 0 24 24" aria-hidden="true">' + glyph + '</svg>';
    const label = el('div');
    label.append(
      el('h3', names[id]),
      el('p', connected[id] ? 'Connected' : available[id] ? 'Detected' : wanted === id ? 'Needed next' : 'Disconnected'),
    );
    row.append(label);
    if (toggle) {
      const button = el('button', connected[id] ? 'Release' : 'Connect', 'push');
      button.disabled = busy;
      button.setAttribute('aria-label', button.textContent + ' ' + names[id]);
      button.onclick = () => toggle(id);
      row.append(button);
    }
    list.append(row);
  }
}

export function step(p: Proposal | undefined, count: number) {
  const q = $('queue');
  q.replaceChildren();
  document.title = (count ? '(' + count + ') ' : '') + 'Remote Bench · Glassworks';
  if (!p) {
    q.append($<HTMLTemplateElement>('idle').content.cloneNode(true));
    return;
  }
  const card = el('div', '', 'stack');
  const head = el('div', '', 'bar');
  const what = (p.target === 'kiln' ? 'Kiln · ' : '') + (p.kind === 'action' ? 'Physical step' : names[p.transport]);
  head.append(el('span', what + (count > 1 ? ' · 1 of ' + count : ''), 'label'));
  const [impact, style] =
    p.kind === 'action'
      ? ['Physical step', 'warn']
      : p.impact === 'write'
        ? ['Writes storage', 'err']
        : p.impact === 'ram-only'
          ? ['Changes device state', 'warn']
          : ['Read only', 'ok'];
  head.append(el('span', impact, 'pill ' + style));
  card.append(head, el('h1', p.title), el('p', p.explanation));
  if (p.commands.length) {
    const commands = el('div', '', 'cmd');
    p.commands.forEach((cmd, i) => {
      commands.append(
        el('span', String(i + 1)),
        el('code', cmd.replaceAll('\x03', 'Ctrl+C') + (p.sizes?.[i] ? ' · ' + p.sizes[i].toLocaleString() + ' bytes' : '')),
      );
    });
    card.append(commands);
  }
  for (const backup of p.backups ?? []) {
    card.append(
      el('div', 'Backup verified · ' + backup.target + ' · ' + backup.size.toLocaleString() + ' bytes · SHA-256 matched', 'handoff'),
    );
  }
  const progress = el('div', '', 'stack');
  progress.id = 'progress';
  progress.hidden = true;
  card.append(progress);
  q.append(card);
  if (p.progress) showProgress(p.progress);
  return card;
}

export function showProgress(p: Progress) {
  const box = $('progress');
  if (!box) return;
  box.hidden = false;
  const steps = document.querySelectorAll('.cmd span');
  steps.forEach((node, i) => {
    node.className = i < p.index ? 'done' : i === p.index ? 'current' : '';
    node.textContent = i < p.index ? '✓' : i === p.index ? '›' : String(i + 1);
  });
  const bar = el('progress');
  if (p.fraction !== undefined) bar.value = p.fraction;
  box.replaceChildren(el('h3', 'Command ' + (p.index + 1) + ' of ' + steps.length + ' · ' + p.detail), bar, el('pre', p.output));
}

export function activity(entries: Entry[]) {
  $('activity').hidden = !entries.length;
  $('history').replaceChildren(
    ...entries
      .slice(-60)
      .reverse()
      .map(e => {
        const row = el('div', '', 'event');
        const content = el('div');
        const suffix = e.kind === 'kiln' ? (e.percent == null ? e.state : e.percent + '%') : (e.automatic ? 'automatic · ' : '') + e.kind;
        content.append(el('b', e.title));
        if (suffix) content.append(el('small', ' · ' + suffix, 'muted'));
        const detail = [e.reason, e.error, e.output].filter(Boolean).join('\n');
        if (detail)
          content.append(
            el('pre', e.kind === 'kiln' ? detail.replace(/^\d\d:\d\d:\d\d /gm, '') : detail, e.kind === 'kiln' ? 'logline' : ''),
          );
        if (e.photo && /^[a-f0-9]{32}$/.test(e.photo)) {
          const img = el('img');
          img.src = '/blobs/' + e.photo;
          img.alt = 'Owner attachment';
          content.append(img);
        }
        row.append(el('time', new Date(e.at).toLocaleTimeString([], { hour12: false })), content);
        return row;
      }),
  );
}

function showKiln(k: Kiln) {
  const box = $('kiln');
  box.hidden = false;
  const title = el('div', '', 'bar');
  title.append(
    el('span', 'Kiln · ' + k.frame + (k.demo ? ' · Simulation' : ''), 'label'),
    el('span', k.connected ? k.state : 'Disconnected', 'pill signal ' + (!k.connected ? '' : k.state === 'Stopped' ? 'err' : 'ok')),
  );
  box.replaceChildren(title);
  if (k.total && k.at) {
    const rail = el('div', '', 'rail');
    for (let i = 1; i <= k.total; i++)
      rail.append(el('span', '', i < k.at || k.state === 'Complete' ? 'past' : i === k.at ? 'active' : ''));
    box.append(rail, el('small', 'Step ' + k.at + ' of ' + k.total, 'muted'));
  }
  box.append(el('h1', k.step));
  const bar = el('progress');
  if (k.percent != null) bar.value = k.percent / 100;
  const phases: Record<string, string> = {
    'Connect adb': 'Waiting for ADB',
    'Connect fastboot': 'Waiting for Fastboot',
    boot: 'Starting the installer',
    backup: 'Backing up partitions',
    patch: 'Preparing software',
    flash: 'Writing software',
    verify: 'Checking the write',
    waiting: 'Waiting for Android',
    settings: 'App settings',
  };
  const phase = phases[k.phase] ?? (k.phase.toLowerCase() !== k.step.toLowerCase() ? k.phase : '');
  if (phase || k.percent != null) box.append(el('p', [phase, k.percent != null ? k.percent + '%' : ''].filter(Boolean).join(' · ')));
  if (k.percent != null) box.append(bar);
}

function requestPanel() {
  const kind = $<HTMLSelectElement>('requestKind');
  const submit = btn('requestSend');
  const status = $('requestStatus');
  const describe = () => {
    $('requestCommands').hidden = kind.value === 'action';
    $('requestHint').textContent =
      kind.value === 'action'
        ? 'The owner can reply without leaving the wizard.'
        : kind.value === 'adb'
          ? 'Examples include uptime, getprop sys.boot_completed and logcat -d -t 100.'
          : 'Examples include getvar product and getvar current-slot.';
  };
  kind.onchange = describe;
  describe();
  submit.onclick = async () => {
    const title = input('requestTitle').value.trim(),
      explanation = input('requestWhy').value.trim();
    const commands = input('requestCmd')
      .value.split('\n')
      .map(s => s.trim())
      .filter(Boolean);
    const spec = kind.value === 'action' ? { kind: 'action' } : { transport: kind.value, commands, impact: 'read-only' };
    submit.disabled = true;
    try {
      const res = await fetch('/propose', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ ...spec, target: 'kiln', title, explanation }),
      });
      const reply = await res.json();
      status.textContent = res.ok ? 'Sent to Kiln for review.' : reply.error;
      if (res.ok) for (const id of ['requestTitle', 'requestWhy', 'requestCmd']) input(id).value = '';
    } catch {
      status.textContent = 'Check the queue before retrying.';
    } finally {
      submit.disabled = false;
    }
  };
  return (owner: Snapshot['owner'], scope: TransportId[]) => {
    $('requestPanel').hidden = !owner.kilnRequests;
    $('supportState').textContent = owner.kilnBusy ? 'Busy' : owner.kilnAdb ? 'ADB ready' : 'Ready';
    for (const option of kind.options) option.disabled = option.value !== 'action' && !scope.includes(option.value as TransportId);
    if (kind.selectedOptions[0]?.disabled) {
      kind.value = [...kind.options].find(o => !o.disabled)!.value;
      describe();
    }
  };
}

export function admin() {
  document.body.className = 'admin';
  $('view').textContent = 'Bench observer';
  $('footer').textContent = 'Private observer · Keep this port on the engineer’s computer.';
  const showRequests = requestPanel();
  const es = new EventSource('/events');
  es.onerror = () => online(false);
  const term = $('liveTerm');
  const follow = input('follow');
  follow.onchange = () => {
    if (follow.checked) term.scrollTop = term.scrollHeight;
  };
  es.addEventListener('terminal', e => {
    const { live, reset, text } = JSON.parse(e.data);
    if (reset) term.textContent = '';
    term.append(text);
    if (term.textContent.length > 1048576) term.textContent = term.textContent.slice(-1048576);
    $('livePanel').hidden = !live && !term.textContent;
    $('liveState').textContent = live ? 'Live · redacted' : 'Sharing stopped';
    $('liveState').className = live ? 'pill signal ok' : 'pill';
    if (follow.checked) term.scrollTop = term.scrollHeight;
  });
  let last = '';
  es.addEventListener('status', e => {
    online(true);
    if (last === e.data) return;
    last = e.data;
    const { scope, owner, proposals, entries }: Snapshot = JSON.parse(e.data);
    showRequests(owner, scope);
    const k = owner.kiln;
    $('kiln').hidden = !k;
    if (k) showKiln(k);
    $('task').hidden = !!k && !proposals.length;
    $('connections').hidden = !!k && !owner.benchConnected;
    $('ownerStatus').textContent = !owner.browserConnected
      ? 'Owner offline'
      : owner.autoUntil > Date.now()
        ? 'Auto reads on'
        : 'Owner online';
    $('ownerStatus').className = 'pill signal ' + (owner.browserConnected ? 'ok' : '');
    const p = proposals[0];
    connections(scope, owner.transports, owner.available, p?.transport);
    const card = step(p, proposals.length);
    if (card && p?.stale)
      card.append(
        el(
          'p',
          'Outcome unknown. The original operation may still be running. The queue is paused until the result arrives or the engineer checks the device.',
          'notice',
        ),
      );
    else if (card && !p?.progress) card.append(el('small', p?.status === 'running' ? 'Running…' : 'Waiting for owner'));
    activity(entries);
  });
  fetch('/invite')
    .then(r => r.json())
    .then(({ kiln, kilnSupport, owner, publicUrl }) => {
      input('ownerUrl').value = publicUrl;
      input('kilnUrl').value = kiln.split('#')[0];
      for (const type of ['Owner', 'Kiln', 'Support']) {
        const button = btn('copy' + type);
        const label = button.textContent;
        button.onclick = async () => {
          try {
            const url = new URL(input(type === 'Owner' ? 'ownerUrl' : 'kilnUrl').value);
            if (url.protocol !== 'https:' && !(url.protocol === 'http:' && ['127.0.0.1', 'localhost'].includes(url.hostname)))
              throw Error('Use HTTPS outside localhost.');
            if (type === 'Owner') url.search = owner.slice(1);
            else url.hash = new URL(type === 'Support' ? kilnSupport : kiln).hash;
            await navigator.clipboard.writeText(url.href);
            notice();
            button.textContent = 'Link copied';
            setTimeout(() => {
              button.textContent = label;
            }, 1800);
          } catch (e) {
            notice(String(e));
          }
        };
      }
    });
}
