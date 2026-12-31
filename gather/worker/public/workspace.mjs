import { part, stage } from './uplight.mjs';
import {
  fromFragment,
  label,
  script,
  scriptSchema,
  profiles,
  fields,
  questions,
  connections,
  evidenceLimit,
  readEvidence,
  reportKeys,
  needsReview,
} from './frames/checks.mjs';
import { redact } from './bench/policy.mjs';

const reports = new Map();
const drafts = new Map();
const get = (id) => document.getElementById(id);
const names = {
  model: 'Model',
  usage: 'Screen use',
  port: 'Port',
  computer: 'Computer',
  power: 'Power source',
  zigbee: 'Zigbee',
  usb: 'USB',
  'adb-version': 'Android version',
  'adb-platform': 'Platform',
  'adb-memory': 'Memory',
  'adb-display': 'Display',
  'adb-features': 'Hardware features',
  'adb-boot': 'Boot and build',
  'adb-policy': 'Device owner',
  'adb-apps': 'App summary',
  'adb-sensors': 'Sensors',
  'adb-partitions': 'Partition names',
  fastboot: 'Fastboot',
  rockusb: 'RockUSB',
  serial: 'Serial',
  fel: 'FEL',
};
// Pasted reports are untrusted observations, scoped to this frame in this tab.
// Nothing here can trigger a read or start a room.
export function parseReport(raw) {
  if (raw.length > evidenceLimit) return;
  if (raw.trim().startsWith('{')) {
    try {
      const { check, source, rows } = readEvidence(raw);
      return observations(check.name, source, rows);
    } catch {
      return;
    }
  }
  const lines = raw.trim().split(/\r?\n/);
  if (!lines[0].startsWith('### Gather · ') || !lines.some((line) => line.startsWith('Check `'))) return;
  const rows = [];
  for (const line of lines) {
    if (!line.startsWith('- ')) continue;
    const split = line.indexOf(' — ');
    if (split < 3) continue;
    const key = line.slice(2, split);
    if (reportKeys.has(key)) rows.push([key, line.slice(split + 3, split + 803)]);
  }
  const source = lines.find((line) => line.startsWith('Check \`')).split(' · ')[1];
  return observations(lines[0].slice('### Gather · '.length, 103), source, rows);
}

function observations(name, source, rows) {
  if (!rows.length) return;
  const fields = new Map(rows.map(([k, v]) => [k, redact(v)]));
  const cli = source === 'CLI' && fields.get('ADB') === 'Connected';
  const usb = fields.get('USB');
  const seen = cli || (fields.get('USB entry appeared on connection') === 'Yes' && fields.has('USB vendor/product'));
  const outcome =
    source === 'Saved capture'
      ? 'Saved capture'
      : cli
        ? 'USB ADB reported'
        : seen
          ? 'USB detected'
          : fields.get('USB list') === 'My device didn’t appear'
            ? 'Device didn’t appear'
            : usb === 'WebUSB unavailable'
              ? 'Browser without USB'
              : usb === 'Not attempted'
                ? 'USB skipped'
                : usb
                  ? 'USB unconfirmed'
                  : 'Observations';
  return { fields, outcome, seen, device: redact(name), rows: rows.map(([k, v]) => [k, redact(v)]) };
}

