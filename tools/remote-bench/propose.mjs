#!/usr/bin/env node
// Local CLI for proposing a command to a connected Remote Bench Relay owner browser,
// waiting for explicit owner approval, and printing the sanitized reply.
//
// Touches: local control API ONLY (127.0.0.1:8789 by default). The owner may opt into a limited set of automatic probes.

import { writeTargets, readTarget } from './backups.mjs';

const args = process.argv.slice(2);
const controlUrl = process.env.BENCH_CONTROL_URL || 'http://127.0.0.1:8789';

function usage() {
  console.error(`Usage:
  node tools/remote-bench/propose.mjs \\
    [--kiln] [--transport serial|adb|fastboot|fel|rockusb] \\
    --title "Short title" \\
    --impact read-only|ram-only|write \\
    --explain "Plain-English explanation of what this does and why" \\
    --cmd "command 1" [--cmd "command 2" ...] \\
    [--prompt "u-boot=>"] [--timeout-ms <ms>] [--backup <read-proposal-id>] [--pace-ms 4] [--wait-ms 300000]
  node tools/remote-bench/propose.mjs [--kiln] --action|--screenshot|--artifact|--pull <path> --title "Power cycle" --explain "Disconnect and reconnect power."
  node tools/remote-bench/propose.mjs --wait-for browser|kiln|kiln-requests|terminal|serial|adb|fastboot|fel|rockusb
  node tools/remote-bench/propose.mjs --terminal [--follow]
  node tools/remote-bench/propose.mjs --status`);
  process.exit(2);
}

let transport, target, attachment, path;
let title = '';
let impact = '';
let explanation = '';
const commands = [];
let waitPrompt = 'u-boot=>';
let timeoutMs;
const backupSteps = [];
let paceMs = 4;
let waitMs = 300000;
let terminal = false, follow = false;
let statusOnly = false, action = false, json = false, waitFor;

for (let i = 0; i < args.length; i++) {
  const a = args[i];
  if (a === '--kiln') { target = 'kiln'; continue; }
  if (a === '--terminal') { terminal = true; continue; }
  if (a === '--follow') { follow = true; continue; }
  if (a === '--pull') { action = true; attachment = 'pull'; path = args[++i]; continue; }
  if (a === '--screenshot' || a === '--artifact') { action = true; attachment = a.slice(2); continue; }
  if (a === '--action') { action = true; continue; }
  if (a === '--json') { json = true; continue; }
  if (a === '--wait-for') { waitFor = args[++i]; continue; }
  if (a === '--status') { statusOnly = true; continue; }
  if (a === '--transport') { transport = args[++i] || 'serial'; continue; }
  if (a === '--title') { title = args[++i] || ''; continue; }
  if (a === '--impact') { impact = args[++i] || ''; continue; }
  if (a === '--explain') { explanation = args[++i] || ''; continue; }
  if (a === '--backup') { backupSteps.push(args[++i]); continue; }
  if (a === '--cmd') { commands.push(args[++i] || ''); continue; }
  if (a === '--prompt') { waitPrompt = args[++i] ?? ''; continue; }
  if (a === '--timeout-ms') { timeoutMs = Number(args[++i]); continue; }
  if (a === '--pace-ms') { paceMs = Number(args[++i]); continue; }
  if (a === '--wait-ms') { waitMs = Number(args[++i]); continue; }
  usage();
}

if (terminal) {
  const res = await fetch(controlUrl + '/terminal' + (follow ? '?follow=1' : ''));
  if (!res.ok) throw Error('Terminal unavailable');
  if (res.headers.get('X-Bench-Live') !== 'yes') console.error('[bench] Terminal sharing is off. Showing any recent output.');
  const { pipeline } = await import('node:stream/promises');
  await pipeline(res.body,process.stdout);
  process.exit(0);
}
if (follow) usage();

if (statusOnly || waitFor) {
  const res = await fetch(controlUrl + (waitFor ? `/wait-for-transport?transport=${encodeURIComponent(waitFor)}&timeoutMs=${waitMs}` : '/status'));
  console.log(JSON.stringify(await res.json(), null, 2));
  process.exit(res.ok ? 0 : 1);
}

transport ??= target ? 'adb' : 'serial';
if (target && !action && !impact) impact = 'read-only';
if (!title || !explanation || (action ? commands.length || impact : !impact || !commands.length)) usage();

const backups = [];
const targets = new Set(commands.flatMap(writeTargets));
for (const id of backupSteps) {
  const step = await (await fetch(controlUrl + '/proposals/' + encodeURIComponent(id))).json();
  if (step.status !== 'completed') throw new Error('Backup step did not complete');
  for (const result of step.results) {
    if (result.blob && targets.delete(readTarget(step.transport,result.cmd))) backups.push(result.blob);
  }
}
const propRes = await fetch(`${controlUrl}/propose`, {
  method: 'POST',
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify(action ? { target, kind: 'action', attachment, path, title, explanation } : { target, transport, title, impact, explanation, commands, backups, waitPrompt, timeoutMs, paceMs }),
});
const prop = await propRes.json();
if (!propRes.ok) {
  console.error(`Proposal rejected by relay: ${prop.error || propRes.status}`);
  process.exit(1);
}

console.error(`[bench] Proposal ${prop.id} sent (${impact || 'action'}). Waiting for owner...`);
let seq = 0;
const watch = setInterval(async () => {
  try {
    const { progress } = await (await fetch(controlUrl + '/proposals/' + prop.id)).json();
    if (!progress || progress.seq <= seq) return;
    seq = progress.seq;
    console.error(`[bench] ${progress.index + 1}/${commands.length} · ${progress.detail}`);
  } catch { /* The blocking wait below owns the final status. */ }
}, 750);
const waitRes = await fetch(`${controlUrl}/proposals/${encodeURIComponent(prop.id)}/wait?timeoutMs=${waitMs}`);
clearInterval(watch);
const result = await waitRes.json();
if (json) console.log(JSON.stringify(result,null,2));
if (!waitRes.ok && !result.timedOutWaiting) { console.error(result.error); process.exit(1); }

if (result.timedOutWaiting) {
  console.error('[bench] Timed out waiting for owner approval.');
  process.exit(124);
}
if (result.status === 'rejected') {
  console.error(`[bench] Rejected by hardware owner: ${result.reason || 'no reason given'}`);
  process.exit(3);
}
if (result.status !== 'completed') {
  console.error(`[bench] Execution error: ${result.error || result.status}`);
  if (!json && result.output) process.stdout.write(result.output + '\n');
  process.exit(4);
}
if (!json && result.file) console.log(controlUrl + '/blobs/' + result.file);
if (!json && result.output) process.stdout.write(result.output);
process.exit(0);
