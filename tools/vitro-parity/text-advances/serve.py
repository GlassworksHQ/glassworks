#!/usr/bin/env python3
"""GeckoView's text widths on an emulator, next to Android's (MIT): the server half of the text advance probe
(docs/research/vitro-gecko-text-advances.md).

  python3 tools/vitro-parity/text-advances/serve.py 18431 OUT_DIR ['Roboto|sans-serif']
  adb reverse tcp:18431 tcp:18431
  adb shell am instrument -w -e page http://127.0.0.1:18431 \
      -e class dev.glassworks.engine.vitro.device.TextAdvanceProbe \
      dev.glassworks.engine.vitro.test/androidx.test.runner.AndroidJUnitRunner

The androidTest TextAdvanceProbe opens page.html in GeckoView (the engine the device parity run uses), which measures
every string of SPEC at every size and weight with Range.getBoundingClientRect (whole, each prefix, each character)
and posts it here (OUT_DIR/web.json); then the test measures the same strings with Android's Paint, as Vitro sets it
up and hinted, and posts that (OUT_DIR/android.json). predict.py compares them with Gecko's rule.

Touches: listens on 127.0.0.1 only and writes OUT_DIR/web.json and OUT_DIR/android.json. Run the instrumentation on an
emulator only, through an adb server of your own with USB and mDNS off (ADB_USB=0 ADB_MDNS=0, a port of your own).
"""
import http.server
import json
import os
import sys

OUT = sys.argv[2]
FAMILY = sys.argv[3] if len(sys.argv) > 3 else 'Roboto'
SPEC = {
    "strings": ["Bins go out tonight", "Run", "R", "Ru", "…", "R…", "Go", "0123456789", "Kitchen Pendant",
                "Living Room Temperature", "The quick brown fox jumps over the lazy dog", "Bins go out tonig…", "Off",
                "Eco", "open", "22.5 °C", "WWWWWWWWWW", "iiiiiiiiii", "AVAVAVAV", "To"],
    "sizes": [12, 12.6, 13, 14, 16, 20, 24],
    "weights": [400, 500],
}
HERE = os.path.dirname(os.path.abspath(__file__))


class Handler(http.server.BaseHTTPRequestHandler):
    def send(self, body, kind='text/plain'):
        self.send_response(200)
        self.send_header('Content-Type', kind)
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path == '/spec':
            return self.send(json.dumps(SPEC).encode(), 'application/json')
        if self.path == '/status':
            return self.send(b'1' if os.path.exists(os.path.join(OUT, 'web.json')) else b'0')
        page = open(os.path.join(HERE, 'page.html'), encoding='utf-8').read()
        consts = 'const STRINGS=%s,SIZES=%s,WEIGHTS=%s,FAMILIES=%s;' % (
            json.dumps(SPEC['strings']), json.dumps(SPEC['sizes']), json.dumps(SPEC['weights']),
            json.dumps(FAMILY.split('|')))
        self.send(page.replace('<script>', '<script>' + consts, 1).encode(), 'text/html; charset=utf-8')

    def do_POST(self):
        body = self.rfile.read(int(self.headers['Content-Length']))
        name = 'web.json' if self.path == '/result' else 'android.json'
        with open(os.path.join(OUT, name), 'wb') as f:
            f.write(body)
        self.send(b'ok')

    def log_message(self, *args):
        pass


if __name__ == '__main__':
    os.makedirs(OUT, exist_ok=True)
    http.server.HTTPServer(('127.0.0.1', int(sys.argv[1])), Handler).serve_forever()
