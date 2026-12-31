// The Agent access tab: approve a coding agent by its code, and revoke the ones that have access.
import { part } from './uplight.mjs';
import { digest } from './kiln-report.mjs';

const find = (id) => document.getElementById(id);
const state = find('accessState'),
  approval = find('approval'),
  current = find('agents');
// What the page gives this tab: `fetch` for a maintainer's requests, `claim` for whose request it is, `until` when it is over,
// and `answered` once it is decided. Without it the tab is closed: it keeps nothing and shows nothing.
let host;
// The code from the link an agent gave out. Opening the link never approves anything.
let pending = '';
let asked = 0;
let expiry;
const code = (id) => id.slice(0, 6).toUpperCase() + ' · ' + id.slice(-6).toUpperCase();

async function update(body) {
  const response = await host.fetch('/maintainer-access', {
    method: body ? 'POST' : 'GET',
    cache: 'no-store',
    redirect: 'error',
    headers: { 'X-Gather': 'access', ...(body ? { 'Content-Type': 'application/json' } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  });
  if (!response.ok) throw Object.assign(Error(), { status: response.status });
  return response.json();
}
function control(text, action, cls = 'strong', keepAsk = false) {
  const b = part('button', text, cls);
  b.type = 'button';
  b.onclick = async () => {
    b.disabled = true;
    try {
      const result = await update(action);
      if (result) show(result, keepAsk);
    } catch (e) {
      const why = 'Approval expired or unavailable. Check your agent and try again.';
      // Gather says that this request can't be approved any more. Without an answer it may still be.
      if (action.op === 'authorize' && e.status === 409) drop(why);
      else state.textContent = why;
    } finally {
      b.disabled = false;
    }
  };
  return b;
}
// Only this browser forgets the request. It was never approved, and Gather drops it after five minutes.
function drop(why) {
  pending = '';
  clearTimeout(expiry);
  approval.replaceChildren();
  approval.hidden = true;
  state.textContent = why;
  host.answered();
}
function dismiss() {
  const b = part('button', 'Don’t authorize', 'ghost');
  b.type = 'button';
  b.onclick = () => drop('Not authorized. The agent has no access.');
  return b;
}
function show(data, ask) {
  approval.replaceChildren();
  current.replaceChildren();
  approval.hidden = true;
  current.hidden = true;
  clearTimeout(expiry);
  if (!data) return;
  // Somebody else signed in since this request was opened. It isn't theirs to answer.
  if (pending && !host.claim(data.login)) pending = '';
  // The code on screen and the one the button approves are the same value.
  const id = pending;
  const agents = Array.isArray(data.agents) ? data.agents : data.active ? [data.active] : [];
  state.textContent = data.revoked && !agents.length ? 'Agent access revoked.' : 'Signed in as ' + data.login;
  if (agents.length) {
    current.hidden = false;
    current.append(
      part('h2', agents.length === 1 ? 'Authorized agent' : `Authorized agents (${agents.length})`),
      part('p', 'Access stays until you revoke it or sign out. Threads sharing a local Gather state directory use the same permission. Up to 10 agents can stay authorized at once.'),
    );
    const list = part('div', '', 'agents');
    for (const agent of agents) {
      const row = part('div');
      row.append(part('pre', code(agent)), control('Revoke', { op: 'revoke', id: agent }, 'ghost', ask));
      list.append(row);
    }
    current.append(list);
    if (agents.length > 1) {
      current.append(control('Revoke all agents', { op: 'revoke' }, 'strong', ask));
    }
  }
  if (agents.includes(id)) {
    pending = '';
    host.answered();
  }
  if (ask && digest(id) && !agents.includes(id)) {
    approval.hidden = false;
    approval.append(
      part('h2', 'Authorize this coding agent?'),
      part('pre', code(id)),
      part(
        'p',
        'Compare this code with the one in your agent. Only continue if you requested access and the codes match.',
      ),
      part(
        'p',
        agents.length >= 10
          ? 'You already have 10 authorized agents. Authorizing this one will revoke the oldest agent below.'
          : 'You can keep up to 10 coding agents authorized across different machines or environments. The request expires in five minutes.',
      ),
      part('p', 'Once authorized, it keeps access until you revoke it or sign out.'),
    );
    const answers = part('div', '', 'answers');
    answers.append(control('Authorize as maintainer', { op: 'authorize', id }), dismiss());
    approval.append(answers);
    expiry = setTimeout(
      () => drop('This request has expired. Ask your agent for a new one.'),
      Math.max(0, host.until() - Date.now()),
    );
  } else if (!agents.length && !data.revoked) {
    state.append(part('p', 'No agent is connected to this login. Use gather_access to start from your coding agent.'));
  }
}
// Called each time the tab opens. `request` is set when a link from an agent brought them here.
export async function open(page, request) {
  host = page;
  const turn = ++asked;
  if (request !== pending) {
    // Another code never slips under a button that is already on screen.
    pending = request;
    approval.replaceChildren();
    approval.hidden = true;
  }
  try {
    const data = await update();
    if (data && turn === asked) show(data, true);
  } catch {
    if (turn === asked) state.textContent = 'Couldn’t verify your login. Refresh to try again.';
  }
}
// The sign-in ended. Nothing that was still on its way arrives any more.
export function clear() {
  host = undefined;
  pending = '';
  asked++;
  show(null);
  state.textContent = 'Checking your maintainer sign-in…';
}
