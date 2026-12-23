// Runs a capture page in headless Firefox for locale-data.mjs: the page loads its capture module and the locale tags
// from a server on 127.0.0.1, and posts back one answer per tag.
import { spawn } from 'node:child_process';
import { createServer } from 'node:http';
import { createReadStream, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { basename, join } from 'node:path';

const TIMEOUT_MS = 30000;

/** What [page] (an HTML file that imports [module] by its file name) posts to `/done` for [tags]: `{ tag: answer }`. */
export async function captureInFirefox({ firefoxBin, page, module, tags, flag }) {
  const profile = mkdtempSync(join(tmpdir(), 'vitro-ff-locale-'));
  let proc = null;
  let server = null;
  let timer = null;
  try {
    return await new Promise((resolve, reject) => {
      timer = setTimeout(() => reject(new Error(`${flag}: headless Firefox timed out after ${TIMEOUT_MS / 1000}s`)), TIMEOUT_MS);
      server = createServer((req, res) => {
        if (req.url === '/') {
          res.writeHead(200, { 'content-type': 'text/html; charset=utf-8' });
          createReadStream(page).pipe(res);
        } else if (req.url === `/${basename(module)}`) {
          res.writeHead(200, { 'content-type': 'text/javascript; charset=utf-8' });
          createReadStream(module).pipe(res);
        } else if (req.url === '/tags.json') {
          res.writeHead(200, { 'content-type': 'application/json; charset=utf-8' });
          res.end(JSON.stringify(tags));
        } else if (req.url === '/done' && req.method === 'POST') {
          let body = '';
          req.on('data', (c) => { body += c; });
          req.on('end', () => {
            res.writeHead(200);
            res.end('ok');
            resolve(JSON.parse(body));
          });
        } else {
          res.writeHead(404);
          res.end();
        }
      });
      server.on('error', reject);
      server.listen(0, '127.0.0.1', () => {
        const { port } = server.address();
        proc = spawn(firefoxBin, ['--headless', '--no-remote', '--profile', profile, `http://127.0.0.1:${port}/`], { stdio: 'ignore' });
        proc.on('error', reject);
      });
    });
  } finally {
    clearTimeout(timer);
    if (server) server.close();
    if (proc) proc.kill();
    rmSync(profile, { recursive: true, force: true, maxRetries: 5, retryDelay: 200 });
  }
}
