const denied = location.search === '?access=denied';
const el = (id) => document.getElementById(id);
// Only the current tab may resume a participant. Never include credentials in the request URL.
const fileView = location.search === '?files';
let key = location.hash.slice(1);
try {
  if (!key && location.search === '?session' && !window.opener) key = sessionStorage.getItem('gather.room') || '';
  if (/^[a-f0-9]{64}$/.test(key)) sessionStorage.setItem('gather.room', key);
} catch {
  /* A reload with storage disabled needs a new link. */
}
history.replaceState(null, '', key ? '/?session' : '/');
const endpoint = new URL('/events', location.origin);
endpoint.protocol = location.protocol === 'https:' ? 'wss:' : 'ws:';
let socket,
  room,
  stopped = false;
const show = (id) => {
  for (const section of document.querySelectorAll('section')) section.hidden = section.id !== id;
};
let renew;
function end(message) {
  closeDevice();
  el('consoleText').textContent = '';
  Object.assign(term, { text: '', queued: '', live: false, seen: false, follow: true });
  releasePreview();
  el('review').replaceChildren();
  clearTimeout(renew);
  try {
    sessionStorage.removeItem('gather.room');
  } catch {}
  stopped = true;
  socket?.close();
  show(null);
  el('home').hidden = false;
  el('error').textContent = message;
  el('feed').replaceChildren();
  el('openOwner').removeAttribute('href');
  el('kiln').removeAttribute('href');
}
function send(event) {
  if (socket?.readyState !== WebSocket.OPEN) {
    el('error').textContent = 'Reconnect before sending.';
    return false;
  }
  socket.send(JSON.stringify(event));
  return true;
}
async function create() {
  el('error').textContent = '';
  try {
    const res = await fetch('/rooms', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ frame: selected }),
    });
    if (!res.ok) throw Error();
    return await res.json();
  } catch {
    el('error').textContent = 'Could not confirm this action. Check the session before trying again.';
  }
}
function render() {
  const owner = room.role === 'owner';
  el('account').textContent = owner ? 'Panel owner' : room.local ? 'Local demo' : '@' + room.login;
  el('roomName').textContent = room.frame.name;
  el('crumb').textContent = owner ? 'Live support' : 'Session';
  el('home').hidden = true;
  el('back').hidden = owner;
  if (owner && !room.joined) {
    el('welcome').textContent = 'Get help with your ' + room.frame.name;
    show('invitation');
    return;
  }
  show('room');
  el('status').replaceChildren(
    piece('span', '', 'dot' + (room.joined ? '' : ' pending')),
    (room.joined ? 'Live' : 'Waiting for the owner') + ' · Ends after 24 h idle',
  );
  el('invite').hidden = owner || room.joined;
  if (!owner && room.invite) el('openOwner').href = '/#' + room.invite;
  else el('openOwner').removeAttribute('href');
  el('connected').hidden = !room.joined;
  if (!room.joined) return;
  el('kiln').hidden = !owner || !room.kiln;
  if (owner && room.kiln) el('kiln').href = room.kiln;
  else el('kiln').removeAttribute('href');
  el('actions').hidden = owner || !room.progress?.support;
  for (const button of el('actions').querySelectorAll('button'))
    button.disabled = room.pending || (button.id === 'startup' && (!room.progress?.adb || room.progress.busy));
  const step = room.progress;
  const connected = room.device?.connected || [];
  el('step').className = step || connected.length ? 'on' : '';
  el('step').replaceChildren(
    icon(step ? 'box' : 'plug'),
    step
      ? ['Kiln', step.step, step.state, step.percent != null ? step.percent + '%' : ''].filter(Boolean).join(' · ')
      : room.device
        ? connected.length
          ? connected.map((t) => transports[t] || t).join(' · ') + ' connected'
          : 'No device connected'
        : room.local && room.frame.id === 'aqara-s1-plus'
          ? 'Kiln disconnected'
          : 'Device controls off',
  );
  renderRoster();
  renderThread();
}
let tab = fileView ? 'files' : 'all',
  drafts = {},
  reviewId,
  transfer;
const rooms = {
  all: 'Everyone',
  direct: 'Private text',
  notes: 'Team notes',
  requests: 'Requests',
  files: 'Shared files',
  activity: 'Activity',
  device: 'Device controls',
  terminal: 'Live terminal',
  github: 'Linked work',
};
const labels = {
  agentJoined: 'Gather AI joined',
  agentLeft: 'Gather AI disconnected',
  joined: 'Owner joined',
  paused: 'Kiln progress stopped',
  approved: 'Owner approved the step',
};
const transports = { adb: 'ADB', serial: 'Serial', fastboot: 'Fastboot', fel: 'FEL', rockusb: 'RockUSB' };
const clock = (t) => new Date(t).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' });
function icon(name) {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  const use = document.createElementNS('http://www.w3.org/2000/svg', 'use');
  use.setAttribute('href', '#i-' + name);
  svg.setAttribute('class', 'i');
  svg.setAttribute('aria-hidden', 'true');
  svg.append(use);
  return svg;
}
function avatar(role) {
  if (role === 'agent') {
    const span = piece('span', '', 'avatar ai');
    const img = document.createElement('img');
    img.src = '/mark.svg';
    img.alt = '';
    span.append(img);
    return span;
  }
  const name = role === 'maintainer' ? (room.local ? 'M' : (room.login || 'M').slice(0, 1).toUpperCase()) : 'O';
  return piece('span', name, 'avatar ' + role);
}
const speakerName = (role) =>
  role === room.role ? 'You' : role === 'agent' ? 'Gather AI' : role === 'maintainer' ? room.login : 'Owner';
const roleTag = { maintainer: 'Maintainer', owner: 'Owner', agent: 'AI assistant' };
function renderRoster() {
  const owner = room.role === 'owner';
  const rows = [
    ['maintainer', owner ? room.login : 'You', 'Maintainer', true],
    ['owner', owner ? 'You' : 'Owner', room.joined ? 'Panel owner' : 'Invited', room.joined],
  ];
  const a = room.agent;
  if (a)
    rows.push([
      'agent',
      'Gather AI',
      a.stage === 'connected' ? 'AI assistant' : a.stage === 'review' ? 'Confirming thread' : 'Awaiting approval',
      a.stage === 'connected',
    ]);
  el('roster').replaceChildren(
    ...rows.map(([role, name, sub, on]) => {
      const row = piece('div', '', 'person');
      const text = piece('div', '');
      text.append(piece('b', name), piece('small', sub));
      row.append(avatar(role), text, piece('span', '', 'dot' + (on ? '' : ' off')));
      return row;
    }),
  );
}
function button(label, handler, style = 'secondary') {
  const element = piece('button', label, style);
  element.type = 'button';
  element.onclick = handler;
  return element;
}
function selectTab(next) {
  drafts[tab] = el('message').value;
  tab = next;
  el('message').value = drafts[tab] || '';
  el('composeRequest').hidden = true;
  el('feedback').textContent = '';
  renderThread(true);
}
function renderAgent() {
  const owner = room.role === 'owner',
    a = room.agent,
    card = el('agentPanel');
  card.replaceChildren();
  card.hidden = false;
  const detach = () => send({ op: 'detach' });
  if (!a) {
    if (owner) {
      card.hidden = true;
      return;
    }
    if (!room.pairId) {
      card.append(button('Connect AI', () => send({ op: 'pair' })));
      return;
    }
    card.append(
      piece('strong', 'Pair a T3 thread'),
      piece(
        'p',
        'Use gather_connect with this room ID within two minutes. Compare the confirmation code before continuing.',
      ),
      piece('code', room.pairId),
      button('Cancel', detach, 'quiet'),
    );
    return;
  }
  if (a.stage === 'connected') {
    card.append(piece('strong', 'Gather AI connected'), button('Disconnect AI', detach, 'quiet'));
    return;
  }
  if (a.stage === 'review') {
    card.append(
      piece('strong', 'Confirm your thread'),
      piece('p', 'Only accept if the thread shows this same code.'),
      piece('code', a.code),
      button('Confirm thread', () => send({ op: 'acceptAgent', code: a.code })),
      button('Reject', detach, 'quiet'),
    );
  } else if (owner) {
    card.append(
      piece('strong', 'Allow Gather AI to join?'),
      piece(
        'p',
        'The linked AI thread will see prior and future Everyone messages, requests, results, linked work, shared terminal output and files. It can reply, stage files and propose commands, including writes. You control approval. Private text stays out. Disconnecting cannot recall what has already been shared.',
      ),
      button('Allow AI', () => send({ op: 'acceptAgent', code: a.code })),
      button('Decline', detach, 'quiet'),
    );
  } else card.append(piece('p', 'Waiting for the owner to allow AI access.'), button('Cancel', detach, 'quiet'));
}

