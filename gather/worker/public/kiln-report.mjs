// Kiln and Gather share this closed vocabulary. No command, arbitrary byte range or path is a request.
import { errors, kilnBuildTime, steps as places, systems, tryRanges } from './install-stats.mjs';

export const maxBoot = 64 * 1024 * 1024;
export const pieceSize = 4 * 1024 * 1024;
const day = 24 * 60 * 60 * 1000;
/** How long a report from a Kiln that says 24 hours lives, and any boot image after its upload. */
export const lifetime = day;
/** How long one from a Kiln that says a week lives, when it asks for that. */
export const week = 7 * day;
/** Our last message stays readable this long, like the link in its mail, but no report lives longer than `longest`. */
export const readable = 7 * day;
export const longest = 14 * day;
/** Whether activity moves this report's end: one from a Kiln that says a month. The others never live past `longest`. */
export const renews = (r) => r.expires - r.created > longest;
/**
 * How many reports there can be at once. They used to stay a week, and 1,024 was about 146 a day. With a month, this keeps
 * that many a day. Every one of them at its largest still fits the inbox many times over.
 */
export const maxReports = 4096;
const longestTimer = 2 ** 31 - 1;
/** Runs `then` at a time that can be a month away. A browser runs a timer of more than about 24 days at once. Returns how to stop it. */
export function atTime(time, then) {
  let timer;
  const wait = () => {
    const left = time - Date.now();
    timer = setTimeout(left > longestTimer ? wait : then, Math.min(Math.max(0, left), longestTimer));
  };
  wait();
  return () => clearTimeout(timer);
}
/** The longest note with a report. */
export const longestNote = 4000;
/** The longest message of ours, and the most that is kept of an answer by email. */
export const longestText = 1200;
export const digest = (value) => typeof value === 'string' && /^[a-f0-9]{64}$/.test(value);
// Without vowels, so it spells nothing, and without letters that look like a digit or like each other.
const letters = '23456789CDFHJKMNPQRTVWXY';
/** A report's short name, such as K-7F3R9Q. It opens nothing: only the inbox can look it up. */
export const isReference = (value) => typeof value === 'string' && /^K-[2-9CDFHJKMNPQRTVWXY]{6}$/.test(value);
/** It comes from the report's secret key, so Kiln knows it before the report is sent. Nothing leads back from it to the key or the id. */
export async function referenceOf(key) {
  const sha = new Uint8Array(await crypto.subtle.digest('SHA-256', new TextEncoder().encode('reference:' + key)));
  return 'K-' + Array.from(sha.subarray(0, 6), (n) => letters[n % letters.length]).join('');
}
export const reportId = (value) => typeof value === 'string' && /^[a-f0-9]{32}$/.test(value);
// Ordinary writing needs tabs/newlines (multi-line), joiners (ZWNJ/ZWJ for scripts and joined emoji),
// and weak direction marks (ALM/LRM/RLM). Bidi overrides/isolates and all other control/format chars stay refused.
const allowedMarks = /\u061c|\u200c|\u200d|\u200e|\u200f/g;
const allowedInText = /\t|\n|\u061c|\u200c|\u200d|\u200e|\u200f/g;
const newlyAllowedInReport = /\t|\u061c|\u200c|\u200d|\u200e|\u200f/;
export const hasAllowedReportMark = (value) => typeof value === 'string' && newlyAllowedInReport.test(value);
export const normalizeContact = (value) => value.replaceAll('\t', ' ');
/** The address when all of `value` is one, or undefined: a GitHub or Discord name gets no mail. */
export function mailAddress(value) {
  if (typeof value !== 'string' || value.length > 120) return;
  const [name, domain, more] = value.trim().split('@');
  if (!domain || more !== undefined || !/^[\w.!#$%&'*+/=?^`{|}~-]{1,64}$/.test(name)) return;
  const labels = domain.toLowerCase().split('.');
  if (labels.length < 2 || !/^[a-z][a-z0-9-]*[a-z0-9]$/.test(labels.at(-1))) return;
  if (labels.some((l) => !/^[a-z0-9-]{1,63}$/.test(l) || l.startsWith('-') || l.endsWith('-'))) return;
  return name + '@' + labels.join('.');
}
export function validReportText(value, maxLength, multiline = true) {
  return (
    typeof value === 'string' &&
    !!value.trim() &&
    value.length <= maxLength &&
    !/[\p{Cc}\p{Cf}]/u.test(value.replace(multiline ? allowedInText : allowedMarks, ''))
  );
}
// Reject text whose allowed marks or tabs hide something redact() would catch without them.
export function cleanReportText(value, maxLength, multiline, redact) {
  if (typeof value !== 'string') return false;
  const normalized = multiline ? value : normalizeContact(value);
  if (!validReportText(normalized, maxLength, multiline)) return false;
  if (redact(value) !== value || redact(normalized) !== normalized) return false;
  const withoutMarks = value.replace(allowedMarks, '');
  const asSpaces = withoutMarks.replaceAll('\t', ' ');
  const withoutTabs = withoutMarks.replaceAll('\t', '');
  return redact(asSpaces) === asSpaces && redact(withoutTabs) === withoutTabs;
}
export const knownKeys = (object, names) =>
  !!object &&
  typeof object === 'object' &&
  !Array.isArray(object) &&
  Object.keys(object).every((k) => names.includes(k));
const bootCheck = ['bootTail', 'resourceTail', 'missingLogo', 'missingKernelLogo', 'bootInspect', 'bootPrepare'];
const steps = [
  'layout',
  'backupRead',
  'bootMismatch',
  'bootInspect',
  'backupSave',
  'backupVerify',
  'bootPrepare',
  'appDownload',
  'writePlan',
  'flash',
  'verify',
  'restart',
];
/** How a report that isn't about a stop begins at a Gather that knows only stops. */
export const noStop = 'No stop. ';
/** What a report without a failure of ours is about: somebody tells us of a problem, or that it works. */
export const told = ['problem', 'works'];
/** The `frame` of a problem from before a device was chosen. */
export const noFrame = 'kiln';
const checks = [
  ...steps,
  ...bootCheck,
  ...told,
  'assetDownload',
  'assetMismatch',
  'noRelease',
  'startup',
  'connectStopped',
  'installStopped',
  'undoStopped',
  'setupStopped',
];
const answerSet = {
  blocks: ['present', 'absent', 'unknown'],
  logo: ['present', 'absent', 'unknown'],
  compare: ['same', 'different'],
};
export function validAnswer(kind, value) {
  return kind === 'checksum' ? digest(value) : Object.hasOwn(answerSet, kind) && answerSet[kind].includes(value);
}

export function evidenceFor(check, during, loader, copy) {
  if (loader === 'unconfirmed' || !bootCheck.includes(check)) return 'none';
  if (copy === 'temporary' && during === 'bootInspect') return copy;
  if (copy === 'verified' && during === 'bootPrepare') return copy;
  return 'none';
}

// Where it stopped, in the words of the anonymous counts (install-stats.mjs), which are never joined with a report.
const listed = (list, key) => key === undefined || (typeof key === 'string' && Object.hasOwn(list, key));
function validStop(stop) {
  if (!knownKeys(stop, ['reason', 'step', 'try', 'kiln', 'system'])) return false;
  const nth = stop.try;
  return (
    listed(errors, stop.reason) &&
    listed(places, stop.step) &&
    listed(systems, stop.system) &&
    (nth === undefined || (Number.isInteger(nth) && nth >= 1 && nth <= tryRanges.length)) &&
    (stop.kiln === undefined || kilnBuildTime(stop.kiln) !== undefined)
  );
}
function describeStop({ reason, step, try: nth, kiln, system }) {
  const at = [places[step], errors[reason]].filter(Boolean).join(' · ');
  return [
    at,
    nth && 'Try · ' + tryRanges[nth - 1],
    system && 'Computer · ' + systems[system],
    kiln && 'Kiln · ' + kiln,
  ].filter(Boolean);
}

// What Kiln read of a device, or its owner typed. English, as everything in a report but the person's own words.
export const flows = {
  usb: 'Kiln over USB from a computer',
  browser: 'Kiln in the device’s own browser',
  sideload: 'Sideloaded the APK',
  other: 'Other',
};
export const systemKinds = { stock: 'stock', custom: 'custom' };
/** Where in Kiln somebody was. */
export const stages = {
  done: 'the Done screen',
  stopped: 'a stopped install',
  device: 'the Device screen, in the device’s browser',
  get: 'the Get the app screen, in the device’s browser',
  setup: 'the Open Glassworks screen, in the device’s browser',
  kiln: 'the Finish with Kiln screen, in the device’s browser',
};
export const grades = ['A+', 'A', 'B', 'C', 'D', 'E'];
/** How far Kiln got, as its "diagnostic summary" says it: the ids of `problem.diagnostic.…` in Kiln's catalog. */
export const summaries = [
  'download', 'mismatch', 'downloading', 'verified', 'imageWrite', 'firstBoot', 'restore', 'restoreRestart', 'connection', 'release', 'apkReady',
  'apkCopy', 'apkInstall', 'grants', 'launch', 'backup', 'patch', 'flash', 'verify', 'wifi', 'setup', 'done',
];
/** The short texts a report can have: how long each is at most, and what it can't hold. */
export const shortTexts = {
  where: [120, /[^\p{L}\p{N} ()+.,'’&/_·-]/gu],
  browser: [80, /[^\p{L}\p{N} ().,/_-]/gu],
  model: [100, /[^\p{L}\p{N} ()+.,'’&/_-]/gu],
  rom: [100, /[^\p{L}\p{N} ()+.,'’&/_-]/gu],
  android: [40, /[^\p{L}\p{N} ().]/gu],
  abi: [80, /[^A-Za-z0-9_, -]/g],
};
const plain = (text) => text.replace(shortTexts.where[1], ' ').replace(/\s+/g, ' ').trim();
/** Kiln's texts that name a step: those of the rails, and the few a rail borrows. */
export const isStepText = (id) => /\.rail\.(?!backTo$|locked$)/.test(id) || ['shell.done', 'image.undo.startup.check', 'image.wayBack'].includes(id);
/**
 * Tells whether `where` is a place in Kiln: a device's name or "Kiln", then maybe a step, then maybe ", stopped". Only what
 * Kiln itself can say counts, so nobody's own words pass for it. `words`: Kiln's English texts. `devices`: { name, short }.
 */
export function placesOf(words, devices) {
  const pages = new Set([words['diagnosis.product'], ...devices.map((d) => d.name)].map(plain));
  const named = Object.entries(words).filter(([id]) => isStepText(id)).map(([, text]) => text);
  const steps = new Set([...named, ...devices.map((d) => d.short).filter(Boolean)].map(plain));
  const choosing = plain(words['picker.choose']);
  return (where) => {
    const at = where.endsWith(', stopped') ? where.slice(0, -', stopped'.length) : where;
    const [page, step, ...more] = at.split(' · ');
    return at === choosing || (!more.length && pages.has(page) && (step === undefined || steps.has(step)));
  };
}
/** A version of Glassworks, such as 1.2.3 or 1.2.3-beta.1. */
export function isVersion(value) {
  if (typeof value !== 'string' || value.length > 40) return false;
  const number = value.split(/[-+]/)[0];
  const rest = value.slice(number.length);
  return /^\d+\.\d+\.\d+$/.test(number) && (!rest || /^[-+][0-9A-Za-z.-]+$/.test(rest));
}
const validShort = (name, value) =>
  value === undefined || (validReportText(value, shortTexts[name][0], false) && value.trim() === value && value.replace(shortTexts[name][1], '') === value);
function validDevice(device, devices) {
  if (!knownKeys(device, ['id', 'model', 'android', 'abi', 'rom', 'app', 'clarity', 'flow', 'stage', 'os'])) return false;
  const { id, app, clarity, flow, stage, os } = device;
  return (
    ['model', 'android', 'abi', 'rom'].every((name) => validShort(name, device[name])) &&
    (id === undefined || devices.includes(id)) &&
    (app === undefined || isVersion(app)) &&
    (clarity === undefined || grades.includes(clarity)) &&
    listed(flows, flow) &&
    listed(stages, stage) &&
    listed(systemKinds, os)
  );
}
function describeDevice({ id, model, android, os, rom, abi, app, flow, clarity }) {
  const system = [android && 'Android ' + android, os, rom].filter(Boolean).join(', ');
  return [
    model && 'Device · ' + model,
    id && 'In our list as · ' + id,
    system && 'System · ' + system,
    abi && 'ABI · ' + abi,
    app && 'Glassworks · ' + app,
    flow && 'Installed with · ' + flows[flow],
    clarity && 'Clarity · ' + clarity,
  ].filter(Boolean);
}

// Reject unrelated fields instead of storing an opaque blob. `devices`: the ids of devices we have tested, which a
// report may name.
export function validReport(data, files, devices = []) {
  if (
    !knownKeys(data, [
      'frame',
      'check',
      'during',
      'loader',
      'header',
      'asset',
      'status',
      'screen',
      'copy',
      'note',
      'contact',
      'excerpt',
      'stop',
      'where',
      'browser',
      'summary',
      'device',
    ])
  )
    return false;
  const { frame, check, during, loader, header, asset, status, screen, copy } = data;
  const { excerpt } = data;
  if (
    excerpt !== undefined &&
    (!knownKeys(excerpt, ['reviewed', 'text']) ||
      excerpt.reviewed !== true ||
      typeof excerpt.text !== 'string' ||
      !excerpt.text.length ||
      excerpt.text.length > 1600)
  )
    return false;
  if (typeof frame !== 'string' || !checks.includes(check)) return false;
  if (!Object.hasOwn(files, frame) && !(frame === noFrame && check === 'problem')) return false;
  if (!validShort('where', data.where) || !validShort('browser', data.browser)) return false;
  if (data.summary !== undefined && !summaries.includes(data.summary)) return false;
  if (data.device !== undefined && !validDevice(data.device, devices)) return false;
  // Without a failure of ours, somebody has to say what the problem is.
  if (check === 'problem' && data.note === undefined) return false;
  if (during !== undefined && !steps.includes(during)) return false;
  if (loader !== undefined && !['restored', 'kept', 'unconfirmed'].includes(loader)) return false;
  if (data.stop !== undefined && !validStop(data.stop)) return false;
  if (copy !== evidenceFor(check, during, loader, copy)) return false;
  if (screen !== undefined && (check !== 'startup' || !['home', 'starting', 'logo', 'blank'].includes(screen))) return false;
  if (
    header !== undefined &&
    (!['bootTail', 'resourceTail'].includes(check) ||
      !knownKeys(header, ['version', 'pageSize', 'region']) ||
      ![0, 1, 2].includes(header.version) ||
      ![2048, 4096, 8192, 16384].includes(header.pageSize) ||
      !['afterBlocks', 'beforeFooter'].includes(header.region))
  )
    return false;
  if (asset !== undefined || status !== undefined) {
    if (!['assetDownload', 'assetMismatch'].includes(check)) return false;
    if (asset !== undefined && asset !== 'manifest.json' && !files[frame].includes(asset)) return false;
    if (status !== undefined && (!Number.isInteger(status) || status < 400 || status > 599)) return false;
  }
  return (
    (data.note === undefined || validReportText(data.note, longestNote, true)) &&
    (data.contact === undefined ||
      (typeof data.contact === 'string' && validReportText(normalizeContact(data.contact), 120, false)))
  );
}

/** What happened, in one fixed sentence. */
export const headline = (check, words) => (check === 'works' ? 'It works' : check === 'problem' ? 'A problem' : words['diagnosis.check.' + check]);

// Rebuild the diagnosis from fixed catalog sentences. A reviewed log excerpt stays separate. `name`: of the device, from our list.
export function describeReport(data, words, name) {
  const { frame, check, during, loader, header, asset, status, screen, copy } = data;
  const t = (id, args = {}) => words['diagnosis.' + id].replace(/\{(\w+)\}/g, (_, key) => String(args[key]));
  const from = data.where ?? stages[data.device?.stage];
  const lines = [headline(check, words)];
  if (from && told.includes(check)) lines[0] += ', reported from ' + from;
  if (asset) lines.push(t('asset', { asset }));
  if (status) lines.push(t('http', { status }));
  if (bootCheck.includes(check) && ['bootInspect', 'bootPrepare'].includes(during)) {
    if (check !== during) lines.push(t('check.' + during));
    lines.push(t('readsMatch'));
  }
  if (header) lines.push(t('header', header), t(header.region));
  if (loader) lines.push(t(loader));
  if (screen) lines.push(t('observed.' + screen));
  if (copy !== 'none') lines.push(t('copy.' + copy));
  if (data.summary) lines.push(words['problem.diagnostic.' + data.summary]);
  if (data.device) lines.push(...describeDevice(data.device));
  if (from && !told.includes(check)) lines.push('Reported from · ' + from);
  if (data.browser) lines.push('Browser · ' + data.browser);
  if (data.stop) lines.push(...describeStop(data.stop));
  return { title: frame === noFrame ? 'Kiln' : name, body: lines.join('\n') };
}

/** Whether we can write again: there is no reply yet, or the owner answered it by email. */
export const open = (report) =>
  !report.reply || !!report.messages?.some((m) => m.from === 'owner' && m.at > report.reply.at);

// A single, outstanding, non-repeatable request. A decline cannot be undone by the other side.
export function optionsFor(report) {
  if (
    report.request ||
    !open(report) ||
    report.copy === 'none' ||
    report.items.some((i) => i.kind === 'boot' && !i.declined)
  )
    return [];
  const kinds = [];
  if (report.check === 'bootTail' || report.check === 'resourceTail') kinds.push('blocks');
  if (!['missingLogo', 'missingKernelLogo'].includes(report.check)) kinds.push('logo');
  if (report.copy === 'verified') kinds.push('compare', 'checksum', 'boot');
  return kinds.filter((kind) => !report.items.some((i) => i.kind === kind));
}
