// A private, bounded inbox, separate from room seats, agent pairing and session history.
// Only the Worker can call these methods. A receipt id is a lookup key, never a credential.
import { DurableObject } from 'cloudflare:workers';
import { redact } from '../../../tools/remote-bench/policy.mjs';
import { reviewedLog } from '../../../tools/remote-bench/log-excerpt.mjs';
import {
  cleanReportText,
  describeReport,
  digest,
  knownKeys,
  lifetime,
  longest,
  mailAddress,
  maxBoot,
  normalizeContact,
  optionsFor,
  pieceSize,
  readable,
  validAnswer,
  validReport,
  week,
} from '../public/kiln-report.mjs';
import { reportFiles, reportWords } from './local-catalog.mjs';
import { kilnOrigin } from './kiln.mjs';
import {
  limits,
  linkLife,
  linkToken,
  mailReady,
  nextDay,
  nextTry,
  noMail,
  same,
  sendMail,
  stopToken,
  tokenId,
  tryFor,
  wait,
  who,
} from './mail.mjs';

const maxReports = 1024;
const retryCleanup = 60_000;
const staleUpload = 30 * 60_000;
const problem = (status, data) => (data === undefined ? { status } : { status, data });
const clean = (s, length, multiline = true) => cleanReportText(s, length, multiline, redact);

function snapshot(r, owner) {
  // Object keys, incomplete bytes and credentials never reach the inbox, receipt or any other participant.
  const { file, upload, keep, ...view } = r;
  if (owner && upload) view.upload = { id: upload.id, offset: upload.offset, size: upload.size };
  return { status: 200, data: view };
}

function prepare(input) {
  if (!input || typeof input !== 'object' || Array.isArray(input)) return { error: problem(400) };
  if (input.note !== undefined && !clean(input.note, 600, true)) {
    return { error: problem(400, { field: 'note' }) };
  }
  if (input.contact !== undefined && !clean(input.contact, 120, false)) {
    return { error: problem(400, { field: 'contact' }) };
  }
  const contact = typeof input.contact === 'string' ? normalizeContact(input.contact) : input.contact;
  const normalized = contact === input.contact ? input : { ...input, contact };
  if (!validReport(normalized, reportFiles)) return { error: problem(400) };
  if (normalized.excerpt !== undefined && !reviewedLog(normalized.excerpt)) {
    return { error: problem(400, { field: 'excerpt' }) };
  }
  const { frame, check, copy, note, excerpt } = normalized;
  return {
    report: { frame, check, copy, ...describeReport(normalized, reportWords), note, contact, excerpt: excerpt?.text },
  };
}

