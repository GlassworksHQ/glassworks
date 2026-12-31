import { transports } from './policy.mjs';

export const names = { serial: 'Serial', fastboot: 'Fastboot', adb: 'ADB', fel: 'Allwinner FEL', rockusb: 'RockUSB' };
export type TransportId = keyof typeof names;
export const ids = transports as TransportId[];
export type Progress = { index: number; detail: string; fraction?: number; output?: string };
export interface Proposal {
  id: string;
  kind: 'action' | 'command';
  requestedBy?: 'maintainer' | 'agent';
  agentOf?: string;
  binaryRead?: boolean;
  localSave?: boolean;
  readIds?: string[];
  frame?: string;
  armedUntil?: number;
  unknownEffect?: boolean;
  target?: 'kiln';
  path?: string;
  attachment?: import('./attachment').Attachment;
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
  backups?: { id?: string; target: string; size: number; sha256?: string }[];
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
type Artifact = {
  state: string;
  detail?: string;
  fraction?: number;
  name?: string;
  id?: string;
  type: string;
  title: string;
  size: number;
  at: string;
};
type Snapshot = {
  artifacts: Artifact[];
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
const root = document.getElementById('deviceMount')?.shadowRoot ?? document;
export const $ = <T extends HTMLElement = HTMLElement>(id: string) => root.getElementById(id) as T;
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
  const excluded = ids.filter(id => !scope.includes(id)).map(id => names[id]);
  $('scopeHint').textContent = excluded.length ? 'Outside this session: ' + excluded.join(', ') : '';
  list.replaceChildren();
  for (const id of scope) {
    // Owners need every Connect button. Observers only need active or requested transports.
    if (!toggle && !connected[id] && !available[id] && id !== wanted) continue;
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
      el(
        'p',
        connected[id] ? 'Connected' : available[id] ? 'Detected' : wanted === id ? 'Needed next' : 'Disconnected',
      ),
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
  if (root === document) document.title = (count ? '(' + count + ') ' : '') + 'Remote Bench · Glassworks';
  if (!p) {
    q.append($<HTMLTemplateElement>('idle').content.cloneNode(true));
    return;
  }
  const card = el('div', '', 'stack');
  const head = el('div', '', 'bar');
  const what =
    (p.target === 'kiln' ? 'Kiln · ' : '') +
    (p.attachment ?? (p.kind === 'action' ? 'Physical step' : names[p.transport]));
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
  if (p.requestedBy) {
    card.append(
      el(
        'p',
        'Request from ' +
          (p.requestedBy === 'agent' ? 'Gather AI' : p.agentOf ? p.agentOf + '’s coding agent' : 'the maintainer') +
          '. Read what it runs before you approve it.',
      ),
    );
    if (p.impact === 'ram-only')
      card.append(
        el(
          'p',
          p.commands[0]?.startsWith('boot-blob ')
            ? 'This runs code from RAM. Only approve trusted images for this exact panel. The device may restart or disconnect.'
            : p.transport === 'adb' && p.commands[0]?.startsWith('pm install ')
              ? 'This installs an app on the device. Only approve a package you trust.'
              : 'This can change the device or interrupt its current work. Only approve commands you understand.',
          'warn',
        ),
      );
    if (p.unknownEffect)
      card.append(el('p', 'Gather cannot tell what this code will do. It may change or erase storage.', 'warn'));
    if (p.localSave)
      card.append(
        el(
          'p',
          'Two reads will be compared. The file stays on this computer. Only the target, size and SHA-256 are shared.',
        ),
      );
    if (p.transport === 'serial')
      card.append(
        el(
          'small',
          'Wait for ' + (p.waitPrompt || 'timeout') + ' · ' + Number(p.timeoutMs) / 1000 + ' s · ' + p.paceMs + ' ms per byte',
        ),
      );
    if (p.commands[0] === 'screencap-blob')
      card.append(
        el(
          'p',
          'Approval captures the current Android screen and shares it without redaction. Check for private details first.',
          'warn',
        ),
      );
    else if (p.binaryRead)
      card.append(
        el(
          'p',
          'Approval uploads the unredacted bytes to this session for the maintainer and any paired AI. Check Downloads for each backup. Allow multiple downloads if asked.',
          'warn',
        ),
      );
  }
  if (p.commands.length) {
    const commands = el('div', '', 'cmd');
    p.commands.forEach((cmd, i) => {
      commands.append(
        el('span', String(i + 1)),
        el(
          'code',
          cmd.replaceAll('\x03', 'Ctrl+C') + (p.sizes?.[i] ? ' · ' + p.sizes[i].toLocaleString() + ' bytes' : ''),
        ),
      );
    });
    card.append(commands);
  }
  for (const backup of p.backups ?? []) {
    card.append(
      el(
        'div',
        'Backup verified · ' + backup.target + ' · ' + backup.size.toLocaleString() + ' bytes · SHA-256 matched',
        'handoff',
      ),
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
  const steps = root.querySelectorAll('.cmd span');
  steps.forEach((node, i) => {
    node.className = i < p.index ? 'done' : i === p.index ? 'current' : '';
    node.textContent = i < p.index ? '✓' : i === p.index ? '›' : String(i + 1);
  });
  const bar = el('progress');
  if (p.fraction !== undefined) bar.value = p.fraction;
  box.replaceChildren(
    el('h3', 'Command ' + (p.index + 1) + ' of ' + steps.length + ' · ' + p.detail),
    bar,
    el('pre', p.output),
  );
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
        const suffix =
          e.kind === 'kiln'
            ? e.percent == null
              ? e.state
              : e.percent + '%'
            : (e.automatic ? 'automatic · ' : '') + e.kind;
        content.append(el('b', e.title));
        if (suffix) content.append(el('small', ' · ' + suffix, 'muted'));
        const detail = [e.reason, e.error, e.output].filter(Boolean).join('\n');
        if (detail)
          content.append(
            el(
              'pre',
              e.kind === 'kiln' ? detail.replace(/^\d\d:\d\d:\d\d /gm, '') : detail,
              e.kind === 'kiln' ? 'logline' : '',
            ),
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
    el(
      'span',
      k.connected ? k.state : 'Disconnected',
      'pill signal ' + (!k.connected ? '' : k.state === 'Stopped' ? 'err' : 'ok'),
    ),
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
  if (phase || k.percent != null)
    box.append(el('p', [phase, k.percent != null ? k.percent + '%' : ''].filter(Boolean).join(' · ')));
  if (k.percent != null) box.append(bar);
}

function fileSize(bytes: number) {
  if (bytes < 1024) return bytes.toLocaleString() + ' bytes';
  const mib = bytes >= 1024 * 1024;
  return (
    (bytes / (mib ? 1024 * 1024 : 1024)).toLocaleString(undefined, { maximumFractionDigits: 1 }) +
    (mib ? ' MiB' : ' KiB')
  );
}

function renderArtifacts(files: Artifact[]) {
  $('artifacts').hidden = !files.length;
  $('files').replaceChildren(
    ...files
      .slice()
      .reverse()
      .map(file => {
        const row = el('div', '', 'stack');
        row.append(
          el('b', file.title),
          el(
            'small',
            [file.type, file.name, file.at && new Date(file.at).toLocaleString()].filter(Boolean).join(' · '),
          ),
        );
        if (file.state === 'local') {
          const request = el('button', 'Request ' + file.name + '.img · ' + fileSize(file.size));
          request.disabled =
            file.size > 256 * 1024 * 1024 ||
            files.some(
              other =>
                other.name === file.name && other.type === 'image' && ['pending', 'uploading'].includes(other.state),
            );
          if (file.size > 256 * 1024 * 1024) row.append(el('small', 'Exceeds the 256 MiB transfer limit.'));
          request.onclick = async () => {
            request.disabled = true;
            try {
              const res = await fetch('/propose', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({
                  target: 'kiln',
                  kind: 'action',
                  attachment: 'image',
                  part: file.name,
                  title: 'Share ' + file.name + '.img',
                  explanation: 'Review this saved partition image before sharing a copy with the engineer.',
                }),
              });
              if (!res.ok) throw Error();
              request.textContent = 'Requested';
            } catch {
              request.textContent = 'Check the queue before retrying';
              request.disabled = false;
            }
          };
          row.append(request);
          return row;
        }
        if (!file.id) {
          const detail =
            file.state === 'removed'
              ? 'Temporary copy removed'
              : file.state === 'running'
                ? file.detail || 'Reading'
                : file.state;
          row.append(el('span', detail));
          if (file.state === 'running' || file.state === 'uploading') {
            const bar = el('progress');
            if (file.fraction != null) bar.value = file.fraction;
            row.append(bar);
          }
          return row;
        }
        const link = el('a', 'Download · ' + fileSize(file.size));
        link.href = '/blobs/' + encodeURIComponent(file.id);
        const image = file.type === 'screenshot' || file.type === 'photo';
        link.download =
          file.type + '-' + file.id.slice(0, 8) + (image ? (file.type === 'photo' ? '.jpg' : '.png') : '.bin');
        if (file.type === 'dump' || file.type === 'image') link.download = (file.name || 'dump') + '.img';
        if (file.type === 'pull' && file.name) link.download = file.name;
        if (file.type === 'artifact' && file.name) link.download = 'artifact-' + file.id.slice(0, 8) + '.' + file.name;
        row.append(link);
        if (image) {
          const img = el('img');
          img.loading = 'lazy';
          img.alt = file.title;
          img.src = link.href;
          const full = el('a');
          full.href = link.href;
          full.target = '_blank';
          full.rel = 'noopener';
          full.append(img);
          row.append(full);
        } else if (file.size <= 1024 * 1024) {
          const preview = el('button', 'View as text');
          preview.onclick = async () => {
            try {
              const res = await fetch(link.href);
              if (!res.ok) throw Error();
              preview.replaceWith(el('pre', await res.text()));
            } catch {
              preview.textContent = 'Unavailable · retry';
            }
          };
          row.append(preview);
        }
        return row;
      }),
  );
}

function requestPanel() {
  const kind = $<HTMLSelectElement>('requestKind');
  const submit = btn('requestSend');
  const status = $('requestStatus');
  const destination = $<HTMLSelectElement>('destination');
  let scope: TransportId[] = [];
  let kilnState = '';
  const describe = () => {
    for (const option of kind.options) {
      const value = option.value;
      option.disabled =
        !['action', 'artifact'].includes(value) &&
        (!scope.includes((['pull', 'screenshot'].includes(value) ? 'adb' : value) as TransportId) ||
          (value === 'serial' && destination.value === 'kiln'));
    }
    if (kind.selectedOptions[0]?.disabled) kind.value = [...kind.options].find(o => !o.disabled)!.value;
    $('requestPath').hidden = kind.value !== 'pull';
    $('requestCommands').hidden = ['pull', 'action', 'screenshot', 'artifact'].includes(kind.value);
    const standalone = destination.value === 'bench';
    const hints: Record<string, string> = {
      screenshot: 'The owner previews the Android screen over ADB before sharing.',
      pull: 'The owner reviews the exact ADB path and size before sharing. Up to 256 MiB.',
      artifact: 'The owner chooses a file up to 256 MiB and approves sharing.',
      fel: 'Use version.',
      rockusb: standalone ? 'Use info, gpt or read-blob <start LBA> <sector count>.' : 'Use info or gpt.',
      serial: 'Send a read-only console command for owner review.',
      action: 'The owner can reply with a note.',
      adb: 'Examples include uptime, getprop sys.boot_completed and logcat -d -t 100.',
      // eslint-disable-next-line xss/no-mixed-html -- a hint set with textContent; <partition> is a placeholder
      fastboot: standalone
        ? 'Use getvar product or read-blob <partition>.'
        : 'Use getvar product or getvar current-slot.',
    };
    $('requestHint').textContent = hints[kind.value] ?? '';
    $('supportState').textContent = standalone ? 'Bench' : kilnState;
  };
  kind.onchange = destination.onchange = describe;
  submit.onclick = async () => {
    const title = input('requestTitle').value.trim(),
      explanation = input('requestWhy').value.trim();
    const commands = input('requestCmd')
      .value.split('\n')
      .map(s => s.trim())
      .filter(Boolean);
    const spec = $('requestCommands').hidden
      ? {
          kind: 'action',
          path: kind.value === 'pull' ? input('androidPath').value : undefined,
          attachment: kind.value === 'action' ? undefined : kind.value,
        }
      : { transport: kind.value, commands, impact: 'read-only' };
    submit.disabled = true;
    try {
      const res = await fetch('/propose', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          ...spec,
          target: destination.value === 'kiln' ? 'kiln' : undefined,
          title,
          explanation,
        }),
      });
      const reply = await res.json();
      status.textContent = res.ok ? 'Sent for owner review.' : reply.error;
      if (res.ok) for (const id of ['requestTitle', 'requestWhy', 'requestCmd', 'androidPath']) input(id).value = '';
    } catch {
      status.textContent = 'Check the queue before retrying.';
    } finally {
      submit.disabled = false;
    }
  };
  return (owner: Snapshot['owner'], allowed: TransportId[]) => {
    scope = allowed;
    $('requestPanel').hidden = !owner.kilnRequests && !owner.benchConnected;
    destination.options[0]!.disabled = !owner.kilnRequests;
    destination.options[1]!.disabled = !owner.benchConnected;
    if (destination.selectedOptions[0]?.disabled) destination.value = owner.kilnRequests ? 'kiln' : 'bench';
    kilnState = owner.kilnBusy ? 'Busy' : owner.kilnAdb ? 'ADB ready' : 'Ready';
    describe();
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
  let last = '',
    lastFiles = '';
  es.addEventListener('status', e => {
    online(true);
    if (last === e.data) return;
    last = e.data;
    const { scope, owner, proposals, entries, artifacts = [] }: Snapshot = JSON.parse(e.data);
    const files = JSON.stringify(artifacts);
    if (lastFiles !== files) {
      renderArtifacts(artifacts);
      lastFiles = files;
    }
    showRequests(owner, scope);
    const k = owner.kiln;
    $('kiln').hidden = !k;
    if (k) showKiln(k);
    $('task').hidden = !!k && !proposals.length;

    $('ownerStatus').textContent = !owner.browserConnected
      ? 'Owner offline'
      : owner.autoUntil > Date.now()
        ? 'Auto reads on'
        : 'Owner online';
    $('ownerStatus').className = 'pill signal ' + (owner.browserConnected ? 'ok' : '');
    const p = proposals[0];
    const wanted = p?.attachment === 'pull' || p?.attachment === 'screenshot' ? 'adb' : p?.transport;
    connections(scope, { ...owner.transports, adb: owner.kilnAdb || owner.transports.adb }, owner.available, wanted);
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
            if (
              url.protocol !== 'https:' &&
              !(url.protocol === 'http:' && ['127.0.0.1', 'localhost'].includes(url.hostname))
            )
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
