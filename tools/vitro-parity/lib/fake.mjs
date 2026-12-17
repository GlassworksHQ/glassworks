// Starts the parity harness's fake Home Assistant (tools/perf/fakeha.py with fakehome.py) on a free port of
// 127.0.0.1: [startFakeServer] bare (the device run, device.mjs, hands it its own dashboard and fixtures), and
// [startFake] for one probe: the corpus's home.json, a one-view dashboard of [cards] (or the given [views]) and one
// case [fixture]. For the island tools (island-check.mjs, island-probe.mjs) and layout-probe.mjs; capture.mjs runs its
// own, for every case.
//
// Touches: a python3 child process on 127.0.0.1, stopped when the calling process exits. Reads the corpus.
import { spawn } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';

/**
 * The fake on [port] (a free one by default): {origin, post(path, body), child, release, stop()}. It serves [release]
 * (GW_VITRO_PARITY_HA, frontend_pin.py), else the corpus's default; `stop()` ends it and waits for its exit, so another
 * can take the port (lib/fakerelease.mjs, #2882). Stopped when the calling process exits.
 */
export async function startFakeServer(root, { port: listen = 0, release = null } = {}) {
  const script = `import ctypes, os, signal, sys
if sys.platform == "linux":
    try:
        ctypes.CDLL("libc.so.6", use_errno=True).prctl(1, signal.SIGKILL, 0, 0, 0)
        if os.getppid() != ${process.pid}:
            os.kill(os.getpid(), signal.SIGKILL)
    except Exception:
        pass
sys.path[:0] = ${JSON.stringify([join(root, 'tools', 'perf'), join(root, 'tools', 'vitro-parity')])}
import fakeha, fakehome
srv = fakeha.serve(${Number(listen) || 0}, harness=False, home=fakehome)
print("serving on", srv.server_address[1], flush=True)
srv.serve_forever()`;
  const env = release ? { ...process.env, GW_VITRO_PARITY_HA: release } : process.env;
  const child = spawn(process.env.PYTHON || 'python3', ['-c', script], { stdio: ['ignore', 'pipe', 'pipe'], env });
  process.on('exit', () => { try { child.kill(); } catch {} });
  const port = await new Promise((ok, no) => {
    let out = '';
    const t = setTimeout(() => no(new Error(`the fake HA didn't start:\n${out}`)), 300000);
    const on = (d) => { out += d; const m = out.match(/serving on (\d+)/); if (m) { clearTimeout(t); ok(+m[1]); } };
    child.stdout.on('data', on);
    child.stderr.on('data', on);
    child.on('exit', (code) => { clearTimeout(t); no(new Error(`the fake HA exited (${code}):\n${out}`)); });
  });
  const origin = `http://127.0.0.1:${port}`;
  const post = async (p, b) => {
    const r = await fetch(origin + p, { method: 'POST', body: JSON.stringify(b), headers: { 'Content-Type': 'application/json' } });
    if (!r.ok) throw new Error(`fake HA ${p}: HTTP ${r.status} ${await r.text()}`);
    return r.json();
  };
  const stop = () => new Promise((done) => {
    if (child.exitCode !== null || child.signalCode !== null) return done();
    child.once('exit', () => done());
    try { child.kill(); } catch { done(); }
  });
  return { origin, post, child, release, stop };
}

// `templates`: custom:button-card's `button_card_templates`, at the top of the dashboard where button-card reads them
// (a case's own, or every case's for a page that draws them all). Without them, a button-card that names a template
// is an error card on HA's page.
export async function startFake(root, corpus, { cards, views, fixture, id = 'probe', templates, userId }) {
  const { origin, post, child } = await startFakeServer(root);
  const home = JSON.parse(readFileSync(join(corpus, 'home.json'), 'utf8'));
  if (userId) home.user.id = userId;
  const dashboard = {
    title: id,
    ...(templates && Object.keys(templates).length ? { button_card_templates: templates } : {}),
    views: views || [{ title: id, path: id, type: 'masonry', cards }],
  };
  const res = await post('/vitro-parity/home', { ...home, fixtures_dir: join(corpus, 'fixtures'), dashboard });
  await post('/vitro-parity/case', { id, fixture: fixture || {} });
  // stop(): the fake ends now (otherwise it ends with this process), so a caller that goes on, a test, isn't kept alive.
  return { origin, home, now: Math.round(res.now * 1000), path: `/vitro-harness/${id}`, post, stop: () => { try { child.kill(); } catch {} } };
}
