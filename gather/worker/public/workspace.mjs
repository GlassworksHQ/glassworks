import { part, stage } from './uplight.mjs';
import { fromFragment, label, script, scriptSchema } from './frames/new-device.mjs';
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
const values = [
  'Model',
  'Normal power source',
  'Computer',
  'Screen use',
  'Zigbee hardware',
  'Android API',
  'Accessible USB port',
  'USB',
  'USB list',
  'USB vendor/product',
  'USB entry appeared on connection',
  'Charging',
  'Known data cable',
  'ADB',
  'Android',
  'Platform',
  'Screen',
  'Standard sensors',
  'Device owner',
  'Verified boot',
  'Flash locked',
  'ADB authentication required',
  'Third-party apps',
  'Recognized partitions',
  'CPU architectures',
  'Usable RAM',
  'Features reported by Android',
  'Build fingerprint',
  'Note',
];

// Pasted reports are untrusted observations, scoped to this frame in this tab.
// Nothing here can trigger a read or start a room.
export function parseReport(raw) {
  const lines = raw.trim().split(/\r?\n/);
  if (!lines[0].startsWith('### Gather · ') || !lines.some((line) => line.startsWith('Check `'))) return;
  const fields = new Map();
  for (const line of lines) {
    if (!line.startsWith('- ')) continue;
    const split = line.indexOf(' — ');
    if (split < 3) continue;
    const key = line.slice(2, split);
    if (values.includes(key)) fields.set(key, redact(line.slice(split + 3, split + 303)));
  }
  if (!fields.size) return;
  const usb = fields.get('USB');
  const seen = fields.get('USB entry appeared on connection') === 'Yes' && fields.has('USB vendor/product');
  const outcome = seen
    ? 'USB detected'
    : fields.get('USB list') === 'My device didn’t appear'
      ? 'Device didn’t appear'
      : usb === 'WebUSB unavailable'
        ? 'Browser without USB'
        : usb === 'Not attempted'
          ? 'USB skipped'
          : 'USB unconfirmed';
  return { fields, outcome, seen, device: redact(lines[0].slice('### Gather · '.length, 103)) };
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
  const chips = part('div', '', 'chips');
  const preview = part('a', 'See it as the owner ↗');
  preview.target = '_blank';
  preview.rel = 'noreferrer';
  const msg = part('p', '', 'script-message');
  const save = part('button', 'Use in this tab', 'secondary');
  const copy = copyButton('Copy link', () => preview.href);
  function update() {
    const empty = selected.size === 0;
    save.disabled = copy.disabled = empty;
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
  for (const id of scriptSchema.steps.items.enum) {
    const label = part('label', names[id] ?? id);
    const input = part('input');
    input.type = 'checkbox';
    input.checked = selected.has(id);
    input.value = id;
    input.onchange = () => {
      if (input.checked) selected.add(id);
      else selected.delete(id);
      update();
    };
    label.prepend(input);
    chips.append(label);
  }
  const actions = part('div', '', 'row');
  actions.append(save, copy, preview);
  box.append(
    part('small', 'One-off check · changes stay in this tab. Every connection is optional.'),
    chips,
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
    if (value === 'Read unavailable' || value === 'Read, not recognized' || value === 'Owner unsure') {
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
    for (const [key, value] of item.fields) detail.append(part('p', key + ' · ' + value));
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
