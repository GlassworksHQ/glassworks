#!/usr/bin/env node
// One transition case in desktop Firefox: HA's frontend on the parity fake draws the case's card in its states before,
// the fake pushes the change (as the device run and capture.mjs do), and Firefox's screenshots of both are saved,
// with what each probe expression read. For telling a Gecko quirk from a GeckoView or Vitro one: the device run's web
// side is GeckoView, and this is the same engine on the desktop (docs/research/vitro-device-parity.md, the shopping
// list's checkboxes).
//
// Touches: the parity fake HA (tools/perf/fakeha.py + fakehome.py) on 127.0.0.1, and a headless desktop Firefox with a
// throwaway profile (deleted at the end) and Marionette on a free port. Writes only --out. No device, no real HA.
//
//   node tools/vitro-parity/debug/firefox-transition.mjs --case t-shopping-list-unavailable-to-available [--out DIR]
//        [--probe 'JS expression evaluated in the page, before and after'] [--firefox PATH]
import { spawn } from 'node:child_process';
import { mkdtempSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { createServer, connect } from 'node:net';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { startFake } from '../lib/fake.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const CORPUS = join(ROOT, 'engines', 'engine-vitro', 'src', 'test', 'parity');
const args = Object.fromEntries(process.argv.slice(2).reduce((a, v, i, all) => (v.startsWith('--') ? [...a, [v.slice(2), all[i + 1]]] : a), []));
if (!args.case) { console.error('--case <transition case id>'); process.exit(2); }
const out = resolve(args.out || join(ROOT, 'build', 'firefox-transition', args.case));
const firefox = args.firefox || '/Applications/Firefox.app/Contents/MacOS/firefox';
const c = JSON.parse(readFileSync(join(CORPUS, 'corpus', `${args.case}.json`), 'utf8'));
if (!c.transition || !c.card) { console.error(`${args.case} isn't a card transition case`); process.exit(2); }
mkdirSync(out, { recursive: true });

const freePort = () => new Promise((ok) => { const s = createServer().listen(0, '127.0.0.1', () => { const p = s.address().port; s.close(() => ok(p)); }); });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

/** Marionette's wire protocol: length-prefixed JSON, [0, id, command, params] -> [1, id, error, result]. */
async function marionette(port) {
  let sock;
  for (let i = 0; i < 60 && !sock; i++) {
    sock = await new Promise((ok) => { const s = connect(port, '127.0.0.1', () => ok(s)); s.on('error', () => ok(null)); });
    if (!sock) await sleep(500);
  }
  if (!sock) throw new Error('Marionette never answered');
  let buf = Buffer.alloc(0);
  const waiting = [];
  sock.on('data', (d) => {
    buf = Buffer.concat([buf, d]);
    for (;;) {
      const colon = buf.indexOf(':');
      if (colon < 0) return;
      const n = +buf.subarray(0, colon).toString();
      if (buf.length < colon + 1 + n) return;
      const msg = JSON.parse(buf.subarray(colon + 1, colon + 1 + n).toString());
      buf = buf.subarray(colon + 1 + n);
      waiting.shift()?.(msg);
    }
  });
  const next = () => new Promise((ok) => waiting.push(ok));
  await next(); // the greeting
  let id = 0;
  const send = async (cmd, params = {}) => {
    const b = Buffer.from(JSON.stringify([0, ++id, cmd, params]));
    const reply = next();
    sock.write(`${b.length}:`);
    sock.write(b);
    const [, , err, res] = await reply;
    if (err) throw new Error(`${cmd}: ${JSON.stringify(err).slice(0, 400)}`);
    return res;
  };
  return { send, close: () => sock.destroy() };
}

const fake = await startFake(ROOT, CORPUS, { cards: [c.card], fixture: c.fixture, id: 'ff' });
const profile = mkdtempSync(join(tmpdir(), 'ff-transition-'));
const mport = await freePort();
writeFileSync(join(profile, 'user.js'), [
  `user_pref("marionette.port", ${mport});`, 'user_pref("browser.shell.checkDefaultBrowser", false);',
  'user_pref("datareporting.policy.dataSubmissionEnabled", false);', 'user_pref("app.update.disabledForTesting", true);',
  'user_pref("ui.systemUsesDarkTheme", 1);', 'user_pref("layout.css.devPixelsPerPx", "1.5");',
].join('\n'));
const ff = spawn(firefox, ['-no-remote', '-profile', profile, '-headless', '--marionette', '--window-size=900,1400'], { stdio: 'ignore' });
const probe = args.probe || `(() => { const out = []; const walk = (n) => { for (const e of n.querySelectorAll('*')) { if (e.localName === 'ha-checkbox') { const b = e.shadowRoot && e.shadowRoot.querySelector('[part~=base]'); out.push((e.disabled ? 'disabled' : 'enabled') + ' opacity ' + (b ? getComputedStyle(b).opacity : '?')); } if (e.shadowRoot) walk(e.shadowRoot); } }; walk(document); return out; })()`;
try {
  const m = await marionette(mport);
  await m.send('WebDriver:NewSession', { capabilities: { alwaysMatch: { acceptInsecureCerts: true } } });
  await m.send('WebDriver:Navigate', { url: `${fake.origin}${fake.path}` });
  await sleep(15000);
  const shot = async (name) => writeFileSync(join(out, `${name}.png`), Buffer.from((await m.send('WebDriver:TakeScreenshot', { full: false })).value, 'base64'));
  const read = async () => (await m.send('WebDriver:ExecuteScript', { script: `return ${probe};`, args: [] })).value;
  const before = await read();
  await shot('before');
  await fake.post('/vitro-parity/transition', { states: c.transition.states });
  await sleep(5000);
  const after = await read();
  await shot('after');
  writeFileSync(join(out, 'probe.json'), JSON.stringify({ case: args.case, before, after }, null, 1));
  console.log(JSON.stringify({ before, after }, null, 1));
  await m.send('Marionette:Quit', { flags: ['eForceQuit'] }).catch(() => {});
  m.close();
} finally {
  try { ff.kill(); } catch {}
  fake.stop();
  await sleep(1000);
  rmSync(profile, { recursive: true, force: true });
}
console.log(`firefox-transition: ${out}`);
