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
/** The longest message of ours, and the most that is kept of an answer by email. */
export const longestText = 1200;
export const digest = (value) => typeof value === 'string' && /^[a-f0-9]{64}$/.test(value);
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
const checks = [
  ...steps,
  ...bootCheck,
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

// Reject unrelated fields instead of storing an opaque blob.
export function validReport(data, files) {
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
  if (typeof frame !== 'string' || !Object.hasOwn(files, frame) || !checks.includes(check)) return false;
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
    (data.note === undefined || validReportText(data.note, 600, true)) &&
    (data.contact === undefined ||
      (typeof data.contact === 'string' && validReportText(normalizeContact(data.contact), 120, false)))
  );
}

// Rebuild the diagnosis from fixed catalog sentences. A reviewed log excerpt stays separate.
export function describeReport(data, words) {
  const { frame, check, during, loader, header, asset, status, screen, copy } = data;
  const t = (id, args = {}) => words['diagnosis.' + id].replace(/\{(\w+)\}/g, (_, key) => String(args[key]));
  const lines = [t('check.' + check)];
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
  if (data.stop) lines.push(...describeStop(data.stop));
  return { title: t('frame', { frame }), body: lines.join('\n') };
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
