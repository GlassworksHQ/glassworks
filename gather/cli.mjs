#!/usr/bin/env node
import { constants as osConstants } from 'node:os';
import { parseArgs } from 'node:util';
import { profiles, label, questions, scriptFile, connections } from './checks/new-device.mjs';
import { androidResults, commands, layoutResults, report } from './checks/recipes.mjs';
import { confidence, evidenceFile, questionName, serialMarkers } from './checks/evidence.mjs';
import { compareCopies, loadCheck, output, readText } from './cli/files.mjs';
import { available, collect, tools } from './cli/transports.mjs';
import { clean, research } from './cli/research.mjs';
import { trialAnswers } from './cli/beta.mjs';
import { promptOwner } from './cli/questions.mjs';
import {
  cleanupTempFiles,
  formatStatus,
  initSession,
  killActiveTools,
  listSteps,
  loadSession,
  recordCheckInSession,
  runBenchBackup,
  runBenchFlash,
  runBenchInstall,
  runBenchPull,
  runBenchRamBoot,
  runBenchRestore,
  runBenchStep,
} from './cli/bench.mjs';

for (const sig of ['SIGINT', 'SIGTERM', 'SIGHUP']) {
  process.on(sig, () => {
    killActiveTools(sig);
    cleanupTempFiles();
    process.exit(128 + (osConstants.signals[sig] ?? 15));
  });
}

const usage = [
  'Gather · local bring-up and bench runner',
  '  gather profiles [--json] [--out FILE]',
  '  gather steps [--transport adb|fastboot|rockusb|fel|serial] [--json]',
  '  gather plan [SCRIPT] [--device NAME | --frame ID] [--json] [--out FILE]',
  '  gather plan --steps model,port,adb-display [--mode-switch fastboot|rockusb]',
  '  gather run [SCRIPT] [--via TRANSPORT] [--session DIR] [--json] [--out FILE]',
  '  gather research REPORT-OR-SESSION.json ... [--out draft.md]',
  '',
  'Direct local bench (when you have the panel on your desk, zero Gather login needed):',
  '  gather bench init --session DIR --device NAME [--frame ID]',
  '  gather bench status --session DIR [--json]',
  '  gather bench step [STEP_ID] --session DIR [--transport T --cmd CMD ...] [--confirm] [--json]',
  '  gather bench pull --session DIR --path /remote/file --out LOCAL_FILE',
  '  gather bench backup --session DIR --transport rockusb|adb|fel --target TARGET [--name LABEL]',
  '  gather bench ram-boot --session DIR --transport fastboot|rockusb|fel --image FILE [--spl] --confirm',
  '  gather bench flash --session DIR --transport rockusb|adb --target TARGET --image FILE [--backup ID] [--allow-uboot-a] --confirm',
  '  gather bench restore --session DIR --backup ID [--allow-uboot-a] [--force-restore] --confirm',
  '  gather bench install --session DIR --apk FILE [--device-owner C] [--set-home C] [--disable-pkg P ...] --confirm',
  '',
  'SCRIPT is day0, a profile, a Gather /check link, a saved script, or - for stdin.',
  'Use --frame ID with a saved title or profile. Use --device only for a public product name.',
  'Run options:',
  '  --ask                 Ask unanswered questions in this terminal. Enter skips a question.',
  '  --answer ID=VALUE     Repeat for each known answer, or use --answers FILE for a JSON object.',
  '  --via adb             One authorized USB device. Optionally --wait 1..60 seconds for it.',
  '  --via usb --usb-id VVVV:PPPP   One matching USB device on macOS or Linux.',
  '  --via fastboot | rockusb | fel   Identify the current mode only. No restarts.',
  '  --serial-log FILE     Summarize an existing receive-only log (up to 64 KiB).',
  '  --capture FILE        Replay an array of Android results in plan order, null for a missing read.',
  '  --kiln-report FILE    Use trial --frame ID to summarize a saved Kiln beta test.',
  '  --compare FILE FILE   Compare two separate stock reads locally for a copy-proof question.',
  '  --session DIR         Also append this check result to a local bench session.',
  '',
  'Safety: prohibited commands are refused, every flash requires a verified read-twice backup in the',
  'same session plus immediate read-back verification, and non-read-only steps require --confirm.',
  'No uploads. No overwrites. Keep local bench sessions and backups outside Git.',
].join('\n');