function dayZero(frame) {
  const saved = frame.scripts?.map((s) => fromFragment(s.id)).find((s) => s && !s.modeSwitch);
  const device = frame.id === 'other' ? undefined : label.test(frame.name) ? frame.name : frame.id;
  return drafts.get(frame.id) ?? saved ?? script({ device });
}
function checkUrl(plan) {
  return location.origin + '/check#' + plan.fragment;
}
function message(plan, latest) {
  const start =
    latest?.outcome === 'Device didn’t appear'
      ? 'Thanks! Could you try again with a cable you know carries data?'
      : latest?.outcome === 'Browser without USB'
        ? 'Could you try this in desktop Chrome or Edge?'
        : plan.name === 'New device'
          ? 'Could you check your device in Gather?'
          : 'Could you check your ' + plan.name + ' in Gather?';
  return (
    start +
    ' ' +
    checkUrl(plan) +
    ' Skip anything unavailable. Review the report and paste it back here without private details.'
  );
}
function composer(frame, redraw, copyButton) {
  const plan = dayZero(frame);
  const box = get('editor');
  box.replaceChildren();
  const selected = new Set(plan.steps);
  const preset = part('select');
  preset.id = 'profile';
  preset.add(new Option('Custom steps', ''));
  for (const [id, p] of Object.entries(profiles)) preset.add(new Option(p.title, id));
  const summary = part('small');
  const picker = part('label', 'Bring-up pass');
  picker.append(preset);
  const groups = [
    ['Questions', questions],
    ['Connections', connections],
    ['Android reads', fields],
  ].map(([title, entries]) => {
    const group = part('details');
    const chips = part('div', '', 'chips');
    const header = part('summary');
    group.append(header, chips);
    return { group, title, entries, chips, header };
  });
  const preview = part('a', 'See it as the owner ↗');
  preview.target = '_blank';
  preview.rel = 'noreferrer';
  const msg = part('p', '', 'script-message');
  const save = part('button', 'Use in this tab', 'secondary');
  const copy = copyButton('Copy link', () => preview.href);
  const cli = copyButton('Copy CLI plan', () => 'node gather/cli.mjs plan "' + preview.href + '"');
  function update() {
    for (const { title, entries, header } of groups) {
      const count = Object.keys(entries).filter((id) => selected.has(id)).length;
      header.textContent = title + ' · ' + count;
    }
    summary.textContent = [...selected].map(titleFor).join(' · ');
    const empty = selected.size === 0;
    save.disabled = copy.disabled = cli.disabled = empty;
    if (empty) {
      preview.removeAttribute('href');
      msg.textContent = 'Select at least one check.';
      return;
    }
    const current = script({ device: frame.id === 'other' ? undefined : plan.name, steps: [...selected] });
    msg.textContent = message(current);
    preview.href = checkUrl(current);
    save.onclick = () => {
      drafts.set(frame.id, current);
      box.hidden = true;
      redraw();
    };
  }
  function titleFor(id) {
    return names[id] ?? questions[id]?.[0] ?? fields[id]?.[0][0] ?? id;
  }
  for (const id of scriptSchema.steps.items.enum) {
    const label = part('label', titleFor(id));
    const input = part('input');
    input.type = 'checkbox';
    input.checked = selected.has(id);
    input.value = id;
    input.onchange = () => {
      preset.value = '';
      if (input.checked) selected.add(id);
      else selected.delete(id);
      update();
    };
    label.prepend(input);
    groups.find((g) => Object.hasOwn(g.entries, id)).chips.append(label);
  }
  preset.onchange = () => {
    if (!preset.value) return;
    selected.clear();
    for (const id of profiles[preset.value].steps) selected.add(id);
    for (const input of box.querySelectorAll('input')) input.checked = selected.has(input.value);
    update();
  };
  const actions = part('div', '', 'row');
  actions.append(save, copy, cli, preview);
  box.append(
    picker,
    summary,
    ...groups.map((g) => g.group),
    part('small', 'Changes stay in this tab. Every connection is optional.'),
    msg,
    actions,
  );
  update();
}

