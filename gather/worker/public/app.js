import { evidence } from './workspace.mjs';
import { themeControl, stage } from './uplight.mjs';
import { formatted } from './text.mjs';
import { qrImage } from './qr.mjs';
import { asks, steps } from './steps.mjs';
import { markdown } from './report.mjs';
import * as seats from './seats.mjs';
import { agentName, agentOf } from './names.mjs';
import { download, upload } from './transfers.mjs';
import { request } from './request.mjs';
import { redact } from './bench/policy.mjs';

const denied = location.search === '?access=denied';
const el = (id) => document.getElementById(id);
const chosenTheme = themeControl(el('theme'));
const isKey = (text) => /^[a-f0-9]{64}$/.test(text ?? '');
// Sessions, Inbox and Agent access are tabs of this one page, so a room stays connected behind the other two.
const placeOf = (path) => ({ '/inbox': 'inbox', '/access': 'access' })[path] ?? 'sessions';
let page = placeOf(location.pathname),
  installs = page === 'inbox' && location.hash === '#installs',
  // The code in a link from a coding agent. It is only ever shown for the maintainer to compare and approve.
  asking = '',
  deadline = 0,
  // Whose request it is. Empty until somebody is signed in, so it lasts through the sign-in on the way to it and no other.
  askedBy = '';
// A reload shows the same request again, in this tab only and for the five minutes it can last. Never in the address.
function askedFor() {
  try {
    const [id, until, by] = JSON.parse(sessionStorage.getItem('gather.approval'));
    if (isKey(id) && until > Date.now()) return [id, until, by];
    sessionStorage.removeItem('gather.approval');
  } catch {
    /* Nothing is waiting. */
  }
  return ['', 0, ''];
}
function keepRequest(...request) {
  [asking, deadline, askedBy] = request;
  try {
    sessionStorage.setItem('gather.approval', JSON.stringify(request));
  } catch {
    /* Then it lasts until the page is reloaded. */
  }
}
// A sign-in is there while the request waits, so it belongs to that sign-in, also before the server has said whose it is.
function holdRequest() {
  if (asking && !askedBy) keepRequest(asking, deadline, '?');
}
function ask(id) {
  const kept = askedFor();
  keepRequest(...(id === kept[0] ? kept : [id, Date.now() + 5 * 60_000, '']));
}
// Only the current tab may resume a participant. Never include credentials in the request URL.
const fileView = location.search === '?files';
let pendingFrame = location.search === '?frame' ? location.hash.slice(1) : '';
let key = pendingFrame || page !== 'sessions' ? '' : location.hash.slice(1);
const invited = !!key && !location.search;
try {
  const front = location.pathname === '/' && !location.hash && !location.search;
  if (front) {
    // Signing in always comes back to the front page. Go on in the tab it was asked for.
    const [path, view] = (sessionStorage.getItem('gather.tab') || '').split('#');
    sessionStorage.removeItem('gather.tab');
    page = placeOf(path);
    installs = page === 'inbox' && view === 'installs';
  }
  if (!key && !location.search && page === 'sessions') {
    pendingFrame ||= sessionStorage.getItem('gather.frame') || '';
    sessionStorage.removeItem('gather.frame');
  }
  // Signing in again returns a maintainer to the room they were in.
  const back = location.pathname === '/' && !location.search && sessionStorage.getItem('gather.return');
  sessionStorage.removeItem('gather.return');
  if (!pendingFrame && !key && (back || location.search === '?session') && !window.opener)
    key = sessionStorage.getItem('gather.room') || '';
  if (isKey(key)) sessionStorage.setItem('gather.room', key);
} catch {
  /* A reload with storage disabled needs a new link. */
}
if (page === 'access') {
  const link = location.hash.slice(1);
  if (isKey(link)) ask(link);
  else [asking, deadline, askedBy] = askedFor();
}
let over = false;
// A reload opens the same tab and the same room. No secret and no code ever stays in the address.
const address = () =>
  (page === 'sessions' ? '/' : '/' + page) + (key && !over ? '?session' : '') + (installs ? '#installs' : '');
history.replaceState(null, '', address());
const endpoint = new URL('/events', location.origin);
endpoint.protocol = location.protocol === 'https:' ? 'wss:' : 'ws:';
let socket,
  room,
  stopped = false;
// What the Sessions tab shows, whether the server told us that this is a maintainer, and whether that has ended since.
let base = null,
  staff = false,
  out = false;
const show = (id) => {
  base = id;
  paint();
};
const shownTab = () => (staff || out ? page : 'sessions');
function paint() {
  const at = shownTab();
  const open = at === 'sessions' ? base : staff ? at : 'signin';
  el('places').hidden = !staff;
  for (const a of el('places').children) {
    if (placeOf(a.pathname) === at) a.setAttribute('aria-current', 'page');
    else a.removeAttribute('aria-current');
  }
  el('crumb').hidden = at !== 'sessions';
  el('notices').hidden = staff && at !== 'sessions';
  el('theme').hidden = open === 'room';
  if (open === 'room') document.documentElement.dataset.theme = 'dark';
  else chosenTheme();
  for (const section of document.querySelectorAll('main > section')) section.hidden = section.id !== open;
}
let renew;
function end(message, keepSeat = false) {
  if (key && !keepSeat) seats.drop(key);
  closeSheet();
  closeDevice();
  freeThumbs([]);
  log.clear();
  unread(0);
  el('consoleText').textContent = '';
  Object.assign(term, { text: '', queued: '', live: false, seen: false, follow: true });
  releasePreview();
  drawn = undefined;
  ordered = [];
  complete = older = false;
  el('review').replaceChildren();
  clearTimeout(renew);
  clearTimeout(retry);
  try {
    sessionStorage.removeItem('gather.room');
  } catch {}
  stopped = over = true;
  socket?.close();
  history.replaceState(null, '', address());
  show(null);
  el('home').hidden = false;
  el('error').textContent = message;
  el('feed').replaceChildren();
  el('openOwner').removeAttribute('href');
  el('kiln').removeAttribute('href');
  // Without a room it's the sign-in that decides about the tab they came for.
  if (!staff && !out && page !== 'sessions') void load();
}
function send(event) {
  if (socket?.readyState !== WebSocket.OPEN) {
    el('error').textContent = 'Reconnect before sending.';
    return false;
  }
  socket.send(JSON.stringify(event));
  return true;
}
async function create(body = { frame: selected }) {
  el('error').textContent = '';
  try {
    const res = await asMaintainer('/rooms', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    });
    if (!res.ok) throw Error();
    return await res.json();
  } catch {
    el('error').textContent = 'Could not confirm this action. Check the session before trying again.';
  }
}
// A title comes first, then the name somebody typed for the device. Both stay when the session moves to a frame.
const called = (r) => r.title || r.typed || r.frame.name;
const ending = (r) =>
  'Ends ' + new Date(r.expires).toLocaleDateString(undefined, { month: 'short', day: 'numeric' }) + ' unless somebody uses it';
function render() {
  const owner = room.role === 'owner';
  if (room.role === 'maintainer') member();
  else if (staff || page !== 'sessions') {
    closeTabs();
    [page, installs] = ['sessions', false];
    history.replaceState(null, '', address());
  }
  const watching = room.role === 'observer';
  el('account').textContent = owner
    ? room.you || 'Panel owner'
    : watching
      ? 'Observer'
      : room.local
        ? 'Local demo'
        : '@' + (room.you || room.login);
  el('roomName').textContent = called(room);
  el('rename').hidden = el('move').hidden = room.role !== 'maintainer';
  const crumb = called(room) !== room.frame.name ? room.frame.name : staff ? '' : 'Session';
  el('crumb').textContent = owner ? 'Live support' : crumb;
  el('home').hidden = true;
  el('back').hidden = room.role !== 'maintainer';
  if (!room.joined && room.role !== 'maintainer') {
    drawInvitation();
    return;
  }
  show('room');
  el('status').replaceChildren(
    piece('span', '', 'dot' + (room.joined ? '' : ' pending')),
    (room.joined ? 'Live' : 'Waiting for the owner') + ' · ' + ending(room),
  );
  el('end').hidden = el('report').hidden = watching;
  el('bell').hidden = !('Notification' in window);
  el('report').hidden ||= !room.joined;
  el('invite').hidden = owner || room.joined;
  if (!owner && room.invite) el('openOwner').href = '/#' + room.invite;
  else el('openOwner').removeAttribute('href');
  el('connected').hidden = !room.joined;
  freeThumbs(room.files ?? []);
  if (!room.joined) return;
  el('kiln').hidden = !owner || !room.kiln;
  el('kiln').textContent = room.local ? 'Open Kiln demo ↗' : 'Open Kiln ↗';
  if (owner && room.kiln) el('kiln').href = room.kiln;
  else el('kiln').removeAttribute('href');
  el('actions').hidden = owner || !room.progress?.support;
  for (const button of el('actions').querySelectorAll('button'))
    button.disabled = room.pending || (button.id === 'startup' && (!room.progress?.adb || room.progress.busy));
  const step =
    room.progress || (room.kilnSharing && !room.kilnSharing.sharing ? { ...room.kilnSharing, away: true } : null);
  const connected = room.device?.connected || [];
  el('step').className = (step && !step.away) || connected.length ? 'on' : '';
  el('step').replaceChildren(
    icon(step ? 'box' : 'plug'),
    step
      ? [
          'Kiln',
          step.at && step.total && !step.away ? step.at + ' of ' + step.total : '',
          step.step,
          step.away ? 'last seen ' + clock(step.at) : step.state,
          step.percent != null ? step.percent + '%' : '',
        ]
          .filter(Boolean)
          .join(' · ')
      : room.device
        ? connected.length
          ? connected.map((t) => transports[t] || t).join(' · ') + (place() ? ' · ' + place() : ' connected')
          : 'No device connected'
        : room.local && room.frame.id === 'aqara-s1-plus'
          ? 'Kiln disconnected'
          : 'Device controls off',
  );
  renderRoster();
  renderThread();
}
let tab = fileView ? 'files' : 'all',
  // Private starts off each time the page opens, and only the switch in the message box turns it on.
  aside = false,
  drafts = {},
  reviewId,
  transfer;