const stringOpts = [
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
  'session',
  'transport',
  'transport-id',
  'title',
  'path',
  'target',
  'name',
  'image',
  'backup',
  'apk',
  'device-owner',
  'set-home',
];
const options = Object.fromEntries(stringOpts.map((name) => [name, { type: 'string' }]));
Object.assign(options, {
  json: { type: 'boolean' },
  ask: { type: 'boolean' },
  help: { type: 'boolean', short: 'h' },
  compare: { type: 'boolean' },
  confirm: { type: 'boolean' },
  spl: { type: 'boolean' },
  'allow-uboot-a': { type: 'boolean' },
  'force-restore': { type: 'boolean' },
  answer: { type: 'string', multiple: true },
  cmd: { type: 'string', multiple: true },
  'disable-pkg': { type: 'string', multiple: true },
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
  const evidence = evidenceFile(check, rows, source);
  if (opts.session) await recordCheckInSession(opts.session, evidence, failed);
  return opts.json ? pretty(evidence) : report(check, rows, source);
}

function parseWait(wait) {
  if (!wait) return 0;
  requireThat(/^(?:[1-9]|[1-5]\d|60)$/.test(wait), 'Use --wait 1..60.');
  return Number(wait);
}

async function handleBench(sub, args, opts) {
  const allowed = {
    init: ['session', 'device', 'frame', 'json'],
    status: ['session', 'json', 'out'],
    step: ['session', 'transport', 'cmd', 'title', 'confirm', 'wait', 'transport-id', 'json', 'out'],
    pull: ['session', 'path', 'out', 'wait', 'transport-id', 'json'],
    backup: ['session', 'transport', 'target', 'name', 'wait', 'transport-id', 'json'],
    'ram-boot': ['session', 'transport', 'image', 'spl', 'confirm', 'json'],
    flash: ['session', 'transport', 'target', 'image', 'backup', 'allow-uboot-a', 'confirm', 'wait', 'transport-id', 'json'],
    restore: ['session', 'backup', 'allow-uboot-a', 'force-restore', 'confirm', 'wait', 'transport-id', 'json'],
    install: ['session', 'apk', 'device-owner', 'set-home', 'disable-pkg', 'confirm', 'wait', 'transport-id', 'json'],
  };
  requireThat(sub && Object.hasOwn(allowed, sub), 'Unknown bench subcommand. Use --help.');
  requireThat(
    Object.keys(opts).every((k) => allowed[sub].includes(k)),
    'Invalid option for bench ' + sub + '. Use --help.',
  );
  requireThat(Boolean(opts.session), 'Specify --session DIR.');
  const wait = parseWait(opts.wait);
  const transportId = opts['transport-id'];

  if (sub === 'init') {
    requireThat(!args.length, 'bench init takes no positional arguments.');
    const session = await initSession(opts.session, { device: opts.device, frame: opts.frame });
    return output(undefined, opts.json ? pretty(session) : formatStatus(session));
  }
  if (sub === 'status') {
    requireThat(!args.length, 'bench status takes no positional arguments.');
    const session = await loadSession(opts.session);
    return output(opts.out, opts.json ? pretty(session) : formatStatus(session));
  }
  if (sub === 'step') {
    requireThat(args.length <= 1, 'Pass at most one Gather step ID.');
    const { entry, ok } = await runBenchStep(opts.session, {
      stepId: args[0],
      transport: opts.transport,
      commands: opts.cmd,
      title: opts.title,
      confirm: Boolean(opts.confirm),
      wait,
      transportId,
      out: opts.out,
    });
    if (!ok) process.exitCode = 2;
    const text = opts.json
      ? pretty(entry)
      : [
          entry.id + ' [' + entry.status + '] ' + entry.title + ' (' + entry.transport + ', ' + entry.impact + ')',
          ...entry.results.flatMap((r) => ['$ ' + r.command, r.output || (r.ok ? 'ok' : 'failed')]),
        ].join('\n');
    return output(opts.out, text);
  }
  if (sub === 'pull') {
    requireThat(!args.length, 'bench pull takes no positional arguments.');
    const { entry, ok } = await runBenchPull(opts.session, { path: opts.path, out: opts.out, wait, transportId });
    if (!ok) process.exitCode = 2;
    return output(
      undefined,
      opts.json
        ? pretty(entry)
        : entry.id + ' [' + entry.status + '] ' + entry.title + (ok ? ' (' + entry.size + ' bytes)' : ' — ' + entry.error),
    );
  }
  if (sub === 'backup') {
    requireThat(!args.length, 'bench backup takes no positional arguments.');
    const { entry, backup, ok } = await runBenchBackup(opts.session, {
      transport: opts.transport,
      target: opts.target,
      name: opts.name,
      wait,
      transportId,
    });
    if (!ok) process.exitCode = 2;
    return output(
      undefined,
      opts.json
        ? pretty(entry)
        : ok
          ? entry.id + ' [ok] Verified read-twice backup ' + backup.id + ' (' + backup.size + ' bytes, sha256:' + backup.sha256.slice(0, 12) + ')'
          : entry.id + ' [failed] ' + entry.error,
    );
  }
  if (sub === 'ram-boot') {
    requireThat(!args.length, 'bench ram-boot takes no positional arguments.');
    const { entry, ok } = await runBenchRamBoot(opts.session, {
      transport: opts.transport,
      image: opts.image,
      spl: Boolean(opts.spl),
      confirm: Boolean(opts.confirm),
    });
    if (!ok) process.exitCode = 2;
    return output(undefined, opts.json ? pretty(entry) : entry.id + ' [' + entry.status + '] ' + entry.title + '\n' + entry.output);
  }
  if (sub === 'flash') {
    requireThat(!args.length, 'bench flash takes no positional arguments.');
    const { entry, ok } = await runBenchFlash(opts.session, {
      transport: opts.transport,
      target: opts.target,
      image: opts.image,
      backupId: opts.backup,
      allowUbootA: Boolean(opts['allow-uboot-a']),
      confirm: Boolean(opts.confirm),
      wait,
      transportId,
    });
    if (!ok) process.exitCode = 2;
    return output(
      undefined,
      opts.json
        ? pretty(entry)
        : ok
          ? entry.id + ' [ok] Write completed and read-back matched (' + entry.size + ' bytes, backup ' + entry.backupId + ')'
          : entry.id + ' [failed:' + entry.failurePhase + '] ' + entry.error,
    );
  }
  if (sub === 'restore') {
    requireThat(!args.length, 'bench restore takes no positional arguments.');
    const { entry, ok } = await runBenchRestore(opts.session, {
      backupId: opts.backup,
      allowUbootA: Boolean(opts['allow-uboot-a']),
      forceRestore: Boolean(opts['force-restore']),
      confirm: Boolean(opts.confirm),
      wait,
      transportId,
    });
    if (!ok) process.exitCode = 2;
    return output(
      undefined,
      opts.json
        ? pretty(entry)
        : ok
          ? entry.id + ' [ok] ' + (entry.backupOrigin === 'stock' ? 'Stock' : 'Post-write') + ' backup ' + entry.backupId + ' restored and read-back matched'
          : entry.id + ' [failed:' + entry.failurePhase + '] ' + entry.error,
    );
  }
  if (sub === 'install') {
    requireThat(!args.length, 'bench install takes no positional arguments.');
    const { entry, ok } = await runBenchInstall(opts.session, {
      apk: opts.apk,
      deviceOwner: opts['device-owner'],
      setHome: opts['set-home'],
      disablePkgs: opts['disable-pkg'] ?? [],
      confirm: Boolean(opts.confirm),
      wait,
      transportId,
    });
    if (!ok) process.exitCode = 2;
    return output(
      undefined,
      opts.json
        ? pretty(entry)
        : [
            entry.id + ' [' + entry.status + '] ' + entry.title,
            ...entry.results.map((r) => '  ' + (r.ok ? 'ok' : 'failed') + ' · ' + r.command),
            ...(entry.undoCommands?.length ? ['Undo commands:', ...entry.undoCommands.map((c) => '  ' + c)] : []),
          ].join('\n'),
    );
  }
}

async function main() {
  const {
    values: opts,
    positionals: [cmd, ...args],
  } = parseArgs({ options, allowPositionals: true });
  if (!cmd || opts.help) return console.log(usage);
  requireThat(
    Object.values(opts).every((v) => v !== '' && (!Array.isArray(v) || v.every((item) => item !== ''))),
    'Options need a value.',
  );
  if (cmd === 'bench') {
    const [sub, ...rest] = args;
    return handleBench(sub, rest, opts);
  }
  const common = ['json', 'out', 'device', 'frame', 'steps', 'mode-switch'];
  const runOpts = [
    ...common,
    'via',
    'usb-id',
    'wait',
    'capture',
    'serial-log',
    'answers',
    'kiln-report',
    'ask',
    'compare',
    'answer',
    'session',
  ];
  const valid = {
    profiles: ['json', 'out'],
    steps: ['transport', 'json', 'out'],
    research: ['out'],
    plan: common,
    run: runOpts,
  };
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
  if (cmd === 'steps') {
    requireThat(!args.length, 'Use steps without positional arguments.');
    const items = listSteps(opts.transport);
    return output(
      opts.out,
      opts.json
        ? pretty(items)
        : items.map((s) => s.id.padEnd(18) + s.transport.padEnd(10) + s.impact.padEnd(11) + s.title).join('\n'),
    );
  }
  if (cmd === 'research') {
    requireThat(args.length && args.length <= 40, 'Use research with 1 to 40 Gather evidence or session files.');
    const reports = [];
    for (const arg of args) reports.push(await readText(arg, 4 * 1024 * 1024));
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
    error instanceof UsageError || error?.safe === true
      ? error.message
      : error.code === 'EEXIST'
        ? 'Output already exists. Choose a new file.'
        : 'Could not process this input. Check the script, selected files and options with --help.',
  );
  process.exitCode = 1;
});
