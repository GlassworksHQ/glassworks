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
  el('account').textContent = room.local ? 'Local demo' : '@' + room.login;
  el('roomName').textContent = room.frame.name;
  el('home').hidden = owner;
  if (owner && !room.joined) {
    el('welcome').textContent = room.frame.name + ' · Join ' + room.login;
    show('invitation');
    return;
  }
  show('room');
  el('status').textContent =
    (room.joined ? 'Connected as ' + room.role : 'Waiting for the owner') +
    ' · Expires ' +
    new Date(room.expires).toLocaleTimeString();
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
  el('step').textContent = step
    ? ['Kiln', step.step, step.state, step.percent != null ? step.percent + '%' : ''].filter(Boolean).join(' · ')
    : room.device
      ? room.device.connected.join(' · ') || 'Waiting for device'
      : room.local && room.frame.id === 'aqara-s1-plus'
        ? 'Kiln disconnected'
        : 'Live chat · No device access';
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
  approved: 'Owner approved the diagnostic',
};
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
        'The linked AI thread will see prior and future Everyone messages, requests, results, linked work, shared terminal output and files. It can reply and propose commands. Private text stays out. Disconnecting cannot recall what has already been shared.',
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
  for (const option of el('kind').options) option.disabled = option.value !== 'physical' && !room.uploads;
  if (el('kind').selectedOptions[0].disabled) el('kind').value = 'physical';
  el('fileCount').parentElement.hidden = !room.uploads;
  for (const option of el('kind').options) option.hidden = option.disabled;
  el('notes').hidden = owner;
  el('dm').textContent = owner ? 'Maintainer only' : 'Owner only';
  el('requestCount').textContent = room.pending ? '1' : '';
  el('fileCount').textContent = room.files.length || '';
  for (const item of document.querySelectorAll('[data-tab]'))
    item.setAttribute('aria-pressed', String(item.dataset.tab === tab));
  el('subject').textContent = rooms[tab];
  const who = owner ? 'the maintainer' : 'the owner';
  el('audience').textContent = {
    all:
      'You and ' + who + (room.agent?.stage === 'connected' ? ' · Shared with Gather AI' : ' · Gather AI is offline.'),
    direct: 'Text only between you and ' + who + '. Never sent to AI.',
    notes: 'Only you can read these notes. Hidden from the owner and AI.',
    requests: 'Review requests here or in Everyone. Kiln diagnostics require approval in Kiln.',
    files: 'Shared with the maintainer and any approved AI participant. Files expire with this session.',
    device: 'Selecting a device does not approve a command.',
    terminal: 'Live redacted output is opt-in and separate from the room transcript.',
    github: 'GlassworksHQ / glassworks · Shared with the room',
    activity: 'Connection changes and decisions. Private messages are excluded.',
  }[tab];
  el('ask').hidden = owner || !shared || room.progress?.support === false;
  el('ask').disabled = room.pending;
  if (el('ask').hidden || room.pending) el('composeRequest').hidden = true;
  el('actions').hidden = owner || !shared || !room.progress?.support;
  el('chat').hidden = !chat;
  el('message').placeholder =
    tab === 'all' ? 'Message everyone' : tab === 'notes' ? 'Write an internal note' : 'Message ' + who + ' privately';
  el('send').textContent = tab === 'notes' ? 'Save note' : tab === 'direct' ? 'Send privately' : 'Send';
  const feed = el('feed');
  const follow = scroll || feed.scrollHeight - feed.scrollTop - feed.clientHeight < 45;
  const rows = [];
  const decisions = new Map(room.events.filter((e) => e.requestId).map((e) => [e.requestId, e]));
  for (const e of room.events) {
    if (e.type === 'chat' ? (e.channel || 'all') !== tab : !shared && tab !== 'activity') continue;
    if (tab === 'requests' && !['request', 'result', 'shared', 'approved'].includes(e.type)) continue;
    if (shared && e.type === 'request' && decisions.has(e.id)) continue;
    if (
      shared &&
      e.type === 'request' &&
      e.id &&
      (e.id === room.request?.id || e.id === room.diagnostic?.id || e.id === room.device?.proposal?.id)
    )
      continue;
    if (tab === 'all' && e.type === 'progress') continue;
    const li = piece('li', '', e.type);
    const speaker =
      e.type === 'chat'
        ? e.role === room.role
          ? 'You'
          : e.role === 'agent'
            ? 'Gather AI'
            : e.role === 'maintainer'
              ? room.login
              : 'Owner'
        : e.status || (e.type === 'progress' ? 'Kiln' : e.type === 'request' ? 'Request' : 'Gather');
    if (e.type === 'chat' && e.role === room.role) li.classList.add('own');
    li.append(
      piece('b', speaker + ' · ' + new Date(e.at).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })),
      labels[e.type] ||
        e.text ||
        [e.title, e.reason, e.output, e.step, e.state, e.percent != null ? e.percent + '%' : '']
          .filter(Boolean)
          .join(' · '),
    );
    if (tab === 'all' && e.type === 'shared' && room.files.some((f) => f.id === e.requestId))
      li.append(button('View files', () => selectTab('files'), 'quiet'));
    rows.push(li);
  }
  if (shared && room.device?.proposal && !(owner && hardware && room.device.attached)) {
    const p = room.device.proposal;
    const li = piece('li', '', 'request');
    li.append(
      piece('b', p.title + ' · ' + p.transport),
      piece('p', p.explanation),
      button(owner ? 'Review command' : 'View command', () => selectTab('device')),
    );
    rows.push(li);
  }
  if (tab === 'files') for (const file of room.files) rows.push(fileCard(file));
  if (!rows.length && (!room.pending || !shared))
    rows.push(
      piece(
        'li',
        chat ? 'No messages here yet.' : tab === 'files' ? 'No files shared yet.' : 'No activity yet.',
        'empty',
      ),
    );
  feed.replaceChildren(...rows);
  if (follow) feed.scrollTop = feed.scrollHeight;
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
}
function reviewCard(r) {
  const box = el('review');
  box.append(
    piece(
      'small',
      (room.diagnostic ? 'KILN · ' : '') + 'REQUEST FROM ' + (r.requestedBy === 'agent' ? 'Gather AI' : room.login),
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
    box.append(
      piece('small', 'Waiting for the owner'),
      button('Cancel request', () => resolve('cancel'), 'quiet'),
    );
    return;
  }
  const controls = piece('div', '', 'line');
  if (r.check !== 'archive') box.append(piece('small', 'Shared with the maintainer and any approved AI participant.'));
  if (r.check === 'archive') {
    controls.append(button('Allow private archiving', () => resolve('archive'), 'primary'));
  } else if (r.check === 'physical') {
    const reply = piece('input', '');
    reply.placeholder = 'Optional reply';
    reply.maxLength = 500;
    reply.setAttribute('aria-label', 'Reply to request');
    box.append(reply);
    controls.append(button('Done', () => resolve('answer', reply.value), 'primary'));
  } else filePicker(box, controls, r);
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
  const li = piece('li', '', 'file');
  li.append(
    piece('strong', file.name),
    piece('p', size(file.size) + ' · ' + (file.archive ? 'Private archiving permitted' : 'Session use only')),
  );
  li.append(piece('small', 'Shared ' + new Date(file.at).toISOString()));
  if (file.name === 'boot.img' && !file.archive && room.role === 'maintainer') {
    const ask = button('Ask to archive', () => {
      if (send({ op: 'archive', id: file.id })) selectTab('all');
    });
    ask.disabled = room.pending || room.progress?.support === false;
    li.append(ask);
  }
  li.append(
    button('Download', async () => {
      try {
        const response = await fetch('/artifacts/' + file.id, { headers: { Authorization: 'Bearer ' + key } });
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
  li.append(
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
    if (!send({ op: 'device', action, body, ack })) finish(false);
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
  return fetch('/transfer/' + path, {
    method: 'PUT',
    headers: { Authorization: 'Bearer ' + key, 'X-SHA256': sha },
    body: bytes,
  });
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
      diagnosticsOnly: room.local !== true,
      send: deviceRPC,
      download: (id) => fetch('/artifacts/' + id, { headers: { Authorization: 'Bearer ' + key } }),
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
function terminalPacket(packet) {
  const output = el('consoleText');
  const follow = output.scrollHeight - output.scrollTop - output.clientHeight < 40;
  output.textContent = ((packet.reset ? '' : output.textContent) + packet.text).slice(-1048576);
  el('terminalStatus').textContent = packet.live ? 'Sharing filtered output' : 'Terminal stopped';
  if (follow) output.scrollTop = output.scrollHeight;
}
function renderDevice() {
  const owner = room.role === 'owner',
    d = room.device,
    p = d?.proposal;
  el('devicePanel').hidden = tab !== 'device';
  el('terminalTab').hidden = owner;
  el('terminal').hidden = tab !== 'terminal' || owner;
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
  el('deviceState').textContent = room.progress
    ? 'Stop sharing in Kiln before using standalone controls.'
    : !d
      ? 'Device controls are off. The owner can enable them here.'
      : owner && !d.attached
        ? 'Connected in another tab.'
        : d.connected.length
          ? 'Connected · ' + d.connected.join(' / ')
          : 'Waiting for a transport';
  if (hardware && d?.attached) hardware.receive(p || undefined);
  else if (hardware) closeDevice();
  el('propose').hidden = owner || !d || !!p;
  el('proposeButton').disabled = room.pending;
  el('pilotNotice').hidden = room.local === true;
  el('staging').hidden = room.local !== true;
  el('impact').disabled = room.local !== true;
  if (room.local !== true) el('impact').value = 'read-only';
  el('stageUpload').disabled = room.local !== true || !room.uploads;
  const staged = room.files.filter((f) => f.staged);
  el('staged').replaceChildren(
    ...staged.map((f) => {
      const block = piece('div', '', 'staged');
      block.append(
        piece('small', 'Staged · ' + size(f.size)),
        button('Use in command', () => {
          const adb = el('transport').value === 'adb';
          el('commands').value = adb
            ? 'push-blob ' + f.id + ' /path/to/file'
            : (el('impact').value === 'write' ? 'flash-blob PARTITION ' : 'stage-blob ') + f.id;
          el('commands').focus();
        }),
      );
      return block;
    }),
  );
  const status = el('commandStatus');
  status.replaceChildren();
  if (p && !owner) {
    status.append(
      piece('h3', p.title),
      piece('p', p.explanation),
      piece('pre', p.commands.join('\n')),
      piece('small', p.status === 'pending' ? 'Waiting for owner' : p.progress?.detail || 'Running'),
    );
    if (p.status === 'pending')
      status.append(button('Cancel request', () => deviceRPC('cancel', { id: p.id }).catch(deviceFailure), 'quiet'));
  }
  const result = room.events.findLast((e) => e.type === 'result');
  el('lastOutput').replaceChildren();
  if (result) el('lastOutput').append(piece('h4', result.status), piece('pre', result.output || result.title));
}
function deviceFailure() {
  el('feedback').textContent =
    'Request refused or not confirmed. Review the device, command syntax, impact and backup before retrying.';
}
el('attach').onclick = attachDevice;
el('release').onclick = async () => {
  try {
    await deviceRPC('release');
    closeDevice();
  } catch {
    deviceFailure();
  }
};
el('stageUpload').onclick = async () => {
  const file = el('stageFile').files[0];
  if (!file || file.size === 0 || file.size > 67108864) {
    el('feedback').textContent = 'Choose a nonempty file up to 64 MiB.';
    return;
  }
  try {
    const res = await uploadBinary('stage', file, await digest(file));
    if (!res.ok) throw Error();
    el('stageFile').value = '';
    el('feedback').textContent = 'Staged for this room. No device changes made.';
  } catch {
    deviceFailure();
  }
};
el('saveTerm').onclick = () => {
  const url = URL.createObjectURL(new Blob([el('consoleText').textContent], { type: 'text/plain' }));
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
        .map((c) => (c === 'Ctrl+C' ? '\x03' : c)),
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
  const a = piece('a', (ref.kind === 'pull' ? 'PR ' : 'Issue ') + '#' + ref.number + ' · ' + ref.title, 'ref');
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
    if (e.code === 4000 || !room || Date.now() >= room.expires || ++failures > 3) {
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
  el('overview').hidden = view === 'overview';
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
    const time = new Date(item.expires - 3600000).toLocaleTimeString();
    const header = piece('div', '', 'line');
    header.append(
      piece('strong', item.links?.[0]?.title || item.step || 'Support session · ' + time),
      piece(
        'span',
        item.pending ? 'Review pending' : item.joined ? 'Joined' : 'Invited',
        'badge ' + (item.joined ? 'open' : ''),
      ),
    );
    row.append(
      header,
      piece(
        'small',
        [
          item.step,
          item.percent != null ? item.percent + '%' : '',
          ...(item.transports || []),
          item.agent ? 'AI connected' : '',
          item.files ? item.files + ' files' : '',
          ...(item.links || []).map((l) => '#' + l.number),
        ]
          .filter(Boolean)
          .join(' · ') || 'Expires ' + new Date(item.expires).toLocaleTimeString(),
      ),
    );
    if (item.percent != null) {
      const meter = document.createElement('progress');
      meter.max = 100;
      meter.value = item.percent;
      row.append(meter);
    }
    row.append(piece('span', 'Open session →', 'enter'));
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
  if (!workspace.local && !workspace.fallback && !el('githubView').hidden) void recentCommits(frame.id, history);
  if (!refs.size) work.append(piece('small', 'Link an issue or pull request from a session to track it here.'));
  const metrics = el('metrics');
  metrics.replaceChildren();
  for (const [id, label, n] of [
    ['sessions', 'Sessions', sessions.length],
    ['pending', 'Pending', sessions.filter((s) => s.pending).length],
    ['checks', 'Checks', el('checks').querySelectorAll('.checkrow').length],
    ['github', 'GitHub links', refs.size],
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
    tile.append(piece('strong', n), piece('small', label));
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
