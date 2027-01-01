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
import { reportFiles, reportQuestions, reportWords } from './local-catalog.mjs';
import { kilnOrigin } from './kiln.mjs';
import {
  limits,
  linkLife,
  linkPause,
  mailReady,
  mailTokens,
  nextTry,
  noMail,
  sendMail,
  today,
  tokenHash,
  tomorrow,
  tryFor,
  wait,
  who,
} from './mail.mjs';

const maxReports = 1024;
const retryCleanup = 60_000;
const staleUpload = 30 * 60_000;
/** Browsers that can read with one link at a time. One more takes the place of the first. */
const maxReaders = 50;
const problem = (status, data) => (data === undefined ? { status } : { status, data });
const clean = (s, length, multiline = true) => cleanReportText(s, length, multiline, redact);

function snapshot(r, owner) {
  // Object keys, incomplete bytes and credentials never reach the inbox, receipt or any other participant.
  const { file, upload, keep, mail, turn, ...view } = r;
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
    // One row per mail, sent or waiting. `at`: when to try it next. `first`, `tried`, `tries`: the attempts so far, written
    // before each one. `link`, `stop`: hashes of its two links. `reader`: unused, see below.
    // `said`: what we wrote, as its first attempt sent it, because a retry has to be the same mail. Only while it can be tried again.
    // No address, only its keyed hash. The report has the address and how many mails it ever had (`mail` in its data).
    this.sql.exec(
      'CREATE TABLE IF NOT EXISTS mails (id TEXT PRIMARY KEY, report TEXT NOT NULL, who TEXT NOT NULL, language TEXT NOT NULL, ' +
        "state TEXT NOT NULL DEFAULT 'waiting', at INTEGER NOT NULL, first INTEGER, tried INTEGER, tries INTEGER NOT NULL DEFAULT 0, " +
        'link TEXT, stop TEXT, reader TEXT, said TEXT)',
    );
    if (!this.sql.exec('PRAGMA table_info(mails)').toArray().some((column) => column.name === 'said'))
      this.sql.exec('ALTER TABLE mails ADD COLUMN said TEXT');
    // A Gather from before `said` leaves it as it is, so after a rollback and back it may be over.
    this.sql.exec("UPDATE mails SET said = NULL WHERE said IS NOT NULL AND (state <> 'waiting' OR first IS NULL)");
    // The browsers that opened a mail's link: the id of each one's key. Until 2027 a link had only one, in its mail's row.
    this.sql.exec('CREATE TABLE IF NOT EXISTS readers (id TEXT PRIMARY KEY, mail TEXT NOT NULL)');
    this.sql.exec('INSERT OR IGNORE INTO readers SELECT reader, id FROM mails WHERE reader IS NOT NULL');
    this.sql.exec('UPDATE mails SET reader = NULL WHERE reader IS NOT NULL');
    // Who never wants another mail, as the same keyed hash.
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
    result.data.mail = this.#mailState(r);
    return result;
  }

  #discard(keys) {
    for (const key of keys) this.sql.exec('INSERT OR IGNORE INTO discard VALUES (?)', key);
  }

  /** Keeps a report for at least `time` from now, but never longer than two weeks. One that was promised a day keeps that. */
  #stay(r, time) {
    if (r.keep === 'week') r.expires = Math.min(r.created + longest, Math.max(r.expires, Date.now() + time));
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
    this.#cancelMail(r.id);
    this.#forgetMail();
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
    await this.#mailAlarm();
    await this.#cleanup();
  }

  // Emails. A mail is a row that only waits, and whatever makes it pointless cancels it in the same step: they looked,
  // answered, changed the address or stopped it. A report never waits for any of this.
  #row(id) {
    return id && this.sql.exec('SELECT * FROM mails WHERE id = ?', id).toArray()[0];
  }

  #setRow(id, state) {
    this.sql.exec('UPDATE mails SET state = ?, said = NULL WHERE id = ?', state, id);
  }

  /** One that is on its way to Resend right now can't be called back, but its row stays to hear what became of it. */
  #cancelMail(report) {
    this.sql.exec("DELETE FROM mails WHERE report = ? AND state = 'waiting' AND tries = 0", report);
    this.sql.exec("UPDATE mails SET state = 'cancelled', said = NULL WHERE report = ? AND state = 'waiting'", report);
  }

  /** A mail's row goes with its report, but not before the day whose limits it counts for is over. */
  #forgetMail() {
    this.sql.exec(
      'DELETE FROM mails WHERE COALESCE(tried, 0) < ? AND report NOT IN (SELECT id FROM reports WHERE data IS NOT NULL)',
      today(Date.now()),
    );
    this.sql.exec('DELETE FROM readers WHERE mail NOT IN (SELECT id FROM mails)');
  }

  /** They are looking at the report, so no mail about it is needed, unless what they see is older than our last message. */
  #here(r, latest = true) {
    if (latest) this.#cancelMail(r.id);
  }

  #mailState({ mail }) {
    if (!mail?.language) return;
    if (!mail.who || !mailReady(this.env)) return 'off';
    const last = this.#row(mail.last)?.state;
    return mail.no ?? (['sent', 'failed'].includes(last) ? last : 'on');
  }

  #never(who) {
    return !!this.sql.exec('SELECT 1 FROM never WHERE who = ? AND until > ?', who, Date.now()).toArray().length;
  }

  // An email address that was entered with the promise of a mail. Any other contact, or none, gets no mail. Whoever
  // entered it learns only that we can't email it, not that its owner once said "never again".
  async #wanted(contact, language) {
    const address = language && mailAddress(contact);
    if (!address) return;
    if (!mailReady(this.env)) return { language };
    try {
      const person = await who(this.env, address);
      return { language, who: person, no: this.#never(person) ? 'refused' : undefined };
    } catch (error) {
      console.warn('Mail step failed', error?.name);
      return { language };
    }
  }

  #setContact(r, contact, mail) {
    const had = r.mail;
    const kept = mail?.who && !mail.no && !had?.no && had?.who === mail.who && mailAddress(r.contact) === mailAddress(contact);
    r.contact = contact;
    if (kept) had.language = mail.language;
    else {
      // The count goes on: it is this report's limit. No link sent before opens anything again.
      this.#cancelMail(r.id);
      this.#endLinks(r.id);
      r.mail = { ...mail, count: had?.count ?? 0 };
    }
    return this.#save(r, true);
  }

  /** Ends a report's links and whoever reads with one. */
  #endLinks(report) {
    this.sql.exec('DELETE FROM readers WHERE mail IN (SELECT id FROM mails WHERE report = ?)', report);
    this.sql.exec('UPDATE mails SET link = NULL WHERE report = ?', report);
  }

  /**
   * Puts a mail in line, unless this report gets none or has had its five. One that already waits for its first attempt goes
   * out at this time instead, with our newest message. `asked`: only for a new link, which changes nothing about that one.
   */
  async #plan(r, at, asked = false) {
    const { who, no, language, count } = r.mail ?? {};
    if (!who || no || count >= limits.report) return;
    const waiting = this.sql.exec("SELECT tries FROM mails WHERE report = ? AND state = 'waiting'", r.id).toArray()[0];
    if (waiting) {
      if (asked || waiting.tries) return;
      this.sql.exec("UPDATE mails SET at = ? WHERE report = ? AND state = 'waiting'", at, r.id);
      return this.#schedule(at);
    }
    const id = crypto.randomUUID();
    this.sql.exec(
      'INSERT INTO mails (id, report, who, language, at) VALUES (?, ?, ?, ?, ?)',
      id,
      r.id,
      who,
      language,
      at,
    );
    if (asked) {
      r.mail.asked = id;
      this.#save(r, true);
    }
    await this.#schedule(at);
  }

  async #mailAlarm() {
    const now = Date.now();
    this.sql.exec('DELETE FROM never WHERE until <= ?', now);
    this.#forgetMail();
    const due = this.sql.exec("SELECT id FROM mails WHERE state = 'waiting' AND at <= ? ORDER BY at LIMIT 10", now).toArray();
    // If this is interrupted, by a deployment for one, it goes on in a minute.
    if (due.length) await this.#schedule(now + retryCleanup);
    for (const { id } of due) {
      await this.#send(id).catch((error) => {
        console.warn('Mail step failed', error?.name);
        this.sql.exec('UPDATE mails SET at = ? WHERE id = ? AND at <= ?', nextTry(Date.now(), 1), id, now);
      });
    }
    const { at } = this.sql.exec("SELECT MIN(at) AS at FROM mails WHERE state = 'waiting'").one();
    const { until } = this.sql.exec('SELECT MIN(until) AS until FROM never').one();
    const { left } = this.sql.exec('SELECT COUNT(*) AS "left" FROM mails').one();
    const next = Math.min(at ?? Infinity, until ?? Infinity, left ? tomorrow(now) : Infinity);
    if (Number.isFinite(next)) await this.#schedule(Math.max(next, Date.now() + 1));
  }

  async #send(id) {
    const { env } = this;
    const { report } = this.#row(id) ?? {};
    if (!report) return;
    const later = (until) => this.sql.exec("UPDATE mails SET at = ? WHERE id = ? AND state = 'waiting'", until, id);
    if (!mailReady(env)) return later(tomorrow(Date.now()));
    const tokens = await mailTokens(env, id, report);
    const link = await tokenHash(tokens.open),
      stop = await tokenHash(tokens.stop);

    // From here to the request there is no await. So what is checked is still true when it leaves, and what is written
    // is there if we never hear back.
    const now = Date.now(),
      row = this.#row(id),
      r = this.#read(report);
    if (row?.state !== 'waiting') return;
    if (r?.mail?.who !== row.who || r.mail.no || !(r.reply || r.request)) return this.#cancelMail(report);
    if (this.#never(row.who)) return this.#refuse(row, 'refused');
    if (row.first && now >= row.first + tryFor) return this.#setRow(id, 'failed');
    const { all, own } = this.sql
      .exec('SELECT COUNT(*) AS "all", COALESCE(SUM(who = ?), 0) AS own FROM mails WHERE tried >= ? AND id <> ?', row.who, today(now), id)
      .one();
    if (all >= limits.day || own >= limits.address) return later(tomorrow(now));
    const said = row.said ?? JSON.stringify(r.reply ? { text: r.reply.text } : { ...reportQuestions[row.language][r.request.kind], asked: true });
    this.sql.exec(
      'UPDATE mails SET first = ?, tried = ?, tries = ?, at = ?, link = ?, stop = ?, said = ? WHERE id = ?',
      row.first ?? now,
      now,
      row.tries + 1,
      nextTry(now, row.tries + 1),
      link,
      stop,
      said,
      id,
    );
    if (!row.tries) Object.assign(r.mail, { count: r.mail.count + 1, last: id });
    // A mail can go out long after our message, and the report is there as long as its link. Not for one that was asked for
    // with the report's id alone: that must not keep a report.
    if (!row.first && r.mail.asked !== id) this.#stay(r, linkLife);
    this.#save(r, true);
    const local = env.LOCAL_DEMO === '1';
    const gather = local ? 'http://127.0.0.1:8792' : 'https://gather.glassworks.dev';
    const { sent, again, none } = await sendMail(env, {
      address: mailAddress(r.contact),
      language: row.language,
      key: id,
      said: JSON.parse(said),
      // After the #, so it is in no request and no log. The page only uses it when its button is pressed.
      open: kilnOrigin(local) + '/reports#open=' + tokens.open,
      stop: gather + '/mail/stop?t=' + tokens.stop,
      privacy: 'https://www.glassworks.dev/privacy',
    });

    // Nothing went out, now or before, so the next try is the first one again: a full day must not use up its time, and by
    // then we may have written something else.
    if (none && !row.first) this.sql.exec('UPDATE mails SET first = NULL, said = NULL WHERE id = ?', id);
    // Whatever happened to the report meanwhile, the answer is only about this mail. The webhook may have been faster.
    if (sent) this.sql.exec("UPDATE mails SET state = 'sent', said = NULL WHERE id = ? AND state IN ('waiting', 'cancelled')", id);
    else if (again === 'tomorrow') later(tomorrow(Date.now()));
    else if (!again) this.sql.exec("UPDATE mails SET state = 'failed', said = NULL WHERE id = ? AND state = 'waiting'", id);
  }

  /** No more mails about this report, if it still has the address that mail went to. */
  #refuse({ report, who }, no) {
    const r = this.#read(report);
    if (r?.mail?.who !== who) return;
    r.mail.no = no;
    r.turn = (r.turn ?? 0) + 1;
    this.#cancelMail(report);
    this.#save(r, true);
  }

  /**
   * The link in a mail: `reader` is the id of a key the browser just made. Until its time is over, it opens the reply as
   * often as needed, in any browser. Another address ends it, a newer mail doesn't.
   */
  async open(token, reader) {
    const link = await tokenHash(token);
    const row = link && this.sql.exec('SELECT * FROM mails WHERE link = ?', link).toArray()[0];
    if (!row || row.first + linkLife <= Date.now()) return problem(410);
    this.sql.exec('INSERT OR REPLACE INTO readers VALUES (?, ?)', reader, row.id);
    this.sql.exec(
      'DELETE FROM readers WHERE mail = ? AND rowid NOT IN (SELECT rowid FROM readers WHERE mail = ? ORDER BY rowid DESC LIMIT ?)',
      row.id,
      row.id,
      maxReaders,
    );
    return this.shared(reader);
  }

  // What the link shows on another device. Never the note, contact, log lines, answers or a file: a mistyped address or
  // a forwarded mail must not give those away. It can't answer, change or delete anything either.
  shared(reader) {
    const row = this.sql.exec('SELECT report, first FROM mails WHERE link IS NOT NULL AND id = (SELECT mail FROM readers WHERE id = ?)', reader).toArray()[0];
    const ends = row?.first + linkLife;
    const r = ends > Date.now() && this.#read(row.report);
    if (!r) return problem(410);
    this.#here(r);
    this.#save(r, false);
    const { id, frame, title, body, created, reply, request } = r;
    const expires = Math.min(r.expires, ends);
    const asked = request && { kind: request.kind, at: request.at };
    return { status: 200, data: { id, frame, title, stopped: body.split('\n')[0], created, expires, reply, asked } };
  }

  /** A new link, only ever to the address that is saved, only after a mail went there, and an hour after the last one. */
  async again(id) {
    const r = this.#read(id);
    if (!r?.mail?.who || !(r.reply || r.request)) return;
    const { before, last } = this.sql
      .exec("SELECT MAX(state = 'sent' AND who = ?) AS before, MAX(tried) AS last FROM mails WHERE report = ?", r.mail.who, id)
      .one();
    if (before) await this.#plan(r, Math.max(Date.now(), last + linkPause), true);
  }

  async #stopRow(token) {
    const stop = await tokenHash(token);
    return stop && this.sql.exec('SELECT * FROM mails WHERE stop = ?', stop).toArray()[0];
  }

  async stopMail(token, never) {
    const row = await this.#stopRow(token);
    if (!row) return;
    this.#refuse(row, 'stopped');
    if (!never) return;
    const until = Date.now() + 365 * 24 * 60 * 60_000;
    this.sql.exec('INSERT OR REPLACE INTO never VALUES (?, ?)', row.who, until);
    await this.#schedule(until);
  }

  /** The page behind the stop link: its language, if that link still means something. */
  async stopPage(token) {
    return (await this.#stopRow(token))?.language;
  }

  /**
   * What became of a mail, from Resend's signed webhook: `failed` or `refused`. It names the mail by our own id, so it
   * counts even if Resend's answer never reached us. The same again changes nothing.
   */
  mailEvent(id, state) {
    const row = this.#row(id);
    if (!row || row.state === state || row.state === 'refused') return;
    this.#setRow(row.id, state);
    if (state === 'refused') this.#refuse(row, state);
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
    const mail = await this.#wanted(report.contact, language);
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
    const r = { id, ...report, mail: mail && { ...mail, count: 0 }, keep, created: now, expires, items: [] };
    this.#save(r, true);
    await this.#schedule(expires);
    // It is stored. Looking up the domain takes two seconds at most, and only the answer waits for that.
    if (mail?.who && !mail.no && (await noMail(mailAddress(report.contact)))) this.#refuse({ report: id, who: mail.who }, 'refused');
    const latest = this.#read(id);
    return latest ? { ...this.#shown(latest, true), status: 201 } : problem(410);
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
    this.#stay(r, readable);
    // A mail that waits is about this message now, whoever asked for it.
    if (r.mail) delete r.mail.asked;
    const result = this.#save(r, false);
    // Each message gets its own mail, or goes out with the one that is still in line.
    const { last, count } = r.mail ?? {};
    const before = this.#row(last);
    // One that is being tried again can only repeat what we wrote before, so this message gets its own, if there is one left.
    if (before?.state === 'waiting' && before.said && count < limits.report) this.#cancelMail(r.id);
    await this.#plan(r, Date.now() + wait);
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
    if (action.op === 'seen' && knownKeys(action, ['op', 'at'])) {
      // `at` is the message on their screen. If it isn't the last one, or the page doesn't say, the mail still goes out.
      this.#here(r, Number.isSafeInteger(action.at) && action.at >= (r.reply ?? r.request)?.at);
      return this.#save(r, true);
    }
    if (action.op === 'contact' && knownKeys(action, ['op', 'contact', 'mail'])) {
      if (action.contact !== undefined && !clean(action.contact, 120, false)) return problem(400, { field: 'contact' });
      const contact = action.contact === undefined ? undefined : normalizeContact(action.contact);
      // Whatever is decided about the contact while this one is looked up is newer, so that stays.
      const turn = (r.turn = (r.turn ?? 0) + 1);
      this.#save(r, true);
      const mail = await this.#wanted(contact, action.mail);
      if (mail?.who && !mail.no && (await noMail(mailAddress(contact)))) mail.no = 'refused';
      const latest = this.#read(id);
      if (!latest) return problem(410);
      return latest.turn === turn ? this.#setContact(latest, contact, mail) : problem(409);
    }
    const ask = r.request;
    if (!ask || action.request !== ask.id) return problem(409);
    const answered = () => {
      this.#here(r);
      delete r.request;
    };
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
      this.#here(r);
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
      answered();
    } else if (
      action.op === 'answer' &&
      knownKeys(action, ['op', 'request', 'value']) &&
      validAnswer(ask.kind, action.value)
    ) {
      r.items.push({ id: ask.id, kind: ask.kind, value: action.value, at: Date.now() });
      answered();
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
      this.#here(r);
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
