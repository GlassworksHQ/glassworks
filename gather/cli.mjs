#!/usr/bin/env node
import { parseArgs } from 'node:util';
import { profiles, label, questions, scriptFile, connections } from './checks/new-device.mjs';
import { androidResults, commands, layoutResults, report } from './checks/recipes.mjs';
import { confidence, evidenceFile, questionName, serialMarkers } from './checks/evidence.mjs';
import { compareCopies, loadCheck, output, readText } from './cli/files.mjs';
import { available, collect, tools } from './cli/transports.mjs';
import { clean, research } from './cli/research.mjs';
import { trialAnswers } from './cli/beta.mjs';
import { promptOwner } from './cli/questions.mjs';

const usage = [
  'Gather · local bring-up',
  '  node gather/cli.mjs profiles',
  '  node gather/cli.mjs plan [SCRIPT] [--device NAME | --frame ID] [--json] [--out FILE]',
  '  node gather/cli.mjs plan --steps model,port,adb-display [--mode-switch fastboot|rockusb]',
  '  node gather/cli.mjs run [SCRIPT] [--via TRANSPORT] [--json] [--out FILE]',
  '  node gather/cli.mjs research REPORT.json ... [--out draft.md]',
  '',
  'SCRIPT is day0, a profile, a Gather /check link, a saved script, or - for stdin.',
  'Use --frame ID with a saved title or profile. Use --device only for a public product name.',
  'Plan shows the exact reads, valid answers and browser link. Plan --json saves the script.',
  'Run needs at least one of the following options. Run --json saves evidence for review.',
  '  --ask                 Ask unanswered questions in this terminal. Enter skips a question.',
  '  --answer ID=VALUE     Repeat for each known answer, or use --answers FILE for a JSON object.',
  '  --via adb             One authorized USB device. Optionally --wait 1..60 seconds for it.',
  '  --via usb --usb-id VVVV:PPPP   One matching USB device on macOS or Linux.',
  '  --via fastboot | rockusb | fel   Identify the current mode only. No restarts.',
  '  --serial-log FILE     Summarize an existing receive-only log (up to 64 KiB).',
  '  --capture FILE        Replay an array of Android results in plan order, null for a missing read.',
  '  --kiln-report FILE    Use trial --frame ID to summarize a saved Kiln beta test.',
  '  --compare FILE FILE   Compare two separate stock reads locally for a copy-proof question.',
  '',
  'No uploads. No overwrites. Review before sharing. A partial read or mismatch exits with code 2.',
].join('\n');

const options = Object.fromEntries(
  [
    'out',
    'device',
    'frame',
    'via',
    'usb-id',
    'wait',
    'capture',
    'serial-log',
    'answers',
    'kiln-report',
    'steps',
    'mode-switch',
  ].map((name) => [name, { type: 'string' }]),
);
Object.assign(options, {
  json: { type: 'boolean' },
  ask: { type: 'boolean' },
  help: { type: 'boolean', short: 'h' },
  compare: { type: 'boolean' },
  answer: { type: 'string', multiple: true },
});
const pretty = (data) => JSON.stringify(data, null, 2);
const url = (check) => 'https://gather.glassworks.dev/check#' + (check.fragment ?? check.id);
function plan(check) {
  const paths = available(check);
  const items = [check.title, url(check), '', 'Read-only · nothing runs during planning.'];
  for (const id of check.questions ?? []) {
    const [, choices] = questions[id];
    items.push(id + ' — ' + questionName(id) + ' · ' + (choices?.join(' / ') ?? 'Public product name only'));
  }
  for (const path of paths) items.push('--via ' + path + ' · ' + tools[path]);
  if (check.paths?.includes('serial')) items.push('--serial-log FILE · keep only known boot markers');
  if (check.questions?.includes('copy-proof'))
    items.push('--compare FILE FILE · local comparison only, no image or checksum leaves this computer');
  if (check.questions?.includes('trial-stage'))
    items.push('--kiln-report FILE · use --frame ID with the saved beta recording for that frame');
  if (check.modeSwitch)
    items.push(
      'Optional restart to ' +
        connections[check.modeSwitch][0] +
        ' and return require separate owner approval in the browser. The CLI stays in the current mode.',
    );
  if (check.usb === 'Loader')
    items.push('Use the browser for the partition table or --capture with [userdata start, sector count].');
  if (check.commands.length) items.push('', commands(check));
  return items.join('\n');
}

function requireThat(condition, message) {
  if (!condition) throw new UsageError(message);
}
class UsageError extends Error {}

async function responses(check, opts, pair) {
  const ids = check.questions ?? [];
  const input = opts.answers ? JSON.parse(await readText(opts.answers)) : {};
  requireThat(input && typeof input === 'object' && !Array.isArray(input), 'Use a JSON object for answers.');
  const answers = new Map(Object.entries(input));
  if (opts['kiln-report']) {
    const recorded = trialAnswers(await readText(opts['kiln-report'], 65536), opts.frame);
    for (const [id, value] of Object.entries(recorded)) {
      requireThat(!answers.has(id), 'Keep answers from the beta recording separate.');
      answers.set(id, value);
    }
  }
  for (const raw of opts.answer ?? []) {
    const split = raw.indexOf('=');
    const id = raw.slice(0, split);
    requireThat(split > 0 && !answers.has(id), 'Use --answer ID=VALUE once per question.');
    answers.set(id, raw.slice(split + 1));
  }
  if (opts.ask) {
    requireThat(process.stdin.isTTY && ids.length, 'Use --ask in a terminal with a script that includes questions.');
    await promptOwner(
      ids.filter((id) => !opts.compare || id !== 'copy-proof'),
      answers,
    );
  }
  for (const [id, value] of answers) {
    requireThat(
      ids.includes(id) &&
        typeof value === 'string' &&
        (id === 'model' ? label.test(value) && value === clean(value) : questions[id][1].includes(value)),
      'Unknown question or invalid answer. Use plan to see the choices.',
    );
  }
  if (opts.compare) {
    requireThat(
      ids.includes('copy-proof') && !answers.has('copy-proof'),
      'Use --compare only for a copy-proof question without a supplied answer.',
    );
    answers.set('copy-proof', await compareCopies(pair));
  }
  return ids.map((id) => [questionName(id), answers.get(id) ?? 'Not attempted']);
}

