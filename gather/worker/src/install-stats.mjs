import { DurableObject } from 'cloudflare:workers';
import { principal } from './auth.mjs';
import { kilnOrigin } from './kiln.mjs';
import { frames, reportFiles } from './local-catalog.mjs';
import { abandonReasons, detailLimit, errors, kilnBuildTime, validOutcome } from '../public/install-stats.mjs';
import { counts, frameInstalls } from '../public/install-tries.mjs';
import { readJson } from './handoff.mjs';

const day = 86400_000;
const week = 7 * day;
// A tab left open for longer than the counts are kept, or a name somebody made up. It says nothing about a deploy.
const oldest = 60 * day;
const mostBuilds = 60;
const mostDetails = 64;
const startOfWeek = (now = Date.now()) => Math.floor((now - 4 * day) / week) * week + 4 * day;
const startOfDay = (now = Date.now()) => Math.floor(now / day) * day;
// Today and the 27 days before.
const firstDay = () => startOfDay() - 27 * day;

// This database has no private report rows, per-install objects or per-install timestamps.
// One record per populated bucket per UTC week. Keep the current week and the previous three.
// Apart from those, one number per UTC day, frame and result, for 28 days. Nothing else is kept by day: on a quiet day
// a version, a system or an error could point at one person.
export class InstallCounts extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.sql.exec(
      'CREATE TABLE IF NOT EXISTS totals (week INTEGER, bucket TEXT, n INTEGER, PRIMARY KEY (week,bucket))',
    );
    // Tries by Kiln's build, and by the computer's system: never together, nor with the device's version. WITHOUT ROWID
    // keeps them sorted by what they count, so no order says which rows came with the same result.
    this.sql.exec(
      'CREATE TABLE IF NOT EXISTS tries (week INTEGER, kind TEXT, bucket TEXT, n INTEGER, ' +
        'PRIMARY KEY (week,kind,bucket)) WITHOUT ROWID',
    );
    this.sql.exec(
      'CREATE TABLE IF NOT EXISTS days (day INTEGER, frame TEXT, result TEXT, n INTEGER, ' +
        'PRIMARY KEY (day,frame,result)) WITHOUT ROWID',
    );
    // The day this began. Weeks from before have no days, and that isn't the same as a day without results.
    this.sql.exec('CREATE TABLE IF NOT EXISTS days_since (day INTEGER)');
    this.sql.exec('INSERT INTO days_since SELECT ? WHERE NOT EXISTS (SELECT 1 FROM days_since)', startOfDay());
  }

  async count(input) {
    if (!validOutcome(input, reportFiles)) return false;
    const made = kilnBuildTime(input.kiln);
    if (made > Date.now() + day) return false;
    const apart = counts(made < Date.now() - oldest ? { ...input, kiln: 'other' } : input);
    const { frame, result, phase, reason, last, step, firmware, build, android, duration, apkLine, abi } = apart.result;
    const version = { frame, result, firmware, build, android };
    const { flow, choice, source, skippedRemove, radio, check, startup } = apart.result;
    const bucket =
      flow === 'undo'
        ? { frame, flow, result, step, last, choice, source, skippedRemove, radio, check, startup, reason }
        : result === 'success'
          ? { ...version, duration }
          : result === 'download'
            ? { ...version, apkLine, abi }
            : { ...version, phase, reason, last, step };
    const at = Date.now();
    const now = startOfWeek(at);
    // All of it or nothing, so the day and the week never disagree.
    this.ctx.storage.transactionSync(() => {
      if (apart.result.detail && this.keepDetail(now, frame, apart.result.detail)) bucket.detail = apart.result.detail;
      this.sql.exec(
        'INSERT INTO totals VALUES (?, ?, 1) ON CONFLICT(week, bucket) DO UPDATE SET n = n + 1',
        now,
        JSON.stringify(bucket),
      );
      if (apart.build) this.add(now, 'build', this.known(now, apart.build));
      if (apart.system) this.add(now, 'system', apart.system);
      // Like the weekly trend, the days are about installs only.
      if (flow !== 'undo')
        this.sql.exec(
          'INSERT INTO days VALUES (?, ?, ?, 1) ON CONFLICT(day, frame, result) DO UPDATE SET n = n + 1',
          startOfDay(at),
          frame,
          result,
        );
    });
    if ((await this.ctx.storage.getAlarm()) === null) await this.ctx.storage.setAlarm(startOfDay(at) + day);
    return true;
  }

  days() {
    const from = firstDay();
    const rows = this.sql
      .exec('SELECT day, frame, result, n AS count FROM days WHERE day >= ? ORDER BY day, frame, result', from)
      .toArray();
    return { from, since: this.sql.exec('SELECT day FROM days_since').one().day, rows };
  }

  // A new string beyond this week's limit still counts under its reason. Existing groups keep growing.
  keepDetail(week, frame, detail) {
    const seen = this.sql.exec(
      "SELECT DISTINCT json_extract(bucket,'$.detail') AS detail FROM totals " +
        "WHERE week = ? AND json_extract(bucket,'$.frame') = ? AND json_extract(bucket,'$.detail') IS NOT NULL",
      week, frame,
    ).toArray();
    return seen.length < mostDetails || seen.some((row) => row.detail === detail);
  }

  add(week, kind, bucket) {
    this.sql.exec(
      'INSERT INTO tries VALUES (?, ?, ?, 1) ON CONFLICT(week, kind, bucket) DO UPDATE SET n = n + 1',
      week,
      kind,
      JSON.stringify(bucket),
    );
  }

  // Anyone can send a build's name, so a frame keeps only so many of them a week.
  known(week, bucket) {
    const names = this.sql
      .exec(
        "SELECT DISTINCT json_extract(bucket,'$.kiln') AS kiln FROM tries " +
          "WHERE week = ? AND kind = 'build' AND json_extract(bucket,'$.frame') = ?",
        week,
        bucket.frame,
      )
      .toArray()
      .map((row) => row.kiln);
    const full = names.filter((kiln) => kiln !== 'other').length >= mostBuilds;
    return full && !names.includes(bucket.kiln) ? { ...bucket, kiln: 'other' } : bucket;
  }

  tries(kind, from) {
    return this.sql
      .exec('SELECT bucket, SUM(n) AS count FROM tries WHERE week >= ? AND kind = ? GROUP BY bucket', from, kind)
      .toArray()
      .map((row) => ({ ...JSON.parse(row.bucket), count: row.count }));
  }

  summary() {
    const from = startOfWeek() - week * 3;
    const all = this.sql
      .exec(
        'SELECT bucket, SUM(n) AS count FROM totals WHERE week >= ? GROUP BY bucket ORDER BY count DESC, bucket ASC',
        from,
      )
      .toArray()
      .map((row) => ({ ...JSON.parse(row.bucket), count: row.count }));
    // Older rows have no flow. Undo never enters an install total, build, system or weekly trend.
    const rows = all.filter((row) => row.flow !== 'undo');
    const byFrame = new Map();
    for (const row of all) {
      if (row.flow !== 'undo') continue;
      const entry = byFrame.get(row.frame) ?? { frame: row.frame, started: 0, finished: 0, stopped: 0, left: 0, rows: [] };
      entry.rows.push(row);
      entry.started += row.count;
      entry[row.result === 'success' ? 'finished' : row.result === 'failure' ? 'stopped' : 'left'] += row.count;
      byFrame.set(row.frame, entry);
    }
    // The version stays with each weekly count, so the trend can follow the page's filters.
    const weeks = this.sql
      .exec(
        "SELECT week, json_extract(bucket,'$.result') AS result, json_extract(bucket,'$.frame') AS frame, json_extract(bucket,'$.firmware') AS firmware, json_extract(bucket,'$.build') AS build, json_extract(bucket,'$.android') AS android, SUM(n) AS count FROM totals WHERE week >= ? AND json_extract(bucket,'$.flow') IS NULL GROUP BY week, result, frame, firmware, build, android ORDER BY week",
        from,
      )
      .toArray();
    const days = this.days();
    const seen = new Set([...all, ...days.rows].map((row) => row.frame));
    const names = Object.fromEntries(frames.filter((f) => seen.has(f.id)).map((f) => [f.id, f.name]));
    const installs = frameInstalls(rows, this.tries('build', from), this.tries('system', from));
    return { from, rows, weeks, days, names, installs, undo: [...byFrame.values()] };
  }

  async alarm() {
    const now = startOfWeek();
    this.sql.exec('DELETE FROM totals WHERE week < ?', now - 3 * week);
    this.sql.exec('DELETE FROM tries WHERE week < ?', now - 3 * week);
    this.sql.exec('DELETE FROM days WHERE day < ?', firstDay());
    if (this.sql.exec('SELECT 1 FROM totals UNION ALL SELECT 1 FROM days LIMIT 1').toArray().length)
      await this.ctx.storage.setAlarm(startOfDay() + day);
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
  // Leave room for escaped Unicode. A malformed optional detail never costs a count.
  const data = req.method === 'POST' && (await readJson(req, 8192));
  if (data?.result === 'failure' || data?.result === 'abandoned') {
    if (typeof data.detail === 'string') data.detail = data.detail.slice(0, detailLimit);
    else delete data.detail;
    if (typeof data.reason === 'string' &&
        !Object.hasOwn(errors, data.reason) && !Object.hasOwn(abandonReasons, data.reason)) data.reason = 'other';
  }
  const ok = validOutcome(data, reportFiles) && (await db.count(data));
  return new Response(null, { status: ok ? 204 : 400, headers });
}
