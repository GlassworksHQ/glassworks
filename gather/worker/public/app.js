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
endpoint.protocol = 'ws:';
let socket,
  room,
  stopped = false;
const show = (id) => {
  for (const section of document.querySelectorAll('section')) section.hidden = section.id !== id;
};
function end(message) {
  try {
    sessionStorage.removeItem('gather.room');
  } catch {}
  stopped = true;
  socket?.close();
  show(null);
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
    const res = await fetch('/rooms', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{}' });
    if (!res.ok) throw Error();
    return await res.json();
  } catch {
    el('error').textContent = 'Could not confirm this action. Check the session before trying again.';
  }
}
function render() {
  const owner = room.role === 'owner';
  if (owner && !room.joined) {
    show('invitation');
    return;
  }
  show('room');
  el('status').textContent =
    (room.joined ? 'Connected as ' + room.role : 'Waiting for the owner') +
    ' · Expires ' +
    new Date(room.expires).toLocaleTimeString();
  el('invite').hidden = owner || room.joined;
  if (!owner) el('openOwner').href = '/#' + room.invite;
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
    : 'Kiln disconnected';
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
    room = update;
    el('error').textContent = '';
    render();
  };
  socket.onclose = (e) => {
    if (stopped) return;
    if (e.code === 4000 || !room || Date.now() >= room.expires) {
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
  const res = await create();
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
if (/^[a-f0-9]{64}$/.test(key)) listen();
else if (key) end('Invalid invitation.');
else show('start');
