import { part, themeControl } from './uplight.mjs';
import { digest, maxBoot, optionsFor, reportId } from './kiln-report.mjs';
import { installs } from './install-trends.mjs';

const view = document.getElementById('view');
const status = document.getElementById('state');
const reload = document.getElementById('refresh');
themeControl(document.getElementById('theme'));
const date = (at) => new Date(at).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' });
const flags = { new: 'New', opened: 'Opened', waiting: 'Waiting', updated: 'Updated', replied: 'Replied' };
const questions = {
  blocks: [
    'Check for a repeated device tree',
    'Compare the extra region with the device tree in the same boot image. Only the result comes back.',
  ],
  logo: [
    'Check for a second startup logo',
    'Look for logo_kernel.bmp in the local resource table. The image stays on the owner’s computer.',
  ],
  compare: [
    'Compare with a known build',
    'Provide a SHA-256 from a public reference boot image. The owner returns only a match or difference.',
  ],
  checksum: [
    'Request the boot checksum',
    'Use only to identify a specific boot image across reports. The owner can review the checksum first.',
  ],
  boot: [
    'Request the original boot image',
    'Use only when the exact bytes are needed to reproduce this issue. The owner must approve the unredacted file separately.',
  ],
};
const outcomes = {
  blocks: {
    present: 'A copy of the device tree follows the boot blocks.',
    absent: 'No matching copy was found after the boot blocks.',
    unknown: 'The device tree check was inconclusive.',
  },
  logo: {
    present: 'The resource table contains logo_kernel.bmp.',
    absent: 'No logo_kernel.bmp entry.',
    unknown: 'The logo table could not be read.',
  },
  compare: { same: 'The image matches the reference.', different: 'The image differs from the reference.' },
};

let current = '';
const chosen = { frame: '', version: '' };
let generation = 0;
let expireTimer;
function button(label, fn, cls) {
  const b = part('button', label, cls);
  b.type = 'button';
  b.onclick = async () => {
    if (b.disabled) return;
    b.disabled = true;
    const before = generation;
    try {
      await fn();
    } catch (e) {
      if (before === generation) failure(e);
    } finally {
      b.disabled = false;
    }
  };
  return b;
}
function block(title) {
  const box = part('div', '', 'block');
  box.append(part('h2', title));
  return box;
}

async function api(path, action, binary = false) {
  if (path !== '' && !/^\/[0-9a-f]{32}(?:\/boot)?$/.test(path)) throw Error('Invalid receipt reference');
  // nosemgrep: rules_lgpl_javascript_ssrf_rule-node-ssrf -- fixed same-origin route plus a validated receipt id, redirects disabled
  const r = await fetch('/kiln-reports' + path, {
    method: action ? 'POST' : 'GET',
    cache: 'no-store',
    credentials: 'same-origin',
    redirect: 'error',
    headers: { 'X-Gather': 'inbox', ...(action ? { 'Content-Type': 'application/json' } : {}) },
    body: action ? JSON.stringify(action) : undefined,
  });
  if (!r.ok) throw Object.assign(Error('Report not available'), { status: r.status });
  return binary ? r : r.json();
}

function failure(e) {
  if (e.status === 401 || e.status === 403) {
    view.replaceChildren();
    const sign = part('a', 'Sign in to Gather');
    sign.href = '/auth/login';
    status.replaceChildren('Maintainer access is required. ', sign);
    return;
  }
  if (e.status === 410) {
    view.replaceChildren(button('Back to inbox', list, 'link'));
    status.textContent = 'This report has expired or was deleted.';
    return;
  }
  status.textContent =
    e.status === 409
      ? 'The report changed. Refresh to see the latest request or transfer.'
      : e.status === 400
        ? 'Check the reply or reference, and leave out private details.'
        : 'Couldn’t confirm the request. Refresh before trying again.';
}

async function download(report) {
  const r = await api('/' + report.id + '/boot', null, true);
  const bytes = await r.arrayBuffer();
  const sha = Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', bytes)), (b) =>
    b.toString(16).padStart(2, '0'),
  ).join('');
  if (
    bytes.byteLength > maxBoot ||
    bytes.byteLength !== report.items.find((i) => i.kind === 'boot')?.size ||
    sha !== r.headers.get('X-SHA256') ||
    current !== report.id ||
    report.expires <= Date.now()
  )
    throw Error('File check failed');
  const a = part('a');
  a.download = 'boot.img';
  a.href = URL.createObjectURL(new Blob([bytes], { type: 'application/octet-stream' }));
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 60_000);
  status.textContent = 'File verified. Keep it private and delete your copy when the investigation ends.';
}

