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
  }

  // Every read and update checks expiry, even if an alarm was delayed. Mutations contain no
  // await between reading the active row and replacing it, including on the last upload chunk.
  #read(id) {
    const row = this.sql.exec('SELECT data FROM reports WHERE id = ? AND expires > ?', id, Date.now()).toArray()[0];
    return row?.data ? JSON.parse(row.data) : null;
  }

  #save(r, owner) {
    this.sql.exec('INSERT OR REPLACE INTO reports VALUES (?, ?, ?)', r.id, r.expires, JSON.stringify(r));
    return snapshot(r, owner);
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
    await this.#cleanup();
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

  async submit(id, data, keep) {
    const { report, error } = prepare(data);
    if (error) return error;
    const prior = this.sql.exec('SELECT id FROM reports WHERE id = ?', id).toArray();
    if (prior.length) {
      const r = this.#read(id);
      if (!r) return problem(410);
      if (Object.entries(report).some(([name, value]) => r[name] !== value)) return problem(409);
      return snapshot(r, true);
    }
    if (this.sql.exec('SELECT COUNT(*) AS n FROM reports').one().n >= maxReports) return problem(429);
    const now = Date.now();
    const expires = now + (keep === 'week' ? week : lifetime);
    const receipt = this.#save({ id, ...report, keep, created: now, expires, items: [] }, true);
    await this.#schedule(expires);
    return { ...receipt, status: 201 };
  }

  view(id, owner) {
    const r = this.#read(id);
    if (!r) return problem(410);
    if (owner || r.opened) return snapshot(r, owner);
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
    return this.#save(r, false);
  }

  async owner(id, action) {
    const r = this.#read(id);
    if (!r) return problem(410);
    if (action.op === 'delete' && knownKeys(action, ['op'])) {
      this.#retire(r);
      await this.#cleanup();
      return problem(204);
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
        return snapshot(r, true);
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