const rooms = {
  all: 'Chat',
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
Object.assign(labels, {
  observerJoined: 'joined as an observer',
  observersLeft: 'Observers can no longer see this session',
  phoneJoined: 'The owner added their phone',
  reinvite: 'created a new owner link',
  rejoined: 'The owner joined from another browser',
});
// Where the board is, as the owner's browser can tell from USB and the console.
const places = {
  uboot: 'at the U-Boot prompt',
  autoboot: 'about to start, waiting for a key',
  linux: 'running Linux',
  android: 'running Android',
  recovery: 'in recovery',
  fastboot: 'in Fastboot',
  loader: 'in Loader mode',
  maskrom: 'in MaskROM mode',
  fel: 'in FEL mode',
};
const place = () => places[room.device?.connected.length ? room.device.board?.state : ''] || '';
// The owner sees the fix in their own panel. This tells everyone else what is going on.
const troubles = {
  unsupported: 'Their browser can’t reach USB or serial devices. They need desktop Chrome or Edge.',
  picker: 'They didn’t pick a device, or it wasn’t in the list.',
  claimed: 'Another program is using the device, such as Kiln, adb or another tab.',
  driver: 'Windows is blocking the device. It needs the WinUSB driver.',
  udev: 'Linux isn’t letting the browser use the device. It needs a udev rule.',
  busy: 'The serial port is busy in another program.',
  denied: 'The device refused the connection.',
  failed: 'The connection failed.',
  'visible-adb': 'The device is there, but it’s in Android (ADB).',
  'visible-fastboot': 'The device is there, but it’s in Fastboot.',
  'visible-loader': 'The device is there, but it’s in Loader mode.',
  'visible-maskrom': 'The device is there, but it’s in MaskROM mode.',
  'visible-fel': 'The device is there, but it’s in FEL mode.',
};
const systems = { win: ' (Windows)', linux: ' (Linux)' };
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
function avatar(role, name, bot) {
  if (bot) {
    const span = piece('span', '', 'avatar bot');
    span.append(icon('bot'));
    return span;
  }
  if (role === 'agent') {
    const span = piece('span', '', 'avatar ai');
    const img = document.createElement('img');
    img.src = '/mark.svg';
    img.alt = '';
    span.append(img);
    return span;
  }
  const from = name || (role === 'maintainer' ? (room.local ? 'M' : room.login) : roleTag[role]) || '?';
  return piece('span', Array.from(from)[0].toUpperCase(), 'avatar ' + role);
}
const mine = (e) => e.role === room.role && (e.by || '') === (room.you || '');
// A maintainer's coding agent has the maintainer's access, but is never shown as the person.
const workerName = (login) => (room.role === 'maintainer' && login === room.you ? 'Your agent' : agentName(login));
const speakerName = (e) =>
  e.role === 'agent'
    ? 'Gather AI'
    : agentOf(e)
      ? workerName(agentOf(e))
    : mine(e)
      ? 'You'
      : e.by || (e.role === 'maintainer' ? room.login : roleTag[e.role] || 'Guest');
const roleTag = { maintainer: 'Maintainer', owner: 'Owner', agent: 'AI assistant', observer: 'Observer' };
function renderRoster() {
  const rows = [];
  for (const p of room.people || []) {
    const self = p.role === room.role && (p.name || '') === (room.you || '');
    const bot = agentOf({ ...p, by: p.name });
    const name = bot ? workerName(bot) : p.name || roleTag[p.role];
    const sub = bot ? 'Agent' : p.role === 'owner' ? 'Panel owner' : roleTag[p.role];
    rows.push([p.role, self ? 'You' : name, sub, p.online, name, bot]);
  }
  const order = ['maintainer', 'owner', 'observer'];
  // People first, then the agents that work for them.
  rows.sort((a, b) => order.indexOf(a[0]) - order.indexOf(b[0]) || !!a[5] - !!b[5]);
  const a = room.agent;
  if (a)
    rows.push([
      'agent',
      'Gather AI',
      a.offline
        ? 'Reconnecting'
        : a.stage === 'connected'
          ? 'AI assistant'
          : a.stage === 'review'
            ? 'Confirming thread'
            : 'Awaiting approval',
      a.stage === 'connected' && !a.offline,
    ]);
  el('roster').replaceChildren(
    ...rows.map(([role, name, sub, on, full, bot]) => {
      const row = piece('div', '', 'person');
      const text = piece('div', '');
      text.append(piece('b', name), piece('small', on || role === 'agent' ? sub : sub + ' · Away'));
      row.append(avatar(role, full, bot), text, piece('span', '', 'dot' + (on ? '' : ' off')));
      return row;
    }),
  );
  const actions = el('peopleActions');
  actions.replaceChildren();
  if (room.role === 'owner') actions.append(iconButton('phone', 'Add your phone', addPhone));
  if (room.role === 'maintainer') actions.append(iconButton('link', 'New owner link', replaceOwner));
  if (room.observe) actions.append(iconButton('eye', 'Observers', manageObservers));
  else if (room.role === 'maintainer') actions.append(iconButton('eye', 'Add observers', askObservers));
}
function iconButton(glyph, label, handler) {
  const b = button('', handler, 'quiet');
  b.append(icon(glyph), piece('span', label));
  return b;
}
function button(label, handler, style = 'secondary') {
  const element = piece('button', label, style);
  element.type = 'button';
  element.onclick = handler;
  return element;
}
// Where the message box sends to. `direct` is for the owner and the maintainers, never for an agent.
const channel = () => (tab === 'all' && aside ? 'direct' : tab);
function sayTo(privately) {
  if (privately === aside) return;
  const text = el('message').value;
  drafts[channel()] = text;
  aside = privately;
  // Each side keeps its own draft. Something half written for everyone may still turn private, never the reverse.
  if (aside && text && !drafts.direct) [drafts.direct, drafts.all] = [text, ''];
  el('message').value = drafts[channel()] || '';
  fit();
  renderThread();
  el('message').focus();
}
// Something somebody typed and didn't send, on whichever side or tab they left it.
const unsent = () =>
  !!el('message').value ||
  Object.entries(drafts).some(([to, text]) => text && to !== channel()) ||
  !el('composeRequest').hidden ||
  el('sheet').open ||
  !!loaded.inbox?.unsent();
el('sayAll').onclick = () => sayTo(false);
el('sayPrivately').onclick = () => sayTo(true);
function selectTab(next) {
  drafts[channel()] = el('message').value;
  tab = next;
  el('message').value = drafts[channel()] || '';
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
  // Nothing to decide: phones leave this out to save space.
  card.toggleAttribute('data-idle', !a || a.stage === 'connected');
  const detach = () => send({ op: 'detach' });
  if (!a) {
    if (room.role !== 'maintainer') {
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
    if (a.offline)
      card.append(piece('p', 'The AI’s connection dropped. It rejoins by itself when its thread is running again.'));
    else card.append(piece('strong', 'Gather AI connected'));
    if (room.role !== 'observer') card.append(button('Disconnect AI', detach, 'quiet'));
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
        'The linked AI thread will see prior and future Everyone messages, requests, results, linked work, shared terminal output and files. It can reply, stage files and propose commands, including writes. You control approval. Private messages stay out. Disconnecting cannot recall what has already been shared.',
      ),
      button('Allow AI', () => send({ op: 'acceptAgent', code: a.code })),
      button('Decline', detach, 'quiet'),
    );
  } else card.append(piece('p', 'Waiting for the owner to allow AI access.'), button('Cancel', detach, 'quiet'));
}

