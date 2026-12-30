import { DurableObject } from 'cloudflare:workers';
import { principal } from './auth.mjs';
import { kilnOrigin } from './kiln.mjs';
import { frames, reportFiles } from './local-catalog.mjs';
import { validOutcome } from '../public/install-stats.mjs';
import { readJson } from './handoff.mjs';

const day = 86400_000;
const week = 7 * day;
const startOfWeek = () => Math.floor((Date.now() - 4 * day) / week) * week + 4 * day;

// This database has no private report rows, per-install objects or per-install timestamps.
// One record per populated bucket per UTC week. Keep the current week and the previous three.
export class InstallCounts extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.sql.exec(
      'CREATE TABLE IF NOT EXISTS totals (week INTEGER, bucket TEXT, n INTEGER, PRIMARY KEY (week,bucket))',
    );
  }

  async count(input) {
    if (!validOutcome(input, reportFiles)) return false;
    const { frame, result, phase, reason, last, firmware, build, android, duration, apkLine, abi } = input;
    const version = { frame, result, firmware, build, android };
    const bucket =
      result === 'success'
        ? { ...version, duration }
        : result === 'download'
          ? { ...version, apkLine, abi }
          : { ...version, phase, reason, last };
    const now = startOfWeek();
    this.sql.exec(
      'INSERT INTO totals VALUES (?, ?, 1) ON CONFLICT(week, bucket) DO UPDATE SET n = n + 1',
      now,
      JSON.stringify(bucket),
    );
    if ((await this.ctx.storage.getAlarm()) === null) await this.ctx.storage.setAlarm(now + week);
    return true;
  }

  summary() {
    const from = startOfWeek() - week * 3;
    const rows = this.sql
      .exec(
        'SELECT bucket, SUM(n) AS count FROM totals WHERE week >= ? GROUP BY bucket ORDER BY count DESC, bucket ASC',
        from,
      )
      .toArray()
      .map((row) => ({ ...JSON.parse(row.bucket), count: row.count }));
    // The version stays with each weekly count, so the trend can follow the page's filters.
    const weeks = this.sql
      .exec(
        "SELECT week, json_extract(bucket,'$.result') AS result, json_extract(bucket,'$.frame') AS frame, json_extract(bucket,'$.firmware') AS firmware, json_extract(bucket,'$.build') AS build, json_extract(bucket,'$.android') AS android, SUM(n) AS count FROM totals WHERE week >= ? GROUP BY week, result, frame, firmware, build, android ORDER BY week",
        from,
      )
      .toArray();
    const seen = new Set(rows.map((row) => row.frame));
    const names = Object.fromEntries(frames.filter((f) => seen.has(f.id)).map((f) => [f.id, f.name]));
    return { from, rows, weeks, names };
  }

  async alarm() {
    const now = startOfWeek();
    this.sql.exec('DELETE FROM totals WHERE week < ?', now - 3 * week);
    if (this.sql.exec('SELECT 1 FROM totals LIMIT 1').toArray().length) await this.ctx.storage.setAlarm(now + week);
  }
}

export async function installStats(req, env, url, local) {
  if (!env.INSTALL_COUNTS) return new Response(null, { status: 404 });
  const origin = req.headers.get('Origin');
  const db = env.INSTALL_COUNTS.get(env.INSTALL_COUNTS.idFromName('totals'));
  if (req.method === 'GET') {
    if (req.headers.get('X-Gather') !== 'inbox' || (origin && origin !== url.origin) || !(await principal(req, env)))
      return new Response(null, { status: 401 });
    return Response.json(await db.summary(), { headers: { 'Cache-Control': 'private, no-store' } });
  }
  // Reject credentials and referers, even from the real installer. No session key exists for this endpoint.
  if (origin !== kilnOrigin(local) || ['Cookie', 'Authorization', 'Referer'].some((h) => req.headers.has(h)))
    return new Response(null, { status: 403 });
  const headers = { 'Access-Control-Allow-Origin': origin, Vary: 'Origin', 'Cache-Control': 'no-store' };
  if (req.method === 'OPTIONS')
    return new Response(null, {
      status: 204,
      headers: {
        ...headers,
        'Access-Control-Allow-Methods': 'POST',
        'Access-Control-Allow-Headers': 'Content-Type',
      },
    });
  const data = req.method === 'POST' && (await readJson(req, 256));
  const ok = validOutcome(data, reportFiles) && (await db.count(data));
  return new Response(null, { status: ok ? 204 : 400, headers });
}
