#!/usr/bin/env node
// Local CLI for proposing a command to a connected Remote Bench Relay owner browser,
// waiting for explicit owner approval, and printing the sanitized reply.
//
// Touches: local control API ONLY (127.0.0.1:8789 by default). The owner may opt into a limited set of automatic probes.

const args = process.argv.slice(2);
const controlUrl = process.env.BENCH_CONTROL_URL || 'http://127.0.0.1:8789';

function usage() {
  console.error(`Usage:
  node tools/remote-bench/propose.mjs \\
    [--transport serial|adb|fastboot|fel|rockusb] \\
    --title "Short title" \\
    --impact read-only|ram-only|write \\
    --explain "Plain-English explanation of what this does and why" \\
    --cmd "command 1" [--cmd "command 2" ...] \\
    [--prompt "u-boot=>"] [--timeout-ms 20000] [--pace-ms 4] [--wait-ms 300000]
  node tools/remote-bench/propose.mjs --action --title "Power cycle" --explain "Disconnect and reconnect power."
  node tools/remote-bench/propose.mjs --wait-for browser|kiln|serial|adb|fastboot|fel|rockusb
  node tools/remote-bench/propose.mjs --status`);
  process.exit(2);
}

let transport = 'serial';
let title = '';
let impact = '';
let explanation = '';
const commands = [];
let waitPrompt = 'u-boot=>';
let timeoutMs = 20000;
let paceMs = 4;
let waitMs = 300000;
let statusOnly = false, action = false, json = false, waitFor;

for (let i = 0; i < args.length; i++) {
  const a = args[i];
  if (a === '--action') { action = true; continue; }
  if (a === '--json') { json = true; continue; }
  if (a === '--wait-for') { waitFor = args[++i]; continue; }
  if (a === '--status') { statusOnly = true; continue; }
  if (a === '--transport') { transport = args[++i] || 'serial'; continue; }
  if (a === '--title') { title = args[++i] || ''; continue; }
  if (a === '--impact') { impact = args[++i] || ''; continue; }
  if (a === '--explain') { explanation = args[++i] || ''; continue; }
  if (a === '--cmd') { commands.push(args[++i] || ''); continue; }
  if (a === '--prompt') { waitPrompt = args[++i] ?? ''; continue; }
  if (a === '--timeout-ms') { timeoutMs = Number(args[++i]); continue; }
  if (a === '--pace-ms') { paceMs = Number(args[++i]); continue; }
  if (a === '--wait-ms') { waitMs = Number(args[++i]); continue; }
  usage();
}

if (statusOnly || waitFor) {
  const res = await fetch(controlUrl + (waitFor ? `/wait-for-transport?transport=${encodeURIComponent(waitFor)}&timeoutMs=${waitMs}` : '/status'));
  console.log(JSON.stringify(await res.json(), null, 2));
  process.exit(res.ok ? 0 : 1);
}

if (!title || !explanation || (action ? commands.length || impact : !impact || !commands.length)) usage();

const propRes = await fetch(`${controlUrl}/propose`, {
  method: 'POST',
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify(action ? { kind: 'action', title, explanation } : { transport, title, impact, explanation, commands, waitPrompt, timeoutMs, paceMs }),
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
if (result.status === 'error') {
  console.error(`[bench] Execution error: ${result.error}`);
  if (!json && result.output) process.stdout.write(result.output + '\n');
  process.exit(4);
}
if (!json && result.output) process.stdout.write(result.output);
process.exit(0);