// Who can read what is about to be sent. An agent that comes or goes changes it at once.
function renderReaders() {
  const ai = room.agent?.stage === 'connected' || room.people?.some((p) => agentOf({ ...p, by: p.name }));
  const everyone = 'Everyone here' + (ai ? ', AI too' : '');
  const readers =
    channel() === 'direct'
      ? 'Only ' + (room.role === 'owner' ? 'you' : 'the owner') + ' and the maintainers. No AI.'
      : everyone;
  if (el('readers').textContent !== readers) el('readers').textContent = readers;
  // A request is never private, whatever the message box is set to.
  if (el('askReaders').textContent !== everyone) el('askReaders').textContent = everyone;
}
function renderThread(scroll = false) {
  const owner = room.role === 'owner';
  const watching = room.role === 'observer';
  const chat = ['all', 'notes'].includes(tab) && (!watching || room.observers?.chat);
  const shared = tab === 'all' || tab === 'requests';
  renderAgent();
  renderDevice();
  renderLinks();
  el('thinking').hidden = tab !== 'all' || !room.agent?.thinking;
  const deviceAsk = !room.device && !room.progress;
  for (const option of el('kind').options)
    option.disabled = option.value === 'device' ? !deviceAsk : option.value !== 'physical' && !room.uploads;
  if (el('kind').selectedOptions[0].disabled) el('kind').value = 'physical';
  el('fileCount').parentElement.hidden = !room.uploads || watching;
  el('attachFile').hidden = !room.uploads || channel() !== 'all' || watching;
  for (const option of el('kind').options) option.hidden = option.disabled;
  el('notes').hidden = room.role !== 'maintainer';
  el('requestCount').textContent = room.pending || room.request || room.device?.proposal ? '1' : '';
  el('fileCount').textContent = room.files.length || '';
  for (const item of document.querySelectorAll('[data-tab]'))
    item.setAttribute('aria-pressed', String(item.dataset.tab === tab));
  el('subject').textContent = rooms[tab];
  const who = owner ? 'the maintainer' : 'the owner';
  el('audience').textContent = {
    all: watching
      ? room.observers?.chat
        ? 'You are observing. You can read and write here.'
        : 'You are observing. You can read along, but not write.'
      : 'You and ' +
        who +
        (room.agent?.stage === 'connected' ? ' · Gather AI can read and reply' : '') +
        (room.observers ? ' · Observers can read' + (room.observers.chat ? ' and write' : '') : ''),
    notes: 'Only maintainers and their authorized coding agents. Hidden from the owner and room guests.',
    requests: 'Open and past requests. Kiln diagnostics are approved inside Kiln.',
    files: 'Shared with the maintainer and any approved AI. Files expire with the session.',
    device: owner
      ? 'Connect your panel here. Connecting never approves a command.'
      : 'Propose steps for the owner to approve on their device.',
    terminal: 'Redacted live output the owner chose to share.',
    github: 'GlassworksHQ / glassworks · Visible to everyone in the session',
    activity: 'Connections and decisions. Private messages are left out.',
  }[tab];
  el('ask').hidden = room.role !== 'maintainer' || !shared || room.progress?.support === false;
  el('ask').disabled = room.pending || room.request || room.device?.proposal;
  if (el('ask').hidden || el('ask').disabled) el('composeRequest').hidden = true;
  el('actions').hidden = room.role !== 'maintainer' || !shared || !room.progress?.support;
  el('chat').hidden = !chat;
  const choice = tab === 'all' && !watching;
  const privately = channel() === 'direct';
  el('chat').classList.toggle('split', choice);
  el('chat').classList.toggle('private', privately);
  el('who').hidden = el('readers').hidden = !choice;
  el('sayAll').setAttribute('aria-pressed', String(!privately));
  el('sayPrivately').setAttribute('aria-pressed', String(privately));
  // The team notes say who reads them in their own header.
  if (choice) el('message').setAttribute('aria-describedby', 'readers');
  else el('message').removeAttribute('aria-describedby');
  renderReaders();
  el('message').placeholder = privately
    ? 'Message ' + (owner ? 'the maintainers' : 'the owner') + ' privately'
    : tab === 'notes'
      ? 'Write an internal note'
      : 'Message everyone';
  el('send').textContent = tab === 'notes' ? 'Save note' : privately ? 'Send privately' : 'Send';
  const scroller = el('scroller');
  const isLog = logTabs.includes(tab);
  if (scroll) pinned = true;
  const follow = isLog && pinned;
  if (scroll && !isLog) scroller.scrollTop = 0;
  const events = timeline();
  // Device progress arrives several times a second. Only rebuild the
  // conversation when something in it changed, so reading and selecting stay calm.
  const p = room.device?.proposal;
  const signature = JSON.stringify([
    tab,
    visibleRows,
    events.length,
    events.at(-1)?.seq,
    older,
    room.you,
    room.files,
    room.request?.id,
    room.diagnostic?.id,
    p && [p.id, p.status, p.progress?.detail, p.armedUntil],
    !!hardware,
    room.device?.attached,
    room.uploads,
    room.archive,
  ]);
  const same = signature === drawn && el('feed').childElementCount;
  drawn = signature;
  const rows = [];
  const decisions = new Map(
    timeline()
      .filter((e) => e.requestId)
      .map((e) => [e.requestId, e]),
  );
  let last;

  const asked = new Map(events.filter((e) => e.type === 'request' && e.id).map((e) => [e.id, e]));
  for (const e of events) {
    // Private messages stand in the same timeline, marked. The server sends them to nobody else.
    const home = e.channel === 'direct' ? 'all' : e.channel || 'all';
    if (e.type === 'chat' ? home !== tab : !shared && tab !== 'activity') continue;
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
    const li = entry(e, last, asked.get(e.requestId));
    const file = e.type === 'shared' && room.files.find((f) => f.id === e.requestId);
    if (tab === 'all' && file) li.append(sharedFile(file));
    last = e;
    rows.push(li);
  }
  if (shared && room.device?.proposal && !(owner && hardware && room.device.attached)) rows.push(proposalCard());
  const hiddenRows = Math.max(0, rows.length - visibleRows);
  rows.splice(0, hiddenRows);
  el('earlier').hidden = !logTabs.includes(tab) || !(hiddenRows || older);
  if (tab === 'files') for (const file of [...room.files].reverse()) rows.push(fileCard(file));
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
  if (!same) el('feed').replaceChildren(...rows);
  loadThumbs();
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
// Stay with the newest message until the reader scrolls away, including when a
// picture finishes loading and pushes everything down.
let drawn,
  pinned = true;
const settle = () => {
  if (pinned && logTabs.includes(tab)) el('scroller').scrollTop = el('scroller').scrollHeight;
};
const logTabs = ['all', 'notes', 'requests', 'activity'];
const shown = (command) => command.replaceAll('\x03', 'Ctrl+C');
const outcome = (status = '') =>
  /declin|cancel|fail|error|refus|unknown|removed/i.test(status)
    ? 'bad'
    : /complet|reply|approved|enabled|shared|verified|published|finished/i.test(status)
      ? 'ok'
      : 'neutral';
const asker = (r) =>
  r.requestedBy === 'agent' ? 'Gather AI' : agentOf(r) ? workerName(agentOf(r)) : r.by || room.login;
function entry(e, prev, request) {
  const time = piece('time', clock(e.at));
  if (e.type === 'chat') {
    const secret = e.channel === 'direct';
    const li = piece('li', '', 'msg' + (e.channel === 'notes' ? ' notes' : secret ? ' private' : ''));
    const bot = agentOf(e);
    const same = prev?.type === 'chat' && prev.channel === e.channel && prev.role === e.role && prev.by === e.by && agentOf(prev) === bot;
    if (same && e.at - prev.at < 300000)
      li.classList.add('cont');
    const body = piece('div', '');
    const who = piece('div', '', 'who');
    who.append(piece('b', speakerName(e)), bot ? piece('span', 'Agent', 'tag') : piece('span', roleTag[e.role] || ''), time);
    if (secret) {
      const mark = piece('span', '', 'mark');
      mark.append(icon('lock'), 'Private');
      who.append(mark);
    }
    body.append(who, formatted(e.text));
    li.append(avatar(e.role, e.by, bot), body);
    return li;
  }
  if ((e.type === 'result' && (e.output || e.reason)) || (e.type === 'request' && (e.reason || e.title))) {
    const li = piece('li', '', 'card ' + e.type + (e.type === 'result' ? ' ' + outcome(e.status) : ''));
    const top = piece('div', '', 'top');
    top.append(
      piece(
        'span',
        e.type === 'request'
          ? 'Request' + (e.requestedBy === 'agent' || agentOf(e) ? ' · ' + asker(e) : '')
          : e.status || 'Result',
        'eyebrow',
      ),
      time,
    );
    li.append(top);
    if (e.title && e.title !== e.status) li.append(piece('h3', e.title));
    if (e.reason) li.append(piece('p', e.reason));
    // Keep what ran next to what came back.
    const commands = e.commands || request?.commands;
    if (commands) li.append(piece('pre', commands.map((c) => '$ ' + shown(c)).join('\n'), 'ran'));
    if (e.output) {
      const text = String(e.output);
      li.append(piece(/\n|\s{2,}/.test(text) || text.length > 160 || e.status !== 'Owner reply' ? 'pre' : 'p', text));
    }
    return li;
  }
  const li = piece('li', '', 'event ' + e.type + (e.type === 'result' ? ' ' + outcome(e.status) : ''));
  const text =
    (e.type === 'observerJoined' || e.type === 'reinvite'
      ? (agentOf(e) ? workerName(agentOf(e)) : e.by || 'A maintainer') + ' '
      : '') +
      (labels[e.type] || '') ||
    (e.type === 'shared' && e.role ? (fromBefore(e) ? 'A maintainer' : speakerName(e)) + ' shared ' + e.title : '') ||
    e.text ||
    [
      e.status && e.status !== e.title ? e.status : '',
      e.title,
      e.place && e.total ? 'Step ' + e.place + ' of ' + e.total : '',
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
    piece('small', 'From ' + (p.requestedBy === 'agent' || agentOf(p) ? asker(p) : 'the maintainer')),
  );
  const waits = p.status === 'pending' && p.armedUntil > Date.now();
  li.append(top, piece('h3', p.title), piece('p', p.explanation));
  if (p.commands?.length) li.append(piece('pre', p.commands.map(shown).join('\n')));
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
  } else if (room.role === 'observer') row.append(piece('small', 'Waiting for the owner'));
  else if (owner) row.append(button('Review on Device', () => selectTab('device')));
  else {
    row.append(
      piece(
        'small',
        waits
          ? 'Approved. Runs once, as soon as the panel connects. Expires at ' + clock(p.armedUntil) + '.'
          : p.status === 'pending'
            ? 'Waiting for the owner'
            : p.progress?.detail || 'Running',
      ),
    );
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
          : r.check === 'observers'
            ? 'Observers'
            : room.diagnostic
              ? 'Kiln check'
              : 'File request';
  box.append(
    piece(
      'span',
      (kind === r.title ? 'Request' : kind) + ' · ' + asker(r),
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
  if (room.role === 'observer') {
    box.append(piece('small', 'Waiting for the owner'));
    return;
  }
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
  } else if (r.check === 'observers') {
    box.append(
      piece(
        'p',
        'Observers see the Everyone conversation from the start, requests, device output and who is here. They never see private messages or files, and cannot approve or run anything. You can remove them at any time.' +
          (r.chat ? ' They can also write in Everyone.' : ''),
        'muted',
      ),
    );
    controls.append(button('Allow observers', () => resolve('allow'), 'primary'));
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
  } else if (r.check !== 'device' && r.check !== 'observers') filePicker(box, controls, r);
  controls.append(
    button(
      'Decline',
      () => resolve('decline', box.querySelector('input:not([type=file],[type=checkbox])')?.value),
      'quiet',
    ),
  );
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
const size = (n) =>
  n < 1024
    ? n + ' bytes'
    : n < 1048576
      ? (n / 1024).toFixed(1) + ' KiB'
      : n < 1073741824
        ? (n / 1048576).toFixed(1) + ' MiB'
        : (n / 1073741824).toFixed(2) + ' GiB';
async function saveFile(file) {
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
    el('feedback').textContent = 'Could not verify the download. Try again.';
  }
}
const fromBefore = (e) =>
  e.role === 'maintainer' && !agentOf(e) && room.files.some((f) => f.id === e.requestId && !f.role);
function sharer(file) {
  if (file.role === 'agent') return 'Gather AI';
  if (agentOf(file)) return workerName(agentOf(file));
  // Files from before the server kept `role` name the maintainer even when their agent shared them.
  const role = file.role ?? ordered.find((e) => e.type === 'shared' && e.requestId === file.id)?.role;
  return file.role || role === 'owner' || file.by === room.ownerName ? file.by : 'a maintainer';
}
function fileCard(file) {
  const li = piece('li', '', 'card file');
  const glyph = piece('span', '', 'fileicon');
  glyph.append(icon(file.name.endsWith('.bin') || file.name.endsWith('.img') ? 'box' : 'file'));
  const actions = piece('div', '', 'row');
  li.append(
    glyph,
    piece('strong', file.name),
    piece(
      'p',
      [size(file.size), file.target, file.archive ? 'Private archiving permitted' : 'Session use only']
        .filter(Boolean)
        .join(' · '),
    ),
    piece('small', (file.by || file.role === 'agent' ? 'From ' + sharer(file) + ' · ' : 'Shared ') + clock(file.at)),
    actions,
  );
  if (file.name === 'boot.img' && !file.archive && room.role === 'maintainer') {
    const ask = button('Ask to archive', () => {
      if (send({ op: 'archive', id: file.id })) selectTab('all');
    });
    ask.disabled = room.pending || room.progress?.support === false;
    actions.append(ask);
  }
  actions.append(button('Download', () => saveFile(file)));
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
  if (file.sha) li.append(piece('code', 'SHA-256 ' + file.sha, 'sha'));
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
      reject(Object.assign(Error('No confirmation arrived. Check the session before trying again.'), { lost: true }));
    }, 15000);
    const finish = (ok, reason) => {
      clearTimeout(timer);
      receipts.delete(ack);
      if (ok) resolve();
      else reject(Error(reason || ''));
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
const uploadBinary = (path, bytes, sha, name, progress) =>
  upload(location.origin, key, path, bytes, sha, name, progress);
const downloadBinary = (id) =>
  download(
    location.origin,
    key,
    room.files.find((f) => f.id === id),
  );
async function attachDevice(take) {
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
      // eslint-disable-next-line xss/no-mixed-html, no-unsanitized/property -- our own owner.txt, built from client.html and served by this origin
      template.innerHTML = fragment; // nosemgrep: javascript.browser.security.insecure-document-method.insecure-document-method, javascript.browser.security.insecure-innerhtml.insecure-innerhtml
      shadow.append(css, template.content.cloneNode(true));
    }
    deviceModule ??= await import('/bench/device.js');
    await deviceRPC('attach', take === true ? { take: true } : {});
    hardware = deviceModule.attachGather({
      get diagnosticsOnly() {
        return room?.benchMode !== 'full';
      },
      send: deviceRPC,
      download: downloadBinary,
      upload: (bytes, sha, id) => uploadBinary(id, bytes, sha),
    });
    renderThread();
  } catch (error) {
    el('feedback').textContent =
      error?.message || 'Device controls are unavailable. Close other connections and try again.';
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
    // eslint-disable-next-line no-control-regex -- strips ANSI control sequences from terminal output
    .replace(/\x1b\[[0-9;?]*[ -\/]*[@-~]/g, '')
    // eslint-disable-next-line no-control-regex -- strips terminal character-set escapes
    .replace(/\x1b[()][0-9A-Za-z]/g, '')
    .replace(/\r+\n/g, '\n')
    .replace(/\r/g, '')
    // eslint-disable-next-line no-control-regex -- strips the remaining control characters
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
  const manager = room.role === 'maintainer';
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
            ? d.connected.map((t) => transports[t] || t).join(' · ') +
              ' connected' +
              (place() ? '. The panel is ' + place() + '.' : '')
            : owner
              ? 'Device controls are on. Connect your panel below.'
              : 'Device controls are on. Waiting for the owner to connect the panel.',
  );
  const trouble = !live && d?.trouble;
  if (trouble && !owner)
    el('deviceState').append(
      piece(
        'p',
        (transports[trouble.transport] || 'USB') + ': ' + troubles[trouble.code] + (systems[trouble.os] || ''),
        'notice',
      ),
    );
  if (owner && d && !d.attached) el('deviceState').append(button('Use this tab instead', () => attachDevice(true)));
  el('askDevice').hidden = !manager || !!d || !!room.progress;
  el('askDevice').disabled = room.pending;
  if (hardware && d?.attached) hardware.receive(p || undefined);
  else if (hardware) closeDevice();
  el('propose').hidden = !manager || !d || !!p;
  el('proposeButton').disabled = room.pending;
  const full = room.benchMode === 'full';
  el('diagnosticsNotice').hidden = full;
  el('staging').hidden = !full || !room.uploads;
  el('impact').disabled = !full;
  if (!full) el('impact').value = 'read-only';
  el('stageUpload').disabled = !full || !room.uploads || uploading || room.files.length >= 128;
  const staged = room.files.filter((f) => f.staged);
  el('staged').replaceChildren(
    ...staged.map((f) => {
      const block = piece('div', '', 'staged');
      block.append(
        piece('small', f.name + ' · ' + size(f.size)),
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
        (transports[p.transport] || p.transport) +
          ' · ' +
          (p.armedUntil > Date.now()
            ? 'Approved, waiting for the panel'
            : p.status === 'pending'
              ? 'Awaiting approval'
              : 'Running'),
        'eyebrow',
      ),
      piece('h3', p.title),
      piece('p', p.explanation),
      piece('pre', p.commands.join('\n').replaceAll('\x03', 'Ctrl+C')),
      piece(
        'small',
        p.armedUntil > Date.now()
          ? 'Approved. It runs once, as soon as the panel connects.'
          : p.status === 'pending'
            ? 'Waiting for the owner to approve'
            : p.progress?.detail || 'Running on the panel…',
      ),
    );
    if (p.status === 'pending' && manager)
      status.append(button('Cancel request', () => deviceRPC('cancel', { id: p.id }).catch(deviceFailure), 'quiet'));
  }
  const result = timeline().findLast((e) => e.type === 'result' && e.output);
  el('lastOutput').replaceChildren();
  if (result && !owner)
    el('lastOutput').append(
      piece('h4', 'Last result · ' + (result.status || result.title)),
      piece('pre', result.output || result.title),
    );
}
function deviceFailure(error) {
  el('feedback').textContent =
    error?.message ||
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
  } catch (error) {
    deviceFailure(error);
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
    const res = await uploadBinary('stage', file, await digest(file), file.name);
    if (!res.ok) throw Error();
    el('stageFile').value = '';
    el('feedback').textContent = 'Staged for this room. No device changes made.';
  } catch (error) {
    deviceFailure(error);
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
function fillTemplate(select, first, groups) {
  select.replaceChildren(new Option(first, ''));
  for (const [label, items] of groups) {
    const group = document.createElement('optgroup');
    group.label = label;
    for (const item of items) group.append(new Option(item.name, item.id));
    select.append(group);
  }
}
fillTemplate(
  el('template'),
  'Start from a ready-made step…',
  Object.entries(transports).map(([id, name]) => [name, steps.filter((s) => s.transport === id)]),
);
el('template').onchange = () => {
  const step = steps.find((s) => s.id === el('template').value);
  if (!step) return;
  el('transport').value = step.transport;
  el('impact').value = step.impact;
  el('taskTitle').value = step.title;
  el('explain').value = step.explanation;
  el('commands').value = step.commands.join('\n');
  el('template').value = '';
};
fillTemplate(el('askTemplate'), 'Write your own…', [['Ready to send', asks]]);
el('askTemplate').onchange = () => {
  const ask = asks.find((a) => a.id === el('askTemplate').value);
  if (!ask) return;
  el('kind').value = ask.check;
  el('reason').value = ask.reason;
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
  } catch (error) {
    deviceFailure(error);
  }
};
async function githubAction(body) {
  el('feedback').textContent = '';
  try {
    const res = await asMaintainer('/github', {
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
  // What the maintainer confirms: a draft keeps its own name, a new one gets this frame's.
  const frame = room.frame.id;
  const target = release ? release.tag : room.frame.name;
  form.append(piece('small', 'GlassworksHQ / glassworks-private-bins · ' + target), version, label, submit);
  form.onsubmit = async (e) => {
    e.preventDefault();
    submit.disabled = true;
    await githubAction({
      op: release ? 'publish' : 'draft',
      id: file.id,
      version: version.value,
      confirm: confirm.checked,
      frame,
    });
    submit.disabled = false;
  };
  li.append(form);
}

// The whole conversation as this tab knows it. A snapshot only carries the
// newest events, so older pages are fetched and merged by sequence number.
const log = new Map();
let ordered = [],
  complete = false,
  older = false,
  backfill = 0,
  visibleRows = 200;
const pageWaiters = new Set();
const timeline = () => ordered;
function merge(events) {
  const newest = ordered.at(-1)?.seq ?? 0;
  const fresh = events.filter((e) => !log.has(e.seq));
  if (!fresh.length) return [];
  for (const e of fresh) log.set(e.seq, e);
  ordered = [...log.values()].sort((a, b) => a.seq - b.seq);
  return newest ? fresh.filter((e) => e.seq > newest) : [];
}
function takePage({ events, more }) {
  merge(events);
  if (!more) complete = true;
  older = !complete;
  // After a reconnect, close the gap between what we had and what we have now.
  if (more && backfill && events[0]?.seq > backfill + 1) send({ op: 'history', before: events[0].seq });
  else backfill = 0;
  const { scrollHeight, scrollTop } = el('scroller');
  renderThread();
  el('scroller').scrollTop = Math.max(el('scroller').scrollTop, scrollTop + el('scroller').scrollHeight - scrollHeight);
  for (const done of [...pageWaiters]) done();
}
async function loadAll() {
  for (let pages = 0; !complete; pages++) {
    // Stay well under the room's message limit in a very long session.
    if (pages) await new Promise((resolve) => setTimeout(resolve, 500));
    if (!send({ op: 'history', before: ordered[0]?.seq })) throw Error('offline');
    await new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        pageWaiters.delete(done);
        reject(Error('No history'));
      }, 10000);
      const done = () => {
        clearTimeout(timer);
        pageWaiters.delete(done);
        resolve();
      };
      pageWaiters.add(done);
    });
  }
  return timeline();
}
el('earlier').onclick = () => {
  visibleRows += 200;
  if (older) send({ op: 'history', before: ordered[0]?.seq });
  else renderThread();
};

function remember(name, value) {
  try {
    if (value) localStorage.setItem(name, value);
    else localStorage.removeItem(name);
  } catch {
    /* Preferences are a convenience. */
  }
}
const recall = (name) => {
  try {
    return localStorage.getItem(name) || '';
  } catch {
    return '';
  }
};
let missed = 0;
function unread(count) {
  missed = count;
  titled();
}
// The number beside a tab's name, and the same in words for a screen reader.
function badge(id, count) {
  const link = el(id).parentElement;
  el(id).textContent = count || '';
  if (count) link.setAttribute('aria-label', link.firstChild.textContent + ', ' + count + ' new');
  else link.removeAttribute('aria-label');
}
function titled() {
  const at = shownTab();
  badge('missedCount', at === 'sessions' ? 0 : missed);
  document.title =
    (missed ? '(' + missed + ') ' : '') +
    (at === 'inbox'
      ? 'Kiln inbox · Gather'
      : at === 'access'
        ? 'Agent access · Gather'
        : room && missed
          ? called(room)
          : 'Gather · Glassworks');
}
// Nobody sees a new message while the window or the room is behind something else.
const behind = () => shownTab() !== 'sessions';
const away = () => document.hidden || behind();
const alerting = () => recall('gather.notify') === 'on' && window.Notification?.permission === 'granted';
// Say that something arrived, never what it says. Lock screens are public.
function announce(fresh) {
  const news = fresh.filter(
    (e) => ['chat', 'request', 'result', 'shared', 'joined', 'agentJoined'].includes(e.type) && !(e.role && mine(e)),
  );
  if (!news.length || !away()) return;
  unread(missed + news.length);
  if (!alerting()) return;
  const e = news.at(-1);
  const body =
    e.type === 'chat'
      ? 'New message from ' + speakerName(e).replace(/^Your/, 'your')
      : e.type === 'request'
        ? room.role === 'owner'
          ? 'A step is waiting for you'
          : 'New request'
        : e.type === 'joined'
          ? 'The owner joined'
          : e.type === 'shared'
            ? 'A file was shared'
            : e.type === 'result'
              ? 'A step finished'
              : 'Gather AI joined';
  const note = new Notification(called(room), { body, icon: '/mark.svg', tag: 'gather' });
  note.onclick = () => {
    window.focus();
    if (page !== 'sessions') go('sessions');
    note.close();
  };
}
document.addEventListener('visibilitychange', () => {
  if (!away()) unread(0);
});
const drawBell = () => el('bell').setAttribute('aria-pressed', String(alerting()));
el('bell').onclick = async () => {
  if (alerting()) remember('gather.notify', '');
  else if ((await Notification.requestPermission()) === 'granted') remember('gather.notify', 'on');
  else el('feedback').textContent = 'Your browser is blocking notifications for Gather. Allow them in the address bar.';
  if (alerting()) el('feedback').textContent = 'You’ll get a notification when something arrives while you’re away.';
  drawBell();
};
drawBell();

let retry,
  failures = 0,
  fallback;
// This browser may already hold a seat in the room. Prefer it over an old
// invitation link, which people naturally open again.
{
  // Only for an invitation. A maintainer who also tried the owner link in this
  // browser must come back as a maintainer.
  const seat = invited && seats.list().find((s) => s.key.slice(0, 24) === key.slice(0, 24));
  if (seat && seat.key !== key && /^[a-f0-9]{64}$/.test(key)) [fallback, key] = [key, seat.key];
}
function setKey(next) {
  key = next;
  try {
    sessionStorage.setItem('gather.room', key);
  } catch {
    /* The tab works until it is closed. */
  }
}
function listen() {
  clearTimeout(retry);
  const ws = new WebSocket(endpoint, ['gather', key]);
  socket = ws;
  let opened = false,
    synced = false;
  const opening = signIns;
  ws.onopen = () => (opened = true);
  ws.onmessage = (e) => {
    if (ws !== socket || stopped) return;
    const update = JSON.parse(e.data);
    if (update.build) initialBuild ??= update.build;
    if (update.reload || (update.build && update.build !== initialBuild)) {
      // A deploy already dropped every device connection, and this tab keeps its
      // seat. Pick up the new version, unless that would lose something unsent.
      closeDevice();
      if (!unsent()) {
        stopped = true;
        location.reload();
        return;
      }
      el('error').replaceChildren(
        'Gather was updated. Reload to keep using device controls. ',
        button('Reload', () => location.reload()),
      );
      el('attach').disabled = true;
      if (update.reload) return;
    }
    if (update.terminal) {
      terminalPacket(update.terminal);
      return;
    }
    if (update.history) {
      takePage(update.history);
      return;
    }
    if (update.presence) {
      if (!room) return;
      room.people = update.presence;
      if (room.joined) {
        renderRoster();
        renderReaders();
      }
      return;
    }
    if (update.ack) {
      receipts.get(update.ack)?.(update.ok, update.reason);
      return;
    }
    if (update.ended) {
      end(update.reason || 'Session ended.');
      return;
    }
    if (update.error) {
      el('error').textContent = update.error;
      return;
    }
    if (update.resume) {
      setKey(update.resume);
      fallback = undefined;
      seats.keep(key, { name: called(update) });
    }
    if (update.reauthorize && !update.local) {
      clearTimeout(renew);
      renew = setTimeout(
        () => ws.close(4001, 'Refresh access'),
        Math.max(10000, update.reauthorize - Date.now() - 3000),
      );
    }
    if (update.role === 'observer') {
      const seat = seats.list().find((s) => s.key === key);
      if (update.joined) seats.keep(key, { name: called(update), you: update.you });
      else if (seat?.you) {
        room ??= update;
        ws.send(JSON.stringify({ op: 'join', name: seat.you }));
        return;
      }
    }
    failures = 0;
    room = update;
    // The server only lets a maintainer in who is signed in, so a connection opened after a sign-out ends it.
    if (opening === signIns && room.role === 'maintainer') out = false;
    if (!out && (!initialBuild || !update.build || update.build === initialBuild)) el('error').textContent = '';
    if (room.joined && room.events) {
      if (!synced) {
        synced = true;
        backfill = ordered.at(-1)?.seq ?? 0;
        send({ op: 'history', before: room.events[0]?.seq });
      }
      announce(merge(room.events));
    }
    render();
  };
  ws.onclose = async (e) => {
    if (ws !== socket) return;
    closeDevice();
    clearTimeout(renew);
    if (stopped) return;
    if (e.code === 4000) {
      if (fallback) {
        setKey(fallback);
        fallback = undefined;
        listen();
        return;
      }
      end('This session has ended, or the link was already used. Ask your maintainer for a new link.');
      return;
    }
    if (e.code === 4001) {
      listen();
      return;
    }
    if (room) el('error').textContent = 'Connection lost. Reconnecting…';
    if (!opened && (await turnedAway(ws))) return;
    if (ws !== socket || stopped) return;
    retry = setTimeout(listen, Math.min(15000, 800 * 2 ** failures++));
  };
}
// A refused connection, a restarting server and a missing network all look the
// same to a WebSocket. Ask, and never give up a seat on a guess.
async function turnedAway(ws) {
  let status = 0;
  try {
    const headers = { Authorization: 'Bearer ' + key };
    // A maintainer who isn't signed in any more is told so there, and this stops.
    status = (await asMaintainer('/seat', { cache: 'no-store', headers })).status;
  } catch {
    if (!room) el('error').textContent = 'Can’t reach Gather. Check your connection. Trying again…';
    return false;
  }
  if (ws !== socket || stopped) return true;
  if (status !== 410) return false;
  if (fallback) {
    setKey(fallback);
    fallback = undefined;
    listen();
    return true;
  }
  end('This session has ended, or the link was already used. Ask your maintainer for a new link.');
  return true;
}
function signBackIn() {
  comeBack();
  location.assign('/auth/login');
}
// Signing in leaves the page. It comes back to this tab, this room and the agent's request.
function comeBack() {
  try {
    if (key && !over) sessionStorage.setItem('gather.return', '1');
    if (page !== 'sessions') sessionStorage.setItem('gather.tab', address().replace('?session', ''));
  } catch {
    /* The dashboard lists the session anyway. */
  }
}
el('signInLink').onclick = comeBack;
// Somebody may have signed in in another tab meanwhile. Look again before this one sends them to GitHub for nothing.
document.addEventListener('visibilitychange', async () => {
  if (document.hidden || el('signin').hidden) return;
  const res = await request('/workspace', { cache: 'no-store' }).catch(() => null);
  if (res?.ok && !el('signin').hidden) location.reload();
});

// The other two tabs load their code when a maintainer first opens them.
const codeOf = (tab) => (tab === 'inbox' ? import('./inbox.mjs') : import('./access.mjs'));
const loaded = {};
// Whether the number beside Inbox is known, and which answer is the latest. An older one never replaces it.
let counted = false,
  counting = 0;
const host = {
  fetch: asMaintainer,
  // The reports that wait for a maintainer: nobody opened them yet, or the owner answered.
  unread(rows) {
    counted = true;
    counting++;
    badge('newReports', rows.filter((r) => ['new', 'updated'].includes(r.status)).length);
  },
  // When the request on screen can't be approved any more.
  until: () => deadline,
  // Whether this login may see the request on screen. The first one that sees it keeps it.
  claim(login) {
    if (askedBy && askedBy !== '?' && askedBy !== login) host.answered();
    else if (asking) keepRequest(asking, deadline, login);
    return !!asking;
  },
  answered() {
    asking = askedBy = '';
    try {
      sessionStorage.removeItem('gather.approval');
    } catch {
      /* It was never kept. */
    }
  },
};
// Only the server's answer opens the tabs, never the address: the room's when there is one, and the sign-in's without.
// Until then nothing of them is loaded or asked for. An owner's room has none, also in a maintainer's own browser.
function member() {
  if (staff || out || (room ? room.role !== 'maintainer' : key && !over)) return;
  staff = true;
  holdRequest();
  paint();
  titled();
  // Once, for the count. After that it follows the list whenever somebody opens or refreshes it.
  if (page !== 'inbox' || installs) void countReports();
  void enter();
}
// Every request that needs a maintainer's sign-in goes through here, and so does what follows from it. A refusal ends the
// sign-in for the whole page. When it ended while a request was under way, the answer never arrives: whoever waits for
// it simply doesn't go on, so nothing old is drawn, said or asked for again.
let signIns = 0;
const never = new Promise(() => {});
// Here a 403 is about the session or the archive. The sign-in itself is fine.
const notTheSignIn = ['/github', '/rooms/frame'];
async function asMaintainer(route, options) {
  const started = signIns;
  const current = async (work) => {
    try {
      const result = await work();
      if (started === signIns) return result;
    } catch (e) {
      if (started === signIns) throw e;
    }
    return never;
  };
  const res = await current(() => request(route, options));
  if (res.status === 401 || (res.status === 403 && !notTheSignIn.includes(route))) {
    signedOut();
    return never;
  }
  const { ok, status, headers } = res;
  return { ok, status, headers, json: () => current(() => res.json()), arrayBuffer: () => current(() => res.arrayBuffer()) };
}
// The tabs forget everything they had, on screen and in memory, and nothing that is still on its way brings it back.
function closeTabs() {
  signIns++;
  staff = counted = false;
  counting++;
  badge('newReports', 0);
  for (const tab of Object.values(loaded)) tab.clear();
}
// The one place for a sign-in that ended: signed out in another window, or no longer a maintainer. Whoever hears it first
// calls this, and it asks nobody. An open room keeps its messages and its draft until the server closes it.
function signedOut() {
  const before = staff;
  closeTabs();
  out = true;
  // Somebody else may sign in next. A request nobody has seen yet still waits for the sign-in on the way to it.
  if (askedBy) host.answered();
  if (base !== 'room' && (!key || over)) base = 'signin';
  closeSheet();
  // Both link to rooms by their key.
  for (const id of ['directory', 'frameFiles']) el(id).replaceChildren();
  el('logout').hidden = true;
  if (base !== 'room') el('account').textContent = '';
  // They waited for an answer that isn't coming.
  el('refresh').disabled = el('verifyGitHub').disabled = false;
  el('gitStatus').textContent = '';
  if (!el('signinStage').firstChild)
    stage(el('signinStage'), { name: 'Glassworks Gather' })([
      [false, 'Hardware', 'Unknown'],
      [false, 'USB', 'Unknown'],
      [false, 'Android', 'Unknown'],
    ]);
  drawSeats();
  paint();
  titled();
  if (pendingFrame)
    try {
      sessionStorage.setItem('gather.frame', pendingFrame);
    } catch {
      /* The link still has it. */
    }
  if (denied && !before)
    el('error').textContent = 'Could not verify maintainer access. Check your GitHub role and try again.';
  else if (page !== 'sessions')
    el('error').textContent = asking
      ? 'Sign in to check the request from your coding agent.'
      : page === 'inbox'
        ? 'Sign in to open the Kiln inbox.'
        : 'Sign in to see your authorized agents.';
  else if (pendingFrame) el('error').textContent = 'Sign in to review the proposed frame.';
  else if (key && !over)
    el('error').replaceChildren(
      room ? 'Your GitHub sign-in expired. The session is still open. ' : 'Sign in with GitHub to open this session. ',
      button(room ? 'Sign in again' : 'Sign in', signBackIn),
    );
  else if (before) el('error').textContent = 'Your GitHub sign-in expired.';
}
async function countReports() {
  // The inbox has its own list by now. Then both follow the same answer.
  if (loaded.inbox) return loaded.inbox.update(host);
  const turn = ++counting;
  try {
    const res = await asMaintainer('/kiln-reports', { cache: 'no-store', headers: { 'X-Gather': 'inbox' } });
    const rows = res.ok && (await res.json());
    if (rows && turn === counting) host.unread(rows);
  } catch {
    /* The tab itself says what is wrong. */
  }
}
async function enter() {
  const at = page;
  if (!staff || at === 'sessions') return;
  try {
    loaded[at] ??= await codeOf(at);
  } catch {
    if (!staff) return;
    el(at === 'inbox' ? 'kilnState' : 'accessState').replaceChildren(
      'Could not load this tab. ',
      button('Try again', enter),
    );
    return;
  }
  if (staff && page === at) await loaded[at].open(host, at === 'inbox' ? installs : asking);
}
// Changes the tab and nothing else: the room keeps its connection, its place in the chat and what somebody was typing.
let reading, handled;
function go(next, trends = false, visited = false) {
  if (!el('room').hidden) reading = el('scroller').scrollTop;
  const moved = next !== page || trends !== installs;
  // A dialog belongs to the tab it was opened in.
  if (next !== page) closeSheet();
  page = next;
  installs = trends;
  history[moved && !visited ? 'pushState' : 'replaceState'](null, '', address());
  handled = location.href;
  paint();
  // The first try may have failed.
  if (staff && !counted && (page !== 'inbox' || installs)) void countReports();
  if (page !== 'sessions') void enter();
  else if (!el('room').hidden) {
    renderThread();
    fit();
    if (!pinned) el('scroller').scrollTop = reading;
  }
  if (away()) titled();
  else unread(0);
}
function follow(e) {
  if (e.button || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
  e.preventDefault();
  const link = e.currentTarget;
  go(placeOf(link.pathname), link.hash === '#installs');
}
for (const link of document.querySelectorAll('#places a, #inbox .seg a')) link.onclick = follow;
// Back, forward, and a link pasted into a tab that already shows Gather. The browser only changes the address, so a
// room's invitation starts the page over, and an agent's link opens its request.
function arrive() {
  // A changed fragment is reported twice.
  if (location.href === handled) return;
  const link = location.hash.slice(1),
    next = placeOf(location.pathname);
  if (next === 'sessions' && isKey(link)) {
    location.reload();
    return;
  }
  if (next === 'access' && isKey(link)) {
    ask(link);
    if (staff) holdRequest();
  }
  go(next, next === 'inbox' && link === 'installs', true);
}
window.addEventListener('popstate', arrive);
window.addEventListener('hashchange', arrive);
window.addEventListener('online', () => {
  if (!stopped && room && socket?.readyState > 1) listen();
});
el('decline').onclick = () => end('Invitation declined.');
el('join').onclick = () => {
  const name = el('myName').value.trim();
  remember('gather.name', name);
  send({ op: 'join', name });
};
for (const check of ['screen', 'startup']) el(check).onclick = () => send({ op: 'request', check });
el('chat').onsubmit = (e) => {
  e.preventDefault();
  const text = el('message').value;
  if (text.trim() && send({ op: 'chat', text, channel: channel() }) && el('message').value === text) {
    el('message').value = '';
    fit();
    pinned = true;
    drafts[channel()] = '';
  }
};
let selected = 'aqara-s1-plus',
  workspace;
const github = 'https://github.com/GlassworksHQ/glassworks';
function piece(type, text, style) {
  const element = document.createElement(type);
  element.textContent = text;
  if (style) element.className = style;
  return element;
}
function modelFor(frame, slot) {
  const art = document.createElement('gather-model');
  const screen = workspace.sha ? '/frame-screen/' + workspace.sha + '/' + frame.id : '/frames/' + frame.id + '.webp';
  art.design = { frame, slot, screen: frame.image ? screen : undefined };
  if (slot === 'list') art.setAttribute('aria-hidden', 'true');
  return art;
}
function drawFrames() {
  const nav = el('frames'),
    filter = el('filter').value.trim().toLowerCase();
  nav.replaceChildren();
  const other = piece('button', 'A new device', 'frame new');
  other.setAttribute('aria-pressed', String(selected === 'other'));
  other.prepend(icon('plus'));
  const waiting = workspace.rooms.filter((r) => r.frame === 'other').length;
  if (waiting) other.append(piece('span', waiting, 'count'));
  other.onclick = () => choose('other');
  nav.append(other);
  const brandOf = (f) => f.brand || f.name.split(' ')[0];
  const brands = [...new Set(workspace.frames.map(brandOf))].sort((a, b) => a.localeCompare(b));
  for (const brand of brands) {
    const rows = workspace.frames
      .filter((f) => brandOf(f) === brand && f.name.toLowerCase().includes(filter))
      .sort((a, b) => a.name.localeCompare(b.name));
    if (!rows.length) continue;
    nav.append(piece('h4', brand));
    for (const frame of rows) {
      const title = frame.name.startsWith(brand + ' ') ? frame.name.slice(brand.length + 1) : frame.name;
      const button = piece('button', title, 'frame');
      button.setAttribute('aria-pressed', String(selected === frame.id));
      button.setAttribute('aria-label', frame.name);
      button.prepend(modelFor(frame, 'list'));
      if (frame.status !== 'stable') button.append(piece('small', frame.status));
      const count = workspace.rooms.filter((r) => r.frame === frame.id).length;
      if (count) button.append(piece('span', count, 'count'));
      button.onclick = () => choose(frame.id);
      nav.append(button);
    }
  }
  if (nav.childElementCount === 1) nav.append(piece('p', 'No matching frames.'));
}
// Phones show one frame at a time, so the list folds away behind the current one.
function pickFrame(open) {
  el('start').classList.toggle('picking', open);
  el('pickFrame').setAttribute('aria-expanded', String(open));
  el('pickHint').textContent = open ? 'Close' : 'Change';
}
el('pickFrame').onclick = () => pickFrame(el('pickFrame').getAttribute('aria-expanded') !== 'true');
function choose(id) {
  const picking = el('pickFrame').getAttribute('aria-expanded') === 'true';
  if (picking) el('filter').value = '';
  selected = id;
  view = 'overview';
  drawFrames();
  drawDetail();
  if (!picking) {
    document.scrollingElement?.scrollTo?.(0, 0);
    return;
  }
  pickFrame(false);
  el('pickFrame').focus();
  scrollTo(0, 0);
}
let recipes = [];
function checkLinks(frame) {
  const list = el('checks');
  list.replaceChildren();
  for (const check of [...(frame.scripts ?? []), ...recipes.filter((c) => !c.frame || c.frame === frame.id)]) {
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
        (check.frame ? 'Frame' : 'General') + ' · ' + check.usb + (check.modeSwitch ? ' · Optional restart' : ''),
      ),
    );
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
const unlisted = {
  id: 'other',
  name: 'A new device',
  status: 'bring-up',
  summary:
    'Start here for a panel Glassworks doesn’t support yet. You get the same room, with chat, files and device controls for ADB, Serial, Fastboot, RockUSB and FEL.',
};
el('overview').onclick = () => {
  view = 'overview';
  drawDetail();
};
function betaButton(frame, pr) {
  const box = piece('div', '', 'row');
  const status = piece('small', '');
  const lookup = button(
    'Copy Kiln beta link',
    async () => {
      lookup.disabled = true;
      try {
        const query = { frame, pr };
        const result = await asMaintainer('/kiln-beta', { query, mode: 'same-origin', redirect: 'error' });
        if (!result.ok) throw Error();
        const beta = await result.json();
        if (!beta.ready) {
          status.textContent = beta.reason || 'No beta for ' + beta.sha.slice(0, 10) + '. ';
          if (beta.workflow) {
            const build = piece('a', 'Open workflow ↗');
            build.href = beta.workflow;
            build.target = '_blank';
            build.rel = 'noreferrer';
            status.append(build);
          }
          return;
        }
        const link = piece('a', 'Kiln beta · ' + beta.sha.slice(0, 10) + ' ↗');
        link.href = beta.url;
        link.target = '_blank';
        link.rel = 'noreferrer';
        status.replaceChildren(link);
        try {
          await navigator.clipboard.writeText(beta.url);
          status.append(' · Copied');
        } catch {
          status.append(' · Copy the link to share');
        }
      } catch {
        status.textContent = 'Could not verify the beta.';
      } finally {
        lookup.disabled = false;
      }
    },
    'secondary',
  );
  box.append(lookup, status);
  return box;
}
function drawDetail() {
  el('overview').hidden = true;
  el('factsView').hidden = el('reportsView').hidden = view !== 'overview';
  for (const id of ['sessions', 'checks', 'github', 'files'])
    el(id + 'View').hidden = view !== 'overview' && view !== id && !(id === 'sessions' && view === 'pending');
  const frame = selected === 'other' ? unlisted : workspace.frames.find((f) => f.id === selected);
  const fresh = frame === unlisted;
  el('githubView').hidden ||= fresh;
  el('source').hidden = fresh || (frame.draft && !frame.pr);
  checkLinks(frame);
  const sessions = workspace.rooms.filter((r) => r.frame === frame.id);
  el('picked').textContent = frame.name;
  el('panelArt').hidden = fresh;
  const screen = workspace.sha ? '/frame-screen/' + workspace.sha + '/' + frame.id : '/frames/' + frame.id + '.webp';
  el('panelArt').replaceChildren();
  evidence(frame, frame.image ? screen : undefined, drawDetail, copyButton);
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
  el('stage').className = 'caps ' + frame.status;
  const ref = workspace.sha || 'main';
  el('source').href = github + '/tree/' + ref + '/frames/' + frame.id;
  el('source').textContent =
    (workspace.local ? 'Checkout · ' : workspace.fallback ? 'Saved catalog · ' : 'main · ' + ref.slice(0, 7) + ' · ') +
    'View frame ↗';
  if (frame.draft && frame.pr) {
    el('source').href = github + '/pull/' + frame.pr;
    el('source').textContent = 'PR #' + frame.pr + ' ↗';
  }
  for (const kind of ['issues', 'pulls'])
    el(kind).href =
      github + '/' + kind + '?q=' + encodeURIComponent('is:' + (kind === 'issues' ? 'issue' : 'pr') + ' ' + frame.name);
  el('mode').textContent =
    workspace.local && frame.id === 'aqara-s1-plus'
      ? 'Open the owner tab to try Kiln with a simulated panel. No real hardware is connected.'
      : 'Chat, guided checks and owner-controlled USB and serial connections.';
  const directory = el('directory');
  // A month of sessions makes a long list, so the ones nobody used for a week fold away below it.
  const quiet = piece('details');
  quiet.open = !!directory.querySelector('details')?.open;
  directory.replaceChildren();
  for (const item of sessions.filter((s) => view !== 'pending' || s.pending)) {
    const row = piece('div', '', 'session');
    const started = item.created ? ' · ' + clock(item.created) : '';
    const header = piece('div', '', 'line');
    const state = item.pending ? 'Review pending' : item.joined ? 'Live' : 'Invited';
    const badge = piece('span', '', 'badge ' + (item.pending ? 'pending' : item.joined ? 'live' : ''));
    badge.append(piece('span', '', 'dot' + (item.pending ? ' pending' : item.joined ? '' : ' off')), state);
    const name = item.title || item.device || item.links?.[0]?.title || item.step || 'Support session' + started;
    header.append(piece('strong', name), badge);
    row.append(
      header,
      piece(
        'small',
        [
          item.title && item.device,
          item.login && !workspace.local
            ? 'Opened by ' + (item.agentOf ? agentName('@' + item.login) : '@' + item.login)
            : '',
          item.step,
          item.percent != null ? item.percent + '%' : '',
          ...(item.transports || []).map((t) => transports[t] || t),
          item.files ? item.files + (item.files === 1 ? ' file' : ' files') : '',
        ]
          .filter(Boolean)
          .concat(ending(item))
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
    const move = button('Move', () => moveSession(item.key, item.frame, item.title || item.device), 'quiet');
    move.setAttribute('aria-label', 'Move ' + name + ' to a frame');
    // The link covers the whole card. The button sits above it.
    const enter = piece('a', 'Open session', 'enter');
    enter.href = '/?session#' + item.key;
    enter.target = '_blank';
    enter.rel = 'noreferrer';
    enter.setAttribute('aria-label', 'Open ' + name);
    enter.append(icon('arrow'));
    foot.append(tags, move, enter);
    row.append(foot);
    const old = !item.pending && item.expires - item.idle < Date.now() - 7 * 86400000;
    (old ? quiet : directory).append(row);
  }
  if (quiet.childElementCount) {
    quiet.prepend(piece('summary', 'Quiet for more than a week · ' + quiet.childElementCount));
    directory.append(quiet);
  }
  const work = el('frameWork');
  work.replaceChildren();
  const refs = new Map(
    workspace.rooms
      .filter((r) => r.frame === frame.id)
      .flatMap((r) => r.links || [])
      .map((r) => [r.number, r]),
  );
  if (frame.pr && !refs.has(frame.pr)) refs.set(frame.pr, { kind: 'pull', number: frame.pr, title: frame.name });
  for (const ref of refs.values()) {
    work.append(referenceLink(ref));
    if (ref.kind === 'pull' && !workspace.local) work.append(betaButton(frame.id, ref.number));
  }
  const revisions = el('revisions');
  revisions.replaceChildren();
  const history = piece('a', 'Frame history ↗', 'quiet');
  history.href = github + '/commits/main/frames/' + frame.id;
  history.target = '_blank';
  history.rel = 'noreferrer';
  if (!frame.draft) revisions.append(history);
  if (!frame.draft && !workspace.local && !el('githubView').hidden) void recentCommits(frame.id, history);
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
    const response = await asMaintainer('/revisions', { query: { frame: id } });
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
function reviewFrame() {
  const value = pendingFrame;
  pendingFrame = '';
  try {
    const data = JSON.parse(decodeURIComponent(value));
    const problem = piece('small', '', 'bad');
    sheet(
      'Save frame to Gather?',
      [
        ...(data.pr
          ? [piece('p', 'Gather will also import scripts from this PR. You’ll see the saved scripts after import.')]
          : []),
        piece('p', 'Team members will see this frame and its scripts. No files will be changed on GitHub.'),
        piece('pre', JSON.stringify(data, null, 2)),
        problem,
      ],
      [
        [
          'Save frame',
          async () => {
            try {
              const result = await asMaintainer('/workspace/frame', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify(data),
              });
              const reply = await result.json();
              if (!result.ok) {
                problem.textContent = reply.error;
                return false;
              }
              selected = reply.id;
              view = 'overview';
              await load();
              if (data.pr && reply.scripts?.length) {
                sheet(
                  'Saved scripts',
                  [
                    piece(
                      'p',
                      'These team scripts include any imported from the PR. A merged script with the same title takes priority.',
                    ),
                    piece('pre', JSON.stringify(reply.scripts, null, 2)),
                  ],
                  [['Done', undefined, 'primary']],
                );
                return false;
              }
            } catch {
              problem.textContent = 'Could not confirm the save. Refresh the workspace to check.';
              return false;
            }
          },
          'primary',
        ],
        ['Cancel', undefined, 'quiet'],
      ],
    );
  } catch {
    el('error').textContent = 'Invalid frame link.';
  }
}
async function load() {
  el('refresh').disabled = true;
  let status;
  el('error').replaceChildren();
  try {
    const res = await asMaintainer('/workspace', { cache: 'no-store' });
    status = res.status;
    if (!res.ok) throw Error();
    workspace = await res.json();
    out = false;
    // Refreshing the front page refreshes the count too.
    if (staff) void countReports();
    else member();
    try {
      // Nothing secret, but what follows shows the workspace.
      const list = await (await asMaintainer('/checks/index.json')).json();
      recipes = Array.isArray(list) ? list : [];
    } catch {
      recipes = [];
    }
    if (selected !== 'other' && !workspace.frames.some((f) => f.id === selected)) selected = workspace.frames[0].id;
    el('account').textContent = workspace.local ? 'Local workspace' : '@' + workspace.login;
    el('crumb').textContent = '';
    el('logout').hidden = workspace.local;
    el('verifyGitHub').hidden = !!workspace.local;
    el('total').textContent = workspace.frames.length;
    el('home').hidden = true;
    el('error').textContent = '';
    show('start');
    if (!document.getElementById('modelRenderer')) {
      const renderer = document.createElement('script');
      renderer.id = 'modelRenderer';
      renderer.type = 'module';
      renderer.src = '/frames/models.js';
      document.head.append(renderer);
    }
    drawFrames();
    drawDetail();
    if (pendingFrame) reviewFrame();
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
    const res = await asMaintainer('/integrations', { cache: 'no-store' });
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
// One reusable dialog. An action keeps it open by returning false.
function closeSheet() {
  const box = el('sheet');
  if (!box.hasAttribute('open')) return;
  if (box.close) box.close();
  else box.removeAttribute('open');
}
function sheet(title, body, actions) {
  // Something slow finished after they went to another tab.
  if (behind()) return;
  const box = el('sheet');
  el('sheetTitle').textContent = title;
  el('sheetBody').replaceChildren(...body);
  el('sheetActions').replaceChildren(
    ...actions.map(([label, handler, style = 'secondary']) =>
      button(
        label,
        async (e) => {
          const pressed = e.currentTarget;
          pressed.disabled = true;
          const stay = (await handler?.(pressed)) === false;
          pressed.disabled = false;
          if (!stay) closeSheet();
        },
        style,
      ),
    ),
  );
  if (box.showModal) {
    if (!box.open) box.showModal();
  } else box.setAttribute('open', '');
}
el('sheet').onclick = (e) => {
  if (e.target === el('sheet')) el('sheet').close();
};
// Enter in a field presses the main action rather than silently closing.
el('sheet').querySelector('form').onsubmit = (e) => {
  e.preventDefault();
  el('sheetActions').querySelector('.primary')?.click();
};
function field(label, input) {
  const wrap = piece('label', label);
  wrap.append(input);
  return wrap;
}
function textInput(value = '', placeholder = '', max = 90) {
  const input = piece('input', '');
  Object.assign(input, { value, placeholder, maxLength: max });
  return input;
}
const linkFor = (secret) => location.origin + '/#' + secret;
function linkRow(secret) {
  const input = textInput(linkFor(secret), '', 200);
  input.readOnly = true;
  input.onfocus = () => input.select();
  input.setAttribute('aria-label', 'Private link');
  const row = piece('div', '', 'linkrow');
  row.append(
    input,
    copyButton('Copy link', () => input.value),
  );
  return row;
}
function copyButton(label, value) {
  return button(label, async (e) => {
    const pressed = e.currentTarget;
    try {
      await navigator.clipboard.writeText(await value());
      pressed.textContent = 'Copied';
    } catch {
      pressed.textContent = 'Select and copy it';
    }
    setTimeout(() => (pressed.textContent = label), 2500);
  });
}
// Ask the room for a link, and wait for the snapshot that carries it.
async function issue(op, name) {
  const before = room[name];
  if (!send(op)) return;
  for (let i = 0; i < 40; i++) {
    if (room[name] && room[name] !== before) return room[name];
    await new Promise((resolve) => setTimeout(resolve, 100));
  }
}

el('create').onclick = async () => {
  if (selected === 'other') {
    const device = textInput('', 'Sonoff NSPanel Pro 86', 80),
      title = textInput('', 'First look: can we get in over USB?');
    const problem = piece('small', '', 'bad');
    sheet(
      'Start a session for a new device',
      [
        piece(
          'p',
          'For panels Glassworks doesn’t support yet. Everything works the same way, including device controls.',
        ),
        field('Device', device),
        field('What is it about? (optional)', title),
        problem,
      ],
      [
        [
          'Create session',
          async () => {
            if (!device.value.trim()) {
              problem.textContent = 'Give the device a name.';
              return false;
            }
            return open(await create({ device: device.value, title: title.value }));
          },
          'primary',
        ],
        ['Cancel', undefined, 'quiet'],
      ],
    );
    device.focus();
    return;
  }
  el('create').disabled = true;
  open(await create());
  el('create').disabled = false;
};
function open(res) {
  if (!res) return false;
  setKey(res.key);
  history.replaceState(null, '', address());
  show(null);
  listen();
}
el('rename').onclick = () => {
  const title = textInput(room.title, 'Loader won’t start after 4.10.0');
  sheet(
    'Name this session',
    [piece('p', 'Everyone in the session sees this name.'), field('Name', title)],
    [
      ['Save', () => void send({ op: 'title', text: title.value }), 'primary'],
      ['Cancel', undefined, 'quiet'],
    ],
  );
  title.select();
};
// Lists the catalog's frames. The server looks the choice up again and takes nothing else from here.
// `name` is what somebody called the session or its device, if anybody did. Only that stays its heading.
async function moveSession(session, current, name) {
  const body = piece('div', '', 'frames'),
    status = piece('small', '');
  status.setAttribute('role', 'alert');
  body.append(piece('p', 'Loading frames…'));
  const move = async () => {
    const picked = body.querySelector('input:checked')?.value;
    // The frame it's in already is a fine answer: that puts a list right that missed the last move.
    if (!picked) {
      status.textContent = 'Choose a frame first.';
      return false;
    }
    try {
      const res = await asMaintainer('/rooms/frame', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + session },
        body: JSON.stringify({ frame: picked }),
      });
      if (!res.ok) {
        status.textContent = (await res.json()).error;
        return false;
      }
    } catch {
      status.textContent = 'Could not move the session. Check your connection and try again.';
      return false;
    }
    // A room hears about it by itself. The workspace follows the session to where it went.
    if (room) return;
    selected = picked;
    view = 'overview';
    await load();
    // The list is new, so the button that opened this is gone. Go to the same one on the moved card.
    el('sheet').close?.();
    const card = [...el('directory').querySelectorAll('.session')].find((c) => c.querySelector('.enter')?.hash === '#' + session);
    // Nothing in a folded list can have the focus.
    const folded = card?.closest('details');
    if (folded) folded.open = true;
    card?.querySelector('button').focus();
  };
  sheet(
    'Move to a frame',
    [
      piece(
        'p',
        (name ? '“' + name + '” keeps its name,' : 'The session keeps its') +
          ' people, messages and files. Everyone in it sees the new frame.',
      ),
      body,
      status,
    ],
    [
      ['Move', move, 'primary'],
      ['Cancel', undefined, 'quiet'],
    ],
  );
  let frames;
  try {
    frames = workspace?.frames ?? (await (await asMaintainer('/workspace', { cache: 'no-store' })).json()).frames;
    frames = [...frames].sort((a, b) => a.name.localeCompare(b.name));
  } catch {
    body.replaceChildren(piece('p', 'Could not load the frames. Close this and try again.'));
    return;
  }
  const find = textInput('', 'Find a frame');
  find.type = 'search';
  find.setAttribute('aria-label', 'Find a frame');
  const list = piece('div', '', 'framelist');
  list.setAttribute('role', 'radiogroup');
  list.setAttribute('aria-label', 'Frames');
  for (const { id, name: label, status: stage } of [
    { id: 'other', name: 'No frame', status: 'a new device' },
    ...frames,
  ]) {
    const row = piece('label', ''),
      pick = document.createElement('input');
    Object.assign(pick, { type: 'radio', name: 'frame', value: id, checked: id === current });
    row.append(pick, piece('span', label));
    const note = id === current ? 'now' : stage === 'stable' ? '' : stage;
    if (note) row.append(piece('small', note));
    list.append(row);
  }
  const none = piece('p', 'No matching frames.');
  none.hidden = true;
  find.oninput = () => {
    const text = find.value.trim().toLowerCase();
    none.hidden = false;
    for (const row of list.children) {
      const match = row.children[1].textContent.toLowerCase().includes(text);
      if (match) none.hidden = true;
      // The chosen one stays in sight, and in reach of the arrow keys.
      row.hidden = !match && !row.firstChild.checked;
    }
  };
  list.onchange = () => {
    status.textContent = '';
    find.oninput();
  };
  // Browsers don't submit a form from a radio button here.
  list.onkeydown = (e) => {
    if (e.key !== 'Enter') return;
    e.preventDefault();
    el('sheetActions').querySelector('.primary').click();
  };
  body.replaceChildren(find, list, none);
  // Not the search field: on a phone that would open the keyboard over the list.
  list.querySelector('input:checked')?.focus();
}
el('move').onclick = () => moveSession(key, room.frame.id, room.title || room.typed);
el('end').onclick = () => {
  const count = room.files?.length || 0;
  sheet(
    'End this session for everyone?',
    [
      piece(
        'p',
        'This deletes the conversation' +
          (count ? ' and ' + count + (count === 1 ? ' file' : ' files') : '') +
          ' for everyone, right away. It can’t be undone. You can also just close this tab and come back within a month.',
      ),
      ...(room.files?.some((f) => f.target)
        ? [
            piece(
              'p',
              'Some of these files are backups from the panel. Make sure the owner has saved a copy first.',
              'notice',
            ),
          ]
        : []),
    ],
    [
      ...(room.joined ? [['Save report first', () => (saveReport(), false)]] : []),
      ['End session', () => void send({ op: 'end' }), 'danger'],
      ['Keep it open', undefined, 'quiet'],
    ],
  );
};
function saveText(name, text, type = 'text/markdown') {
  const a = document.createElement('a');
  a.href = URL.createObjectURL(new Blob([text], { type }));
  a.download = name;
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 30000);
}
function saveReport() {
  const chat = document.createElement('input');
  chat.type = 'checkbox';
  const choice = piece('label', '', 'choice');
  choice.append(chat, 'Include the Everyone conversation');
  const status = piece('small', '');
  const build = async () => {
    status.textContent = 'Reading the whole session…';
    try {
      const text = markdown(room, await loadAll(), { chat: chat.checked });
      status.textContent = '';
      return text;
    } catch (error) {
      status.textContent = 'Could not read the whole session. Check your connection and try again.';
      throw error;
    }
  };
  const name =
    'gather-' +
    called(room)
      .toLowerCase()
      .replace(/[^a-z0-9]+/g, '-')
      .slice(0, 50) +
    '.md';
  sheet(
    'Save a session report',
    [
      piece(
        'p',
        'A Markdown draft with every step, its commands, output and result, plus file checksums. Private messages and team notes are left out.',
      ),
      piece('p', 'Read it before you publish it. Filtering can miss a serial number or a network name.', 'notice'),
      choice,
      status,
    ],
    [
      [
        'Save file',
        async () => (
          await build().then(
            (text) => saveText(name, text),
            () => {},
          ),
          false
        ),
        'primary',
      ],
      [
        'Copy',
        async (b) => (
          await build()
            .then((t) => navigator.clipboard.writeText(t))
            .then(
              () => (b.textContent = 'Copied'),
              () => {},
            ),
          false
        ),
      ],
      ['Done', undefined, 'quiet'],
    ],
  );
}
el('report').onclick = saveReport;

async function addPhone() {
  const secret = await issue({ op: 'phone' }, 'phone');
  if (!secret) return;
  sheet(
    'Add your phone',
    [
      piece(
        'p',
        'Scan this with your phone’s camera to chat and send photos from it. Keep device controls open on this computer.',
      ),
      qrImage(linkFor(secret)),
      piece('small', 'Works once, for the next ten minutes. Don’t share it: it joins as you.'),
    ],
    [['Done', undefined, 'primary']],
  );
}
async function replaceOwner() {
  const show = (secret) =>
    sheet(
      'New owner link',
      [
        piece(
          'p',
          'Use this if the owner lost their tab or switched computers. The current owner stays connected until someone opens the new link, then their old browser is signed out.',
        ),
        linkRow(secret),
        piece('small', 'Works once. Everyone in the session can see that a new link was created.'),
      ],
      [
        ['Done', undefined, 'primary'],
        ['Cancel this link', () => void send({ op: 'reinvite', cancel: true }), 'quiet'],
      ],
    );
  if (room.reinvite) return show(room.reinvite);
  sheet(
    'Create a new owner link?',
    [piece('p', 'Whoever opens it becomes the owner and approves device steps. Send it only to the panel’s owner.')],
    [
      [
        'Create link',
        async () => {
          const secret = await issue({ op: 'reinvite' }, 'reinvite');
          if (secret) setTimeout(() => show(secret));
        },
        'primary',
      ],
      ['Cancel', undefined, 'quiet'],
    ],
  );
}
function askObservers() {
  const reason = textInput('', 'Another maintainer’s friend with the same panel wants to follow along', 300);
  const write = document.createElement('input');
  write.type = 'checkbox';
  const choice = piece('label', '', 'choice');
  choice.append(write, 'Let observers write in Everyone');
  sheet(
    'Add observers',
    [
      piece('p', 'Observers follow along without a panel or an account. The owner has to agree first.'),
      field('Who are they, and why?', reason),
      choice,
    ],
    [
      [
        'Ask the owner',
        () =>
          void send({
            op: 'ask',
            check: 'observers',
            chat: write.checked,
            reason: reason.value.trim() || 'We’d like to let a few people follow along.',
          }),
        'primary',
      ],
      ['Cancel', undefined, 'quiet'],
    ],
  );
  reason.focus();
}
function manageObservers() {
  const write = document.createElement('input');
  write.type = 'checkbox';
  write.checked = !!room.observers?.chat;
  // Widening what observers can do is the owner's call.
  write.disabled = room.role !== 'owner' && !write.checked;
  write.onchange = () => send({ op: 'observers', chat: write.checked });
  const choice = piece('label', '', 'choice');
  choice.append(write, 'Observers can write in Everyone');
  sheet(
    'Observers',
    [
      piece('p', 'Anyone with this link can watch the session. They never see private messages or files.'),
      linkRow(room.observe),
      choice,
    ],
    [
      ['Done', undefined, 'primary'],
      ['Remove observers', () => void send({ op: 'observers', off: true }), 'danger'],
    ],
  );
}

const invitations = {
  owner: [
    'Glassworks live support',
    () => 'Get help with your ' + room.frame.name,
    () =>
      (room.agentOf
        ? (room.local ? 'A maintainer’s agent' : agentName('@' + room.agentOf)) +
          ' opened this session for Glassworks to help'
        : (room.login && !room.local ? '@' + room.login + ' from Glassworks' : 'A Glassworks maintainer') +
          ' is ready to help') +
      ' with your panel. Joining opens a chat. It never gives anyone access to your device.',
    'Join chat',
  ],
  phone: [
    'Add this phone',
    () => 'Use this phone in your session',
    () => 'Chat and send photos from here. Keep device controls open on the computer the panel is plugged into.',
    'Add this phone',
  ],
  invite: [
    'Rejoin your session',
    () => 'Pick up where you left off',
    () =>
      'The conversation and files are still here. If the session is open in another browser, that one is signed out.',
    'Rejoin',
  ],
  observer: [
    'Observer invitation',
    () => 'Watch the ' + room.frame.name + ' session',
    () =>
      'Follow the shared conversation and device output as they happen.' +
      (room.chat ? ' You can write in Everyone too.' : ' You can read, not write.') +
      ' Everyone in the session can see that you’re here.',
    'Join as an observer',
  ],
};
function drawInvitation() {
  const kind = room.role === 'observer' ? 'observer' : room.via || 'owner';
  const [label, title, text, action] = invitations[kind];
  el('inviteKind').textContent = label;
  el('welcome').textContent = title();
  el('inviteText').textContent = text();
  el('join').textContent = action;
  el('inviteFacts').hidden = kind !== 'owner';
  el('nameField').hidden = kind === 'phone' || kind === 'invite';
  if (!el('myName').value) el('myName').value = recall('gather.name');
  show('invitation');
}
// Each seat is asked about once. One that is over stays off the list, also when the browser can't store that.
const checked = new Map();
function drawSeats() {
  const rows = seats.list().filter((seat) => checked.get(seat.key) !== 'over');
  el('seats').hidden = !rows.length;
  el('seatList').replaceChildren(
    ...rows.map((seat) => {
      // Only the server knows whether a session is really over.
      if (!checked.has(seat.key)) {
        checked.set(seat.key, 'asked');
        const headers = { Authorization: 'Bearer ' + seat.key };
        fetch('/seat', { cache: 'no-store', headers })
          .then(({ status }) => {
            if (status !== 410) return;
            checked.set(seat.key, 'over');
            seats.drop(seat.key);
            // Another tab may have a newer seat in this room by now. It gets the button instead.
            drawSeats();
          })
          .catch(() => {});
      }
      const row = button('', () => {
        setKey(seat.key);
        location.assign('/#' + seat.key);
        location.reload();
      });
      row.append(
        piece('span', seat.name || 'Session'),
        piece('small', 'Last open ' + new Date(seat.at).toLocaleString()),
      );
      return row;
    }),
  );
}

// Files can come from anyone, at any time, by button, paste or drop.
const textual = /\.(?:txt|log|json|xml|csv|md|conf|cfg|prop|dts|ini|rc|ya?ml)$/i;
async function offerFile(file) {
  if (!file || !room?.joined || !room.uploads || room.role === 'observer') return;
  const status = piece('small', '');
  const body = [];
  let blob = file,
    name = file.name || 'file',
    hint = 'This file is shared exactly as it is. Check it for passwords, serial numbers and addresses first.';
  try {
    if (/^image\/(?:jpeg|png|webp)$/.test(file.type)) {
      const kind = file.type === 'image/jpeg' ? 'photo' : 'screenshot';
      blob = await prepareFile(file, kind);
      name = name.replace(/\.[^.]*$/, '') + (kind === 'photo' ? '.jpg' : '.png');
      hint = 'Location and camera details are removed. Anything visible in the picture is shared.';
      releasePreview();
      const img = document.createElement('img');
      img.src = preview = URL.createObjectURL(blob);
      img.alt = 'Preview';
      img.className = 'preview';
      body.push(img);
    } else if ((textual.test(name) || /^text\//.test(file.type)) && file.size <= 5 * 1024 * 1024) {
      const text = await file.text();
      const filtered = redact(text);
      blob = new Blob([filtered], { type: 'text/plain' });
      hint =
        (filtered === text ? 'Nothing that looks like' : 'We hid what looked like') +
        ' an address, key or serial number' +
        (filtered === text ? ' was found' : '') +
        '. That check isn’t perfect, so read it before you share it.';
    }
  } catch (error) {
    el('feedback').textContent = error.message || 'Could not read that file.';
    return;
  }
  if (!blob.size || blob.size > 512 * 1024 * 1024) {
    el('feedback').textContent = 'Choose a file between 1 byte and 512 MiB.';
    return;
  }
  const readers =
    (room.role === 'owner' ? 'the maintainers' : 'the owner and maintainers') +
    (room.agent?.stage === 'connected' ? ' and Gather AI' : '');
  sheet(
    'Share this file?',
    [
      piece('strong', name + ' · ' + size(blob.size)),
      ...body,
      piece('p', hint),
      piece('p', 'Shared with ' + readers + '. Deleted when the session ends.', 'muted'),
      status,
    ],
    [
      [
        'Share',
        async () => {
          try {
            status.textContent = 'Checking the file…';
            const sha = await digest(blob);
            const res = await uploadBinary('share', blob, sha, name, (done) => {
              status.textContent = 'Sharing… ' + Math.round(done * 100) + '%';
            });
            if (!res.ok) throw Error();
          } catch {
            status.textContent = 'That didn’t go through. Check your connection and try again.';
            return false;
          }
        },
        'primary',
      ],
      ['Cancel', undefined, 'quiet'],
    ],
  );
}
el('attachFile').onclick = () => el('pickFile').click();
el('pickFile').onchange = async () => {
  const [file] = el('pickFile').files;
  await offerFile(file);
  el('pickFile').value = '';
};
el('message').onpaste = (e) => {
  const file = [...(e.clipboardData?.files || [])][0];
  if (!file || tab !== 'all') return;
  e.preventDefault();
  if (!noPrivateFiles()) void offerFile(file);
};
// Files go to everyone, so none is offered while the box is private.
const noPrivateFiles = () => {
  if (!aside) return false;
  el('feedback').textContent = 'Files are shared with everyone here. Switch to Everyone to share one.';
  return true;
};
el('scroller').onscroll = () => {
  const { scrollHeight, scrollTop, clientHeight } = el('scroller');
  if (!el('room').hidden && logTabs.includes(tab)) pinned = scrollHeight - scrollTop - clientHeight < 60;
};
window.addEventListener('resize', settle);
el('scroller').ondragover = (e) => {
  if (tab === 'all' && [...(e.dataTransfer?.types || [])].includes('Files')) e.preventDefault();
};
el('scroller').ondrop = (e) => {
  const file = e.dataTransfer?.files?.[0];
  if (!file || tab !== 'all') return;
  e.preventDefault();
  if (!noPrivateFiles()) void offerFile(file);
};
const thumbs = new Map();
// Pictures load while somebody can see the room, and leave the memory with their file.
function loadThumbs() {
  if (behind()) return;
  for (const { dataset } of el('feed').querySelectorAll('[data-thumb]:not([src])')) {
    const id = dataset.thumb;
    if (thumbs.has(id)) continue;
    const loading = downloadBinary(id)
      .then((res) => res.blob())
      .then((blob) => {
        if (thumbs.get(id) !== loading) return;
        const url = URL.createObjectURL(new Blob([blob], { type: 'image/*' }));
        thumbs.set(id, url);
        for (const img of document.querySelectorAll('[data-thumb="' + id + '"]')) img.src = url;
      })
      .catch(() => thumbs.get(id) === loading && thumbs.delete(id));
    thumbs.set(id, loading);
  }
}
function freeThumbs(files) {
  for (const [id, known] of thumbs) {
    if (files.some((f) => f.id === id)) continue;
    if (typeof known === 'string') URL.revokeObjectURL(known);
    thumbs.delete(id);
  }
}
function sharedFile(file) {
  const box = piece('div', '', 'attachment');
  if (file.image && room.role !== 'observer') {
    const img = document.createElement('img');
    img.alt = file.name;
    img.loading = 'lazy';
    const known = thumbs.get(file.id);
    if (typeof known === 'string') img.src = known;
    img.dataset.thumb = file.id;
    img.onload = settle;
    img.onclick = () => {
      const full = document.createElement('img');
      full.src = img.src;
      full.alt = file.name;
      full.className = 'full';
      sheet(
        file.name,
        [full],
        [
          ['Download', () => saveFile(file)],
          ['Close', undefined, 'primary'],
        ],
      );
    };
    box.append(img);
    return box;
  }
  const row = piece('div', '', 'row');
  row.append(icon('file'), piece('span', file.name), piece('small', size(file.size)));
  if (room.role !== 'observer') row.append(button('Download', () => saveFile(file), 'quiet'));
  box.append(row);
  return box;
}

// Enter sends, Shift+Enter adds a line, and the box grows with the text.
const message = el('message');
const fit = () => {
  message.style.height = 'auto';
  message.style.height = Math.min(message.scrollHeight, 180) + 'px';
};
message.oninput = fit;
message.onkeydown = (e) => {
  if (e.key !== 'Enter' || e.shiftKey || e.isComposing) return;
  e.preventDefault();
  el('chat').requestSubmit();
};
if (isKey(key)) listen();
else if (key) end('Invalid invitation.');
else load();