function renderThread(scroll = false) {
  const owner = room.role === 'owner';
  const chat = ['all', 'direct', 'notes'].includes(tab);
  const shared = tab === 'all' || tab === 'requests';
  renderAgent();
  renderDevice();
  renderLinks();
  el('thinking').hidden = tab !== 'all' || !room.agent?.thinking;
  const deviceAsk = !room.device && !room.progress;
  for (const option of el('kind').options)
    option.disabled = option.value === 'device' ? !deviceAsk : option.value !== 'physical' && !room.uploads;
  if (el('kind').selectedOptions[0].disabled) el('kind').value = 'physical';
  el('fileCount').parentElement.hidden = !room.uploads;
  for (const option of el('kind').options) option.hidden = option.disabled;
  el('notes').hidden = owner;
  el('dmLabel').textContent = owner ? 'Maintainer only' : 'Owner only';
  el('requestCount').textContent = room.pending || room.request || room.device?.proposal ? '1' : '';
  el('fileCount').textContent = room.files.length || '';
  for (const item of document.querySelectorAll('[data-tab]'))
    item.setAttribute('aria-pressed', String(item.dataset.tab === tab));
  el('subject').textContent = rooms[tab];
  const who = owner ? 'the maintainer' : 'the owner';
  el('audience').textContent = {
    all: 'You and ' + who + (room.agent?.stage === 'connected' ? ' · Gather AI can read and reply' : ''),
    direct: 'Only you and ' + who + '. Never shared with Gather AI.',
    notes: 'Only maintainers can read these. Hidden from the owner and Gather AI.',
    requests: 'Open and past requests. Kiln diagnostics are approved inside Kiln.',
    files: 'Shared with the maintainer and any approved AI. Files expire with the session.',
    device: owner
      ? 'Connect your panel here. Connecting never approves a command.'
      : 'Propose steps for the owner to approve on their device.',
    terminal: 'Redacted live output the owner chose to share.',
    github: 'GlassworksHQ / glassworks · Visible to everyone in the session',
    activity: 'Connections and decisions. Private messages are left out.',
  }[tab];
  el('ask').hidden = owner || !shared || room.progress?.support === false;
  el('ask').disabled = room.pending || room.request || room.device?.proposal;
  if (el('ask').hidden || el('ask').disabled) el('composeRequest').hidden = true;
  el('actions').hidden = owner || !shared || !room.progress?.support;
  el('chat').hidden = !chat;
  el('message').placeholder =
    tab === 'all' ? 'Message everyone' : tab === 'notes' ? 'Write an internal note' : 'Message ' + who + ' privately';
  el('send').textContent = tab === 'notes' ? 'Save note' : tab === 'direct' ? 'Send privately' : 'Send';
  const scroller = el('scroller');
  const log = chat || ['requests', 'activity'].includes(tab);
  const follow = log && (scroll || scroller.scrollHeight - scroller.scrollTop - scroller.clientHeight < 60);
  if (scroll && !log) scroller.scrollTop = 0;
  const rows = [];
  const decisions = new Map(room.events.filter((e) => e.requestId).map((e) => [e.requestId, e]));
  let last;
  for (const e of room.events) {
    if (e.type === 'chat' ? (e.channel || 'all') !== tab : !shared && tab !== 'activity') continue;
    if (tab === 'requests' && !['request', 'result', 'shared', 'approved'].includes(e.type)) continue;
    if (tab === 'activity' && e.type === 'chat') continue;
    if (shared && e.type === 'request' && decisions.has(e.id)) continue;
    if (
      shared &&
      e.type === 'request' &&
      e.id &&
      (e.id === room.request?.id || e.id === room.diagnostic?.id || e.id === room.device?.proposal?.id)
    )
      continue;
    if (tab === 'all' && e.type === 'progress') continue;
    const li = entry(e, last);
    if (tab === 'all' && e.type === 'shared' && room.files.some((f) => f.id === e.requestId))
      li.append(button('View files', () => selectTab('files'), 'quiet'));
    last = e;
    rows.push(li);
  }
  if (shared && room.device?.proposal && !(owner && hardware && room.device.attached)) rows.push(proposalCard());
  if (tab === 'files') for (const file of room.files) rows.push(fileCard(file));
  if (!rows.length && (!room.pending || !shared) && !(shared && room.request))
    rows.push(
      piece(
        'li',
        chat
          ? tab === 'notes'
            ? 'No notes yet. Notes stay with maintainers.'
            : 'No messages yet. Say hello.'
          : tab === 'files'
            ? 'No files shared yet. Ask for a photo, screenshot or boot image from Everyone.'
            : tab === 'requests'
              ? 'No requests yet.'
              : 'No activity yet.',
        'empty',
      ),
    );
  el('feed').replaceChildren(...rows);
  const request = room.request || room.diagnostic;
  el('review').hidden = !shared || !request;
  if (!request || reviewId !== request.id) {
    releasePreview();
    el('review').replaceChildren();
    reviewId = request?.id;
    if (request) reviewCard(request);
  }
  if (room.diagnostic)
    el('decision').textContent = request.running ? 'Running in Kiln…' : 'Waiting for the owner to review in Kiln.';
  if (follow) scroller.scrollTop = scroller.scrollHeight;
}
const outcome = (status = '') =>
  /declin|cancel|fail|error|refus|unknown|removed/i.test(status)
    ? 'bad'
    : /complet|reply|approved|enabled|shared|verified|published|finished/i.test(status)
      ? 'ok'
      : 'neutral';