async function replay(check, file) {
  const raw = JSON.parse(await readText(file, 2 * 1024 * 1024));
  requireThat(Array.isArray(raw), 'Use a JSON array of results.');
  if (check.usb === 'Loader') {
    requireThat(raw.length === 2, 'Use [userdata start, sector count].');
    return layoutResults([{ name: 'userdata', startLba: raw[0], sectors: raw[1] }]);
  }
  requireThat(
    check.commands.length &&
      raw.length <= check.commands.length &&
      raw.every((v) => v === null || typeof v === 'string'),
    'Use a string or null for each selected Android read, in order.',
  );
  return androidResults(
    check,
    raw.map((v) => v ?? undefined),
  );
}

async function run(check, opts, pair) {
  const { via, capture, wait, 'usb-id': usbId, 'serial-log': log, 'kiln-report': trial } = opts;
  requireThat(
    via || capture || log || trial || opts.compare || opts.answer || opts.answers || opts.ask,
    'Select one way to collect evidence. Use plan first.',
  );
  requireThat(!opts['mode-switch'], 'Only plan can request an optional browser restart. The CLI never changes mode.');
  requireThat(
    !via || available(check).includes(via),
    'That transport is not available in this script. Use plan to see the options.',
  );
  requireThat(!wait || (via === 'adb' && /^(?:[1-9]|[1-5]\d|60)$/.test(wait)), 'Use --wait 1..60 only with --via adb.');
  requireThat(
    via === 'usb' ? /^[a-f0-9]{4}:[a-f0-9]{4}$/i.test(usbId) : !usbId,
    'Use --usb-id VVVV:PPPP only with --via usb.',
  );
  requireThat(
    !(capture || trial) || (!via && !log && !opts.compare && !(capture && trial)),
    'Keep saved captures and live checks in separate passes.',
  );
  requireThat(!trial || opts.frame, 'Specify the matching --frame ID for a saved beta test.');
  requireThat(!log || check.paths?.includes('serial'), 'This script has no serial check.');
  const rows = await responses(check, opts, pair);
  if (log) rows.push(['Serial', serialMarkers(await readText(log, 65536))]);
  if (capture) rows.push(...(await replay(check, capture)));
  if (via) rows.push(...(await collect(check, { via, wait: Number(wait ?? 0), usbId: usbId?.toLowerCase() })));
  for (const path of check.paths ?? []) {
    if (path === via || (path === 'usb' && (via === 'adb' || capture)) || (path === 'serial' && log)) continue;
    rows.push([connections[path][0], 'Not attempted']);
  }
  const source = capture || trial ? 'Saved capture' : 'CLI';
  const failed = rows.some(
    (row) =>
      row[1] !== 'Not attempted' &&
      ((confidence(source, row) === 'untested' && !check.questions?.some((id) => questionName(id) === row[0])) ||
        ['Differ', 'Verification failed', 'Failed'].includes(row[1])),
  );
  if (failed) process.exitCode = 2;
  return opts.json ? pretty(evidenceFile(check, rows, source)) : report(check, rows, source);
}

async function main() {
  const {
    values: opts,
    positionals: [cmd, ...args],
  } = parseArgs({ options, allowPositionals: true });
  if (!cmd || opts.help) return console.log(usage);
  requireThat(
    Object.values(opts).every((v) => v !== ''),
    'Options need a value.',
  );
  const common = ['json', 'out', 'device', 'frame', 'steps', 'mode-switch'];
  const valid = { profiles: ['json', 'out'], research: ['out'], plan: common, run: Object.keys(options) };
  requireThat(
    Object.hasOwn(valid, cmd) && Object.keys(opts).every((k) => valid[cmd].includes(k)),
    'Unknown command or invalid option. Use --help.',
  );
  if (cmd === 'profiles') {
    requireThat(!args.length, 'Use profiles without a script.');
    return output(
      opts.out,
      opts.json
        ? pretty(profiles)
        : Object.entries(profiles)
            .map(([id, p]) => id.padEnd(12) + p.title)
            .join('\n'),
    );
  }
  if (cmd === 'research') {
    requireThat(args.length && args.length <= 40, 'Use research with 1 to 40 Gather evidence files.');
    const reports = [];
    for (const arg of args) reports.push(await readText(arg));
    return output(opts.out, research(reports));
  }
  const [input, ...pair] = args;
  requireThat(
    pair.length === (opts.compare ? 2 : 0),
    'Use one script and, only with --compare, two separate stock reads.',
  );
  const check = await loadCheck(input, opts);
  requireThat(check && clean(check.name) === check.name, 'Use a Gather script with a public product name.');
  if (cmd === 'plan') return output(opts.out, opts.json ? pretty(scriptFile(check)) : plan(check));
  return output(opts.out, await run(check, opts, pair));
}

main().catch((error) => {
  // Native errors, CLI arguments and parse excerpts can contain a private path or a raw device response.
  console.error(
    error instanceof UsageError
      ? error.message
      : error.code === 'EEXIST'
        ? 'Output already exists. Choose a new file.'
        : 'Could not process this input. Check the script, selected files and options with --help.',
  );
  process.exitCode = 1;
});