async function change(report, action) {
  const before = generation;
  const updated = await api('/' + report.id, action);
  if (before === generation) display(updated);
}
function offered(report, kind, primary) {
  const box = part('div', '', 'block');
  const [label, why] = questions[kind];
  box.append(part('b', label), part('p', why));
  let input;
  if (kind === 'compare') {
    input = part('input');
    input.type = 'text';
    input.maxLength = 64;
    input.autocomplete = 'off';
    const prompt = part('label', 'SHA-256 of reference boot.img');
    prompt.append(input);
    box.append(prompt);
  }
  const ask = async () => {
    const reference = input?.value.trim().toLowerCase();
    if (input && !digest(reference)) {
      status.textContent = 'Provide a full SHA-256 from the reference boot image.';
      input.focus();
      return;
    }
    await change(report, { op: 'ask', kind, reference });
  };
  box.append(
    button(
      kind === 'boot' ? 'Ask for boot.img' : kind === 'checksum' ? 'Ask for checksum' : 'Ask for local check',
      ask,
      primary ? 'strong' : '',
    ),
  );
  return box;
}

function requestChoices(report) {
  if (report.request) {
    const box = block('Waiting for the owner');
    box.append(
      part('p', questions[report.request.kind][0]),
      part('small', 'The owner can decline. Refresh to check for a response.'),
    );
    if (report.request.reference) box.append(part('pre', report.request.reference));
    return box;
  }
  const options = optionsFor(report);
  if (!options.length)
    return part(
      'p',
      report.copy === 'none'
        ? 'No file requests are available for this failure.'
        : 'Use the evidence above or reply to the owner.',
    );
  const box = block('What would change your next step?');
  box.append(
    part(
      'p',
      report.copy === 'temporary'
        ? 'The owner may still have the temporary copy. Only a local check is available.'
        : 'Ask for one item at a time. Use the smallest item that can answer the question.',
    ),
  );
  if (!report.items.length) box.append(offered(report, options.shift(), true));
  if (options.length) {
    const more = part('details');
    more.append(part('summary', report.items.length ? 'Ask a different question' : 'Other questions'));
    for (const k of options) more.append(offered(report, k, false));
    box.append(more);
  }
  return box;
}

function replyBox(report) {
  if (report.reply) {
    const box = block('Your reply');
    box.append(part('p', report.reply.text, 'body'), part('small', date(report.reply.at)));
    return box;
  }
  const box = block('Reply privately');
  const label = part('label', 'Message for the owner');
  const input = part('textarea');
  input.maxLength = 1200;
  input.placeholder = 'What did you learn? What should they do next?';
  label.append(input);
  box.append(
    label,
    part(
      'small',
      report.request
        ? 'A reply closes the pending request. It cannot interrupt an upload.'
        : 'A reply closes further requests. Leave out personal details.',
    ),
  );
  box.append(
    button(
      'Send reply',
      async () => {
        if (!input.value.trim()) return input.focus();
        await change(report, { op: 'reply', text: input.value.trim() });
      },
      'strong',
    ),
  );
  return box;
}

// They see the same on their receipt. A reply is there for them either way.
const mails = {
  on: 'Gather emails them about a reply they haven’t seen.',
  sent: 'Emailed about a reply.',
  failed: 'The last email didn’t go out.',
  bounced: 'This address doesn’t take email.',
  stopped: 'They stopped the emails.',
  off: 'Email isn’t set up here, so they get none.',
};

