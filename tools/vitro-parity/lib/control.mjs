// The device run's control server (device.mjs): what the test app on the emulator asks for and posts through
// `adb reverse` (/png, /result, /probe/request and the rest), and what HA's page polls.
//
// Touches: nothing itself; it serves on the port device.mjs listens on.

import { createServer } from 'node:http';

/**
 * An HTTP server for [handler] whose every answer closes its connection (#2994). The test app's HttpURLConnection keeps
 * a connection for its next request, and Node closes one it keeps after 5 s idle: a POST the app sent after a longer
 * draw (36 s on a CPU-starved emulator) went on a connection the server had just closed, came back empty ("unexpected
 * end of stream"), and Android doesn't retry a POST, so the batch crashed. With `Connection: close` the app keeps
 * none, and each request opens its own: one connection through `adb reverse` per request, which the run makes a few
 * of per screen.
 */
export function controlServer(handler) {
  return createServer((req, res) => {
    res.setHeader('Connection', 'close');
    return handler(req, res);
  });
}
