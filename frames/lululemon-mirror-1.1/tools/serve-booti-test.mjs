#!/usr/bin/env node
// Serves ONLY uart-booti-test.html on "/" (127.0.0.1:8765 by default) so it can be
// safely exposed through an HTTPS tunnel (Cloudflare Tunnel / Tailscale Funnel / ngrok)
// without exposing any other repository files or directory listings.

import { readFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const dir = dirname(fileURLToPath(import.meta.url));
const htmlPath = join(dir, 'uart-booti-test.html');
const host = process.env.HOST || '127.0.0.1';
const port = Number(process.env.PORT || 8765);

const server = createServer((req, res) => {
  const url = (req.url || '/').split('?')[0];
  if (req.method === 'GET' && (url === '/' || url === '/uart-booti-test.html')) {
    const html = readFileSync(htmlPath, 'utf8');
    res.writeHead(200, {
      'Content-Type': 'text/html; charset=utf-8',
      'Cache-Control': 'no-store',
      'X-Content-Type-Options': 'nosniff',
    });
    res.end(html);
    return;
  }
  res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
  res.end('Not found\n');
});

server.listen(port, host, () => {
  console.log(`Serving uart-booti-test.html ONLY on http://${host}:${port}/`);
  console.log(`Example tunnel: cloudflared tunnel --url http://${host}:${port}`);
});