export class KilnInbox extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.sql.exec('CREATE TABLE IF NOT EXISTS reports (id TEXT PRIMARY KEY, expires INTEGER NOT NULL, data TEXT)');
    this.sql.exec('CREATE TABLE IF NOT EXISTS discard (object TEXT PRIMARY KEY)');
    // Who gets a mail about which report. `count`: mails sent, which also numbers the link in the last one. `away`: one
    // was sent, and they haven't been back. `due`, `since`, `tries`, `key`: the mail to send now. `reader`: who used
    // the link. A row goes with its report. No link or key to a report is in here.
    this.sql.exec(
      'CREATE TABLE IF NOT EXISTS mail (id TEXT PRIMARY KEY, address TEXT NOT NULL, language TEXT NOT NULL, state TEXT NOT NULL, ' +
        'count INTEGER NOT NULL DEFAULT 0, away INTEGER NOT NULL DEFAULT 0, due INTEGER, since INTEGER, tries INTEGER NOT NULL DEFAULT 0, ' +
        'key TEXT, sent TEXT, until INTEGER, reader TEXT)',
    );
    // Addresses only as a keyed hash: today's counts, and those who never want another mail.
    this.sql.exec('CREATE TABLE IF NOT EXISTS mailed (who TEXT NOT NULL, at INTEGER NOT NULL)');
    this.sql.exec('CREATE TABLE IF NOT EXISTS never (who TEXT PRIMARY KEY, until INTEGER NOT NULL)');
  }

  // Every read and update checks expiry, even if an alarm was delayed. Mutations contain no
  // await between reading the active row and replacing it, including on the last upload chunk.
  #read(id) {
    const row = this.sql.exec('SELECT data FROM reports WHERE id = ? AND expires > ?', id, Date.now()).toArray()[0];
    return row?.data ? JSON.parse(row.data) : null;
  }

  #save(r, owner) {
    this.sql.exec('INSERT OR REPLACE INTO reports VALUES (?, ?, ?)', r.id, r.expires, JSON.stringify(r));
    return this.#shown(r, owner);
  }

  #shown(r, owner) {
    const result = snapshot(r, owner);
    result.data.mail = this.#mail(r.id)?.state;
    return result;
  }

  #mail(id) {
    return this.sql.exec('SELECT * FROM mail WHERE id = ?', id).toArray()[0];
  }

  #discard(keys) {
    for (const key of keys) this.sql.exec('INSERT OR IGNORE INTO discard VALUES (?)', key);
  }

  #stopUpload(r) {
    if (!r.upload) return;
    this.#discard(r.upload.parts);
    delete r.upload;
  }

  #retire(r) {
    this.#stopUpload(r);
    if (r.file) this.#discard([r.file.object]);
    // An early deletion retains only the id until the original deadline, so retrying a lost
    // creation response cannot bring the deleted delivery back.
    this.sql.exec('UPDATE reports SET data = NULL WHERE id = ?', r.id);
    this.sql.exec('DELETE FROM mail WHERE id = ?', r.id);
  }

  // A boot image is the most private part, so it never lives longer than a day, whatever the report does.
  // The bucket's own one-day rule would take it then anyway.
  #dropFile(r) {
    this.#discard([r.file.object]);
    delete r.file;
    for (const item of r.items) if (item.kind === 'boot' && !item.declined) item.gone = true;
  }

  async #schedule(at) {
    const alarm = await this.ctx.storage.getAlarm();
    if (alarm === null || alarm > at) await this.ctx.storage.setAlarm(at);
  }

  async #cleanup() {
    // Deletion can race a replacement or be interrupted by a deployment. Keys are never reused.
    const keys = this.sql
      .exec('SELECT object FROM discard LIMIT 128')
      .toArray()
      .map((row) => row.object);
    if (!keys.length) return;
    await this.#schedule(Date.now() + retryCleanup);
    await this.env.FILES.delete(keys);
    for (const key of keys) this.sql.exec('DELETE FROM discard WHERE object = ?', key);
  }

  async alarm() {
    const now = Date.now();
    let next = Infinity;
    for (const row of this.sql.exec('SELECT * FROM reports').toArray()) {
      if (row.expires <= now) {
        if (row.data) this.#retire(JSON.parse(row.data));
        this.sql.exec('DELETE FROM reports WHERE id = ?', row.id);
        continue;
      }
      next = Math.min(next, row.expires);
      const r = row.data && JSON.parse(row.data);
      if (r?.file?.until <= now) {
        this.#dropFile(r);
        this.#save(r, true);
      } else if (r?.file?.until) next = Math.min(next, r.file.until);
      if (r?.upload) {
        const deadline = r.upload.updated + staleUpload;
        if (deadline <= now) {
          this.#stopUpload(r);
          r.request.id = crypto.randomUUID();
          this.#save(r, true);
        } else next = Math.min(next, deadline);
      }
    }
    if (Number.isFinite(next)) await this.#schedule(next);
    await this.#sendDue();
    await this.#cleanup();
  }

  // Emails. Every step ends in the row, so an interrupted one is tried again with the same key and the same link, and
  // Resend sends it once. A report never waits for any of this.
  async #sendDue() {
    const now = Date.now();
    this.sql.exec('DELETE FROM mailed WHERE at <= ?', now - 24 * 60 * 60_000);
    this.sql.exec('DELETE FROM never WHERE until <= ?', now);
    const rows = this.sql.exec('SELECT * FROM mail WHERE due <= ? ORDER BY due LIMIT 10', now).toArray();
    // If this is interrupted, by a deployment for one, it goes on in a minute.
    if (rows.length) await this.#schedule(now + retryCleanup);
    for (const row of rows) {
      await this.#sendOne(row).catch((error) => {
        console.warn('Mail step failed', error?.name);
        this.#later(row, nextTry(Date.now(), row.tries + 1));
      });
    }
    const { due } = this.sql.exec('SELECT MIN(due) AS due FROM mail').one();
    if (due) await this.#schedule(Math.max(due, Date.now() + 1));
  }

  // Only the mail that was tried: the person may have come back, stopped it or changed the address meanwhile.
  #later(row, at) {
    const over = at > row.since + tryFor;
    this.sql.exec(
      'UPDATE mail SET due = ?, tries = tries + 1, state = ? WHERE id = ? AND key = ?',
      over ? null : at,
      over ? 'failed' : 'on',
      row.id,
      row.key,
    );
  }

  async #sendOne(row) {
    const { env } = this;
    if (!mailReady(env)) return this.#endMail(row, 'off');
    const person = await who(env, row.address);
    if (this.sql.exec('SELECT 1 FROM never WHERE who = ?', person).toArray().length) return this.#endMail(row, 'stopped');
    const day = Date.now() - 24 * 60 * 60_000;
    const { all, own } = this.sql
      .exec('SELECT COUNT(*) AS "all", COALESCE(SUM(who = ?), 0) AS own FROM mailed WHERE at > ?', person, day)
      .one();
    if (all >= limits.day || own >= limits.address) return this.#later(row, nextDay(Date.now()));
    const local = env.LOCAL_DEMO === '1';
    const gather = local ? 'http://127.0.0.1:8792' : 'https://gather.glassworks.dev';
    const { sent, again } = await sendMail(env, {
      address: row.address,
      language: row.language,
      key: row.key,
      // After the #, so it is in no request and no log. The page only uses it when its button is pressed.
      open: kilnOrigin(local) + '/reports#open=' + (await linkToken(env, row.id, row.count + 1)),
      stop: gather + '/mail/stop?t=' + (await stopToken(env, row.id)),
      privacy: 'https://www.glassworks.dev/privacy',
    });
    if (again) return this.#later(row, again === 'tomorrow' ? nextDay(Date.now()) : nextTry(Date.now(), row.tries + 1));
    if (!sent) return this.#endMail(row, 'failed');
    this.sql.exec('INSERT INTO mailed VALUES (?, ?)', person, Date.now());
    // A new link ends the one before, and whoever had opened it.
    this.sql.exec(
      "UPDATE mail SET state = 'sent', count = count + 1, away = 1, due = NULL, tries = 0, key = NULL, sent = ?, until = ?, reader = NULL WHERE id = ? AND key = ?",
      sent,
      Date.now() + linkLife,
      row.id,
      row.key,
    );
  }

  #endMail(row, state) {
    this.sql.exec('UPDATE mail SET state = ?, due = NULL, key = NULL WHERE id = ?', state, row.id);
  }

  #plan(id, at) {
    this.sql.exec(
      'UPDATE mail SET due = ?, since = ?, tries = 0, key = ? WHERE id = ?',
      at,
      at,
      crypto.randomUUID(),
      id,
    );
    return this.#schedule(at);
  }

  // An email address that was entered with the promise of a mail. Any other contact, or none, gets no mail.
  async #setMail(r, language) {
    const address = language && mailAddress(r.contact);
    if (!address) return void this.sql.exec('DELETE FROM mail WHERE id = ?', r.id);
    const had = this.#mail(r.id);
    if (had?.address === address && ['on', 'sent'].includes(had.state)) return;
    const state = mailReady(this.env) ? 'on' : 'off';
    // The count stays: it is this report's limit, and no link may come back.
    this.sql.exec(
      'INSERT OR REPLACE INTO mail (id, address, language, state, count) VALUES (?, ?, ?, ?, ?)',
      r.id,
      address,
      language,
      state,
      had?.count ?? 0,
    );
    if (state !== 'on') return;
    const never = this.sql.exec('SELECT 1 FROM never WHERE who = ?', await who(this.env, address)).toArray().length;
    const next = never ? 'stopped' : (await noMail(address)) ? 'bounced' : undefined;
    if (next) this.sql.exec('UPDATE mail SET state = ? WHERE id = ? AND address = ?', next, r.id, address);
  }

  /** They are looking at the report: no mail now, and the next message may send one again. */
  #back(id) {
    this.sql.exec('UPDATE mail SET away = 0, due = NULL, key = NULL WHERE id = ?', id);
  }

  /** The one-time link: `reader` is the id of a key the browser just made. The same browser may ask again. */
  async open(token, reader) {
    const id = tokenId(token);
    const row = id && this.#mail(id);
    if (!row?.count || !same(token, await linkToken(this.env, id, row.count))) return problem(410);
    const now = this.#mail(id);
    if (!this.#read(id) || now?.count !== row.count || now.until <= Date.now()) return problem(410);
    if (now.reader && now.reader !== reader) return problem(410);
    this.sql.exec('UPDATE mail SET reader = ? WHERE id = ?', reader, id);
    return this.shared(reader);
  }

  // What the link shows on another device. Never the note, contact, log lines, answers or a file: a mistyped address or
  // a forwarded mail must not give those away. It can't answer, change or delete anything either.
  shared(reader) {
    const id = this.sql.exec('SELECT id FROM mail WHERE reader = ?', reader).toArray()[0]?.id;
    const r = id && this.#read(id);
    if (!r) return problem(410);
    this.#back(id);
    const { frame, title, body, created, expires, reply, request } = r;
    const asked = request && { kind: request.kind, at: request.at };
    return { status: 200, data: { id, frame, title, stopped: body.split('\n')[0], created, expires, reply, asked } };
  }

  /** A new link, only ever to the address that is saved, and only once there was one. */
  async again(id) {
    const row = this.#mail(id);
    if (!this.#read(id) || row?.state !== 'sent' || row.due) return;
    if (row.count < limits.report) await this.#plan(id, Date.now());
  }

  async stopMail(token, never) {
    const id = tokenId(token);
    const row = id && this.#mail(id);
    if (!row || !same(token, await stopToken(this.env, id))) return;
    if (never) {
      const person = await who(this.env, row.address);
      this.sql.exec('INSERT OR REPLACE INTO never VALUES (?, ?)', person, Date.now() + 365 * 24 * 60 * 60_000);
    }
    this.#endMail(row, 'stopped');
  }

  /** The page behind the stop link: its language, if that link still means something. */
  async stopPage(token) {
    const id = tokenId(token);
    const row = id && this.#mail(id);
    if (row && same(token, await stopToken(this.env, id))) return row.language;
  }

  /** What became of a mail, from Resend's signed webhook. An event that comes twice changes nothing. */
  mailEvent(sent, state) {
    this.sql.exec('UPDATE mail SET state = ?, due = NULL, key = NULL WHERE sent = ?', state, sent);
  }

  list() {
    const summaries = this.sql
      .exec('SELECT data FROM reports WHERE expires > ? AND data IS NOT NULL ORDER BY expires DESC', Date.now())
      .toArray()
      .map((row) => {
        const { id, frame, body, opened, request, created, expires, reply, items } = JSON.parse(row.data);
        const status = reply ? 'replied' : request ? 'waiting' : !opened ? 'new' : items.length ? 'updated' : 'opened';
        return { id, frame, subject: body.split('\n')[0], created, expires, status };
      });
    return { status: 200, data: summaries };
  }

  async submit(id, data, keep, language) {
    const { report, error } = prepare(data);
    if (error) return error;
    const prior = this.sql.exec('SELECT id FROM reports WHERE id = ?', id).toArray();
    if (prior.length) {
      const r = this.#read(id);
      if (!r) return problem(410);
      if (Object.entries(report).some(([name, value]) => r[name] !== value)) return problem(409);
      return this.#shown(r, true);
    }
    if (this.sql.exec('SELECT COUNT(*) AS n FROM reports').one().n >= maxReports) return problem(429);
    const now = Date.now();
    const expires = now + (keep === 'week' ? week : lifetime);
    const r = { id, ...report, keep, created: now, expires, items: [] };
    this.#save(r, true);
    await this.#schedule(expires);
    await this.#setMail(r, language).catch((error) => console.warn('Mail step failed', error?.name));
    return { ...this.#shown(r, true), status: 201 };
  }

  view(id, owner) {
    const r = this.#read(id);
    if (!r) return problem(410);
    if (owner || r.opened) return this.#shown(r, owner);
    r.opened = Date.now();
    return this.#save(r, false);
  }

  async maintain(id, action) {
    const r = this.#read(id);
    if (!r) return problem(410);
    if (r.reply) return problem(409);
    if (action.op === 'ask' && knownKeys(action, ['op', 'kind', 'reference'])) {
      if (r.request || !optionsFor(r).includes(action.kind)) return problem(409);
      if (action.kind === 'compare' ? !digest(action.reference) : action.reference !== undefined) return problem(400);
      r.request = { id: crypto.randomUUID(), kind: action.kind, at: Date.now(), reference: action.reference };
    } else if (action.op === 'reply' && knownKeys(action, ['op', 'text']) && clean(action.text, 1200)) {
      if (r.upload) return problem(409);
      r.reply = { text: action.text, at: Date.now() };
      delete r.request;
    } else return problem(400);
    r.opened ||= Date.now();
    if (r.keep === 'week') r.expires = Math.min(r.created + longest, Math.max(r.expires, Date.now() + readable));
    const result = this.#save(r, false);
    const mail = this.#mail(id);
    if (['on', 'sent'].includes(mail?.state) && !mail.away && mail.count < limits.report) await this.#plan(id, Date.now() + wait);
    return result;
  }

  async owner(id, action) {
    const r = this.#read(id);
    if (!r) return problem(410);
    if (action.op === 'delete' && knownKeys(action, ['op'])) {
      this.#retire(r);
      await this.#cleanup();
      return problem(204);
    }
    if (action.op === 'seen' && knownKeys(action, ['op'])) {
      this.#back(id);
      return this.#shown(r, true);
    }
    if (action.op === 'contact' && knownKeys(action, ['op', 'contact', 'mail'])) {
      if (action.contact !== undefined && !clean(action.contact, 120, false)) return problem(400, { field: 'contact' });
      r.contact = action.contact === undefined ? undefined : normalizeContact(action.contact);
      this.#save(r, true);
      await this.#setMail(r, action.mail);
      const now = this.#read(id);
      return now ? this.#shown(now, true) : problem(410);
    }
    const ask = r.request;
    if (!ask || action.request !== ask.id) return problem(409);
    if (action.op === 'begin' && knownKeys(action, ['op', 'request', 'size', 'sha', 'consent'])) {
      if (
        ask.kind !== 'boot' ||
        r.copy !== 'verified' ||
        action.consent !== 'share-original' ||
        !digest(action.sha) ||
        !Number.isSafeInteger(action.size) ||
        action.size < 1660 ||
        action.size > maxBoot
      )
        return problem(400);
      if (r.upload) {
        if (r.upload.sha !== action.sha || r.upload.size !== action.size) return problem(409);
        return this.#shown(r, true);
      }
      r.upload = {
        id: crypto.randomUUID(),
        sha: action.sha,
        size: action.size,
        offset: 0,
        parts: [],
        updated: Date.now(),
      };
      const result = this.#save(r, true);
      await this.#schedule(r.upload.updated + staleUpload);
      return result;
    }
    if (action.op === 'cancel' && ask.kind === 'boot' && knownKeys(action, ['op', 'request'])) {
      this.#stopUpload(r);
      ask.id = crypto.randomUUID();
    } else if (action.op === 'decline' && knownKeys(action, ['op', 'request'])) {
      this.#stopUpload(r);
      r.items.push({ id: ask.id, kind: ask.kind, declined: true, at: Date.now() });
      delete r.request;
    } else if (
      action.op === 'answer' &&
      knownKeys(action, ['op', 'request', 'value']) &&
      validAnswer(ask.kind, action.value)
    ) {
      r.items.push({ id: ask.id, kind: ask.kind, value: action.value, at: Date.now() });
      delete r.request;
    } else return problem(400);
    const result = this.#save(r, true);
    await this.#cleanup();
    return result;
  }

  // Only the precise, still-approved upload may commit at its expected offset.
  #grant(id, upload, offset, length) {
    const r = this.#read(id);
    const u = r?.upload;
    if (!u || u.id !== upload || u.offset !== offset || length !== Math.min(pieceSize, u.size - offset)) return;
    return r;
  }

  permit(id, upload, offset, length) {
    return this.#grant(id, upload, offset, length)?.upload;
  }

  async commitPart(id, upload, offset, length, object) {
    const r = this.#grant(id, upload, offset, length);
    if (!r) return problem(409);
    const u = r.upload;
    u.offset += length;
    if (u.offset === u.size) {
      r.file = { object, size: u.size, sha: u.sha, until: Date.now() + lifetime };
      r.items.push({ id: r.request.id, kind: 'boot', size: u.size, at: Date.now() });
      this.#stopUpload(r);
      delete r.request;
    } else {
      u.parts.push(object);
      u.updated = Date.now();
    }
    const result = this.#save(r, true);
    if (r.file) await this.#schedule(r.file.until);
    await this.#cleanup();
    return result;
  }

  download(id) {
    const file = this.#read(id)?.file;
    // From before files had their own end, a file goes with its report.
    return file && !(file.until <= Date.now()) ? file : undefined;
  }
}
