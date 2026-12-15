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
  const feed = el('feed');
  const follow = feed.scrollHeight - feed.scrollTop - feed.clientHeight < 45;
  feed.replaceChildren();
  for (const e of room.events) {
    const li = document.createElement('li'),
      label = document.createElement('b');
    const messages = {
      joined: 'Owner joined',
      paused: 'Kiln progress stopped',
      approved: 'Owner approved the diagnostic',
    };
    li.className = e.type;
    label.textContent =
      (e.type === 'chat'
        ? e.role === room.role
          ? 'You'
          : e.role === 'maintainer'
            ? 'Maintainer'
            : 'Owner'
        : e.status || (e.type === 'progress' ? 'Kiln' : e.type === 'request' ? 'Request' : 'Gather')) +
      ' · ' +
      new Date(e.at).toLocaleTimeString();
    li.append(
      label,
      messages[e.type] ||
        e.text ||
        [e.title, e.output, e.step, e.state, e.percent != null ? e.percent + '%' : ''].filter(Boolean).join(' · '),
    );
    feed.append(li);
  }
  if (follow) feed.scrollTop = feed.scrollHeight;
}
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
  if (text.trim() && send({ op: 'chat', text }) && el('message').value === text) el('message').value = '';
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
function drawDetail() {
  const frame = workspace.frames.find((f) => f.id === selected);
  el('name').textContent = frame.name;
  el('stage').textContent = frame.status;
  el('stage').className = frame.status;
  const ref = workspace.sha || 'main';
  el('source').href = github + '/tree/' + ref + '/frames/' + frame.id;
  el('source').textContent = (workspace.local ? 'Checkout · ' : 'main · ' + ref.slice(0, 7) + ' · ') + 'View frame ↗';
  for (const kind of ['issues', 'pulls'])
    el(kind).href =
      github + '/' + kind + '?q=' + encodeURIComponent('is:' + (kind === 'issues' ? 'issue' : 'pr') + ' ' + frame.name);
  el('mode').textContent =
    workspace.local && frame.id === 'aqara-s1-plus'
      ? 'Open the owner tab to try Kiln with a simulated panel. No real hardware or AI is connected.'
      : 'Chat only. No Kiln connection, hardware or AI for this frame yet.';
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
  try {
    const res = await fetch('/workspace', { cache: 'no-store' });
    if (res.status === 401) {
      show('signin');
      if (denied) el('error').textContent = 'Could not verify maintainer access. Check your GitHub role and try again.';
      return;
    }
    if (!res.ok) throw Error();
    workspace = await res.json();
    if (!workspace.frames.some((f) => f.id === selected)) selected = workspace.frames[0].id;
    el('account').textContent = workspace.local ? 'Local demo · Chat and simulator' : '@' + workspace.login;
    el('logout').hidden = workspace.local;
    el('total').textContent = workspace.frames.length;
    el('error').textContent = '';
    show('start');
    drawFrames();
    drawDetail();
  } catch {
    el('error').textContent = 'Could not load the workspace. Reload to retry.';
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