export function evidence(frame, screen, redraw, copyButton) {
  const items = reports.get(frame.id) ?? [];
  const latest = items.at(-1);
  const fields = latest?.fields ?? new Map();
  const usb = !!latest?.seen;
  const android = usb && fields.get('ADB') === 'Connected';
  const hardware = !!(frame.model || frame.display || frame.body || fields.has('Model'));
  const plan = dayZero(frame);
  const facts = get('facts');
  facts.replaceChildren();
  let known = 0,
    total = 0;
  function fact(key, value, source) {
    total++;
    if (
      [
        'Read unavailable',
        'Read, not recognized',
        'Owner unsure',
        'Not attempted',
        'Unknown',
        'Not checked',
        'Not tested',
      ].includes(value)
    ) {
      source = value;
      value = null;
    }
    if (value) known++;
    const line = part('div', '', value ? 'fact' : 'fact unknown');
    const detail = part('dd', value || 'Unknown');
    detail.append(part('small', source));
    line.append(part('i'), part('dt', key), detail);
    facts.append(line);
  }
  const from = frame.draft ? 'Team draft' : 'Frame design';
  fact('Model', fields.get('Model') || frame.name, fields.has('Model') ? 'Owner report' : from);
  if (fields.has('Accessible USB port')) fact('Port', fields.get('Accessible USB port'), 'Owner report');
  const screenSize = frame.display && frame.display.width + ' × ' + frame.display.height;
  fact(
    'Screen',
    screenSize || (usb && fields.get('Screen')),
    screenSize ? from : usb && fields.has('Screen') ? 'Owner report' : 'Awaiting display details',
  );
  const size = frame.model?.body ?? frame.body;
  if (size) fact('Body', [size.width, size.height, size.depth].join(' × ') + ' mm', from);
  fact('USB data', usb ? 'Detected' : null, latest?.outcome ?? 'Awaiting an owner check');
  const version = android && fields.get('Android');
  fact(
    'Android',
    version || (frame.api ? 'API ' + frame.api : null),
    version ? 'Owner report' : frame.api ? from : 'Requires an authorized ADB connection',
  );
  if (usb)
    for (const key of ['Platform', 'Usable RAM', 'Device owner', 'Standard sensors'])
      if (fields.has(key)) fact(key, fields.get(key), 'Owner report');
  get('factCount').textContent = known + ' of ' + total + ' known';
  const status = usb
    ? 'Detected'
    : latest?.outcome === 'Device didn’t appear'
      ? 'Not listed'
      : latest
        ? 'Unconfirmed'
        : 'Unknown';
  if (frame.id !== 'other') {
    const paint = stage(get('panelArt'), frame, screen);
    paint(
      [
        [hardware, 'Hardware', hardware ? 'Identified' : 'Unknown'],
        [usb, 'USB', status],
        [!!(android || frame.api), 'Android', android ? 'Connected' : frame.api ? 'API ' + frame.api : 'Unknown'],
      ],
      latest ? 'layers' : 'front',
      known / total,
    );
  }
  const next = get('nextAction');
  next.replaceChildren();
  const summary = get('reports');
  summary.replaceChildren();
  const add = get('addReport');
  const form = get('importReport');
  form.hidden = true;
  get('pasteReport').value = '';
  get('importStatus').textContent = '';
  add.onclick = () => {
    form.hidden = !form.hidden;
    if (!form.hidden) get('pasteReport').focus();
  };
  get('importButton').onclick = () => {
    const result = parseReport(get('pasteReport').value);
    if (!result) {
      get('importStatus').textContent = 'Paste a Gather report with its heading and at least one observation.';
      return;
    }
    if (
      result.device !== frame.name &&
      result.device !== plan.name &&
      !window.confirm('This report names a different device. Add it to ' + frame.name + '?')
    )
      return;
    reports.set(frame.id, [...items.slice(-19), result]);
    redraw();
    document.scrollingElement?.scrollTo?.(0, 0);
  };
  for (const item of [...items].reverse()) {
    const detail = part('details');
    detail.append(part('summary', item.outcome + ' · ' + item.device));
    for (const [key, value] of item.rows) detail.append(part('p', key + ' · ' + value));
    const remove = part('button', 'Remove report', 'quiet');
    remove.onclick = () => {
      reports.set(
        frame.id,
        items.filter((r) => r !== item),
      );
      redraw();
    };
    detail.append(remove);
    summary.append(detail);
  }
  if (!items.length)
    summary.append(part('small', 'Paste a reviewed report to see what the owner learned. Reports stay in this tab.'));
  const editor = get('editor');
  editor.hidden = true;
  const edit = get('editScript');
  edit.textContent = drafts.has(frame.id) ? 'Edit check' : 'Customize';
  edit.onclick = () => {
    editor.hidden = !editor.hidden;
    if (!editor.hidden) composer(frame, redraw, copyButton);
  };
  const quick = get('quickCheck');
  quick.replaceChildren();
  const preview = part('a', 'See it as the owner ↗');
  preview.href = checkUrl(plan);
  preview.target = '_blank';
  preview.rel = 'noreferrer';
  quick.append(
    part('b', drafts.has(frame.id) ? 'Custom check' : 'Day 0'),
    part('small', plan.steps.length + ' steps · ' + plan.usb),
    preview,
    copyButton('Copy link', () => preview.href),
  );
  const issue = latest?.rows.some(needsReview);
  if (issue || fields.has('Final device state') || fields.has('Recovery outcome')) {
    const last = fields.get('Final device state');
    next.append(
      part('small', 'Next', 'caps'),
      part('h3', issue ? 'Check the unresolved result' : 'Confirm the return state'),
      part(
        'p',
        issue
          ? 'Stop before further changes. Review the report with the owner.'
          : 'Last reported state · ' + (last ?? 'Unknown') + '. Confirm the owner can still use the panel.',
      ),
    );
    return;
  }
  if (!frame.draft && !latest && frame.status !== 'bring-up') return;
  const missed = latest?.outcome === 'Device didn’t appear';
  const title = usb ? 'Look at it together' : missed ? 'The device didn’t appear over USB' : 'Find out if USB works';
  const hint = usb
    ? 'The owner can approve further steps in a live session.'
    : missed
      ? 'Check whether the cable carries data. An empty list alone can’t tell us if the port does.'
      : 'Ask an owner to run the check. No sign-in or live session needed.';
  const action = usb
    ? part('button', 'Start a session')
    : copyButton(latest ? 'Copy the follow-up' : 'Copy the message', () => message(plan, latest));
  if (usb) action.onclick = () => get('create').click();
  action.className = 'primary';
  next.append(part('small', 'Next', 'caps'), part('h3', title), part('p', hint), action);
}
