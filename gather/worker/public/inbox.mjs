// The Inbox tab: private Kiln reports, with the list beside the open one, and the shared install counts.
import { part } from './uplight.mjs';
import { repository } from './public-issue.mjs';
import { atTime, digest, maxBoot, maxReports, open as canWrite, optionsFor, renews, reportId } from './kiln-report.mjs';
import { installs } from './install-trends.mjs';

const root = document.getElementById('inbox');
const view = document.getElementById('kilnView');
const status = document.getElementById('kilnState');
const box = document.getElementById('kilnList');
const date = (at) => new Date(at).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' });
const issueLink = (number) => {
  const a = part('a', '#' + number + ' on GitHub ↗', 'link');
  a.href = 'https://github.com/' + repository + '/issues/' + number;
  a.target = '_blank';
  a.rel = 'noreferrer';
  return a;
};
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

// What the page gives this tab: `fetch` for a maintainer's requests, `unread` for the count in the header. Without it the
// tab is closed: it keeps nothing, shows nothing and asks for nothing.
let host;
let current = '';
let trends = false;
let rows = [];
// What the right side shows: a report's id, `intro`, `installs`, or nothing yet.
let shown = '';
// Something happened to the open report while another tab was in front. The message waits until they are back.
let news = false;
// A reply somebody is still writing stays with its report, whatever else they open.
const drafts = new Map();
const chosen = { frame: '', version: '' };
let generation = 0;
// The report that was asked for last, and the generation it was asked in.
let wanted = { id: '', turn: 0 };
let listing = 0;
/** They stop the timer for the open report's end, and for the next end in the list. */
let stopExpiry = () => {};
/** The open report's end, while it waits for the one somebody is on the way to. */
let overdue;
/** Whether another report was asked for and isn't here yet. */
const leaving = (id) => wanted.turn === generation && wanted.id !== id;
let stopList = () => {};
/**
 * When to look again at something that ends then. Gather just gave it to us, so if that is over already, this computer's clock
 * runs ahead. It would ask again and again at once.
 */
const notPast = (time) => (time > Date.now() ? time : Date.now() + 30_000);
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

/** Why an answer by email was dropped (`dropped` in the Worker's inbox.mjs), after its number. */
const reasons = {
  sender: 'from an address other than the one we wrote to',
  from: 'without one clear sender',
  checks: 'didn’t pass the sender checks',
  automatic: 'sent automatically',
  own: 'from our own domain',
};
/** While Gather can't read answers by email: since when, and how many were given up. And how many it dropped. */
let unread = null;
function unreadNotice({ since, lost, last, above, aboveLast, dropped }) {
  const now = since ? `Gather can’t read answers by email since ${date(since)}: Resend refuses its key. Set a new RESEND_READ_KEY.` : '';
  const many = lost === 1 ? '1 answer by email wasn’t read' : `${lost} answers by email weren’t read`;
  const before = lost ? `${many}, the last one on ${date(last)}. Resend keeps them for 30 days: replay their events there, under Webhooks.` : '';
  const some = above === 1 ? '1 answer by email came' : `${above} answers by email came`;
  const full = above
    ? `${some} when Resend’s quota was used up, the last one on ${date(aboveLast)}, and Resend doesn’t let us read ${above === 1 ? 'it' : 'them'}. That may take a bigger plan. Then replay the events there, under Webhooks, within 30 days.`
    : '';
  const counts = Object.entries(dropped ?? {});
  const total = counts.reduce((sum, [, n]) => sum + n, 0);
  const why = counts.map(([name, n]) => `${n} ${reasons[name] ?? 'for another reason'}`).join(', ');
  const gone = total ? `${total === 1 ? '1 answer by email was' : `${total} answers by email were`} dropped in the last 30 days: ${why}.` : '';
  return part('p', [now, before, full, gone].filter(Boolean).join(' '), 'unread');
}
async function api(path, action, binary = false) {
  if (path !== '' && !/^\/[0-9a-f]{32}(?:\/boot)?$/.test(path)) throw Error('Invalid receipt reference');
  const r = await host.fetch('/kiln-reports', {
    item: path,
    method: action ? 'POST' : 'GET',
    cache: 'no-store',
    credentials: 'same-origin',
    redirect: 'error',
    headers: { 'X-Gather': 'inbox', ...(action ? { 'Content-Type': 'application/json' } : {}) },
    body: action ? JSON.stringify(action) : undefined,
  });
  if (!r.ok) throw Object.assign(Error('Report not available'), { status: r.status });
  if (path === '' && !action) unread = JSON.parse(r.headers?.get('X-Unread-Answers') ?? 'null');
  return binary || r.status === 204 ? r : r.json();
}

