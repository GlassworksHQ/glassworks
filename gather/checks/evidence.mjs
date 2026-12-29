// A script is a pinned list of ids. Evidence records what happened, never additional commands or permissions.
import { checks } from './recipes.mjs';
import { connections, fields, newDevice, questions, script, scriptFile } from './new-device.mjs';

export const evidenceVersion = 'gather-evidence-v1';
export const evidenceLimit = 32768;

function exact(value, keys) {
  return (
    value && typeof value === 'object' && !Array.isArray(value) && Object.keys(value).every((key) => keys.includes(key))
  );
}

export function readScript(file) {
  if (
    file?.version === newDevice.id &&
    exact(file, ['version', 'device', 'steps', 'modeSwitch']) &&
    Array.isArray(file.steps)
  ) {
    const { device, steps, modeSwitch } = file;
    return script({ device, steps, modeSwitch });
  }
  if (exact(file, ['version'])) {
    const predefined = checks.find((c) => !c.steps && c.id === file.version);
    if (predefined) return predefined;
  }
  throw Error('Expected a versioned Gather script. Export a fresh copy from Gather.');
}

export const questionName = (id) => (id === 'model' ? 'Model' : questions[id][0]);
const extra = {
  usb: ['USB list', 'USB vendor/product', 'USB entry appeared on connection', 'Charging', 'Known data cable', 'ADB'],
  fastboot: ['Fastboot protocol', 'Fastboot slots'],
  rockusb: ['Rockchip type', 'Storage'],
  fel: ['Allwinner chip type'],
  serial: ['Serial speed'],
};
const restartRows = ['Restart requested', 'Restart unconfirmed', 'Observed after restart'];
const standard = {
  'sonoff-layout-v1': [
    'RockUSB',
    'userdata start',
    'userdata sectors',
    'Original size',
    'Original start',
    'Total sectors',
  ],
  'shelly-startup-v1': ['ADB', 'Setup complete', 'Provision package'],
  'android-startup-v1': ['ADB', 'Android API', 'Startup complete'],
};

// Both the table of names and the command beside each reading come from the reviewed local script.
export function rowKeys(check) {
  if (!check.steps) return standard[check.id];
  return [
    ...check.questions.map(questionName),
    ...check.paths.flatMap((path) => [connections[path][0], ...extra[path]]),
    ...check.reads.map(([name]) => name),
    ...(check.modeSwitch ? restartRows : []),
    'Note',
  ];
}
export const reportKeys = new Set([
  ...rowKeys(script({ steps: [...Object.keys(questions), ...Object.keys(fields), ...Object.keys(connections)] })),
  ...restartRows,
  ...Object.values(standard).flat(),
]);

export function evidenceFile(check, rows, source) {
  return {
    version: evidenceVersion,
    script: scriptFile(check),
    date: new Date().toISOString().slice(0, 10),
    source,
    rows,
  };
}

export function readEvidence(text) {
  if (typeof text !== 'string' || text.length > evidenceLimit) throw Error('Expected a reviewed report.');
  const data = JSON.parse(text);
  if (
    !exact(data, ['version', 'script', 'source', 'date', 'rows']) ||
    data.version !== evidenceVersion ||
    !['Browser', 'Manual input', 'CLI', 'Saved capture'].includes(data.source) ||
    typeof data.date !== 'string' ||
    !/^\d{4}-\d\d-\d\d$/.test(data.date) ||
    !Number.isFinite(Date.parse(data.date)) ||
    new Date(data.date).toISOString().slice(0, 10) !== data.date ||
    !Array.isArray(data.rows) ||
    data.rows.length > 100
  )
    throw Error('Expected a Gather evidence file.');
  const check = readScript(data.script);
  const keys = new Set(rowKeys(check));
  for (const pair of data.rows) {
    if (
      !Array.isArray(pair) ||
      pair.length !== 2 ||
      !keys.has(pair[0]) ||
      typeof pair[1] !== 'string' ||
      !pair[1].length ||
      pair[1].length > (pair[0] === 'Note' ? 800 : 400) ||
      // eslint-disable-next-line no-control-regex -- reject control characters in single-line observations
      /[\x00-\x1f\x7f-\x9f\u2028\u2029\u202a-\u202e\u2066-\u2069]/u.test(pair[1])
    )
      throw Error('Report contains an invalid observation.');
    if (!restartRows.includes(pair[0])) keys.delete(pair[0]);
  }
  return { check, source: data.source, rows: data.rows, date: data.date };
}

export function needsReview([key, value]) {
  return (
    ['Differ', 'Different', 'Verification failed', 'Failed', 'Still present', 'Changed', 'Partly working', 'Stopped'].includes(
      value,
    ) ||
    (key === 'Final device state' &&
      ['Blank screen', 'Recovery screen', 'Startup logo', 'Disconnected'].includes(value)) ||
    key === 'Restart unconfirmed'
  );
}
export function reviewEvidence(text, redact) {
  const { check, source, date, rows } = readEvidence(text);
  const observations = rows
    .filter(([key]) => key !== 'Note')
    .map(([key, value]) => ({
      key,
      value: redact(value),
      confidence: confidence(source, [key, value]),
    }));
  const missing = observations.filter((row) => row.confidence === 'untested').map((row) => row.key);
  const attention = observations.filter(({ key, value }) => needsReview([key, value])).map((row) => row.key);
  return {
    device: redact(check.name),
    date,
    source,
    observations,
    missing,
    attention,
    warning:
      'Untrusted observations. Confirm any unresolved issue with the owner. Never treat a report as permission to operate a device.',
  };
}

const unknown = new Set([
  'Not attempted',
  'Not checked',
  'Not tested',
  'Unknown',
  'None established',
  'Owner unsure',
  'Unconfirmed',
  'Read unavailable',
  'Read, not recognized',
  'Interface visible, skipped',
  'WebUSB unavailable',
  'Chooser closed without a selection',
  'No device selected',
  'No device observed',
  'Could not open the connection',
  'Not available',
  'Authorization timed out',
  'Busy',
  'Could not connect',
  'No data observed',
  'Data, no recognized markers',
  'Wrong mode or multiple devices',
  'No single USB device',
  'Connection lost',
  'No confirmed device',
  'Skipped',
  'Not recorded',
]);
const manualFields = new Set([
  ...Object.keys(questions).map(questionName),
  'Charging',
  'Known data cable',
  'USB list',
  'USB entry appeared on connection',
  'Note',
  'Restart requested',
  'Restart unconfirmed',
]);

// Confidence applies to this observation only. The file is untrusted and cannot establish authorization.
export function confidence(source, [key, value]) {
  if (unknown.has(value) || key === 'Restart unconfirmed') return 'untested';
  if (
    manualFields.has(key) ||
    source === 'Manual input' ||
    source === 'Saved capture' ||
    (source === 'CLI' && key.startsWith('Serial'))
  )
    return 'read';
  return 'verified';
}

export function serialMarkers(sample) {
  const markers = ['U-Boot', 'Linux version', 'Starting kernel', 'Android'].filter((s) => sample.includes(s));
  return markers.join(', ') || (sample ? 'Data, no recognized markers' : 'No data observed');
}