function entry(e, prev) {
  const time = piece('time', clock(e.at));
  if (e.type === 'chat') {
    const li = piece('li', '', 'msg' + (e.channel === 'notes' ? ' notes' : ''));
    if (prev?.type === 'chat' && prev.role === e.role && e.at - prev.at < 300000) li.classList.add('cont');
    const body = piece('div', '');
    const who = piece('div', '', 'who');
    who.append(piece('b', speakerName(e.role)), piece('span', roleTag[e.role] || ''), time);
    body.append(who, piece('p', e.text));
    li.append(avatar(e.role), body);
    return li;
  }
  if ((e.type === 'result' && (e.output || e.reason)) || (e.type === 'request' && (e.reason || e.title))) {
    const li = piece('li', '', 'card ' + e.type + (e.type === 'result' ? ' ' + outcome(e.status) : ''));
    const top = piece('div', '', 'top');
    top.append(
      piece(
        'span',
        e.type === 'request' ? 'Request' + (e.requestedBy === 'agent' ? ' · Gather AI' : '') : e.status || 'Result',
        'eyebrow',
      ),
      time,
    );
    li.append(top);
    if (e.title && e.title !== e.status) li.append(piece('h3', e.title));
    if (e.reason) li.append(piece('p', e.reason));
    if (e.output) {
      const text = String(e.output);
      li.append(piece(/\n|\s{2,}/.test(text) || text.length > 160 || e.status !== 'Owner reply' ? 'pre' : 'p', text));
    }
    return li;
  }
  const li = piece('li', '', 'event ' + e.type + (e.type === 'result' ? ' ' + outcome(e.status) : ''));
  const text =
    labels[e.type] ||
    e.text ||
    [
      e.status && e.status !== e.title ? e.status : '',
      e.title,
      e.step,
      e.state,
      e.percent != null ? e.percent + '%' : '',
    ]
      .filter(Boolean)
      .join(' · ');
  li.append(piece('span', text), time);
  return li;
}
function proposalCard() {
  const owner = room.role === 'owner';
  const p = room.device.proposal;
  const li = piece('li', '', 'card request');
  const top = piece('div', '', 'top');
  top.append(
    piece(
      'span',
      (transports[p.transport] || p.transport) +
        ' · ' +
        (p.impact === 'write' ? 'Writes storage' : p.impact === 'ram-only' ? 'Changes device state' : 'Read only'),
      'eyebrow',
    ),
    piece('small', p.requestedBy === 'agent' ? 'From Gather AI' : 'From the maintainer'),
  );
  li.append(top, piece('h3', p.title), piece('p', p.explanation));
  if (p.commands?.length) li.append(piece('pre', p.commands.map((c) => c.replaceAll('\x03', 'Ctrl+C')).join('\n')));
  const row = piece('div', '', 'row');
  if (owner && !hardware) {
    li.append(
      piece(
        'p',
        'Turn on device controls to connect your panel and review this step. Nothing runs until you approve it.',
      ),
    );
    const enable = button('Enable device controls', attachDevice, 'primary');
    enable.disabled = el('attach').disabled;
    row.append(enable);
  } else if (owner) row.append(button('Review on Device', () => selectTab('device')));
  else {
    row.append(piece('small', p.status === 'pending' ? 'Waiting for the owner' : p.progress?.detail || 'Running'));
    if (p.status === 'pending')
      row.append(button('Cancel request', () => deviceRPC('cancel', { id: p.id }).catch(deviceFailure), 'quiet'));
  }
  li.append(row);
  return li;
}
function reviewCard(r) {
  const box = el('review');
  const kind =
    r.check === 'device'
      ? 'Device controls'
      : r.check === 'physical'
        ? 'Physical step'
        : r.check === 'archive'
          ? 'Archive permission'
          : room.diagnostic
            ? 'Kiln check'
            : 'File request';
  box.append(
    piece(
      'span',
      (kind === r.title ? 'Request' : kind) + ' · ' + (r.requestedBy === 'agent' ? 'Gather AI' : room.login),
      'eyebrow',
    ),
    piece('h3', r.title),
  );
  if (room.diagnostic) {
    if (r.reason) box.append(piece('p', r.reason));
    box.append(
      piece(
        'p',
        r.check === 'startup'
          ? 'Read the simulated startup flag once. No other commands will run.'
          : 'What do you see on the panel?',
      ),
    );
    const status = piece('small', '');
    status.id = 'decision';
    box.append(status);
    return;
  }
  box.append(piece('p', r.reason));
  const resolve = (action, text) => send({ op: 'resolve', id: r.id, action, text });
  if (room.role === 'maintainer') {
    const row = piece('div', '', 'row');
    row.append(
      piece('small', 'Waiting for the owner'),
      button('Cancel request', () => resolve('cancel'), 'quiet'),
    );
    box.append(row);
    return;
  }
  const controls = piece('div', '', 'row');
  if (r.check === 'device') {
    box.append(
      piece(
        'p',
        'This lets you connect your panel over USB or serial in this tab. Connecting never runs anything. You review and approve every step.',
        'muted',
      ),
    );
    const enable = button('Enable device controls', attachDevice, 'primary');
    enable.disabled = el('attach').disabled || !!room.progress;
    controls.append(enable);
  } else if (r.check !== 'archive')
    box.append(piece('small', 'Shared with the maintainer and any approved AI participant.'));
  if (r.check === 'archive') {
    controls.append(button('Allow private archiving', () => resolve('archive'), 'primary'));
  } else if (r.check === 'physical') {
    const reply = piece('input', '');
    reply.placeholder = 'Optional reply';
    reply.maxLength = 500;
    reply.setAttribute('aria-label', 'Reply to request');
    reply.onkeydown = (e) => {
      if (e.key === 'Enter') resolve('answer', reply.value);
    };
    box.append(reply);
    controls.append(button('Done', () => resolve('answer', reply.value), 'primary'));
  } else if (r.check !== 'device') filePicker(box, controls, r);
  controls.append(button('Decline', () => resolve('decline'), 'quiet'));
  box.append(controls);
}
let preview;
function releasePreview() {
  if (preview) URL.revokeObjectURL(preview);
  preview = undefined;
  transfer?.abort();
  transfer = undefined;
}
async function digest(blob) {
  const sum = await crypto.subtle.digest('SHA-256', await blob.arrayBuffer());
  return Array.from(new Uint8Array(sum), (v) => v.toString(16).padStart(2, '0')).join('');
}
async function prepareFile(file, kind) {
  if (!file.size) throw Error('Empty file.');
  if (kind === 'boot') {
    if (file.name !== 'boot.img' || file.size > 64 * 1024 * 1024 || (await file.slice(0, 8).text()) !== 'ANDROID!')
      throw Error('Choose a stock Android boot.img up to 64 MiB.');
    return file;
  }
  if (!['image/jpeg', 'image/png', 'image/webp'].includes(file.type) || file.size > 10 * 1024 * 1024)
    throw Error('Choose a JPEG, PNG or WebP up to 10 MiB.');
  const bitmap = await createImageBitmap(file);
  try {
    const canvas = document.createElement('canvas');
    const scale = Math.min(1, 2048 / Math.max(bitmap.width, bitmap.height));
    canvas.width = Math.max(1, Math.round(bitmap.width * scale));
    canvas.height = Math.max(1, Math.round(bitmap.height * scale));
    canvas.getContext('2d').drawImage(bitmap, 0, 0, canvas.width, canvas.height);
    const blob = await new Promise((resolve) =>
      canvas.toBlob(resolve, kind === 'photo' ? 'image/jpeg' : 'image/png', 0.9),
    );
    if (!blob || blob.size > 10 * 1024 * 1024) throw Error('Image too large. Choose a smaller one.');
    return blob;
  } finally {
    bitmap.close();
  }
}
function filePicker(box, controls, r) {
  const boot = r.check === 'boot',
    input = document.createElement('input'),
    detail = piece('div', ''),
    archive = document.createElement('input');
  input.type = 'file';
  input.accept = boot ? '.img' : 'image/jpeg,image/webp,image/png';
  input.setAttribute('aria-label', 'Choose ' + r.title);
  archive.type = 'checkbox';
  archive.onchange = () => (submit.textContent = archive.checked ? 'Share and allow archiving' : 'Share once');
  box.append(
    piece(
      'p',
      boot
        ? 'Use a stock image only. It is not redacted. Keep your recovery copy.'
        : 'Preview the image first. Metadata is removed, but anything visible in the image will be shared.',
    ),
    input,
    detail,
  );
  if (boot) {
    const label = piece('label', '', 'choice');
    label.append(archive, 'Also allow this exact image to be kept in the private GitHub archive after the session.');
    box.append(label);
  }
  box.append(piece('p', 'The room copy expires with the session. Downloaded copies cannot be recalled.'));
  let prepared;
  const submit = button(
    'Share once',
    async () => {
      if (!prepared || transfer || reviewId !== r.id) return;
      const controller = new AbortController();
      transfer = controller;
      controls.querySelector('.quiet').disabled = true;
      input.disabled = submit.disabled = archive.disabled = true;
      submit.textContent = 'Sharing…';
      try {
        const sha = await digest(prepared);
        const response = await fetch('/artifacts/' + r.id, {
          method: 'PUT',
          headers: {
            Authorization: 'Bearer ' + key,
            'X-SHA256': sha,
            'X-Consent': 'share',
            'X-Archive': archive.checked ? 'yes' : 'no',
          },
          body: prepared,
          signal: controller.signal,
        });
        if (!response.ok) throw Error();
      } catch {
        if (!controller.signal.aborted)
          el('feedback').textContent = 'Upload not confirmed. Check the Files tab before retrying.';
      } finally {
        if (transfer === controller) transfer = undefined;
        controls.querySelector('.quiet').disabled = false;
        submit.textContent = archive.checked ? 'Share and allow archiving' : 'Share once';
        input.disabled = submit.disabled = archive.disabled = false;
      }
    },
    'primary',
  );
  submit.disabled = true;
  controls.append(submit);
  input.onchange = async () => {
    const file = input.files[0];
    releasePreview();
    prepared = null;
    archive.checked = false;
    submit.textContent = 'Share once';
    submit.disabled = true;
    detail.replaceChildren();
    if (!file) return;
    try {
      const blob = await prepareFile(file, r.check);
      if (!box.isConnected || reviewId !== r.id || file !== input.files[0]) return;
      if (!boot) {
        const img = document.createElement('img');
        preview = URL.createObjectURL(blob);
        img.src = preview;
        img.alt = 'Local image preview';
        detail.append(img);
      }
      detail.append(piece('small', 'Ready to share · ' + size(blob.size)));
      prepared = blob;
      submit.disabled = false;
    } catch {
      if (file === input.files[0])
        detail.textContent = boot
          ? 'Choose a stock boot.img up to 64 MiB.'
          : 'Choose a smaller valid JPEG, PNG or WebP up to 10 MiB.';
    }
  };
}
const size = (n) => (n < 1024 ? n + ' bytes' : (n / 1048576).toFixed(2) + ' MiB');
function fileCard(file) {
  const li = piece('li', '', 'card file');
  const glyph = piece('span', '', 'fileicon');
  glyph.append(icon(file.name.endsWith('.bin') || file.name.endsWith('.img') ? 'box' : 'file'));
  const actions = piece('div', '', 'row');
  li.append(
    glyph,
    piece('strong', file.name),
    piece('p', size(file.size) + ' · ' + (file.archive ? 'Private archiving permitted' : 'Session use only')),
    piece('small', 'Shared ' + clock(file.at)),
    actions,
  );
  if (file.name === 'boot.img' && !file.archive && room.role === 'maintainer') {
    const ask = button('Ask to archive', () => {
      if (send({ op: 'archive', id: file.id })) selectTab('all');
    });
    ask.disabled = room.pending || room.progress?.support === false;
    actions.append(ask);
  }
  actions.append(
    button('Download', async () => {
      try {
        const response = await downloadBinary(file.id);
        if (!response.ok) throw Error();
        const blob = await response.blob();
        if (blob.size !== file.size || (await digest(blob)) !== response.headers.get('X-SHA256')) throw Error();
        const a = document.createElement('a');
        a.href = URL.createObjectURL(blob);
        a.download = file.name;
        a.click();
        setTimeout(() => URL.revokeObjectURL(a.href), 30000);
      } catch {
        el('feedback').textContent = 'Could not verify the download.';
      }
    }),
  );
  actions.append(
    button(
      'Remove',
      async (e) => {
        if (e.target.textContent === 'Remove') {
          e.target.textContent = 'Confirm removal';
          return;
        }
        try {
          const res = await fetch('/artifacts/' + file.id, {
            method: 'DELETE',
            headers: { Authorization: 'Bearer ' + key },
          });
          if (!res.ok) throw Error();
        } catch {
          el('feedback').textContent = 'Removal not confirmed.';
        }
      },
      'quiet',
    ),
  );
  archiveCard(li, file);
  return li;
}
for (const item of document.querySelectorAll('[data-tab]')) item.onclick = () => selectTab(item.dataset.tab);
el('ask').onclick = () => {
  el('composeRequest').hidden = !el('composeRequest').hidden;
  el('reason').focus();
};
el('dismiss').onclick = () => {
  el('composeRequest').hidden = true;
};
el('composeRequest').onsubmit = (e) => {
  e.preventDefault();
  if (send({ op: 'ask', check: el('kind').value, reason: el('reason').value })) {
    el('composeRequest').hidden = true;
    el('reason').value = '';
    selectTab('all');
  }
};
const receipts = new Map();
let initialBuild;
let hardware, deviceModule, closingDevice;
function deviceRPC(action, body = {}) {
  return new Promise((resolve, reject) => {
    const ack = crypto.randomUUID();
    const timer = setTimeout(() => {
      receipts.delete(ack);
      reject(Error('No confirmation'));
    }, 15000);
    const finish = (ok) => {
      clearTimeout(timer);
      receipts.delete(ack);
      if (ok) resolve();
      else reject(Error('Request refused'));
    };
    receipts.set(ack, finish);
    if (!send({ op: 'device', action, body, ack, build: initialBuild })) finish(false);
  });
}
function closeDevice() {
  for (const finish of receipts.values()) finish(false);
  if (hardware) {
    closingDevice = hardware.close();
    hardware = undefined;
  }
  el('deviceMount').hidden = true;
}
async function uploadBinary(path, bytes, sha) {
  const { upload } = await import('/transfers.mjs');
  return upload(location.origin, key, path, bytes, sha);
}
async function downloadBinary(id) {
  const { download } = await import('/transfers.mjs');
  return download(
    location.origin,
    key,
    room.files.find((f) => f.id === id),
  );
}
async function attachDevice() {
  const root = el('deviceMount');
  el('attach').disabled = true;
  try {
    await closingDevice;
    if (!root.shadowRoot) {
      const response = await fetch('/bench/owner.txt');
      if (!response.ok) throw Error();
      const fragment = await response.text();
      const shadow = root.attachShadow({ mode: 'open' });
      const css = document.createElement('link');
      css.rel = 'stylesheet';
      css.href = '/device.css';
      const template = document.createElement('template');
      template.innerHTML = fragment;
      shadow.append(css, template.content.cloneNode(true));
    }
    deviceModule ??= await import('/bench/device.js');
    await deviceRPC('attach');
    hardware = deviceModule.attachGather({
      get diagnosticsOnly() {
        return room?.benchMode !== 'full';
      },
      send: deviceRPC,
      download: downloadBinary,
      upload: (bytes, sha, id) => uploadBinary(id, bytes, sha),
    });
    renderThread();
  } catch {
    el('feedback').textContent = 'Device controls unavailable. Close other connections and try again.';
    if (room.device?.attached) void deviceRPC('release').catch(() => {});
  } finally {
    el('attach').disabled = false;
  }
}
// Continuous output (UART boot logs, shells) can arrive many times a second. Buffer it,
// paint at most once per frame and only follow the tail while the reader is at the bottom.
const termLimit = 1048576;
const term = { text: '', queued: '', rebuild: false, live: false, seen: false, follow: true, docked: true, timer: 0 };
const clean = (text) =>
  String(text)
    .replace(/\x1b\[[0-9;?]*[ -\/]*[@-~]/g, '')
    .replace(/\x1b[()][0-9A-Za-z]/g, '')
    .replace(/\r+\n/g, '\n')
    .replace(/\r/g, '')
    .replace(/[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]/g, '');
function terminalPacket(packet) {
  const text = clean(packet.text || '');
  if (packet.reset) {
    term.text = '';
    term.rebuild = true;
  }
  term.text += text;
  term.queued += text;
  if (term.text.length > termLimit) {
    const cut = term.text.indexOf('\n', term.text.length - termLimit);
    term.text = term.text.slice(cut < 0 ? term.text.length - termLimit : cut + 1);
    term.rebuild = true;
  }
  const opened = packet.live && !term.live;
  term.live = !!packet.live;
  term.seen = true;
  if (!term.timer)
    term.timer = (window.requestAnimationFrame || ((f) => setTimeout(f, 16)))(() => {
      term.timer = 0;
      paintTerminal();
    });
  if (opened && room) placeTerminal();
}
function paintTerminal() {
  const output = el('consoleText');
  if (term.rebuild || output.childNodes.length > 400) output.textContent = term.text;
  else if (term.queued) output.append(term.queued);
  const fresh = !!term.queued || term.rebuild;
  term.queued = '';
  term.rebuild = false;
  const lines = term.text ? term.text.split('\n').length - (term.text.endsWith('\n') ? 1 : 0) : 0;
  el('termLines').textContent = lines ? lines.toLocaleString() + ' lines' : '';
  el('terminalStatus').replaceChildren(
    piece('span', '', 'dot' + (term.live ? '' : ' off')),
    term.live ? 'Live' : term.seen ? 'Sharing stopped' : 'Not shared yet',
  );
  el('termLive').hidden = !term.live;
  el('followTerm').setAttribute('aria-pressed', String(term.follow));
  if (term.follow) output.scrollTop = output.scrollHeight;
  else if (fresh) el('jumpTerm').hidden = false;
}
function placeTerminal() {
  const owner = room.role === 'owner';
  const box = el('terminal');
  const docked = !owner && tab !== 'terminal' && term.live && term.docked;
  const home = docked ? el('dock') : el('scroller');
  const moved = box.parentNode !== home;
  if (moved) {
    if (docked) home.append(box);
    else home.prepend(box);
  }
  el('dock').hidden = !docked;
  box.hidden = owner || (!docked && tab !== 'terminal');
  if (moved && term.follow) el('consoleText').scrollTop = el('consoleText').scrollHeight;
  box.classList.toggle('docked', docked);
  el('dockTerm').textContent = docked ? 'Hide' : 'Show beside chat';
  el('dockTerm').hidden = !docked && !term.live;
  if (!term.seen) paintTerminal();
}
function renderDevice() {
  const owner = room.role === 'owner',
    d = room.device,
    p = d?.proposal;
  el('devicePanel').hidden = tab !== 'device';
  el('terminalTab').hidden = owner;
  placeTerminal();
  el('githubPanel').hidden = tab !== 'github';
  el('feed').hidden = ['github', 'device', 'terminal'].includes(tab);
  el('hardware').hidden = !owner;
  el('attach').hidden = !!d || !!room.progress;
  el('release').hidden = !d?.attached;
  el('release').disabled = p?.status === 'running';
  const mount = el('deviceMount');
  const inline = owner && d?.attached && p && ['all', 'requests'].includes(tab);
  const destination = el(inline ? 'inlineDevice' : 'hardware');
  if (mount.parentNode !== destination) destination.append(mount);
  mount.toggleAttribute('inline', !!inline);
  mount.hidden = !hardware;
  el('deviceCount').textContent = p ? '1' : '';
  const live = !!d?.connected.length;
  el('deviceState').className = live ? 'on' : '';
  el('deviceState').replaceChildren(
    piece('span', '', 'dot' + (live ? '' : d ? ' pending' : ' off')),
    room.progress
      ? 'Kiln is sharing this panel. Stop sharing in Kiln before using device controls.'
      : !d
        ? owner
          ? 'Device controls are off.'
          : 'Device controls are off. The owner needs to turn them on before you can propose steps.'
        : owner && !d.attached
          ? 'Device controls are open in another tab.'
          : live
            ? d.connected.map((t) => transports[t] || t).join(' · ') + ' connected'
            : owner
              ? 'Device controls are on. Connect your panel below.'
              : 'Device controls are on. Waiting for the owner to connect the panel.',
  );
  el('askDevice').hidden = owner || !!d || !!room.progress;
  el('askDevice').disabled = room.pending;
  if (hardware && d?.attached) hardware.receive(p || undefined);
  else if (hardware) closeDevice();
  el('propose').hidden = owner || !d || !!p;
  el('proposeButton').disabled = room.pending;
  const full = room.benchMode === 'full';
  el('diagnosticsNotice').hidden = full;
  el('staging').hidden = !full || !room.uploads;
  el('impact').disabled = !full;
  if (!full) el('impact').value = 'read-only';
  el('stageUpload').disabled = !full || !room.uploads || uploading || room.files.length >= 16;
  const staged = room.files.filter((f) => f.staged);
  el('staged').replaceChildren(
    ...staged.map((f) => {
      const block = piece('div', '', 'staged');
      block.append(
        piece('small', size(f.size) + ' · ' + f.id),
        button('Use in command', () => {
          const transport = el('transport').value;
          const input = el('commands');
          if (transport === 'adb') {
            const write = el('impact').value === 'write';
            el('impact').value = write ? 'write' : 'ram-only';
            input.value =
              'push-blob ' + f.id + (write ? ' /path/to/file' : ' /data/local/tmp/gather-' + f.id.slice(0, 8) + '.apk');
          } else if (transport === 'fel' || transport === 'rockusb') {
            el('impact').value = 'ram-only';
            input.value = /^boot-blob [a-f0-9-]+$/.test(input.value) ? input.value + ' ' + f.id : 'boot-blob ' + f.id;
          } else {
            el('transport').value = 'fastboot';
            const write = el('impact').value === 'write';
            el('impact').value = write ? 'write' : 'ram-only';
            input.value = (write ? 'flash-blob PARTITION ' : 'stage-blob ') + f.id;
          }
          input.focus();
        }),
      );
      return block;
    }),
  );
  const status = el('commandStatus');
  status.replaceChildren();
  if (p && !owner) {
    status.append(
      piece(
        'span',
        (transports[p.transport] || p.transport) + ' · ' + (p.status === 'pending' ? 'Awaiting approval' : 'Running'),
        'eyebrow',
      ),
      piece('h3', p.title),
      piece('p', p.explanation),
      piece('pre', p.commands.join('\n').replaceAll('\x03', 'Ctrl+C')),
      piece(
        'small',
        p.status === 'pending' ? 'Waiting for the owner to approve' : p.progress?.detail || 'Running on the panel…',
      ),
    );
    if (p.status === 'pending')
      status.append(button('Cancel request', () => deviceRPC('cancel', { id: p.id }).catch(deviceFailure), 'quiet'));
  }
  const result = room.events.findLast((e) => e.type === 'result');
  el('lastOutput').replaceChildren();
  if (result && !owner)
    el('lastOutput').append(
      piece('h4', 'Last result · ' + (result.status || result.title)),
      piece('pre', result.output || result.title),
    );
}
function deviceFailure() {
  el('feedback').textContent =
    'Request refused or not confirmed. Review the device, command syntax, impact and backup before retrying.';
}
el('attach').onclick = attachDevice;
el('askDevice').onclick = () => {
  if (
    send({
      op: 'ask',
      check: 'device',
      reason: 'Please turn on device controls to review proposed commands. You choose which steps to approve.',
    })
  )
    selectTab('all');
};
el('release').onclick = async () => {
  try {
    await deviceRPC('release');
    closeDevice();
  } catch {
    deviceFailure();
  }
};
let uploading = false;
el('stageUpload').onclick = async () => {
  const file = el('stageFile').files[0];
  if (!file || file.size === 0 || file.size > 512 * 1024 * 1024) {
    el('feedback').textContent = 'Choose a nonempty file up to 512 MiB.';
    return;
  }
  try {
    uploading = el('stageUpload').disabled = true;
    el('feedback').textContent = 'Verifying and uploading…';
    const res = await uploadBinary('stage', file, await digest(file));
    if (!res.ok) throw Error();
    el('stageFile').value = '';
    el('feedback').textContent = 'Staged for this room. No device changes made.';
  } catch {
    deviceFailure();
  } finally {
    uploading = false;
    if (room) renderDevice();
  }
};
el('consoleText').onscroll = () => {
  const output = el('consoleText');
  const bottom = output.scrollHeight - output.scrollTop - output.clientHeight < 24;
  if (bottom === term.follow) return;
  term.follow = bottom;
  if (bottom) el('jumpTerm').hidden = true;
  el('followTerm').setAttribute('aria-pressed', String(bottom));
};
el('followTerm').onclick = () => {
  term.follow = !term.follow;
  el('jumpTerm').hidden = true;
  paintTerminal();
};
el('jumpTerm').onclick = () => {
  term.follow = true;
  el('jumpTerm').hidden = true;
  paintTerminal();
};
el('clearTerm').onclick = () => {
  term.text = '';
  term.rebuild = true;
  paintTerminal();
};
el('dockTerm').onclick = () => {
  term.docked = tab === 'terminal' ? true : !term.docked;
  if (tab === 'terminal') selectTab('all');
  else renderDevice();
};
el('saveTerm').onclick = () => {
  const url = URL.createObjectURL(new Blob([term.text], { type: 'text/plain' }));
  const a = document.createElement('a');
  a.href = url;
  a.download = 'gather-terminal.log';
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 15000);
};
const probes = {
  adb: [
    'getprop sys.boot_completed',
    'Check Android startup',
    'Read the startup flag. A value of 1 means Android finished starting.',
  ],
  fastboot: ['getvar product', 'Identify the panel', 'Read the product name reported by Fastboot.'],
  fel: ['version', 'Check FEL connectivity', 'Read the Allwinner chip and protocol version.'],
  rockusb: ['info', 'Check RockUSB connectivity', 'Read the chip type and storage capacity.'],
  serial: [
    'version',
    'Read the bootloader version',
    'Only approve at a U-Boot prompt. The console should print its version and return to the prompt.',
  ],
};
el('probe').onclick = () => {
  const [cmd, title, reason] = probes[el('transport').value];
  el('commands').value = cmd;
  el('taskTitle').value = title;
  el('explain').value = reason;
  el('impact').value = 'read-only';
};
el('propose').onsubmit = async (e) => {
  e.preventDefault();
  try {
    await deviceRPC('propose', {
      title: el('taskTitle').value,
      explanation: el('explain').value,
      impact: el('impact').value,
      transport: el('transport').value,
      commands: el('commands')
        .value.split('\n')
        .map((c) => c.trim())
        .filter(Boolean)
        .map((c) => (el('transport').value === 'serial' && c === 'Ctrl+C' ? '\x03' : c)),
      paceMs: Number(el('pace').value),
      timeoutMs: 1000 * Number(el('timeout').value),
      waitPrompt: el('promptText').value,
    });
    el('commands').value = '';
    el('feedback').textContent = 'Sent for review.';
  } catch {
    deviceFailure();
  }
};
async function githubAction(body) {
  el('feedback').textContent = '';
  try {
    const res = await fetch('/github', {
      method: 'POST',
      headers: { Authorization: 'Bearer ' + key, 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    });
    const data = await res.json();
    if (res.ok) return true;
    el('feedback').textContent = data.error;
  } catch {
    el('feedback').textContent = 'GitHub action not confirmed. Check GitHub before retrying.';
  }
  return false;
}
function referenceLink(ref) {
  const a = piece('a', '', 'ref ' + (ref.kind === 'pull' ? 'pull' : 'issue'));
  const text = piece('span', ref.title || '');
  text.append(
    piece('small', (ref.kind === 'pull' ? 'PR #' : 'Issue #') + ref.number + (ref.state ? ' · ' + ref.state : '')),
  );
  a.append(icon(ref.kind === 'pull' ? 'pr' : 'issue'), text);
  a.href = github + '/' + ref.kind + '/' + ref.number;
  a.target = '_blank';
  a.rel = 'noreferrer';
  return a;
}
el('linkForm').onsubmit = async (e) => {
  e.preventDefault();
  if (await githubAction({ op: 'link', ref: el('ref').value })) el('ref').value = '';
};
function renderLinks() {
  const list = el('linked');
  list.replaceChildren();
  el('linkForm').hidden = room.role !== 'maintainer';
  for (const ref of room.links || []) {
    const row = piece('div', '', 'checkrow');
    row.append(referenceLink(ref), piece('span', ref.state, 'badge ' + ref.state));
    if (room.role === 'maintainer')
      row.append(button('Unlink', () => githubAction({ op: 'unlink', ref: String(ref.number) }), 'quiet'));
    list.append(row);
  }
  if (!list.childElementCount) list.append(piece('p', 'No issues or pull requests linked yet.'));
}
function archiveCard(li, file) {
  if (room.role !== 'maintainer' || file.name !== 'boot.img' || !file.archive) return;
  if (room.local) {
    li.append(piece('p', 'Private releases require a hosted GitHub login.'));
    return;
  }
  if (file.publishing) {
    li.append(piece('p', 'Verifying GitHub release…'));
    return;
  }
  const release = file.release;
  if (release) {
    const a = piece(
      'a',
      release.tag + (release.published ? ' · Published privately ↗' : ' · Verified draft ↗'),
      'quiet',
    );
    a.target = '_blank';
    a.rel = 'noreferrer';
    a.href =
      'https://github.com/GlassworksHQ/glassworks-private-bins/releases/' +
      (release.published ? 'tag/' + release.tag : 'edit/' + release.id);
    li.append(a);
    if (release.published) return;
  }
  const form = piece('form', '', 'releaseForm');
  const version = piece('input', '');
  version.placeholder = 'Firmware version';
  version.required = true;
  version.pattern = '[0-9]+([.][0-9]+){1,3}';
  version.value = release?.version || '';
  version.readOnly = !!release;
  const label = piece('label', '', 'choice'),
    confirm = document.createElement('input');
  confirm.type = 'checkbox';
  confirm.required = true;
  label.append(
    confirm,
    'I reviewed this image for secrets, stock provenance and redistribution rights. ' +
      (release ? 'Publish this verified release privately.' : 'Create a private GitHub draft with SHA256SUMS.'),
  );
  const submit = piece('button', release ? 'Publish privately' : 'Create private draft');
  form.append(piece('small', 'GlassworksHQ / glassworks-private-bins · ' + room.frame.name), version, label, submit);
  form.onsubmit = async (e) => {
    e.preventDefault();
    submit.disabled = true;
    await githubAction({
      op: release ? 'publish' : 'draft',
      id: file.id,
      version: version.value,
      confirm: confirm.checked,
    });
    submit.disabled = false;
  };
  li.append(form);
}

function listen() {
  socket = new WebSocket(endpoint, ['gather', key]);
  socket.onmessage = (e) => {
    const update = JSON.parse(e.data);
    if (update.reload || (update.role === 'owner' && initialBuild && update.build !== initialBuild)) {
      closeDevice();
      el('error').textContent = 'Gather was updated. Reload this tab before using device controls again.';
      el('attach').disabled = true;
      return;
    }
    if (update.role === 'owner') initialBuild ??= update.build;
    if (update.terminal) {
      terminalPacket(update.terminal);
      return;
    }
    if (update.ack) {
      receipts.get(update.ack)?.(update.ok);
      return;
    }
    if (update.ended) {
      end('Session ended.');
      return;
    }
    if (update.error) {
      el('error').textContent = update.error;
      return;
    }
    if (update.resume) {
      key = update.resume;
      try {
        sessionStorage.setItem('gather.room', key);
      } catch {}
    }
    if (update.reauthorize && !update.local) {
      clearTimeout(renew);
      renew = setTimeout(
        () => socket.close(4001, 'Refresh access'),
        Math.max(10000, update.reauthorize - Date.now() - 3000),
      );
    }
    failures = 0;
    room = update;
    el('error').textContent = '';
    render();
  };
  socket.onclose = (e) => {
    closeDevice();
    clearTimeout(renew);
    if (stopped) return;
    if (e.code === 4001) {
      listen();
      return;
    }
    if (e.code === 4000 || !room || ++failures > 3) {
      end('Session unavailable or expired. Open a new invitation.');
      return;
    }
    el('error').textContent = 'Connection lost. Reconnecting…';
    setTimeout(() => {
      if (!stopped) listen();
    }, 2500);
  };
}
el('create').onclick = async () => {
  el('create').disabled = true;
  const res = await create();
  el('create').disabled = false;
  if (res) {
    key = res.key;
    try {
      sessionStorage.setItem('gather.room', key);
    } catch {}
    history.replaceState(null, '', '/?session');
    show(null);
    listen();
  }
};
el('decline').onclick = () => end('Invitation declined.');
el('join').onclick = () => send({ op: 'join' });
el('end').onclick = () => {
  send({ op: 'end' });
};
for (const check of ['screen', 'startup']) el(check).onclick = () => send({ op: 'request', check });
el('chat').onsubmit = (e) => {
  e.preventDefault();
  const text = el('message').value;
  if (text.trim() && send({ op: 'chat', text, channel: tab }) && el('message').value === text) {
    el('message').value = '';
    drafts[tab] = '';
  }
};
let selected = 'aqara-s1-plus',
  workspace,
  failures = 0;
const github = 'https://github.com/GlassworksHQ/glassworks';
function piece(type, text, style) {
  const element = document.createElement(type);
  element.textContent = text;
  if (style) element.className = style;
  return element;
}
function drawFrames() {
  const nav = el('frames'),
    filter = el('filter').value.trim().toLowerCase();
  nav.replaceChildren();
  const stages = ['alpha', 'beta', 'stable', 'development', 'planned'];
  for (const stage of stages) {
    const rows = workspace.frames
      .filter((f) => f.status === stage && f.name.toLowerCase().includes(filter))
      .sort((a, b) => a.name.localeCompare(b.name));
    if (!rows.length) continue;
    nav.append(piece('h4', stage + ' · ' + rows.length, stage));
    for (const frame of rows) {
      const button = piece('button', frame.name, 'frame');
      button.setAttribute('aria-pressed', String(selected === frame.id));
      if (frame.image) {
        const art = document.createElement('img');
        art.src = '/frames/' + frame.id + '.webp';
        art.alt = '';
        button.prepend(art);
      }
      const count = workspace.rooms.filter((r) => r.frame === frame.id).length;
      if (count) button.append(piece('span', count, 'count'));
      button.onclick = () => {
        selected = frame.id;
        view = 'overview';
        drawFrames();
        drawDetail();
      };
      nav.append(button);
    }
  }
  if (!nav.childElementCount) nav.append(piece('p', 'No matching frames.'));
}
let recipes = [];
function checkLinks(frame) {
  const list = el('checks');
  list.replaceChildren();
  for (const check of recipes.filter((c) => !c.frame || c.frame === frame.id)) {
    const row = piece('div', '', 'checkrow');
    const link = piece('a', check.title + ' ↗', 'quiet');
    link.href = '/check#' + check.id;
    link.target = '_blank';
    link.rel = 'noreferrer';
    const info = piece('div', '');
    info.append(link, piece('small', (check.frame ? 'Frame' : 'General') + ' · ' + check.usb));
    if (check.issue) {
      const issue = piece('a', 'Issue #' + check.issue + ' ↗', 'quiet');
      issue.href = github + '/issues/' + check.issue;
      issue.target = '_blank';
      issue.rel = 'noreferrer';
      info.append(issue);
    }
    row.append(
      info,
      button('Copy link', async (event) => {
        const button = event.currentTarget;
        try {
          await navigator.clipboard.writeText(link.href);
          button.textContent = 'Copied';
        } catch {
          el('error').textContent = 'Copy the link using the context menu.';
        }
      }),
    );
    list.append(row);
  }
  if (!list.childElementCount) list.append(piece('small', 'No checks available.'));
}
let view = 'overview';
el('overview').onclick = () => {
  view = 'overview';
  drawDetail();
};
function drawDetail() {
  el('overview').hidden = true;
  for (const id of ['sessions', 'checks', 'github', 'files'])
    el(id + 'View').hidden = view !== 'overview' && view !== id && !(id === 'sessions' && view === 'pending');
  const frame = workspace.frames.find((f) => f.id === selected);
  checkLinks(frame);
  const sessions = workspace.rooms.filter((r) => r.frame === frame.id);
  el('panelArt').hidden = !frame.image;
  if (frame.image) el('panelArt').src = '/frames/' + frame.id + '.webp';
  el('description').textContent = frame.summary || '';
  const specs = [
    frame.display ? frame.display.width + ' × ' + frame.display.height : '',
    frame.api ? 'Android API ' + frame.api : '',
  ].filter(Boolean);
  el('specs').replaceChildren(...specs.map((t) => piece('span', t, 'badge')));
  const files = el('frameFiles');
  files.replaceChildren();
  for (const item of sessions)
    for (const file of item.artifacts || []) {
      const a = piece('a', file.name, 'ref');
      a.href = '/?files#' + item.key;
      a.target = '_blank';
      a.rel = 'noreferrer';
      a.append(piece('small', size(file.size) + (file.published ? ' · Archived' : ' · Temporary')));
      files.append(a);
    }
  if (!files.childElementCount)
    files.append(piece('small', 'Shared images and logs appear here until the session expires.'));
  el('name').textContent = frame.name;
  el('stage').textContent = frame.status;
  el('stage').className = frame.status;
  const ref = workspace.sha || 'main';
  el('source').href = github + '/tree/' + ref + '/frames/' + frame.id;
  el('source').textContent =
    (workspace.local ? 'Checkout · ' : workspace.fallback ? 'Saved catalog · ' : 'main · ' + ref.slice(0, 7) + ' · ') +
    'View frame ↗';
  for (const kind of ['issues', 'pulls'])
    el(kind).href =
      github + '/' + kind + '?q=' + encodeURIComponent('is:' + (kind === 'issues' ? 'issue' : 'pr') + ' ' + frame.name);
  el('mode').textContent =
    workspace.local && frame.id === 'aqara-s1-plus'
      ? 'Open the owner tab to try Kiln with a simulated panel. No real hardware is connected.'
      : 'Chat, guided checks and owner-controlled USB and serial connections.';
  const directory = el('directory');
  directory.replaceChildren();
  for (const item of sessions.filter((s) => view !== 'pending' || s.pending)) {
    const row = piece('a', '', 'session');
    row.href = '/?session#' + item.key;
    row.target = '_blank';
    row.rel = 'noreferrer';
    const started = item.created ? ' · ' + clock(item.created) : '';
    const header = piece('div', '', 'line');
    const state = item.pending ? 'Review pending' : item.joined ? 'Live' : 'Invited';
    const badge = piece('span', '', 'badge ' + (item.pending ? 'pending' : item.joined ? 'live' : ''));
    badge.append(piece('span', '', 'dot' + (item.pending ? ' pending' : item.joined ? '' : ' off')), state);
    header.append(piece('strong', item.links?.[0]?.title || item.step || 'Support session' + started), badge);
    row.append(
      header,
      piece(
        'small',
        [
          item.step,
          item.percent != null ? item.percent + '%' : '',
          ...(item.transports || []).map((t) => transports[t] || t),
          item.files ? item.files + (item.files === 1 ? ' file' : ' files') : '',
        ]
          .filter(Boolean)
          .concat('Ends after 24 h idle')
          .join(' · '),
      ),
    );
    if (item.percent != null) {
      const meter = document.createElement('progress');
      meter.max = 100;
      meter.value = item.percent;
      row.append(meter);
    }
    const foot = piece('div', '', 'foot');
    const tags = piece('div', '', 'row');
    if (item.agent) tags.append(piece('span', 'Gather AI', 'badge live'));
    for (const l of item.links || []) tags.append(piece('span', '#' + l.number, 'badge'));
    const enter = piece('span', 'Open session', 'enter');
    enter.append(icon('arrow'));
    foot.append(tags, enter);
    row.append(foot);
    directory.append(row);
  }
  const work = el('frameWork');
  work.replaceChildren();
  const refs = new Map(
    workspace.rooms
      .filter((r) => r.frame === frame.id)
      .flatMap((r) => r.links || [])
      .map((r) => [r.number, r]),
  );
  for (const ref of refs.values()) work.append(referenceLink(ref));
  const revisions = el('revisions');
  revisions.replaceChildren();
  const history = piece('a', 'Frame history ↗', 'quiet');
  history.href = github + '/commits/main/frames/' + frame.id;
  history.target = '_blank';
  history.rel = 'noreferrer';
  revisions.append(history);
  if (!workspace.local && !el('githubView').hidden) void recentCommits(frame.id, history);
  if (!refs.size) work.append(piece('small', 'Link an issue or pull request from a session to track it here.'));
  const metrics = el('metrics');
  metrics.replaceChildren();
  for (const [id, label, n] of [
    ['overview', 'Overview', null],
    ['sessions', 'Sessions', sessions.length],
    ['pending', 'Pending', sessions.filter((s) => s.pending).length],
    ['checks', 'Checks', el('checks').querySelectorAll('.checkrow').length],
    ['github', 'GitHub', refs.size],
    ['files', 'Artifacts', files.querySelectorAll('a').length],
  ]) {
    const tile = button(
      '',
      () => {
        view = view === id ? 'overview' : id;
        drawDetail();
        metrics.querySelector('[data-view="' + id + '"]').focus();
      },
      'metric',
    );
    tile.dataset.view = id;
    tile.setAttribute('aria-pressed', String(view === id));
    tile.append(piece('span', label));
    if (n !== null) tile.append(piece('strong', n));
    metrics.append(tile);
  }
  if (!directory.childElementCount)
    directory.append(
      piece(
        'div',
        view === 'pending' ? 'No requests are waiting for review.' : 'No open sessions. Create one to invite an owner.',
        'empty',
      ),
    );
}
async function recentCommits(id, history) {
  try {
    const response = await fetch('/revisions?frame=' + encodeURIComponent(id));
    if (!response.ok) return;
    const entries = await response.json();
    if (!history.isConnected) return;
    for (const entry of entries) {
      const link = piece('a', entry.title, 'ref');
      link.href = github + '/commit/' + entry.sha;
      link.rel = 'noreferrer';
      link.target = '_blank';
      link.prepend(piece('code', entry.sha.slice(0, 7) + ' '));
      history.before(link);
    }
  } catch {
    /* The frame history link is available even when GitHub is offline. */
  }
}
async function load() {
  el('refresh').disabled = true;
  let status;
  el('error').replaceChildren();
  try {
    const res = await fetch('/workspace', { cache: 'no-store' });
    status = res.status;
    if (res.status === 401) {
      show('signin');
      if (denied) el('error').textContent = 'Could not verify maintainer access. Check your GitHub role and try again.';
      return;
    }
    if (!res.ok) throw Error();
    workspace = await res.json();
    try {
      const list = await (await fetch('/checks/index.json')).json();
      recipes = Array.isArray(list) ? list : [];
    } catch {
      recipes = [];
    }
    if (!workspace.frames.some((f) => f.id === selected)) selected = workspace.frames[0].id;
    el('account').textContent = workspace.local ? 'Local workspace' : '@' + workspace.login;
    el('crumb').textContent = 'Frames';
    el('logout').hidden = workspace.local;
    el('verifyGitHub').hidden = !!workspace.local;
    el('total').textContent = workspace.frames.length;
    el('error').textContent = '';
    show('start');
    drawFrames();
    drawDetail();
  } catch {
    const reason =
      status === 429
        ? 'Too many requests. Wait a minute before retrying.'
        : status === 503
          ? 'The session directory is temporarily unavailable.'
          : status === 200
            ? 'Could not display the workspace data.'
            : status
              ? 'Workspace request failed (HTTP ' + status + ').'
              : 'Unable to connect to Gather.';
    el('error').replaceChildren(reason + ' ', button('Retry', load));
  } finally {
    el('refresh').disabled = false;
  }
}
el('verifyGitHub').onclick = async () => {
  const btn = el('verifyGitHub'),
    label = el('gitStatus');
  btn.disabled = true;
  label.textContent = 'Checking permissions…';
  try {
    const res = await fetch('/integrations', { cache: 'no-store' });
    if (!res.ok) throw Error();
    const { issues, archivePush } = await res.json();
    label.textContent =
      (issues ? 'Issue access confirmed. ' : 'Issue access unavailable. ') +
      (archivePush ? 'Private archive reports push access.' : 'Private archive push access unconfirmed.');
  } catch {
    label.textContent = 'Could not check GitHub. Refresh your sign-in and try again.';
  } finally {
    btn.disabled = false;
  }
};
el('refresh').onclick = load;
window.addEventListener('pageshow', (event) => {
  if (event.persisted) location.reload();
});
el('filter').oninput = drawFrames;
el('copy').onclick = async () => {
  try {
    await navigator.clipboard.writeText(el('openOwner').href);
    el('copy').textContent = 'Copied';
  } catch {
    el('error').textContent = 'Copy the owner link using the link menu.';
  }
};
if (/^[a-f0-9]{64}$/.test(key)) listen();
else if (key) end('Invalid invitation.');
else load();