function close(stop = true) {
  stopExpiry();
  if (stop) generation++;
  current = '';
  root.classList.remove('reading');
}
// The open report is gone. Nothing of it stays, also when another tab is in front.
function forget() {
  // Somebody may already be on the way to another report, or to the install counts. That goes on.
  close(!trends && (wanted.turn !== generation || wanted.id === current));
  if (trends) return;
  intro();
  status.textContent = 'This report has expired or was deleted.';
  news = root.hidden;
}
function failure(e, id = current) {
  if (e.status === 410) {
    drafts.delete(id);
    forget();
    void list();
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
  if (action.op === 'reply') drafts.delete(report.id);
  if (before === generation) display(updated);
  void list();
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
    if (!canWrite(report)) return [box];
    return [box, replyForm(report)];
  }
  return [replyForm(report)];
}

function replyForm(report) {
  const box = block('Reply privately');
  const label = part('label', 'Message for the owner');
  const input = part('textarea');
  input.maxLength = 1200;
  input.placeholder = 'What did you learn? What should they do next?';
  input.value = drafts.get(report.id) || '';
  input.oninput = () => (input.value ? drafts.set(report.id, input.value) : drafts.delete(report.id));
  label.append(input);
  box.append(
    label,
    part(
      'small',
      report.request
        ? 'A reply closes the pending request. It cannot interrupt an upload.'
        : `A reply closes further requests${report.answers ? ' until the owner answers' : ''}. Leave out personal details.`,
    ),
    part('small', `If they left an email address, your reply is also emailed there.${report.answers ? ' Most of them can answer that email.' : ''}`),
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

// One part of the conversation by email: what the owner answered, or a reply of ours from before that.
function message({ from, text, cut, files, at }) {
  const box = block(from === 'owner' ? 'Owner’s answer by email' : 'Our reply before');
  if (text) box.append(part('p', text, 'body'));
  if (cut) box.append(part('p', 'Only the beginning was kept.'));
  if (files) box.append(part('p', files === 1 ? '1 attachment wasn’t kept.' : files + ' attachments weren’t kept.'));
  box.append(part('small', date(at)));
  return box;
}

// They see the same on their receipt. A reply is there for them either way.
const mails = {
  on: 'Gather emails them a reply or question they haven’t seen.',
  sent: 'Emailed about a reply.',
  failed: 'The last email didn’t go out.',
  refused: 'We can’t email this address.',
  stopped: 'They stopped the emails.',
  off: 'Email isn’t set up here, so they get none.',
};

const unmailed = (r) =>
  `Your last message wasn’t emailed. A report gets five emails${r.answers ? ' until its owner answers by email' : ''}. They can still read it in Kiln.`;

function display(r) {
  stopExpiry();
  overdue = undefined;
  current = shown = r.id;
  generation++;
  status.textContent = '';
  if (!canWrite(r)) drafts.delete(r.id);
  // An expired report leaves the page too, also while another tab is open.
  const ends = () => {
    // Its owner may have used it meanwhile, and then it's still there.
    if (renews(r)) {
      if (leaving(r.id)) overdue = ends;
      else if (!trends) void read(r.id);
      return;
    }
    if (!trends) return failure({ status: 410 });
    drafts.delete(r.id);
    current = '';
  };
  stopExpiry = atTime(notPast(r.expires), ends);
  const columns = part('div', '', 'columns'),
    facts = part('div', '', 'stack'),
    aside = part('aside', '', 'stack');
  const source = block('What Kiln observed');
  source.append(part('pre', r.body));
  if (r.excerpt) source.append(part('h3', 'Reviewed log excerpt'), part('pre', r.excerpt));
  if (r.note) source.append(part('h3', 'Owner’s note'), part('p', r.note, 'body'));
  if (r.contact) source.append(part('h3', 'Contact'), part('p', r.contact, 'body'));
  const mailed = r.unmailed ? unmailed(r) : Object.hasOwn(mails, r.mail ?? '') && mails[r.mail];
  if (mailed) source.append(part('p', mailed));
  facts.append(source);
  for (const item of [...r.items, ...(r.messages ?? [])].sort((a, b) => a.at - b.at)) {
    if (item.from) {
      facts.append(message(item));
      continue;
    }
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
  if (canWrite(r)) facts.append(requestChoices(r));
  if (r.issue) facts.append(publicIssue(r));
  const visibility = block('Access and expiry');
  visibility.append(
    part(
      'p',
      'Only the owner, signed-in maintainers and their authorized coding agents. Room invitations give no access.',
    ),
    part(
      'p',
      'Deleted ' + date(r.expires) + (renews(r) ? ', a month after the last activity. Reading it here doesn’t count.' : '.') + ' Downloaded copies cannot be recalled.',
    ),
  );
  visibility.append(removal(r));
  aside.append(...replyBox(r), visibility);
  columns.append(facts, aside);
  const back = part('button', '← All reports', 'link back');
  back.type = 'button';
  back.onclick = () => {
    const id = current;
    close();
    intro();
    drawList();
    box.querySelector('[data-id="' + id + '"]')?.focus();
  };
  const received = ['Received ' + date(r.created), r.reference, r.unlisted && 'New device: it isn’t in our list yet'];
  view.replaceChildren(back, part('h1', r.title), part('p', received.filter(Boolean).join(' · ')), columns);
  mark();
}

/** The public issue about a report whose owner saw what it says. Nothing of the report goes in it. */
function publicIssue(r) {
  const { state, number, down } = r.issue;
  const box = block('Public issue');
  const open = (label) => button(label, () => change(r, { op: 'issue' }));
  if (number) {
    const what = {
      open: 'Open. It counts every report of this problem.',
      completed: canWrite(r) ? 'Closed as fixed. Its owner wasn’t told yet: reply to them here.' : 'Closed as fixed.',
      ended: 'Closed without a fix. There is no new one for this problem.',
    };
    box.append(part('p', what[state]), issueLink(number));
  } else if (state === 'waits')
    box.append(
      part('p', down ? 'Not opened yet: GitHub didn’t answer. Gather tries again by itself.' : 'Not opened yet. It opens in a minute, or later if there were 3 new ones this hour or 10 today.'),
      open(down ? 'Try again now' : 'Open it now'),
    );
  else box.append(part('p', 'This report has no known cause or is mostly about its owner’s own setup, so none opens by itself. It would say exactly this:'), part('pre', r.issueText.title + '\n\n' + r.issueText.body), open('Open a public issue'));
  return box;
}

/** Deletes a report after one more press, for its owner too. */
function removal(r) {
  const box = part('div', '', 'removal');
  const ask = button('Delete report', () => {
    const now = button('Delete now', async () => {
      await api('/' + r.id, { op: 'delete' });
      drafts.delete(r.id);
      if (current === r.id) {
        forget();
        if (!trends) status.textContent = 'The report is deleted.';
      }
      void list();
    });
    const keep = button('Keep it', () => box.replaceChildren(ask));
    box.replaceChildren(part('p', 'Delete this report for its owner too? They aren’t told, and it can’t be undone.'), now, keep);
    keep.focus();
  });
  box.append(ask);
  return box;
}

function intro() {
  shown = 'intro';
  status.textContent = '';
  view.replaceChildren(
    part('h1', 'Kiln reports'),
    // How long a report stays is the server's to say, so each one shows its own date.
    part('p', 'Private reports are deleted after a while, and each one shows when. No session is needed.'),
  );
}
const mark = () => {
  for (const row of box.querySelectorAll('.row')) row.setAttribute('aria-current', String(row.dataset.id === current));
};
// For a long list, or a reference somebody mentions. It stays the same field, so a refresh doesn't take what's in it.
const find = part('input', '', 'find');
find.type = 'search';
find.placeholder = 'Find a reference or device';
find.setAttribute('aria-label', find.placeholder);
find.oninput = () => {
  const words = find.value.trim().toLowerCase();
  for (const row of box.querySelectorAll('.row')) row.parentElement.hidden = !(row.textContent + ' ' + row.dataset.frame).toLowerCase().includes(words);
};
/** Its public issue in a few words. */
const issueOf = ({ issue, status }) =>
  issue?.state === 'waits' ? 'Issue not opened yet' : issue?.state === 'completed' && status !== 'replied' ? `#${issue.number} fixed, not told yet` : issue?.number && '#' + issue.number;
function drawList() {
  const finding = document.activeElement === find;
  const focused = box.contains(document.activeElement) && document.activeElement.dataset.id;
  box.replaceChildren(
    ...rows.map((row) => {
      const b = part('button', '', 'row');
      b.type = 'button';
      b.dataset.id = row.id;
      b.onclick = () => void read(row.id);
      const summary = part('span', '', 'summary');
      const about = [row.reference, row.works && 'It works', row.unlisted && 'New device', issueOf(row)].filter(Boolean).join(' · ');
      // Its id isn't shown, but somebody may look for it.
      b.dataset.frame = row.frame;
      summary.append(part('b', row.title ?? row.frame), part('small', row.subject), ...(about ? [part('small', about)] : []));
      b.append(part('span', flags[row.status], 'flag ' + row.status), part('time', date(row.created)), summary);
      const item = part('div');
      item.role = 'listitem';
      item.append(b);
      return item;
    }),
  );
  if (rows.length > 5 || find.value) {
    box.prepend(find);
    find.oninput();
    if (finding) find.focus();
  }
  if (!rows.length)
    box.append(part('p', 'No active reports. An owner can send one from any step in Kiln.'));
  if (rows.length > maxReports * 0.75)
    box.prepend(part('p', `The inbox holds ${rows.length.toLocaleString()} of ${maxReports.toLocaleString()} reports. Once it’s full, it takes no new ones.`, 'unread'));
  if (unread) box.prepend(unreadNotice(unread));
  if (focused) box.querySelector('[data-id="' + focused + '"]')?.focus();
  mark();
}

// `quiet` is for a refresh nobody asked this tab for, so nobody has to read that it failed.
async function list(quiet = false) {
  if (!host) return;
  const before = ++listing;
  try {
    const found = await api('');
    if (before !== listing) return;
    rows = found.filter((row) => reportId(row.id));
    host.unread(rows);
    for (const id of drafts.keys()) if (!rows.some((row) => row.id === id)) drafts.delete(id);
    const gone = !!current && !rows.some((row) => row.id === current);
    if (gone) forget();
    drawList();
    stopList();
    if (rows.length)
      stopList = atTime(notPast(rows.reduce((first, r) => Math.min(first, r.expires), Infinity)), () => void list());
    return !gone;
  } catch (e) {
    if (before === listing && !quiet) failure(e);
  }
}
async function read(id) {
  const before = ++generation;
  wanted = { id, turn: before };
  try {
    const report = await api('/' + id);
    if (before !== generation) return;
    const other = shown !== id;
    display(report);
    // On a phone the report takes the place of the list.
    root.classList.add('reading');
    if (other) {
      window.scrollTo(0, 0);
      const title = view.querySelector('h1');
      title.tabIndex = -1;
      title.focus({ preventScroll: true });
    }
    void list();
  } catch (e) {
    if (before !== generation) return;
    wanted.id = current;
    failure(e, id);
    // The one that is still open may have ended meanwhile.
    const late = overdue;
    overdue = undefined;
    if (current) late?.();
  }
}
async function counts() {
  const before = ++generation;
  // A refresh keeps the last counts on screen until the new ones arrive.
  if (shown !== 'installs') view.replaceChildren();
  shown = 'installs';
  status.textContent = 'Loading shared installs…';
  try {
    const response = await host.fetch('/kiln-stats', {
      headers: { 'X-Gather': 'inbox' },
      cache: 'no-store',
      redirect: 'error',
    });
    if (!response.ok) throw Object.assign(Error('Counts unavailable'), { status: response.status });
    const totals = await response.json();
    if (before !== generation) return;
    status.textContent = '';
    installs(view, totals, chosen);
  } catch (e) {
    if (before !== generation) return;
    view.replaceChildren();
    shown = '';
    failure(e);
  }
}

// Called each time the tab opens. A report that is already open stays as it is, with a reply half written.
export async function open(page, installsWanted) {
  host = page;
  trends = installsWanted;
  root.classList.toggle('trends', trends);
  for (const a of root.querySelectorAll('.seg a')) {
    if ((a.hash === '#installs') === trends) a.setAttribute('aria-current', 'page');
    else a.removeAttribute('aria-current');
  }
  if (trends) return counts();
  if (current && shown !== current) return read(current);
  if (!current && shown !== 'intro') {
    generation++;
    intro();
    if (!rows.length) status.textContent = 'Opening the private inbox…';
  }
  const told = news;
  news = false;
  if ((await list()) && !current && !trends && !told) status.textContent = '';
}
export const unsent = () => drafts.size > 0;
// The list again without opening the tab, for the count in the header.
export function update(page) {
  host = page;
  return list(true);
}
// The sign-in ended. Nothing that was still on its way arrives any more.
export function clear() {
  host = undefined;
  close();
  stopList();
  listing++;
  rows = [];
  shown = '';
  news = false;
  drafts.clear();
  find.value = '';
  for (const part of [box, view, status]) part.replaceChildren();
}
document.getElementById('kilnRefresh').onclick = () =>
  void (trends ? counts() : current ? read(current) : open(host, false));
