#!/usr/bin/env python3
"""Where GeckoView's canvas puts a `textBaseline: 'middle'` label's glyphs, by fractional y (MIT): the server half of
the canvas baseline probe (docs/research/vitro-device-parity.md, "History graphs: the window's first point").

  python3 tools/vitro-parity/text-advances/canvas_baseline.py 18447 OUT_DIR [path/to/Roboto-Regular.woff2]
  adb reverse tcp:18447 tcp:18447
  adb shell wm size 1620x8100 && adb shell wm density 240          # the device run's 1.5x screen
  adb shell am instrument -w -e page http://127.0.0.1:18447 \
      -e class dev.glassworks.engine.vitro.device.TextAdvanceProbe \
      dev.glassworks.engine.vitro.test/androidx.test.runner.AndroidJUnitRunner
  adb shell wm size reset && adb shell wm density reset

engine-vitro's androidTest TextAdvanceProbe opens the page in GeckoView and waits for /status. The page draws "23" at
y = 15 + f CSS px into one band per f (f from 0 to 1 in 0.005 steps), in a canvas sized as zrender sizes an ECharts
canvas (a bitmap of css * 1.5 px, drawn through `setTransform(1.5, 0, 0, 1.5, 1.5 x, 1.5 y)` and `fillText(text, 0, 0)`,
as zrender draws a label), reads the bitmap back and posts each band's ink rows to OUT_DIR/web.json. It does that in
the system Roboto, in a face with HA's `local("Roboto Regular")` sources, and, with a woff2 given (HA's own, from the
pinned frontend's `static/fonts/roboto/`), in that web font alone. The f where a band's rows step down by one is where
GeckoView rounds the glyphs' baseline.

Touches: listens on 127.0.0.1 only and writes OUT_DIR/web.json (and android.json, which the probe's second half posts).
Run the instrumentation on an emulator only, through an adb server of your own with USB and mDNS off (ADB_USB=0
ADB_MDNS=0, a port of your own), and put the screen back after.
"""
import http.server
import json
import os
import sys

OUT = sys.argv[2]
WOFF2 = sys.argv[3] if len(sys.argv) > 3 else None

PAGE = r"""<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<style>
@font-face{font-family:"HaRoboto";src:local("Roboto Regular"),local("Roboto-Regular"),url(/roboto.woff2) format("woff2");font-weight:400}
@font-face{font-family:"HaRobotoWeb";src:url(/roboto.woff2) format("woff2");font-weight:400}
</style></head><body style="margin:0"><script>
async function go() {
  const fonts = ['normal normal 12px Roboto, Noto, sans-serif', 'normal normal 12px HaRoboto, Noto, sans-serif'];
  if (WEB) { await document.fonts.load('12px HaRobotoWeb'); fonts.push('normal normal 12px HaRobotoWeb, Noto, sans-serif'); }
  await document.fonts.load('12px HaRoboto');
  await document.fonts.ready;
  const out = { dpr: devicePixelRatio, ua: navigator.userAgent, runs: [] };
  const N = 200, band = 30, scale = 1.5;
  for (const font of fonts) {
    const c = document.createElement('canvas');
    c.width = Math.floor(40 * scale); c.height = Math.floor(N * band * scale);
    const ctx = c.getContext('2d');
    ctx.font = font; ctx.textBaseline = 'middle'; ctx.textAlign = 'left'; ctx.fillStyle = '#000';
    for (let k = 0; k < N; k++) {
      ctx.setTransform(scale, 0, 0, scale, scale * 4, scale * (k * band + 15 + k / N));
      ctx.fillText('23', 0, 0);
    }
    const d = ctx.getImageData(0, 0, c.width, c.height).data;
    const rows = [];
    for (let k = 0; k < N; k++) {
      const y0 = Math.round(k * band * scale), y1 = Math.round((k + 1) * band * scale);
      let top = -1, bot = -1;
      for (let y = y0; y < y1; y++) {
        let s = 0;
        for (let x = 0; x < c.width; x++) s += d[(y * c.width + x) * 4 + 3];
        if (s > 255 * 0.5) { if (top < 0) top = y - y0; bot = y - y0; }
      }
      rows.push({ f: k / N, top, bot });
    }
    out.runs.push({ font, loaded: document.fonts.check(font), rows });
  }
  await fetch('/result', { method: 'POST', body: JSON.stringify(out) });
  document.body.textContent = 'done';
}
go();
</script></body></html>"""


class Handler(http.server.BaseHTTPRequestHandler):
    def send(self, body, kind='text/plain'):
        self.send_response(200)
        self.send_header('Content-Type', kind)
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path == '/spec':
            # TextAdvanceProbe measures these with Android's Paint after the page is done; nothing reads them here.
            return self.send(json.dumps({"strings": ["23"], "sizes": [12], "weights": [400]}).encode(), 'application/json')
        if self.path == '/status':
            return self.send(b'1' if os.path.exists(os.path.join(OUT, 'web.json')) else b'0')
        if self.path == '/roboto.woff2' and WOFF2:
            with open(WOFF2, 'rb') as f:
                return self.send(f.read(), 'font/woff2')
        page = PAGE.replace('<script>', '<script>const WEB=%s;' % ('true' if WOFF2 else 'false'), 1)
        self.send(page.encode(), 'text/html; charset=utf-8')

    def do_POST(self):
        body = self.rfile.read(int(self.headers['Content-Length']))
        with open(os.path.join(OUT, 'web.json' if self.path == '/result' else 'android.json'), 'wb') as f:
            f.write(body)
        self.send(b'ok')

    def log_message(self, *args):
        pass


if __name__ == '__main__':
    os.makedirs(OUT, exist_ok=True)
    http.server.HTTPServer(('127.0.0.1', int(sys.argv[1])), Handler).serve_forever()