function display(r) {
  clearTimeout(expireTimer);
  current = r.id;
  generation++;
  status.textContent = '';
  expireTimer = setTimeout(
    () => {
      generation++;
      current = '';
      failure({ status: 410 });
    },
    Math.max(0, r.expires - Date.now()),
  );
  const columns = part('div', '', 'columns'),
    facts = part('div', '', 'stack'),
    aside = part('aside', '', 'stack');
  const source = block('What Kiln observed');
  source.append(part('pre', r.body));
  if (r.excerpt) source.append(part('h3', 'Reviewed log excerpt'), part('pre', r.excerpt));
  if (r.note) source.append(part('h3', 'Owner’s note'), part('p', r.note, 'body'));
  if (r.contact) source.append(part('h3', 'Contact'), part('p', r.contact, 'body'));
  if (Object.hasOwn(mails, r.mail ?? '')) source.append(part('p', mails[r.mail]));
  facts.append(source);
  for (const item of r.items) {
    const box = block(questions[item.kind][0]);
    if (item.declined) box.append(part('p', 'The owner declined this request.'));
    else if (item.gone) box.append(part('p', 'Shared, then deleted 24 hours after the upload.'));
    else if (item.kind === 'boot') {
      box.append(
        part('p', 'Approved by the owner · ' + item.size.toLocaleString() + ' bytes'),
        button('Download boot.img', () => download(r)),
      );
    } else if (item.kind === 'checksum') box.append(part('pre', item.value));
    else box.append(part('p', outcomes[item.kind][item.value]));
    box.append(part('small', date(item.at)));
    facts.append(box);
  }
  if (!r.reply) facts.append(requestChoices(r));
  const visibility = block('Access and expiry');
  visibility.append(
    part(
      'p',
      'Only the owner, signed-in maintainers and their authorized coding agents. Room invitations give no access.',
    ),
    part('p', 'Deleted ' + date(r.expires) + '. Downloaded copies cannot be recalled.'),
  );
  aside.append(replyBox(r), visibility);
  columns.append(facts, aside);
  view.replaceChildren(
    button('← Private inbox', list, 'link'),
    part('h1', r.title),
    part('p', 'Received ' + date(r.created)),
    columns,
  );
}

async function list() {
  clearTimeout(expireTimer);
  current = '';
  const before = ++generation;
  status.textContent = 'Opening the private inbox…';
  view.replaceChildren();
  const rows = await api('');
  if (before !== generation) return;
  status.textContent = '';
  const box = part('div', '', 'list');
  for (const row of rows) {
    if (!reportId(row.id)) continue;
    const b = button('', () => openReport(row.id), 'row');
    const summary = part('span', '', 'summary');
    summary.append(part('b', row.frame), part('small', row.subject));
    b.append(part('span', flags[row.status], 'flag ' + row.status), summary, part('time', date(row.created)));
    box.append(b);
  }
  if (!rows.length) box.append(part('p', 'No active reports. An owner can send one from a stopped install in Kiln.'));
  view.replaceChildren(
    part('h1', 'Kiln reports'),
    part('p', 'Private reports expire a week after delivery, or later if we wrote in the last three days. Boot images are deleted after 24 hours. No session is needed.'),
    box,
  );
  if (rows.length)
    expireTimer = setTimeout(
      () => {
        void list().catch(failure);
      },
      Math.max(100, Math.min(...rows.map((r) => r.expires)) - Date.now()),
    );
}
async function openReport(id) {
  const before = ++generation;
  const report = await api('/' + id);
  if (before === generation) display(report);
}
async function route() {
  const trends = location.hash === '#installs';
  let before = generation;
  for (const a of document.querySelectorAll('nav a')) {
    if (a.hash === (trends ? '#installs' : '#inbox')) a.setAttribute('aria-current', 'page');
    else a.removeAttribute('aria-current');
  }
  try {
    if (!trends) return await list();
    clearTimeout(expireTimer);
    before = ++generation;
    current = '';
    // A refresh keeps the last counts on screen until the new ones arrive.
    if (!view.querySelector('.results')) view.replaceChildren();
    status.textContent = 'Loading shared installs…';
    const response = await fetch('/kiln-stats', {
      headers: { 'X-Gather': 'inbox' },
      cache: 'no-store',
      redirect: 'error',
    });
    if (!response.ok) throw Object.assign(Error('Counts unavailable'), { status: response.status });
    const totals = await response.json();
    if (before === generation) {
      status.textContent = '';
      installs(view, totals, chosen);
    }
  } catch (e) {
    if (trends && before !== generation) return;
    if (trends) view.replaceChildren();
    failure(e);
  }
}
reload.onclick = () => {
  void (current ? openReport(current) : route()).catch(failure);
};
addEventListener('hashchange', () => {
  void route();
});
void route();
