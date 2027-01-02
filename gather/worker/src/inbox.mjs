// A private, bounded inbox, separate from room seats, agent pairing and session history.
// Only the Worker can call these methods. A receipt id is a lookup key, never a credential.
import { DurableObject } from 'cloudflare:workers';
import { redact } from '../../../tools/remote-bench/policy.mjs';
import { reviewedLog } from '../../../tools/remote-bench/log-excerpt.mjs';
import {
  cleanReportText,
  describeReport,
  digest,
  headline,
  knownKeys,
  lifetime,
  longest,
  longestNote,
  longestText,
  mailAddress,
  maxBoot,
  maxReports,
  normalizeContact,
  open as canWrite,
  optionsFor,
  pieceSize,
  placesOf,
  readable,
  shortTexts,
  told,
  validAnswer,
  validReport,
  week,
} from '../public/kiln-report.mjs';
import { around } from './handoff-network.mjs';
import { idleMs } from './idle.mjs';
import { issueText, problemOf, publicFacts } from '../public/public-issue.mjs';
import { kilnBuildTime } from '../public/install-stats.mjs';
import { findIssue, grace, issuesReady, look, nextTry as nextIssueTry, openIssue, openLimits, pace, readIssue, referencesIn, without, writeIssue } from './public-issue.mjs';
import { frames, reportFiles, reportQuestions, reportWords } from './local-catalog.mjs';
import { kilnOrigin } from './kiln.mjs';
import {
  answerHash,
  answerLimits,
  confirmLimits,
  limits,
  linkLife,
  linkPause,
  mailReady,
  mailTokens,
  nextTry,
  noMail,
  replyDomain,
  replyReady,
  sendMail,
  today,
  tokenHash,
  tomorrow,
  tryFor,
  wait,
  who,
} from './mail.mjs';
import { mailWords } from './mail-words.mjs';

const retryCleanup = 60_000;
const day = 24 * 60 * 60_000;
const staleUpload = 30 * 60_000;
/** An open receipt asks every 20 seconds. Its end only moves when that gains this much. */
const gain = 60 * 60_000;
/** New reports of one sender on a UTC day. Far more than an install needs, and far too few to fill the inbox. */
const perSender = 20;
/** The same for a whole IPv6 /48, where one customer can have many networks. */
const perSite = 60;
/** Browsers that can read with one link at a time. One more takes the place of the first. */
const maxReaders = 50;
/** The devices we have tested that Kiln installs with a frame of another kind, such as a tablet with Generic Android. */
const names = new Map(frames.map((f) => [f.id, f.name]));
const tested = new Map(frames.filter((f) => f.kind === 'tested').map((f) => [f.id, f.base]));
const isPlace = placesOf(reportWords, frames);
const problem = (status, data) => (data === undefined ? { status } : { status, data });
const clean = (s, length, multiline = true) => cleanReportText(s, length, multiline, redact);

function snapshot(r, owner) {
  // Object keys, incomplete bytes and credentials never reach the inbox, receipt or any other participant.
  const { file, upload, keep, mail, turn, open: facts, ...view } = r;
  if (owner && upload) view.upload = { id: upload.id, offset: upload.offset, size: upload.size };
  return { status: 200, data: view };
}

function prepare(input) {
  if (!input || typeof input !== 'object' || Array.isArray(input)) return { error: problem(400) };
  if (input.note !== undefined && !clean(input.note, longestNote, true)) {
    return { error: problem(400, { field: 'note' }) };
  }
  if (input.contact !== undefined && !clean(input.contact, 120, false)) {
    return { error: problem(400, { field: 'contact' }) };
  }
  // Short texts are checked like the long ones, and validReport() also knows which characters they can have.
  const short = { ...input.device, where: input.where, browser: input.browser };
  const refused = Object.keys(shortTexts).find((name) => short[name] !== undefined && !clean(short[name], shortTexts[name][0], false));
  if (refused) return { error: problem(400, { field: refused }) };
  const contact = typeof input.contact === 'string' ? normalizeContact(input.contact) : input.contact;
  const normalized = contact === input.contact ? input : { ...input, contact };
  const devices = [...tested].filter(([, base]) => base === normalized.frame).map(([id]) => id);
  if (!validReport(normalized, reportFiles, devices)) return { error: problem(400) };
  if (normalized.excerpt !== undefined && !reviewedLog(normalized.excerpt)) {
    return { error: problem(400, { field: 'excerpt' }) };
  }
  const { frame, check, copy, note, excerpt, device, where } = normalized;
  // A place Kiln doesn't have is left out: only what we know goes into what a report says by itself.
  const facts = { ...normalized, where: where && isPlace(where) ? where : undefined };
  // Generic Android is for any device. Which one it is says only what its owner typed, and a maintainer has to look.
  const unlisted = (check === 'works' && [...tested.values()].includes(frame) && !device?.id) || undefined;
  return {
    report: { frame, check, copy, ...describeReport(facts, reportWords, names.get(device?.id ?? frame)), note, contact, excerpt: excerpt?.text, unlisted },
  };
}

