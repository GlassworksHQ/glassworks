const denied = location.search === '?access=denied';
const el = (id) => document.getElementById(id);
// Only the current tab may resume a participant. Never include credentials in the request URL.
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
    : room.local && room.frame.id === 'aqara-s1-plus'
      ? 'Kiln disconnected'
      : 'Live chat · No device access';
  renderThread();
}
let tab = 'all',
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
        'The linked AI thread will see prior and future Everyone messages, requests, results and shared files. It can reply and ask for checks. Private text stays out. Disconnecting cannot recall what has already been shared.',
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
    if (shared && e.type === 'request' && e.id && (e.id === room.request?.id || e.id === room.diagnostic?.id)) continue;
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
function listen() {
  socket = new WebSocket(endpoint, ['gather', key]);
  socket.onmessage = (e) => {
    const update = JSON.parse(e.data);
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
      const count = workspace.rooms.filter((r) => r.frame === frame.id).length;
      if (count) button.append(piece('span', count, 'count'));
      button.onclick = () => {
        selected = frame.id;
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
    info.append(
      link,
      piece(
        'small',
        (check.frame ? 'Frame' : 'General') + ' · ' + check.usb + (check.issue ? ' · #' + check.issue : ''),
      ),
    );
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
function drawDetail() {
  const frame = workspace.frames.find((f) => f.id === selected);
  checkLinks(frame);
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
      : 'Chat and guided requests. No live device access for this frame yet.';
  const directory = el('directory');
  directory.replaceChildren();
  for (const item of workspace.rooms.filter((r) => r.frame === frame.id)) {
    const row = piece('a', '', 'session');
    row.href = '/?session#' + item.key;
    row.target = '_blank';
    row.rel = 'noreferrer';
    const time = new Date(item.expires - 3600000).toLocaleTimeString();
    row.append(piece('strong', 'Session · ' + time), piece('span', 'Open ↗'));
    directory.append(row);
  }
  if (!directory.childElementCount)
    directory.append(piece('div', 'No open sessions. Create one to invite an owner.', 'empty'));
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
    el('account').textContent = workspace.local ? 'Local demo · Chat and simulator' : '@' + workspace.login;
    el('logout').hidden = workspace.local;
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
