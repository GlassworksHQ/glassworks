import { redact } from '../../tools/remote-bench/policy.mjs';
import { confidence, readEvidence, needsReview } from '../checks/evidence.mjs';
import { label, scriptFile } from '../checks/new-device.mjs';

export function clean(text) {
  return redact(text)
    .replace(/[\w.+-]+@[\w.-]+\.[a-z]{2,}/gi, '[email removed]')
    .replace(/(?:\/(?:private\/)?(?:Users|home|var\/folders|tmp)\/[^\s:'"<>]+|[A-Za-z]:\\Users\\[^\s:'"<>]+)/g, '[path removed]');
}

// Keep imported text inert in Markdown, including in fenced code and in a docs renderer.
function plain(value) {
  return clean(String(value ?? ''))
    .replace(/[\r\n\t]+/g, ' ')
    .replace(/[<>\x60{}|\\~]/g, ' ')
    .replace(/[\[\]*!#]/g, '')
    .trim();
}

function observedCommand(check, key) {
  if (check.reads) return check.reads.find(([name]) => name === key)?.[1];
  if (check.tool !== 'adb') return;
  return check.commands[['Setup complete', 'Android API'].includes(key) ? 0 : 1];
}

function commands({ check, source, rows }) {
  if (source !== 'CLI' && source !== 'Browser') return [];
  const result = [];
  for (const [key] of rows) {
    if (['ADB', 'Note'].includes(key)) continue;
    const cmd = observedCommand(check, key);
    if (cmd) result.push('adb shell ' + cmd);
    if (key === 'Fastboot protocol') result.push('fastboot getvar version');
    if (key === 'Fastboot slots') result.push('fastboot getvar slot-count');
    if (key === 'Rockchip type') result.push('rkdeveloptool rci');
    if (key === 'Storage') result.push('rkdeveloptool rfi');
    if (key === 'Allwinner chip type') result.push('sunxi-fel ver');
  }
  return result;
}

const isoDay = /^\d{4}-\d\d-\d\d$/;
const isoSec = /^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ$/;
const isoMs = /^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d{1,6}Z$/;
// eslint-disable-next-line no-control-regex -- reject control characters in single-line fields
const controlChars = /[\x00-\x1f\x7f-\x9f\u2028\u2029\u202a-\u202e\u2066-\u2069]/u;
const validKinds = new Set(['check', 'step', 'mode-switch', 'screencap', 'pull', 'backup', 'ram-boot', 'write', 'restore', 'install']);
const validImpacts = new Set(['read-only', 'ram-only', 'write']);
const validStatuses = new Set(['started', 'ok', 'partial', 'failed']);
const validConfidence = new Set(['verified', 'read', 'untested']);
const validTransports = new Set(['adb', 'fastboot', 'rockusb', 'fel', 'serial', 'usb']);

function isSingleLine(v, max = 300) {
  return typeof v === 'string' && v.length > 0 && v.length <= max && !controlChars.test(v);
}

function isIsoDate(v) {
  if (typeof v !== 'string' || (!isoDay.test(v) && !isoSec.test(v) && !isoMs.test(v))) return false;
  const d = v.slice(0, 10);
  return Number.isFinite(Date.parse(d)) && new Date(d).toISOString().slice(0, 10) === d;
}

function validateBenchEntry(entry) {
  if (!entry || typeof entry !== 'object' || Array.isArray(entry)) throw Error('Invalid bench entry.');
  if (
    !isIsoDate(entry.at) ||
    !validKinds.has(entry.kind) ||
    !validImpacts.has(entry.impact) ||
    !validStatuses.has(entry.status) ||
    !validConfidence.has(entry.confidence) ||
    !isSingleLine(entry.title, 200)
  ) {
    throw Error('Bench session entry failed validation.');
  }
  if (entry.transport !== undefined && !validTransports.has(entry.transport)) throw Error('Invalid transport.');
  if (entry.size !== undefined && (!Number.isSafeInteger(entry.size) || entry.size < 0)) throw Error('Invalid size.');
  if (entry.target !== undefined && !isSingleLine(entry.target, 200)) throw Error('Invalid target.');
  if (entry.backupId !== undefined && !isSingleLine(entry.backupId, 80)) throw Error('Invalid backupId.');
  if (entry.origin !== undefined && !['stock', 'post-write'].includes(entry.origin)) throw Error('Invalid backup origin.');
  if (entry.backupOrigin !== undefined && !['stock', 'post-write'].includes(entry.backupOrigin)) throw Error('Invalid backup origin.');
  if (entry.writeOk !== undefined && typeof entry.writeOk !== 'boolean') throw Error('Invalid writeOk.');
  if (entry.readBackMatched !== undefined && typeof entry.readBackMatched !== 'boolean') throw Error('Invalid readBackMatched.');
  if (entry.failurePhase !== undefined && !['write', 'verify'].includes(entry.failurePhase)) throw Error('Invalid failurePhase.');
  if (entry.error !== undefined && !isSingleLine(entry.error, 600)) throw Error('Invalid error.');
  if (entry.results !== undefined) {
    if (!Array.isArray(entry.results) || entry.results.length > 64) throw Error('Invalid results.');
    for (const r of entry.results) {
      if (!r || typeof r !== 'object' || !isSingleLine(r.command, 200) || typeof r.ok !== 'boolean') {
        throw Error('Invalid result row.');
      }
    }
  }
}

function validateBenchSession(data) {
  if (
    !data ||
    typeof data !== 'object' ||
    Array.isArray(data) ||
    data.version !== 'gather-bench-v1' ||
    typeof data.device !== 'string' ||
    !label.test(data.device) ||
    !isIsoDate(data.created) ||
    !isIsoDate(data.updated) ||
    !Array.isArray(data.backups) ||
    !Array.isArray(data.entries) ||
    data.entries.length > 500
  ) {
    throw Error('Invalid gather-bench-v1 session.');
  }
  for (const entry of data.entries) validateBenchEntry(entry);
  return data;
}

function parseInput(text) {
  const parsed = JSON.parse(text);
  if (parsed && typeof parsed === 'object' && !Array.isArray(parsed) && parsed.version === 'gather-bench-v1') {
    return { kind: 'bench', session: validateBenchSession(parsed) };
  }
  return { kind: 'evidence', attempt: readEvidence(text) };
}

function renderEvidenceAttempt(index, attempt, { state, missing, attention, outcome, handback }) {
  const { check, date, source, rows } = attempt;
  const lines = [
    index + '. **' + source + ' · ' + check.id + '** (' + date + ')',
    '',
    '   ~~~text',
    '   ' + JSON.stringify(scriptFile(check)),
  ];
  const reads = commands(attempt);
  if (reads.length) lines.push('   Planned reads (a connection can end early)', ...reads.map((cmd) => '   $ ' + cmd));
  for (const row of rows) {
    const [key, value] = row;
    if (key === 'Note') continue; // free text stays with the reviewer
    const level = confidence(source, row);
    state.add(level);
    if (level === 'untested') missing.add(key);
    if (needsReview(row)) attention.add(key);
    if (handback.has(key)) outcome.set(key, plain(value));
    lines.push('   ' + level + ' | ' + key + ' — ' + plain(value));
  }
  lines.push('   ~~~', '');
  return lines;
}

function renderBenchEntry(index, entry, { state, missing, attention, outcome }) {
  const date = plain(entry.at.slice(0, 10));
  const level = entry.confidence;
  state.add(level);
  if (entry.status !== 'ok') attention.add(plain(entry.title));
  if (level === 'untested') missing.add(plain(entry.title));

  const lines = [
    index +
      '. **Bench · ' +
      plain(entry.title) +
      '** (' +
      date +
      ', ' +
      plain(entry.impact) +
      ', ' +
      plain(level) +
      ')',
    '',
    '   ~~~text',
  ];
  if (entry.transport) lines.push('   transport: ' + plain(entry.transport));
  if (entry.kind === 'backup') {
    const summary =
      entry.status === 'ok'
        ? 'Verified read-twice (' +
          (entry.origin ?? 'stock') +
          ', ' +
          String(entry.size) +
          ' bytes, id ' +
          plain(entry.backupId) +
          ')'
        : 'Failed — ' + plain(entry.error || 'mismatch');
    lines.push('   target: ' + plain(entry.target), '   backup: ' + summary);
    outcome.set('Stock backup (' + plain(entry.target) + ')', summary);
  } else if (entry.kind === 'write' || entry.kind === 'restore') {
    const heading = entry.kind === 'restore' ? 'Undo restore' : 'Storage write';
    const isStarted = entry.status === 'started';
    const isMismatch =
      entry.failurePhase === 'verify' &&
      /did not match|changed unexpectedly/i.test(String(entry.error ?? ''));
    const writeLabel = isStarted ? 'unconfirmed (interrupted)' : entry.writeOk ? 'completed' : 'failed';
    const readBackLabel = isStarted
      ? 'unconfirmed (interrupted)'
      : entry.readBackMatched
        ? 'matched'
        : !entry.writeOk
          ? 'not run'
          : isMismatch
            ? 'mismatch'
            : 'unavailable';
    const handbackSummary = isStarted
      ? 'Interrupted before completion (unconfirmed)'
      : entry.readBackMatched
        ? 'Write completed and read-back matched'
        : !entry.writeOk
          ? 'Write failed before verification'
          : isMismatch
            ? 'Write completed, read-back did not match'
            : 'Write completed, read-back verification unavailable';
    lines.push(
      '   target: ' +
        plain(entry.target) +
        ' (backup ' +
        plain(entry.backupId) +
        ', ' +
        plain(entry.backupOrigin ?? 'stock') +
        ', ' +
        String(entry.size) +
        ' bytes)',
      '   status: ' + plain(entry.status),
      '   write: ' + writeLabel,
      '   read-back: ' + readBackLabel,
    );
    if (entry.error) lines.push('   error (' + plain(entry.failurePhase || 'unknown') + '): ' + plain(entry.error));
    outcome.set(heading + ' (' + plain(entry.target) + ')', handbackSummary);
  } else if (entry.kind === 'ram-boot') {
    lines.push('   ram-boot: ' + plain(entry.status) + ' (' + String(entry.size) + ' bytes)');
  } else if (entry.kind === 'pull') {
    lines.push(
      '   pull: ' +
        plain(entry.target) +
        ' — ' +
        (entry.status === 'ok' ? String(entry.size) + ' bytes' : plain(entry.error || 'failed')),
    );
  } else if (Array.isArray(entry.results)) {
    // Keep raw device stdout out of research drafts by default to prevent accidental identifier leaks.
    for (const r of entry.results) {
      lines.push('   $ ' + plain(r.command) + ' -> ' + (r.ok ? 'ok' : 'failed'));
    }
  }
  lines.push('   ~~~', '');
  return lines;
}

export function research(texts) {
  const inputs = texts.map(parseInput);
  if (!inputs.length) throw Error();
  const names = new Set(inputs.map((item) => (item.kind === 'bench' ? item.session.device : item.attempt.check.name)));
  if (names.size !== 1) throw Error();
  const rawName = [...names][0];
  if (clean(rawName) !== rawName) throw Error();
  const device = plain(rawName);
  const state = new Set();
  const missing = new Set();
  const attention = new Set();
  const outcome = new Map();
  const handback = new Set([
    'Way back',
    'Stock copy coverage',
    'Stock file comparison',
    'Recovery outcome',
    'Settings on return',
    'Temporary apps',
    'Physical checks',
    'Radio on return',
    'Final device state',
  ]);
  const lines = [];
  let count = 0;
  let lastDate = '';
  let hasBench = false;

  for (const item of inputs) {
    if (item.kind === 'evidence') {
      count += 1;
      lastDate = item.attempt.date;
      lines.push(...renderEvidenceAttempt(count, item.attempt, { state, missing, attention, outcome, handback }));
    } else {
      hasBench = true;
      lastDate = plain(item.session.updated.slice(0, 10));
      for (const entry of item.session.entries) {
        count += 1;
        if (entry.kind === 'check' && entry.evidence) {
          const attempt = readEvidence(JSON.stringify(entry.evidence));
          lines.push(...renderEvidenceAttempt(count, attempt, { state, missing, attention, outcome, handback }));
        } else {
          lines.push(...renderBenchEntry(count, entry, { state, missing, attention, outcome }));
        }
      }
    }
  }

  const level = state.has('verified') ? 'verified' : state.has('read') ? 'read' : 'untested';
  const date = lastDate || new Date().toISOString().slice(0, 10);
  const reproduceText = hasBench
    ? 'Review each step with `gather plan` or `gather steps` (or `node gather/cli.mjs ...` from a checkout). Every storage write requires a verified read-twice stock backup in the same session and immediate read-back verification. Keep backups and local bench sessions outside Git.'
    : 'Save the JSON line from each pass as a separate script. Review it with `gather plan script.json` (or `node gather/cli.mjs plan script.json`). Use only an already available connection. Device reads leave storage alone. Record any separately approved Kiln changes and how they were undone.';

  return [
    '---',
    'topic: hardware',
    'evidence: ' + level,
    '---',
    '',
    '# ' + device + ' bring-up',
    '',
    '**Status (' +
      date +
      '): untested.** Confirm the overall outcome, revision, firmware and tool versions before publishing. The observations below have individual confidence levels.',
    '',
    '## Question',
    '',
    'Which capabilities and recovery steps have evidence for this revision?',
    '',
    '## How we got here',
    '',
    'Record the starting state, constraints and why each pass was chosen.',
    '',
    '## What we tried',
    '',
    'Confidence applies to individual results. Verify the source of each report. A saved capture or an owner answer counts as read. Missing or inconclusive checks stay untested.',
    '',
    ...lines,
    '## Result',
    '',
    attention.size
      ? 'Review these outcomes before proceeding — ' + [...attention].join(', ') + '.'
      : 'Record what the observations establish. A completed check alone cannot establish that the panel is ready.',
    '',
    '## How to reproduce',
    '',
    reproduceText,
    '',
    '## Recovery and handback',
    '',
    ...(outcome.size
      ? [...outcome].map(([key, value]) => '- ' + key + ' — ' + value)
      : ['Recovery and handback have no recorded observations.']),
    '',
    'Confirm the last reported state with the owner. Never infer a successful recovery from matching stock files.',
    '',
    '## Open questions',
    '',
    missing.size
      ? 'Unconfirmed in at least one pass — ' + [...missing].join(', ') + '.'
      : 'Record the next test or why work stopped.',
    'Review for private details before sharing. Omitted answers, raw command stdout and free-form notes are excluded.',
  ].join('\n');
}