export class KilnInbox extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.sql.exec('CREATE TABLE IF NOT EXISTS reports (id TEXT PRIMARY KEY, expires INTEGER NOT NULL, data TEXT)');
    this.sql.exec('CREATE TABLE IF NOT EXISTS discard (object TEXT PRIMARY KEY)');
    // One row per mail, sent or waiting. `at`: when to try it next. `first`, `tried`, `tries`: the attempts so far, written
    // before each one. `link`, `stop`: hashes of its two links. `answer`: of the address for an answer. `reader`: unused, see below.
    // `said`: what we wrote, as its first attempt sent it, because a retry has to be the same mail. Only while it can be tried again.
    // `kind`: 'got' confirms that the report came. Everything else is about what we wrote.
    // No address, only its keyed hash. The report has the address and how many mails it ever had (`mail` in its data).
    this.sql.exec(
      'CREATE TABLE IF NOT EXISTS mails (id TEXT PRIMARY KEY, report TEXT NOT NULL, who TEXT NOT NULL, language TEXT NOT NULL, ' +
        "state TEXT NOT NULL DEFAULT 'waiting', at INTEGER NOT NULL, first INTEGER, tried INTEGER, tries INTEGER NOT NULL DEFAULT 0, " +
        'link TEXT, stop TEXT, reader TEXT, said TEXT, answer TEXT, kind TEXT)',
    );
    const columns = this.sql.exec('PRAGMA table_info(mails)').toArray();
    for (const added of ['said', 'answer', 'kind'])
      if (!columns.some((column) => column.name === added)) this.sql.exec('ALTER TABLE mails ADD COLUMN ' + added + ' TEXT');
    // A Gather from before `said` leaves it as it is, so after a rollback and back it may be over.
    this.sql.exec("UPDATE mails SET said = NULL WHERE said IS NOT NULL AND (state <> 'waiting' OR first IS NULL)");
    // The browsers that opened a mail's link: the id of each one's key. Until 2027 a link had only one, in its mail's row.
    this.sql.exec('CREATE TABLE IF NOT EXISTS readers (id TEXT PRIMARY KEY, mail TEXT NOT NULL)');
    this.sql.exec('INSERT OR IGNORE INTO readers SELECT reader, id FROM mails WHERE reader IS NOT NULL');
    this.sql.exec('UPDATE mails SET reader = NULL WHERE reader IS NOT NULL');
    // The answers by email that are in a report, by a hash of their Message-ID: one that comes twice is taken once. No text.
    this.sql.exec('CREATE TABLE IF NOT EXISTS answers (id TEXT NOT NULL, report TEXT NOT NULL, at INTEGER NOT NULL, PRIMARY KEY (report, id))');
    // At most one row, while Resend refuses the key that reads answers: since when, how many answers were given up because of
    // it, and when the last one was. Nothing about a mail.
    this.sql.exec('CREATE TABLE IF NOT EXISTS unread (since INTEGER, lost INTEGER NOT NULL, last INTEGER)');
    // How many mails to an address for answers were dropped, for each reason and UTC day. Only the number.
    this.sql.exec('CREATE TABLE IF NOT EXISTS dropped (day INTEGER NOT NULL, why TEXT NOT NULL, n INTEGER NOT NULL, PRIMARY KEY (day, why))');
    // How many reports each sender had today, by a hash with a secret of that day. Both go when it is over, and then nothing
    // leads back to an address. It isn't joined with a report.
    this.sql.exec('CREATE TABLE IF NOT EXISTS senders (who TEXT PRIMARY KEY, day INTEGER NOT NULL, n INTEGER NOT NULL)');
    this.sql.exec('CREATE TABLE IF NOT EXISTS salts (day INTEGER PRIMARY KEY, salt TEXT NOT NULL)');
    // The answers by email that Resend keeps from us because of its quota, by a hash of its own id of the mail.
    this.sql.exec('CREATE TABLE IF NOT EXISTS above (id TEXT PRIMARY KEY, at INTEGER NOT NULL)');
    // The short names of the reports that are here.
    this.sql.exec('CREATE TABLE IF NOT EXISTS named (reference TEXT PRIMARY KEY, report TEXT NOT NULL)');
    // Public issues, one for a problem. `facts`: what it says, ids only. `number`: none until GitHub opened it. `state`: open,
    // completed or ended, as we last saw it, or 'down' while GitHub can't be reached to open it. `text`: what we last wrote, and `was`: what was there before, while we don't know
    // that it arrived. When it's neither by now, a person edited it and it is theirs (`edited`). `at`: when to look at it next. `first`, `tries`: of opening it. `newest`: the newest Kiln with a
    // report. `before`: the issue that was closed as fixed, and `fixed`: when.
    this.sql.exec(
      'CREATE TABLE IF NOT EXISTS issues (problem TEXT PRIMARY KEY, facts TEXT NOT NULL, number INTEGER, state TEXT, text TEXT, edited INTEGER NOT NULL DEFAULT 0, ' +
        'count INTEGER NOT NULL DEFAULT 0, last INTEGER NOT NULL, newest INTEGER, at INTEGER, first INTEGER, tries INTEGER NOT NULL DEFAULT 0, written INTEGER, before INTEGER, fixed INTEGER, hand INTEGER NOT NULL DEFAULT 0, was TEXT)',
    );
    // The reports an issue is about, and since when one is gone. All that is kept of a report then, until its issue is closed.
    // `build`: of its Kiln. `old`: the issue it stays with, when that was closed as fixed and a newer one took its place.
    this.sql.exec('CREATE TABLE IF NOT EXISTS listed (reference TEXT PRIMARY KEY, report TEXT NOT NULL, problem TEXT NOT NULL, gone INTEGER, at INTEGER NOT NULL, build INTEGER, old INTEGER)');
    // The references in the texts we gave GitHub, so that each can be taken out again. `number`: 0 while we don't know whether
    // GitHub opened it. `at`: when to take it out, once its report is gone.
    this.sql.exec('CREATE TABLE IF NOT EXISTS mentions (reference TEXT NOT NULL, problem TEXT NOT NULL, number INTEGER NOT NULL, at INTEGER, tries INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (reference, number))');
    // When we opened one, for the limits of an hour and a day.
    this.sql.exec('CREATE TABLE IF NOT EXISTS opened (at INTEGER NOT NULL)');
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
    if (result.data.mail === 'on' && this.#row(r.mail.got)?.state === 'sent') result.data.confirmed = true;
    if (r.mail?.unmailed && !r.mail.no) result.data.unmailed = true;
    // For maintainers: whether an owner can answer our emails by email. Kiln asks for that before there is a report.
    if (!owner && replyReady(this.env)) result.data.answers = true;
    // Its public issue, for its owner and for us: only ever for a report whose owner saw what would be public.
    const issue = r.open && this.#issueOf(r);
    if (issue && !(owner && issue.state === 'can')) result.data.issue = issue;
    // What would be public, for the maintainer who decides about it.
    if (!owner && issue?.state === 'can') result.data.issueText = this.#issueText({ ...r.open, automatic: false }, { last: Date.now(), references: [r.reference] });
    return result;
  }

  #discard(keys) {
    for (const key of keys) this.sql.exec('INSERT OR IGNORE INTO discard VALUES (?)', key);
  }

  /** Keeps a report that was promised a week for at least `time` from now, but never longer than two weeks. */
  #stay(r, time) {
    if (r.keep === 'week') r.expires = Math.min(r.created + longest, Math.max(r.expires, Date.now() + time));
  }

  /**
   * The owner did something with the report, or we wrote to them. One that was promised a month without activity has it
   * again from now. The others keep what they were promised. Looking through the inbox is no activity: the maintainers'
   * agents do that every hour, and no report would ever end. Returns whether its end moved.
   */
  #active(r, least = 0) {
    const expires = Date.now() + idleMs;
    if (r.keep !== 'month' || expires - r.expires < least) return false;
    r.expires = expires;
    return true;
  }

  #stopUpload(r) {
    if (!r.upload) return;
    this.#discard(r.upload.parts);
    delete r.upload;
  }

  #retire(r) {
    this.#stopUpload(r);
    if (r.file) this.#discard([r.file.object]);
    // An early deletion retains only the id for a day, so retrying a lost creation response
    // cannot bring the deleted delivery back.
    this.sql.exec('UPDATE reports SET data = NULL, expires = MIN(expires, ?) WHERE id = ?', Date.now() + day, r.id);
    this.#cancelMail(r.id);
    this.#forgetMail();
    this.#forgetNames();
    // Its issue says so at its next turn, or is never opened.
    const now = Date.now();
    this.sql.exec('UPDATE listed SET gone = ? WHERE report = ? AND gone IS NULL', now, r.id);
    this.sql.exec('UPDATE issues SET at = MIN(COALESCE(at, ?1), ?1) WHERE problem IN (SELECT problem FROM listed WHERE report = ?2)', now, r.id);
    this.sql.exec('UPDATE mentions SET at = ? WHERE at IS NULL AND reference IN (SELECT reference FROM listed WHERE report = ?)', now, r.id);
    // The issue it stays with is closed.
    this.sql.exec('DELETE FROM listed WHERE report = ? AND old IS NOT NULL', r.id);
  }

  #forgetNames() {
    this.sql.exec('DELETE FROM named WHERE report NOT IN (SELECT id FROM reports WHERE data IS NOT NULL)');
  }

  #issue(problem) {
    return this.sql.exec('SELECT * FROM issues WHERE problem = ?', problem).toArray()[0];
  }

  /** What people see of it. `waits`: we'll open it. `can`: a maintainer may. `limit`, `down`: why it isn't there yet. */
  #issueOf(r) {
    const listed = this.sql.exec('SELECT problem, old FROM listed WHERE reference = ?', r.reference).toArray()[0];
    if (listed?.old) return { state: 'completed', number: listed.old };
    const row = listed && this.#issue(listed.problem);
    if (!row) return issuesReady(this.env) ? { state: 'can' } : undefined;
    if (!row.number) return { state: 'waits', down: row.state === 'down' || undefined };
    return { state: row.state, number: row.number };
  }

  #issueText(facts, about) {
    return issueText(facts, { names: Object.fromEntries(names), words: reportWords, ...about });
  }

  /**
   * Adds a report to the issue of its problem, in the same step that stores it. Two at once can't both open one: only the
   * alarm talks to GitHub. `hand`: a maintainer asked for it, also for what has no known cause.
   */
  #count(r, hand = false) {
    const facts = (hand || r.open.automatic) && r.open;
    if (!facts || this.sql.exec('SELECT 1 FROM listed WHERE reference = ?', r.reference).toArray().length) return;
    const now = Date.now();
    // Without a known cause two reports have nothing in common, so each has an issue of its own.
    const problem = facts.automatic ? problemOf(facts) : 'report:' + r.id;
    const build = kilnBuildTime(facts.kiln) ?? null;
    const list = (old) => this.sql.exec('INSERT INTO listed (reference, report, problem, at, build, old) VALUES (?, ?, ?, ?, ?, ?)', r.reference, r.id, problem, now, build, old);
    // A Kiln from before the fix says nothing about the issue that came after it.
    const known = this.#issue(problem);
    if (known?.fixed && !(build > known.fixed)) return void list(known.before);
    list(null);
    this.sql.exec('INSERT OR IGNORE INTO issues (problem, facts, last, at, hand) VALUES (?, ?, ?, ?, ?)', problem, JSON.stringify(facts), now, now + (hand ? 0 : grace), hand ? 1 : 0);
    const row = this.#issue(problem);
    // Its text is written once an hour at most. One that isn't open yet keeps its turn.
    const at = row.number ? Math.max(now, (row.written ?? 0) + pace) : (row.at ?? now + grace);
    // It names the newest Kiln with this problem.
    const newer = build !== null && build > (row.newest ?? 0);
    this.sql.exec('UPDATE issues SET count = count + 1, last = ?, newest = ?, facts = ?, at = MIN(COALESCE(at, ?), ?) WHERE problem = ?', now, newer ? build : row.newest, newer ? JSON.stringify(facts) : row.facts, at, at, problem);
    return at;
  }

  /** A maintainer opens the issue of a report, or has it tried again right now. */
  async openIssue(id) {
    const r = this.#read(id);
    if (!r) return problem(410);
    if (!r.open || !issuesReady(this.env)) return problem(409);
    const state = this.#issueOf(r).state;
    if (state === 'can') this.#count(r, true);
    else if (state !== 'waits') return problem(409);
    this.sql.exec('UPDATE issues SET at = ?, hand = 1 WHERE number IS NULL AND problem = (SELECT problem FROM listed WHERE reference = ?)', Date.now(), r.reference);
    await this.#schedule(Date.now());
    return this.#shown(this.#read(id), false);
  }

  async #issueAlarm() {
    const { env } = this,
      now = Date.now();
    this.sql.exec('DELETE FROM opened WHERE at < ?', now - 2 * day);
    if (issuesReady(env)) {
      const due = this.sql.exec('SELECT problem FROM issues WHERE at <= ? ORDER BY hand DESC, at LIMIT 5', now).toArray();
      // If this is interrupted, by a deployment for one, it goes on in a minute.
      if (due.length) await this.#schedule(now + retryCleanup);
      for (const { problem: one } of due)
        await this.#tell(one).catch((error) => {
          console.warn('Public issue', /^GitHub \w+ [\w ]+$/.test(error?.message) ? error.message : error?.name);
          const row = this.#issue(one);
          if (row) this.sql.exec('UPDATE issues SET at = ?, state = ? WHERE problem = ?', nextIssueTry(Date.now(), row.number ? Infinity : row.tries), row.number ? row.state : 'down', one);
        });
    }
    if (issuesReady(env)) await this.#eraseOld(now);
    const { at } = this.sql.exec('SELECT MIN(at) AS at FROM (SELECT at FROM issues UNION ALL SELECT at FROM mentions WHERE number > 0 AND number NOT IN (SELECT number FROM issues WHERE number IS NOT NULL))').one();
    // Turned off, nothing is due: what waits goes on when it is on again.
    if (at !== null && issuesReady(env)) await this.#schedule(Math.max(at, Date.now() + 1));
  }

  /** Takes deleted reports out of issues that have no row any more: a newer one took their place, or nothing is left of them. */
  async #eraseOld(now) {
    const due = this.sql
      .exec('SELECT number, MAX(tries) AS tries FROM mentions WHERE number > 0 AND at <= ? AND number NOT IN (SELECT number FROM issues WHERE number IS NOT NULL) GROUP BY number ORDER BY MIN(at) LIMIT 5', now)
      .toArray();
    for (const { number, tries } of due) {
      this.sql.exec('UPDATE mentions SET tries = ?, at = ? WHERE number = ? AND at <= ?', tries + 1, nextIssueTry(now, tries + 1), number, now);
      try {
        await this.#erase(number, (await readIssue(this.env, number)).body);
      } catch (error) {
        console.warn('Public issue', /^GitHub \w+ [\w ]+$/.test(error?.message) ? error.message : error?.name);
      }
    }
  }

  /**
   * Takes the references of deleted reports out of an issue's text, `body`, and changes nothing else in it: a person may have
   * written the rest. If GitHub refuses that, such as for an issue that is gone, they stay. Returns the text it has then.
   */
  async #erase(number, body) {
    const gone = this.sql.exec('SELECT reference FROM mentions WHERE number = ? AND at IS NOT NULL', number).toArray().map((row) => row.reference);
    let text = gone.reduce(without, body);
    try {
      if (text !== body) await writeIssue(this.env, number, text);
    } catch (error) {
      if (!error.refused) throw error;
      console.warn('Public issue', error.message);
      for (const reference of gone) this.sql.exec('DELETE FROM mentions WHERE number = ? AND reference = ?', number, reference);
      text = body;
    }
    this.#erased(number, text);
    return text;
  }

  /** Forgets the deleted reports that aren't in an issue's text any more. */
  #erased(number, text) {
    for (const { reference } of this.sql.exec('SELECT reference FROM mentions WHERE number = ? AND at IS NOT NULL', number).toArray())
      if (without(text, reference) === text) this.sql.exec('DELETE FROM mentions WHERE number = ? AND reference = ?', number, reference);
  }

  #mention(problem, number, text) {
    for (const reference of referencesIn(text))
      this.sql.exec('INSERT OR IGNORE INTO mentions (reference, problem, number, at) VALUES (?1, ?2, ?3, (SELECT gone FROM listed WHERE reference = ?1))', reference, problem, number);
  }

  /** Opens the issue of a problem or brings it up to date. Whatever is read before a request may have changed after it. */
  async #tell(problem) {
    const { env } = this,
      row = this.#issue(problem);
    const live = () => this.sql.exec('SELECT reference FROM listed WHERE problem = ? AND gone IS NULL AND old IS NULL ORDER BY rowid', problem).toArray().map((r) => r.reference);
    const older = () => this.sql.exec('SELECT 1 FROM listed WHERE problem = ? AND gone IS NULL AND old IS NOT NULL', problem).toArray().length > 0;
    const text = () => {
      const { facts, count, last, before } = this.#issue(problem);
      return this.#issueText(JSON.parse(facts), { count, last, before: before ?? undefined, references: live() });
    };
    const forget = () => {
      this.sql.exec('DELETE FROM mentions WHERE problem = ? AND number = 0', problem);
      // Reports from before a fix are still here, and so is the fix.
      if (older()) {
        this.sql.exec('DELETE FROM listed WHERE problem = ? AND old IS NULL', problem);
        return set({ number: null, state: null, text: null, was: null, count: 0, first: null, tries: 0, at: null });
      }
      this.sql.exec('DELETE FROM listed WHERE problem = ?', problem);
      this.sql.exec('DELETE FROM issues WHERE problem = ?', problem);
    };
    const set = (values) => this.sql.exec('UPDATE issues SET ' + Object.keys(values).map((name) => name + ' = ?').join(', ') + ' WHERE problem = ?', ...Object.values(values), problem);
    let { number } = row;
    if (!number) {
      const now = Date.now();
      const references = live();
      // Deleted before it was opened: then there is none. One that was asked for may be there all the same.
      if (!references.length && !row.first) return forget();
      if (row.first) {
        set({ tries: row.tries + 1, at: nextIssueTry(now, row.tries + 1) });
        // What was in the texts that may have arrived, also of reports that are gone since.
        number = await findIssue(env, row.first, this.sql.exec('SELECT reference FROM mentions WHERE problem = ? AND number = 0', problem).toArray().map((r) => r.reference));
        if (!number && !live().length) return forget();
      }
      if (!number) {
        const since = (time) => this.sql.exec('SELECT COUNT(*) AS n, MIN(at) AS first FROM opened WHERE at > ?', now - time).one();
        const hour = since(60 * 60_000),
          all = since(day);
        // A maintainer who asks for one gets it. It counts all the same.
        if (!row.hand && all.n >= openLimits.day) return set({ at: all.first + day + 1000 });
        if (!row.hand && hour.n >= openLimits.hour) return set({ at: hour.first + 60 * 60_000 + 1000 });
        const first = text();
        // Kept before it leaves: if the answer gets lost, this says how to find it, and whether somebody edited it by then.
        this.#mention(problem, 0, first.body);
        set({ text: first.body, was: row.text, ...(!row.first && { first: now, tries: 1, at: nextIssueTry(now, 1) }) });
        number = await openIssue(env, first);
        this.sql.exec('INSERT INTO opened VALUES (?)', now);
        set({ number, state: 'open', was: null, written: Date.now(), tries: 0 });
      } else {
        // It was opened after all, and only the answer got lost.
        this.sql.exec('INSERT INTO opened VALUES (?)', row.first);
        set({ number, state: 'open' });
      }
      this.sql.exec('UPDATE OR REPLACE mentions SET number = ? WHERE problem = ? AND number = 0', number, problem);
      // Maybe one came or went meanwhile.
      const { text: wrote } = this.#issue(problem);
      return set({ at: Date.now() + (text().body === wrote ? look : pace) });
    }
    const found = await readIssue(env, number);
    const now = Date.now(),
      latest = this.#issue(problem);
    const plain = (body) => body.replace(/\r\n/g, '\n').trim();
    const there = plain(found.body);
    const mine = there === latest.text || there === latest.was;
    // Nobody writes this text again, so what is deleted is taken out of it. If it was ours, it still is.
    const erase = async () => {
      const left = plain(await this.#erase(number, found.body));
      if (mine) set({ text: left, was: null });
    };
    if (found.state !== 'open') {
      await erase();
      if (found.state === 'completed' && latest.newest > found.closed) {
        // Reported again with a Kiln from after that: the fix didn't help, or it is another problem. Only what is new counts.
        // The others stay with the issue that was theirs.
        this.sql.exec('DELETE FROM listed WHERE problem = ? AND old IS NULL AND gone IS NOT NULL', problem);
        this.sql.exec('UPDATE listed SET old = ? WHERE problem = ? AND old IS NULL AND COALESCE(build, 0) <= ?', number, problem, found.closed);
        const { count, last } = this.sql.exec('SELECT COUNT(*) AS count, MAX(at) AS last FROM listed WHERE problem = ? AND old IS NULL', problem).one();
        return set({ number: null, state: null, text: null, was: null, edited: 0, before: number, fixed: found.closed, count, last: last ?? latest.last, first: null, tries: 0, written: null, at: now });
      }
      this.sql.exec('DELETE FROM listed WHERE problem = ? AND gone IS NOT NULL', problem);
      if (!live().length && !older()) return forget();
      return set({ state: found.state, at: now + look });
    }
    const { body } = text();
    if (!mine || latest.edited) {
      set({ state: 'open', edited: 1 });
      await erase();
    } else if (body !== there) {
      if (latest.written && now < latest.written + pace) return set({ state: 'open', at: latest.written + pace });
      // If this fails, either text can be there. The next try finds out, and doesn't wait for the hour.
      set({ text: body, was: there });
      this.#mention(problem, number, body);
      await writeIssue(env, number, body);
      set({ was: null, written: now });
      this.#erased(number, body);
    } else this.#erased(number, body);
    // Maybe one came or went while it was written. Once it says that the last one is gone, only closing it matters, and that
    // we look at once in a while.
    const old = mine && !latest.edited && text().body !== body;
    set({ state: 'open', at: Date.now() + (old ? pace : live().length ? look : 7 * day) });
  }

  /** What is left of a report that an issue names, after it is gone. */
  gone(reference) {
    const row = this.sql.exec('SELECT gone, COALESCE(old, (SELECT number FROM issues WHERE problem = listed.problem)) AS number FROM listed WHERE reference = ? AND gone IS NOT NULL', reference).toArray()[0];
    return row && { gone: row.gone, issue: row.number ?? undefined };
  }

  /** The id of the report with this short name. */
  find(reference) {
    return this.sql.exec('SELECT report FROM named WHERE reference = ?', reference).toArray()[0]?.report;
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
    const text = (id) => JSON.parse(this.sql.exec('SELECT data FROM reports WHERE id = ?', id).one().data);
    // Only the times, never all the reports at once: there can be thousands.
    const times = this.sql
      .exec(
        "SELECT id, expires, data IS NULL AS gone, json_extract(data, '$.file.until') AS file, json_extract(data, '$.upload.updated') AS upload FROM reports",
      )
      .toArray();
    for (const { id, expires, gone, file, upload } of times) {
      if (expires <= now) {
        if (!gone) this.#retire(text(id));
        this.sql.exec('DELETE FROM reports WHERE id = ?', id);
        continue;
      }
      next = Math.min(next, expires);
      if (file && file <= now) {
        const r = text(id);
        this.#dropFile(r);
        this.#save(r, true);
      } else if (file) next = Math.min(next, file);
      if (!upload) continue;
      if (upload + staleUpload <= now) {
        const r = text(id);
        this.#stopUpload(r);
        r.request.id = crypto.randomUUID();
        this.#save(r, true);
      } else next = Math.min(next, upload + staleUpload);
    }
    if (Number.isFinite(next)) await this.#schedule(next);
    await this.#mailAlarm();
    await this.#issueAlarm();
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

  /** The same for a mail about what we wrote. A confirmation is about something else. */
  #cancelReply(report) {
    this.sql.exec("DELETE FROM mails WHERE report = ? AND kind IS NULL AND state = 'waiting' AND tries = 0", report);
    this.sql.exec("UPDATE mails SET state = 'cancelled', said = NULL WHERE report = ? AND kind IS NULL AND state = 'waiting'", report);
  }

  /** A mail's row goes with its report, but not before the day whose limits it counts for is over. */
  #forgetMail() {
    this.sql.exec(
      'DELETE FROM mails WHERE COALESCE(tried, 0) < ? AND report NOT IN (SELECT id FROM reports WHERE data IS NOT NULL)',
      today(Date.now()),
    );
    for (const table of ['senders', 'salts']) this.sql.exec('DELETE FROM ' + table + ' WHERE day < ?', today(Date.now()));
    this.sql.exec('DELETE FROM readers WHERE mail NOT IN (SELECT id FROM mails)');
    this.sql.exec('DELETE FROM answers WHERE at < ? AND report NOT IN (SELECT id FROM reports WHERE data IS NOT NULL)', today(Date.now()));
  }

  /** They are looking at the report, so no mail about it is needed, unless what they see is older than our last message. */
  #here(r, latest = true) {
    if (!latest) return;
    this.#cancelReply(r.id);
    if (r.mail) delete r.mail.unmailed;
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
    this.sql.exec('UPDATE mails SET link = NULL, answer = NULL WHERE report = ?', report);
  }

  /**
   * Puts a mail in line, unless this report gets none or has had its five. One that already waits for its first attempt goes
   * out at this time instead, with our newest message. `asked`: only for a new link, which changes nothing about that one.
   */
  async #plan(r, at, asked = false) {
    const { who, no, language, count } = r.mail ?? {};
    if (!who || no || count >= limits.report) return;
    const waiting = this.sql.exec("SELECT tries FROM mails WHERE report = ? AND kind IS NULL AND state = 'waiting'", r.id).toArray()[0];
    if (waiting) {
      if (asked || waiting.tries) return;
      this.sql.exec("UPDATE mails SET at = ? WHERE report = ? AND kind IS NULL AND state = 'waiting'", at, r.id);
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

  /**
   * Confirms to a new address that the report came, at once and once. `asked`: somebody wants a new link, and there is nothing
   * else to send them.
   */
  async #confirm(r, at = Date.now(), asked = false) {
    const { who, no, language } = r.mail ?? {};
    if (!who || no) return;
    const before = this.sql.exec("SELECT MAX(state = 'waiting') AS waits FROM mails WHERE report = ? AND who = ? AND kind = 'got'", r.id, who).one().waits;
    if (asked ? before === 1 : before !== null) return;
    // Somebody who keeps changing the address can't use up the mails of a day.
    const { others } = this.sql.exec("SELECT COUNT(DISTINCT who) AS others FROM mails WHERE report = ? AND who <> ? AND kind = 'got'", r.id, who).one();
    if (others >= confirmLimits.report) return;
    const id = crypto.randomUUID();
    this.sql.exec("INSERT INTO mails (id, report, who, language, at, kind) VALUES (?, ?, ?, ?, ?, 'got')", id, r.id, who, language, at);
    if (asked) r.mail.asked = id;
    r.mail.got = id;
    this.#save(r, true);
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
    const { left } = this.sql.exec('SELECT (SELECT COUNT(*) FROM mails) + (SELECT COUNT(*) FROM answers) + (SELECT COUNT(*) FROM senders) AS "left"').one();
    const next = Math.min(at ?? Infinity, until ?? Infinity, left ? tomorrow(now) : Infinity);
    if (Number.isFinite(next)) await this.#schedule(Math.max(next, Date.now() + 1));
  }

  async #send(id) {
    const { env } = this;
    const { report, kind } = this.#row(id) ?? {};
    if (!report) return;
    const got = kind === 'got';
    /** A confirmation that can't go out now never does. Then the receipt says only that we'll write. One that may have arrived keeps its links. */
    const drop = () => {
      this.sql.exec("DELETE FROM mails WHERE id = ? AND state = 'waiting' AND first IS NULL", id);
      this.sql.exec("UPDATE mails SET state = 'failed', said = NULL WHERE id = ? AND state = 'waiting'", id);
    };
    const later = (until) => this.sql.exec("UPDATE mails SET at = ? WHERE id = ? AND state = 'waiting'", until, id);
    if (!mailReady(env)) return got ? drop() : later(tomorrow(Date.now()));
    const tokens = await mailTokens(env, id, report);
    const link = await tokenHash(tokens.open),
      stop = await tokenHash(tokens.stop),
      answer = await answerHash(tokens.answer);

    // From here to the request there is no await. So what is checked is still true when it leaves, and what is written
    // is there if we never hear back.
    const now = Date.now(),
      row = this.#row(id),
      r = this.#read(report);
    if (row?.state !== 'waiting') return;
    if (r?.mail?.who !== row.who || r.mail.no || !(got || r.reply || r.request)) return this.#cancelMail(report);
    if (this.#never(row.who)) return this.#refuse(row, 'refused');
    if (row.first && now >= row.first + (got ? confirmLimits.tryFor : tryFor)) return this.#setRow(id, 'failed');
    // Each kind has its own count for an address, and all of them together one for the day.
    const { all, own } = this.sql
      .exec('SELECT COUNT(*) AS "all", COALESCE(SUM(who = ? AND kind IS ?), 0) AS own FROM mails WHERE tried >= ? AND id <> ?', row.who, row.kind, today(now), id)
      .one();
    if (got && (all >= confirmLimits.day || own >= confirmLimits.address)) return drop();
    if (all >= limits.day || own >= limits.address) return later(tomorrow(now));
    // A question that is open came after the last reply.
    const words = got ? { got: { device: r.title, reference: r.reference, idle: r.keep === 'month' } } : r.request ? { ...reportQuestions[row.language][r.request.kind], asked: true } : { text: r.reply.text };
    const first = mailWords(row.language)[got ? 'got' : r.request ? 'question' : 'title'];
    const at = '@help.glassworks.dev';
    const follows = !!r.mail.begun && r.mail.begun.id !== id;
    const said =
      row.said ??
      JSON.stringify({
        ...words,
        // Later mails are in the first one's conversation, and some mail apps go by the subject too.
        subject: follows ? 'Re: ' + r.mail.begun.subject : first,
        thread: ['<' + tokens.thread + at + '>', ...(r.mail.thread ?? [])],
        ...(replyReady(env) && { answer: 'reply+' + tokens.answer + '@' + replyDomain(env) }),
      });
    this.sql.exec(
      'UPDATE mails SET first = ?, tried = ?, tries = ?, at = ?, link = ?, stop = ?, said = ?, answer = ? WHERE id = ?',
      row.first ?? now,
      now,
      row.tries + 1,
      nextTry(now, row.tries + 1),
      link,
      stop,
      said,
      JSON.parse(said).answer ? answer : null,
      id,
    );
    if (!follows) r.mail.begun = { id, subject: first };
    if (!row.tries && !got) Object.assign(r.mail, { count: r.mail.count + 1, last: id });
    // It was just written, so our newest message is in it, also the one there seemed to be no mail left for.
    if (!row.said && !got) delete r.mail.unmailed;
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
    else if (again === 'tomorrow') got ? this.#setRow(id, 'failed') : later(tomorrow(Date.now()));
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
    const { id, frame, title, check, created, reply, request } = r;
    const expires = Math.min(r.expires, ends);
    const asked = request && { kind: request.kind, at: request.at };
    return { status: 200, data: { id, frame, title, stopped: headline(check, reportWords), created, expires, reply, asked } };
  }

  /** The mail whose address for an answer this is, and its report, if that still goes to the one it was made for. */
  #answered(hash) {
    const row = this.sql.exec('SELECT * FROM mails WHERE answer = ? AND link IS NOT NULL', hash).toArray()[0];
    const r = row && this.#read(row.report);
    return r?.mail?.who === row?.who && r ? { row, r } : undefined;
  }

  /**
   * If an address for an answer leads to a report, and `from` is who our mail went to: all that we wrote or may have asked
   * there, to tell it from what they write. `false` when it is from somebody else.
   */
  async expectsAnswer(token, from) {
    const hash = await answerHash(token),
      person = await who(this.env, from);
    const { row, r } = this.#answered(hash) ?? {};
    if (!r) return;
    if (row.who !== person) return false;
    const replies = [...(r.messages ?? []).filter((m) => m.from === 'team'), ...(r.reply ? [r.reply] : [])].map((m) => m.text);
    return [r.title, ...replies, ...Object.values(reportQuestions[row.language]).flatMap(({ text, reason }) => [text, reason])];
  }

  /**
   * Resend refuses the key that reads answers. For a day each one comes again, and is saved if somebody sets a new key.
   * From then on it is given up and counted ('over'): Resend turns a webhook off that keeps failing, and the bounces with it.
   */
  async keyRefused() {
    const now = Date.now();
    const { since, lost = 0, last = null } = this.#unread() ?? {};
    const over = since && now - since >= day;
    this.sql.exec('DELETE FROM unread');
    this.sql.exec('INSERT INTO unread VALUES (?, ?, ?)', since ?? now, lost + (over ? 1 : 0), over ? now : last);
    return over ? 'over' : 'again';
  }

  /** A mail could be read: the key is fine, and this one isn't missing any more. */
  async keyWorks(email) {
    this.sql.exec('UPDATE unread SET since = NULL');
    this.sql.exec('DELETE FROM above WHERE id = ?', await answerHash(email));
  }

  /** Resend keeps this mail from us because its quota was used up when it came. Waiting may not change that. */
  async aboveQuota(email) {
    this.sql.exec('INSERT OR IGNORE INTO above VALUES (?, ?)', await answerHash(email), Date.now());
  }

  /** A mail to an address for answers didn't pass a check: `why` is one of our own words in mail-answer.mjs and mail-in.mjs. */
  dropped(why) {
    this.sql.exec('INSERT INTO dropped VALUES (?, ?, 1) ON CONFLICT DO UPDATE SET n = n + 1', today(Date.now()), why);
  }

  /** What maintainers have to know about it. What was given up is still at Resend for 30 days. */
  #unread() {
    this.sql.exec('DELETE FROM unread WHERE since IS NULL AND (lost = 0 OR last < ?)', Date.now() - 30 * day);
    this.sql.exec('DELETE FROM above WHERE at < ?', Date.now() - 30 * day);
    const row = this.sql.exec('SELECT * FROM unread').toArray()[0];
    const { above, aboveLast } = this.sql.exec('SELECT COUNT(*) AS above, MAX(at) AS aboveLast FROM above').one();
    this.sql.exec('DELETE FROM dropped WHERE day < ?', today(Date.now() - 30 * day));
    const dropped = Object.fromEntries(this.sql.exec('SELECT why, SUM(n) AS n FROM dropped GROUP BY why').toArray().map(({ why, n }) => [why, n]));
    const more = { ...(above && { above, aboveLast }), ...(Object.keys(dropped).length && { dropped }) };
    return row || Object.keys(more).length ? { ...row, ...more } : undefined;
  }

  /**
   * Puts what the owner answered by email in the report. `from` has to be the address our mail went to. The same mail, by
   * its `key`, is taken once. 'later' when the day is full. Stopped mails stay stopped: this signs nobody up.
   */
  async takeAnswer(token, from, key, { text, cut, files, messageId }) {
    const hash = await answerHash(token),
      person = await who(this.env, from);
    const { row, r } = this.#answered(hash) ?? {};
    if (!r) return;
    if (row.who !== person) return this.dropped('sender');
    const { before, own, all } = this.sql
      .exec(
        'SELECT COALESCE(SUM(report = ? AND id = ?), 0) AS before, COALESCE(SUM(report = ?), 0) AS own, COALESCE(SUM(at >= ?), 0) AS "all" FROM answers',
        r.id,
        key,
        r.id,
        today(Date.now()),
      )
      .one();
    if (before || own >= answerLimits.report) return;
    if (all >= answerLimits.day) return 'later';
    this.sql.exec('INSERT INTO answers (id, report, at) VALUES (?, ?, ?)', key, r.id, Date.now());
    const ours = Math.max(r.reply?.at ?? 0, r.request?.at ?? 0);
    this.#active(r);
    const message = { id: crypto.randomUUID(), from: 'owner', at: Math.max(Date.now(), ours + 1), text: text || undefined, cut, files: files || undefined };
    r.messages = [...(r.messages ?? []), message];
    if (messageId) r.mail.thread = [...(r.mail.thread ?? []).filter((m) => m !== messageId), messageId].slice(-5);
    // The address is theirs for sure, so the count starts again.
    const missed = r.mail.unmailed;
    delete r.mail.unmailed;
    r.mail.count = 0;
    // They have that mail. One about a newer message still goes out.
    this.sql.exec("UPDATE mails SET state = 'sent', said = NULL WHERE id = ? AND state = 'waiting'", row.id);
    this.#save(r, false);
    // And so does the message that there was no mail left for. One that is being tried again can only repeat an older one.
    if (missed) {
      this.#cancelReply(r.id);
      await this.#plan(r, Date.now() + wait);
    }
  }

  /** A new link, only ever to the address that is saved, only after a mail went there, and an hour after the last one. */
  async again(id) {
    const r = this.#read(id);
    if (!r?.mail?.who) return;
    const { before, last } = this.sql
      .exec("SELECT MAX(state = 'sent' AND who = ?) AS before, MAX(tried) AS last FROM mails WHERE report = ?", r.mail.who, id)
      .one();
    if (!before) return;
    const at = Math.max(Date.now(), last + linkPause);
    await (r.reply || r.request ? this.#plan(r, at, true) : this.#confirm(r, at, true));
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
    const summaries = [];
    // One after the other: all the texts together could be too much.
    for (const row of this.sql.exec('SELECT data FROM reports WHERE expires > ? AND data IS NOT NULL', Date.now())) {
      const { id, title, frame, reference, open: isPublic, unlisted, check, note, body, opened, request, created, expires, reply, items, messages = [] } = JSON.parse(row.data);
      // Whatever the owner sent after our last message, in Kiln or by email.
      const ours = (request ?? reply)?.at ?? 0;
      const news = [...items, ...messages.filter((m) => m.from === 'owner')].some((m) => m.at > ours);
      const status = news ? 'updated' : request ? 'waiting' : reply ? 'replied' : opened ? 'opened' : 'new';
      // What somebody tells us in their own words says more than where they were.
      const subject = told.includes(check) && note ? note.trim().split('\n')[0].slice(0, 120) : body.split('\n')[0];
      summaries.push({ id, reference, title, frame, subject, works: check === 'works' || undefined, unlisted, issue: isPublic && this.#issueOf({ reference }), created, expires, status });
    }
    // The newest first. Their ends say nothing about that now.
    summaries.sort((a, b) => b.created - a.created);
    return { status: 200, data: summaries, unread: this.#unread() };
  }

  /** A sender as today's hash. */
  async #sender(address) {
    const now = today(Date.now());
    this.sql.exec('INSERT OR IGNORE INTO salts VALUES (?, ?)', now, crypto.randomUUID() + crypto.randomUUID());
    return answerHash(this.sql.exec('SELECT salt FROM salts WHERE day = ?', now).one().salt + address);
  }

  async submit(id, reference, data, keep, language, confirm, address, agreed) {
    const { report, error } = prepare(data);
    if (error) return error;
    // Ids for a public issue, only if the person saw what would be in it.
    const open = (agreed && issuesReady(this.env) && publicFacts(data)) || undefined;
    // No Kiln is from the future. A made-up one would count as newer than every fix.
    if (open && kilnBuildTime(open.kiln) > Date.now()) delete open.kiln;
    const wide = address && around(address);
    const senders = [];
    if (address) senders.push({ who: await this.#sender(address), most: perSender });
    if (wide) senders.push({ who: await this.#sender(wide), most: perSite });
    const mail = await this.#wanted(report.contact, language);
    const prior = this.sql.exec('SELECT id FROM reports WHERE id = ?', id).toArray();
    if (prior.length) {
      const r = this.#read(id);
      if (!r) return problem(410);
      if (Object.entries(report).some(([name, value]) => r[name] !== value)) return problem(409);
      return this.#shown(r, true);
    }
    // Of a deleted one only the id is left, for a day. That takes nobody's place.
    if (this.sql.exec('SELECT COUNT(*) AS n FROM reports WHERE data IS NOT NULL').one().n >= maxReports) return problem(429);
    for (const sender of senders) sender.had = this.sql.exec('SELECT n FROM senders WHERE who = ? AND day = ?', sender.who, today(Date.now())).toArray()[0]?.n ?? 0;
    if (senders.some(({ had, most }) => had >= most)) return problem(429);
    // Two in 190 million have the same. Kiln makes a new key then.
    if (this.find(reference)) return problem(409, { field: 'reference' });
    const now = Date.now();
    const expires = now + ({ week, month: idleMs }[keep] ?? lifetime);
    const r = { id, reference, ...report, open, mail: mail && { ...mail, count: 0 }, keep, created: now, expires, items: [] };
    this.#save(r, true);
    this.sql.exec('INSERT INTO named VALUES (?, ?)', reference, id);
    for (const { who: sender, had } of senders) this.sql.exec('INSERT OR REPLACE INTO senders VALUES (?, ?, ?)', sender, today(now), had + 1);
    const due = open && this.#count(r);
    // What is kept of a sender goes as soon as the day is over, whatever else there is to do by then.
    await this.#schedule(Math.min(expires, due || Infinity, senders.length ? tomorrow(now) : Infinity));
    // It is stored. Looking up the domain takes two seconds at most, and only the answer waits for that.
    if (mail?.who && !mail.no && (await noMail(mailAddress(report.contact)))) this.#refuse({ report: id, who: mail.who }, 'refused');
    const latest = this.#read(id);
    if (latest && confirm) await this.#confirm(latest);
    return latest ? { ...this.#shown(latest, true), status: 201 } : problem(410);
  }

  view(id, owner) {
    const r = this.#read(id);
    if (!r) return problem(410);
    if (owner ? !this.#active(r, gain) : r.opened) return this.#shown(r, owner);
    if (!owner) r.opened = Date.now();
    return this.#save(r, owner);
  }

  async maintain(id, action) {
    const r = this.#read(id);
    if (!r) return problem(410);
    if (!canWrite(r)) return problem(409);
    if (action.op === 'ask' && knownKeys(action, ['op', 'kind', 'reference'])) {
      if (r.request || !optionsFor(r).includes(action.kind)) return problem(409);
      if (action.kind === 'compare' ? !digest(action.reference) : action.reference !== undefined) return problem(400);
      r.request = { id: crypto.randomUUID(), kind: action.kind, at: Date.now(), reference: action.reference };
    } else if (action.op === 'reply' && knownKeys(action, ['op', 'text']) && clean(action.text, longestText)) {
      if (r.upload) return problem(409);
      // After an answer by email, our reply before it stays as part of the conversation.
      if (r.reply) r.messages = [...r.messages, { id: crypto.randomUUID(), from: 'team', ...r.reply }].sort((a, b) => a.at - b.at);
      r.reply = { text: action.text, at: Date.now() };
      delete r.request;
    } else return problem(400);
    r.opened ||= Date.now();
    this.#stay(r, readable);
    this.#active(r);
    // A mail that waits is about this message now, whoever asked for it. Without one left, the inbox has to say so.
    const before = this.#row(r.mail?.last);
    if (r.mail) {
      const { who, no, count } = r.mail;
      delete r.mail.asked;
      const inLine = before?.state === 'waiting' && !before.said;
      r.mail.unmailed = (!!who && !no && count >= limits.report && !inLine) || undefined;
    }
    const result = this.#save(r, false);
    // Each message gets its own mail, or goes out with the one that is still in line.
    const { count } = r.mail ?? {};
    // One that is being tried again can only repeat what we wrote before, so this message gets its own, if there is one left.
    if (before?.state === 'waiting' && before.said && count < limits.report) this.#cancelReply(r.id);
    await this.#plan(r, Date.now() + wait);
    return result;
  }

  async #remove(r) {
    this.#retire(r);
    await this.#schedule(Date.now() + (r.open ? 1 : day));
    await this.#cleanup();
    return problem(204);
  }

  /** A maintainer deletes a report, such as one of many that somebody sent to fill the inbox. */
  async remove(id) {
    const r = this.#read(id);
    return r ? this.#remove(r) : problem(410);
  }

  async owner(id, action) {
    const r = this.#read(id);
    if (!r) return problem(410);
    if (action.op === 'delete' && knownKeys(action, ['op'])) {
      return this.#remove(r);
    }
    // Kept only by what is saved below: a refused action is none. Having seen it is reading, which counts once an hour.
    this.#active(r, action.op === 'seen' ? gain : 0);
    if (action.op === 'seen' && knownKeys(action, ['op', 'at'])) {
      // `at` is the message on their screen. If it isn't the last one, or the page doesn't say, the mail still goes out.
      this.#here(r, Number.isSafeInteger(action.at) && action.at >= (r.request ?? r.reply)?.at);
      return this.#save(r, true);
    }
    if (action.op === 'contact' && knownKeys(action, ['op', 'contact', 'mail', 'confirm'])) {
      if (action.contact !== undefined && !clean(action.contact, 120, false)) return problem(400, { field: 'contact' });
      const contact = action.contact === undefined ? undefined : normalizeContact(action.contact);
      // Whatever is decided about the contact while this one is looked up is newer, so that stays.
      const turn = (r.turn = (r.turn ?? 0) + 1);
      this.#save(r, true);
      const mail = await this.#wanted(contact, action.mail);
      if (mail?.who && !mail.no && (await noMail(mailAddress(contact)))) mail.no = 'refused';
      const latest = this.#read(id);
      if (!latest) return problem(410);
      if (latest.turn !== turn) return problem(409);
      this.#setContact(latest, contact, mail);
      if (action.confirm) await this.#confirm(latest);
      return this.#shown(latest, true);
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
        return this.#save(r, true);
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
    this.#active(r);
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
