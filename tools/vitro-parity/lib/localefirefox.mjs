// Runs a capture page in headless Firefox for locale-data.mjs: the page loads its modules and the locale tags from a
// server on 127.0.0.1, and posts back one answer per tag. And the check that it's the GeckoView pin's Firefox.
import { spawn } from 'node:child_process';
import { createServer } from 'node:http';
import { createReadStream, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { basename, join } from 'node:path';

const TIMEOUT_MS = 30000;

/** The pinned GeckoView's version (`159.0.20261102144711`), from `engines/engine-gecko/build.gradle.kts`. */
export function parseGeckoPin(gradleSource) {
  const m = gradleSource.match(/org\.mozilla\.geckoview:geckoview-[^:]+:([\d.]+)/);
  if (!m) throw new Error('could not find GeckoView version pin in engines/engine-gecko/build.gradle.kts');
  return m[1];
}

/** Its major version. */
export function parseGeckoMajor(gradleSource) {
  return Number(parseGeckoPin(gradleSource).split('.')[0]);
}

/** Extracts the Firefox version string (e.g. "159.0") from `firefox --version` output. */
export function parseFirefoxVersion(output) {
  const m = String(output).match(/Firefox\s+(\d+(?:\.\d+)*)/);
  if (!m) throw new Error(`unexpected Firefox --version output: ${JSON.stringify(String(output).trim())}`);
  return m[1];
}

/** Ensures `firefox --version` matches [expectedMajor], refusing any other major version. */
export function assertFirefoxMajor(versionOutput, expectedMajor) {
  const version = parseFirefoxVersion(versionOutput);
  const major = Number(version.split('.')[0]);
  if (major !== expectedMajor) {
    throw new Error(`Firefox ${version} (major ${major}) does not match pinned GeckoView major ${expectedMajor}; set FIREFOX=<path> to a Firefox ${expectedMajor}.x release`);
  }
  return version;
}

/** What [page] (an HTML file that imports [modules] by their file names) posts to `/done` for [tags]: `{ tag: answer }`. */
export async function captureInFirefox({ firefoxBin, page, modules, tags }) {
  const profile = mkdtempSync(join(tmpdir(), 'vitro-ff-locale-'));
  let proc = null;
  let server = null;
  let timer = null;
  try {
    return await new Promise((resolve, reject) => {
      timer = setTimeout(() => reject(new Error(`headless Firefox timed out after ${TIMEOUT_MS / 1000}s`)), TIMEOUT_MS);
      server = createServer((req, res) => {
        if (req.url === '/') {
          res.writeHead(200, { 'content-type': 'text/html; charset=utf-8' });
          createReadStream(page).pipe(res);
        } else if (modules.some((m) => req.url === `/${basename(m)}`)) {
          res.writeHead(200, { 'content-type': 'text/javascript; charset=utf-8' });
          createReadStream(modules.find((m) => req.url === `/${basename(m)}`)).pipe(res);
        } else if (req.url === '/tags.json') {
          res.writeHead(200, { 'content-type': 'application/json; charset=utf-8' });
          res.end(JSON.stringify(tags));
        } else if (req.url === '/done' && req.method === 'POST') {
          // Decoded as one stream: a letter of several bytes can come in two pieces.
          req.setEncoding('utf8');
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
