import { gatherService } from './gatherService';
// An install report has its own credential. It is never a Gather room or a public issue.
// Only the receipt id goes in a bookmark. The credential and original backup reference stay in this browser.
import { FRAMES, INSTALLERS } from '@glassworks/frames/catalog';
import { idleMs } from '../../../../../gather/worker/src/idle.mjs';
import { toHex } from '@glassworks/kiln-core';
import { redact } from '../../../../../tools/remote-bench/policy.mjs';
import { reviewedLog } from '../../../../../tools/remote-bench/log-excerpt.mjs';
import {
  atTime,
  cleanReportText,
  describeReport,
  placesOf,
  digest,
  evidenceFor,
  hasAllowedReportMark,
  isVersion,
  lifetime,
  longest,
  longestNote,
  mailAddress,
  noFrame,
  noStop,
  normalizeContact,
  pieceSize,
  renews,
  reportId,
  shortTexts,
  validReport,
  week,
  type About,
  type DeviceFacts,
  type Receipt,
  type Offers,
  type ReportFacts,
  type SharedReply,
} from '../../../../../gather/worker/public/kiln-report.mjs';
import { issueText, publicFacts } from '../../../../../gather/worker/public/public-issue.mjs';
import { IS_BETA_BUILD } from '../basePath';
import en from '../i18n/catalogs/kiln/en.json';
import { kilnText as t } from '../i18n/kiln';
import type { StartupScreen } from '../wizard/diagnosis';
import { sha256, type BootEvidence, type BootRef } from './bootEvidence';

export { atTime, hasAllowedReportMark, mailAddress, normalizeContact, renews };
export type { About, DeviceFacts, SharedReply, Receipt, ReportFacts, FollowUp, RequestKind } from '../../../../../gather/worker/public/kiln-report.mjs';

export function reportFieldProblems(note = '', contact = ''): { note?: boolean; contact?: boolean } {
  const cleanNote = note.trim() ? redact(note.trim()).slice(0, longestNote) : '';
  const cleanContact = contact.trim() ? redact(contact.trim()).slice(0, 120) : '';
  return {
    ...(cleanNote && !cleanReportText(cleanNote, longestNote, true, redact) ? { note: true } : {}),
    ...(cleanContact && !cleanReportText(cleanContact, 120, false, redact) ? { contact: true } : {}),
  };
}

/** Between the person's words and what Kiln found. Always English, like everything in a report but their own words. */
const between = `\n\n${en['report.found']}:\n`;
/** Room that what Kiln found always leaves for the person's own words. */
const leastRoom = 300;
/** What Kiln found, as the report has it: without what looks private, and where it ends early it says so. */
export function foundText(found = ''): string {
  const text = redact(found.trim()), most = longestNote - between.length - leastRoom;
  return text.length > most ? `${text.slice(0, most - 6)} (cut)` : text;
}
/** How many characters the person's own words can have next to what Kiln found, which is never cut for them. */
export const roomFor = (found?: string) => longestNote - (found ? foundText(found).length + between.length : 0);
/** How many of those are left. What the privacy pass puts into their words can be longer than what it took out. */
export const roomLeft = (note: string, found?: string) => roomFor(found) - redact(note.trim()).length;
/** Their words as the report has them. Where they end early a line says so, and nothing of the privacy pass is cut in two. */
function ownText(note: string, found?: string): string {
  const text = redact(note.trim()), room = roomFor(found);
  if (text.length <= room) return text;
  for (let most = room - '\n(cut)'.length; most > 0; most -= 16) {
    const shorter = redact(text.slice(0, most).replace(/[\ud800-\udbff]$|\[[\w-]{0,20}$/, '').trimEnd());
    if (shorter.length + '\n(cut)'.length <= room) return `${shorter}\n(cut)`;
  }
  return '(cut)';
}

type ShortText = keyof typeof shortTexts;
/** A short text as a report can have it: on one line, and without what looks private or doesn't belong there. */
export function shortText(name: ShortText, value = ''): string | undefined {
  const [length, never] = shortTexts[name];
  const clean = (text: string) => redact(text).replace(never, ' ').replace(/\s+/g, ' ').trim().slice(0, length).trim();
  // Again, because what was taken out can join two pieces into something private.
  const text = clean(clean(value));
  return text && cleanReportText(text, length, false, redact) ? text : undefined;
}
/** Only what there is: an empty field isn't sent. */
function deviceFacts({ id, app, clarity, flow, stage, os, ...typed }: DeviceFacts): DeviceFacts | undefined {
  const texts = Object.fromEntries((['model', 'android', 'abi', 'rom'] as const).map((name) => [name, shortText(name, typed[name])]));
  const version = isVersion(app) ? app : undefined;
  if (os !== 'custom') delete texts.rom;
  const known = Object.entries({ id, ...texts, app: version, clarity: clarity || undefined, flow, stage, os }).filter(([, value]) => value !== undefined);
  return known.length ? Object.fromEntries(known) : undefined;
}

/** What the device is called: the one we have tested, if it is one, or else what Kiln installs it as. */
export const frameName = (frame: string, id?: string) => FRAMES.find((f) => f.id === (id ?? frame))?.name ?? t('diagnosis.product');

/** What a public issue about this report would say, word for word, or undefined when there can't be one. */
export function publicPreview(facts: ReportFacts, reference: string) {
  const open = publicFacts(facts);
  return open && { automatic: open.automatic, ...issueText(open, { names: Object.fromEntries(FRAMES.map((f) => [f.id, f.name])), words: en, last: Date.now(), references: [reference] }) };
}

const isPlace = placesOf(en, FRAMES.map((f) => ({ name: f.name, short: (INSTALLERS[f.id]?.device ?? INSTALLERS[f.id]?.words)?.short })));

/** What a report can say besides the failure. `found`: what Kiln found by itself, apart from the person's own words. */
export interface More { found?: string; where?: string; browser?: string; summary?: ReportFacts['summary']; device?: DeviceFacts }

export function previewFacts(
  frame: string,
  d: About,
  screen: StartupScreen | undefined,
  source: BootEvidence | undefined,
  note = '',
  contact = '',
  excerpt = '',
  stop?: ReportFacts['stop'],
  more: More = {},
) {
  if (!Object.hasOwn(INSTALLERS, frame) && frame !== noFrame) return;
  const assets = Object.values(INSTALLERS[frame]?.flows ?? {}).flatMap((f) =>
    f.steps.flatMap((s) => s.downloads ?? []),
  );
  const copy = evidenceFor(d.check, d.during, d.loader, source?.kind ?? 'none');
  const facts: ReportFacts = { frame, check: d.check, copy };
  if (d.loader) facts.loader = d.loader;
  if (d.during) facts.during = d.during;
  if (d.header) facts.header = { version: d.header.version, pageSize: d.header.pageSize, region: d.header.region };
  if (d.status && Number.isInteger(d.status) && d.status >= 400 && d.status <= 599) facts.status = d.status;
  if (d.asset && (d.asset === 'manifest.json' || assets.includes(d.asset))) facts.asset = d.asset;
  if (screen && d.check === 'startup') facts.screen = screen;
  if (stop) facts.stop = stop;
  // Kiln can recognize a device of our list on another one's page. Then only its model is said: the id belongs to another install.
  const tested = FRAMES.filter((f) => f.kind === 'tested' && f.base === frame).map((f) => f.id);
  const id = tested.find((one) => one === more.device?.id);
  const where = shortText('where', more.where), browser = shortText('browser', more.browser), device = more.device && deviceFacts({ ...more.device, id });
  if (where && isPlace(where)) facts.where = where;
  if (browser) facts.browser = browser;
  if (more.summary) facts.summary = more.summary;
  if (device) facts.device = device;
  const found = foundText(more.found), own = ownText(note, more.found);
  if (found || own) {
    // one field of Gather's has both, theirs first
    const cleanNote = [own, found].filter(Boolean).join(between);
    if (!cleanReportText(cleanNote, longestNote, true, redact)) return;
    facts.note = cleanNote;
  }
  if (contact.trim()) {
    const cleanContact = redact(contact.trim()).slice(0, 120);
    if (!cleanReportText(cleanContact, 120, false, redact)) return;
    facts.contact = normalizeContact(cleanContact);
  }
  if (excerpt) {
    facts.excerpt = { reviewed: true, text: excerpt };
    if (!reviewedLog(facts.excerpt)) return;
  }
  if (!validReport(facts, { ...(frame !== noFrame && { [frame]: assets }) }, tested)) return;
  const report = describeReport({ ...facts, copy: 'none' }, en, frameName(frame, device?.id));
  if (copy !== 'none') report.body += '\n' + t(`diagnosis.copy.${copy}`);
  return { facts, found, own, ...report };
}

/** Gather takes the link in a mail for this long, also when the report stays for longer. */
const linkLife = week;
/**
 * How long this browser remembers a report whose end moves with what happens to it. We or an answer by email can have moved
 * it since this browser last saw it, again and again, so that is far longer than one month. A report that is gone is
 * forgotten when somebody opens it, or the list after the end this browser knows.
 */
const memory = 6 * idleMs;

export interface Ticket {
  key: string;
  id: string;
  frame: string;
  expires: number;
  /** It was sent, and no answer came yet: it may be there or not. */
  unsure?: true;
  /** When this browser forgets the report: a reply can move the end of one that lives longer than a day. */
  last?: number;
  original?: BootRef;
}

const prefix = 'kiln:private-report:';
/** For one from before a device was chosen. A page from before there were such takes it for damaged, and would delete it. */
const otherPrefix = 'kiln:report-without-frame:';
/** This browser's keys to replies it opened with a mail's link, and what is added while no answer came. */
const opened = 'kiln:shared-reply:', unsure = ':pending';
const nameOf = ({ id, frame }: Pick<Ticket, 'id' | 'frame'>) => (frame === noFrame ? otherPrefix : prefix) + id;
export async function newTicket(facts: ReportFacts, source?: BootEvidence): Promise<Ticket> {
  const key = toHex(crypto.getRandomValues(new Uint8Array(32)).buffer);
  const id = (await sha256(new TextEncoder().encode(key))).slice(0, 32);
  return {
    id,
    key,
    frame: facts.frame,
    expires: Date.now() + idleMs,
    ...(facts.copy === 'verified' && source?.ref ? { original: source.ref } : {}),
  };
}
/** The ticket with the end its receipt has now. */
export const follow = (ticket: Ticket, r: Pick<Receipt, 'created' | 'expires'>): Ticket => ({
  ...ticket,
  unsure: undefined,
  expires: r.expires,
  ...(renews(r) ? { last: r.expires + memory } : extendable(r) ? { last: r.created + longest } : {}),
});
/** Whether a reply can move this report's end. One that lives a day keeps it. */
export const extendable = (r: Pick<Receipt, 'created' | 'expires'>) => r.expires - r.created > lifetime;
/** Until when the report can still be there. One without an answer may have arrived, and a reply moved its end since. */
export const lastDay = (ticket: Ticket) => ticket.last ?? ticket.expires + (ticket.unsure ? memory : 0);
/** The reports this browser kept while this page is open, and those somebody forgot on this page. Only ids, never a key. */
export const kept = new Set<string>(), dropped = new Set<string>();
function isStored(id: string) {
  try {
    return [prefix, otherPrefix].some((start) => localStorage.getItem(start + id) !== null);
  } catch {
    return true; // blocked: then nothing was kept that could be forgotten
  }
}
/** Somebody chose to forget it on this page. */
export const wasDropped = (id: string) => dropped.has(id);
/** It was kept in this browser and isn't any more, here or in another tab: nothing may open it again. */
export const wasForgotten = (id: string) => dropped.has(id) || (kept.has(id) && !isStored(id));
/** What is new about a report this browser has. One that was forgotten meanwhile stays forgotten. */
export function update(ticket: Ticket) {
  if (!dropped.has(ticket.id) && isStored(ticket.id)) remember(ticket);
}
export function remember(ticket: Ticket) {
  try {
    localStorage.setItem(nameOf(ticket), JSON.stringify(ticket));
    kept.add(ticket.id);
    window.dispatchEvent(new Event('kiln-receipt'));
    return true;
  } catch {
    return false;
  }
}
/** Somebody wants it gone from this browser, from this page's memory too. */
export function drop(id: string) {
  dropped.add(id);
  forget(id);
}
/** This try was refused, so there is no report. The form goes on with what was written. */
export function release(id: string) {
  forget(id);
  kept.delete(id);
}
export function forget(id: string) {
  dropTabKey(id);
  try {
    for (const start of [prefix, otherPrefix, opened]) localStorage.removeItem(start + id);
    localStorage.removeItem(opened + id + unsure);
    window.dispatchEvent(new Event('kiln-receipt'));
  } catch {
    /* browser storage blocked */
  }
}
/** Clears all saved shared-reply keys from this browser and tab ("Forget all"). */
export function forgetShared() {
  dropTabKey();
  try {
    for (let i = localStorage.length - 1; i >= 0; i--) {
      const name = localStorage.key(i);
      if (name?.startsWith(opened)) localStorage.removeItem(name);
    }
  } catch {
    /* browser storage blocked */
  }
}
export function tickets(): Ticket[] {
  const out: Ticket[] = [];
  try {
    for (let i = localStorage.length - 1; i >= 0; i--) {
      const storageKey = localStorage.key(i);
      if (!storageKey?.startsWith(prefix) && !storageKey?.startsWith(otherPrefix)) continue;
      try {
        const t = JSON.parse(localStorage.getItem(storageKey) ?? 'null') as Ticket | null;
        if (
          !t || !reportId(t.id) ||
          storageKey !== nameOf(t) ||
          !digest(t.key) ||
          !(Object.hasOwn(INSTALLERS, t.frame) || t.frame === noFrame) ||
          !Number.isSafeInteger(t.expires) ||
          (t.last !== undefined && !Number.isSafeInteger(t.last)) ||
          lastDay(t) <= Date.now()
        ) {
          localStorage.removeItem(storageKey);
        } else {
          kept.add(t.id);
          out.push(t);
        }
      } catch {
        /* a damaged entry never grants file access */
      }
    }
  } catch {
    /* stay on this tab */
  }
  return out.sort((a, b) => b.expires - a.expires);
}

export class HandoffError extends Error {
  constructor(
    readonly status: number,
    readonly field?: string,
  ) {
    super(t('handoff.error'));
  }
}

type Chunk = { id: string; offset: number; bytes: Uint8Array };
async function ask(path: string, key: string | undefined, signal: AbortSignal, data?: object, chunk?: Chunk) {
  const service = gatherService();
  if (!service || (key !== undefined && !digest(key))) throw new HandoffError(403);
  const headers = new Headers(key ? { authorization: 'bearer ' + key } : {});
  if (chunk) {
    headers.set('Content-Type', 'application/octet-stream');
    headers.set('X-Upload', chunk.id);
    headers.set('X-Offset', String(chunk.offset));
  } else if (data) headers.set('Content-Type', 'application/json');
  // nosemgrep: rules_lgpl_javascript_ssrf_rule-node-ssrf -- fixed deployment origins and routes only
  const response = await fetch(service + '/kiln-reports/' + path, {
    method: chunk ? 'PUT' : data ? 'POST' : 'GET',
    headers,
    credentials: 'omit',
    cache: 'no-store',
    redirect: 'error',
    referrerPolicy: 'no-referrer',
    signal: AbortSignal.any([signal, AbortSignal.timeout(chunk ? 120_000 : 15_000)]),
    body: chunk ? new Blob([chunk.bytes as Uint8Array<ArrayBuffer>]) : data ? JSON.stringify(data) : undefined,
  });
  if (!response.ok) {
    const body = (await response.json().catch(() => undefined)) as { field?: unknown } | undefined;
    throw new HandoffError(response.status, typeof body?.field === 'string' ? body.field : undefined);
  }
  return response;
}

async function request(ticket: Ticket, signal: AbortSignal, data?: object, chunk?: Chunk) {
  const response = await ask(chunk ? 'mine/boot' : 'mine', ticket.key, signal, data, chunk);
  if (response.status === 204) return;
  const r = (await response.json()) as Receipt;
  const known = (kind: unknown) => typeof kind === 'string' && ['blocks', 'logo', 'compare', 'checksum', 'boot'].includes(kind);
  if (
    r.id !== ticket.id ||
    r.frame !== ticket.frame ||
    (r.messages !== undefined && !Array.isArray(r.messages)) ||
    !Array.isArray(r.items) || r.items.some(item => !known(item.kind)) ||
    (r.request && (!known(r.request.kind) || !/^[a-f0-9-]{36}$/.test(r.request.id))) ||
    !Number.isSafeInteger(r.expires) ||
    r.expires - r.created < lifetime
  )
    throw new HandoffError(502);
  return r;
}

/** Forgets the reports in this list that are gone. An end that has passed here may have moved since, so Gather is asked. */
export async function tidy(all: readonly Ticket[], signal: AbortSignal) {
  for (const ticket of all.filter((t) => t.unsure || t.expires <= Date.now())) {
    try {
      update(follow(ticket, await readReceipt(ticket, signal)));
    } catch (e) {
      if (e instanceof HandoffError && e.status === 410) forget(ticket.id);
    }
  }
}

export async function readReceipt(ticket: Ticket, signal: AbortSignal, action?: object) {
  const result = await request(ticket, signal, action);
  if (!result) throw new HandoffError(502);
  return result;
}

export type Promised = Pick<Offers, 'month' | 'every' | 'issues' | 'mail'>;
export const nothing: Promised = { month: false, mail: false };
/**
 * What this Gather does, asked before anything is promised. No answer, or a Gather from before the question: a report
 * lives a day and there is no email. Nothing about the person or the report is in the question.
 */
export async function readOffers(signal: AbortSignal): Promise<Promised> {
  try {
    const { month, every, mail, confirms, issues } = (await (await ask('offers', undefined, signal)).json()) as Partial<Offers>;
    // The words about emails say that there is one when the report came, too.
    const mails = month === true && mail === true && confirms === true;
    return { month: month === true, ...(every === true ? { every } : {}), ...(issues === true && every === true && !IS_BETA_BUILD ? { issues } : {}), mail: mails };
  } catch {
    return nothing;
  }
}

/** An earlier try arrived after all, and what the person wrote has changed since. Gather keeps the first one as it is. */
export class EarlierVersion extends Error {
  constructor(readonly receipt: Receipt) {
    super();
  }
}
const textOf = (facts: ReportFacts) => describeReport(facts, en, frameName(facts.frame, facts.device?.id)).body.split('\n').sort().join('\n');
const isSame = (r: Receipt, facts: ReportFacts) =>
  r.note === facts.note && r.contact === facts.contact && r.excerpt === facts.excerpt?.text && r.body.split('\n').sort().join('\n') === textOf(facts);

/** The longest note that a Gather from before this form takes. */
const olderNote = 600;
/**
 * The same for a Gather from before this form, when Kiln was deployed first: as the report of a stop, with what it can't
 * hold in front of the note. Undefined when that isn't all of it: then GitHub and the copy are the way.
 */
function forOlder({ where, browser, summary, device, ...facts }: ReportFacts): ReportFacts | undefined {
  const told = facts.check === 'problem' || facts.check === 'works';
  const plain = { ...facts, copy: 'none' as const, stop: undefined };
  const all = textOf({ ...plain, where, browser, summary, device });
  // What it says of a failure by itself isn't said twice.
  const own = textOf(plain).split('\n');
  const more = told ? noStop + all : all.split('\n').filter((line) => !own.includes(line)).join('\n');
  const note = [more, facts.note].filter(Boolean).join('\n\n');
  if (facts.frame === noFrame || note.length > olderNote) return;
  return { ...facts, ...(told ? { check: 'installStopped' as const } : {}), ...(note ? { note } : {}) };
}

/**
 * `offers`: what the person was told. With an address and email, they read that mail in `language`. `isPublic`: they saw what
 * a public issue about it would say. Without that there never is one.
 */
export async function submit(ticket: Ticket, signal: AbortSignal, facts: ReportFacts, offers = nothing, language?: string, isPublic = false): Promise<Receipt> {
  const mail = offers.mail && mailAddress(facts.contact) && language;
  try {
    return await readReceipt(ticket, signal, { op: 'create', facts, ...(offers.month ? { keep: 'month' } : {}), ...(mail ? { mail, confirm: true } : {}), ...(isPublic ? { public: true } : {}) });
  } catch (error) {
    if (signal.aborted) throw error;
    const status = error instanceof HandoffError ? error.status : 0;
    const field = error instanceof HandoffError && error.field;
    const older = status === 400 && !field && !offers.every && (facts.where || facts.browser || facts.summary || facts.device) && forOlder(facts);
    if (older) return submit(ticket, signal, older, offers, language);
    // The receipt could have been committed before the connection dropped. Never open a second report on retry.
    if (field || (status >= 400 && status < 500 && status !== 409)) throw error;
    const there = await readReceipt(ticket, signal).catch(() => undefined);
    if (!there) throw error;
    if (!isSame(there, facts)) throw new EarlierVersion(there);
    return there;
  }
}

export async function deleteReceipt(ticket: Ticket, signal: AbortSignal) {
  await request(ticket, signal, { op: 'delete' });
  forget(ticket.id);
  return null;
}

// Re-read from the same verified original after explicit consent, even for a resumed upload.
// Neither the preview nor the request from the team can send the file by itself.
export async function sendOriginal(
  ticket: Ticket,
  source: BootEvidence,
  requestId: string,
  expected: string,
  signal: AbortSignal,
  progress: (fraction: number) => void,
) {
  if (source.kind !== 'verified' || !digest(expected)) throw new HandoffError(422);
  const data = await source.read();
  if (!data || (await sha256(data)) !== expected) throw new HandoffError(422);
  signal.throwIfAborted();
  let r = await readReceipt(ticket, signal, {
    op: 'begin',
    request: requestId,
    sha: expected,
    size: data.length,
    consent: 'share-original',
  });
  while (r.upload && r.request?.id === requestId) {
    const { id, offset, size } = r.upload;
    if (size !== data.length || !Number.isSafeInteger(offset) || offset < 0 || offset >= size || offset % pieceSize)
      throw new HandoffError(409);
    progress(offset / size);
    const next = await request(ticket, signal, undefined, {
      id,
      offset,
      bytes: data.subarray(offset, offset + pieceSize),
    });
    if (!next || (next.upload && (next.upload.offset <= offset || next.upload.id !== id))) throw new HandoffError(409);
    r = next;
  }
  if (
    !r.items.some(
      (item) => item.id === requestId && item.kind === 'boot' && !item.declined && item.size === data.length,
    )
  )
    throw new HandoffError(409);
  return r;
}

/**
 * The link in a mail, or this tab's reloaded reply: the report it is about, the link's secret when opened from
 * mail, and this browser's own key once it was used here.
 */
export interface MailLink {
  id: string;
  token?: string;
  key?: string;
  /** The key the link was used with when no answer came. Only using the link again tells whether it works. */
  pending?: string;
}
/** Which mail a key came with. Too short a piece of the link to open anything. */
const mark = (token: string) => token.slice(-8);
const isValidId = (id: string) => /^[a-f0-9]{32}$/.test(id);
/**
 * This tab's reader key for surviving a reload. Other tabs don't see it. A browser can bring a closed tab back with it, and somebody
 * else may be at the computer by then: it's for an hour after the reply was last read.
 */
const tabOpened = 'kiln:shared-reply:tab';
const tabLife = 3_600_000;
/** How long this browser may keep a reader key: no longer than the link itself is good. */
const linkUntil = (r: Pick<SharedReply, 'expires'>) => {
  const end = Number(r.expires);
  return end > 0 ? Math.min(end, Date.now() + linkLife) : Date.now() + linkLife;
};

interface StoredShared {
  mark?: unknown;
  key?: unknown;
  until?: unknown;
}
function readSaved(name: string): StoredShared | null {
  try {
    return JSON.parse(localStorage.getItem(name) ?? 'null') as StoredShared | null;
  } catch {
    return null;
  }
}
/** This browser's keys to replies that can still be there, gated by the mail's link. All expired or damaged ones go. */
function sharedKeys(id: string, token: string): Pick<MailLink, 'key' | 'pending'> {
  const found: Pick<MailLink, 'key' | 'pending'> = {};
  try {
    for (let i = localStorage.length - 1; i >= 0; i--) {
      const name = localStorage.key(i);
      if (!name?.startsWith(opened)) continue;
      const saved = readSaved(name);
      if (!saved || !digest(saved.key) || !(Number(saved.until) > Date.now())) localStorage.removeItem(name);
      // A newer mail has a new link, and this browser keeps the key of the one it opened last.
      else if (!token || saved.mark !== mark(token)) continue;
      else if (name === opened + id) found.key = saved.key;
      else if (name === opened + id + unsure) found.pending = saved.key;
    }
  } catch {
    /* browser storage blocked */
  }
  return found;
}
function readTabKey(): { id: string; key: string; until: number } | undefined {
  try {
    const saved = JSON.parse(sessionStorage.getItem(tabOpened) ?? 'null') as { id?: unknown; key?: unknown; until?: unknown } | null;
    const until = Number(saved?.until);
    if (!saved || typeof saved.id !== 'string' || !isValidId(saved.id) || !digest(saved.key) || !(until > Date.now())) {
      sessionStorage.removeItem(tabOpened);
      return;
    }
    return { id: saved.id, key: saved.key, until };
  } catch {
    return;
  }
}
function keepTabKey(id: string, key: string, until: number) {
  try {
    sessionStorage.setItem(tabOpened, JSON.stringify({ id, key, until: Math.min(until, Date.now() + tabLife) }));
  } catch {
    /* it stays on this page */
  }
}
export function dropTabKey(id?: string) {
  try {
    if (!id || readTabKey()?.id === id) sessionStorage.removeItem(tabOpened);
  } catch {
    /* browser storage blocked */
  }
}
function keepKey(name: string, link: MailLink, key: string, until: number) {
  if (!link.token) return;
  try {
    localStorage.setItem(opened + name, JSON.stringify({ mark: mark(link.token), key, until }));
  } catch {
    /* it stays on this page */
  }
}
function dropKey(name: string) {
  try {
    localStorage.removeItem(opened + name);
  } catch {
    /* browser storage blocked */
  }
}

/**
 * The link in the address, if it is one, or this tab's reloaded reply from sessionStorage. An email link (`#open=...`)
 * leaves the address bar at once so the token isn't bookmarked or shared.
 */
export function takeLink(): MailLink | undefined {
  const [, token = '', id = ''] = /^#open=(([a-f0-9]{32})[a-f0-9]{48})$/.exec(location.hash) ?? [];
  const keys = sharedKeys(id, token);
  if (token) {
    dropTabKey();
    history.replaceState(history.state, '', location.pathname + location.search);
    return { id, token, ...keys };
  }
  if (location.hash) return;
  const saved = readTabKey();
  return saved ? { id: saved.id, key: saved.key } : undefined;
}

export async function readShared(link: MailLink, signal: AbortSignal) {
  try {
    const r = (await (await ask('link', link.key, signal)).json()) as SharedReply;
    if (signal.aborted) return r;
    if (r.id !== link.id) throw new HandoffError(502);
    const until = linkUntil(r);
    if (until > Date.now() && link.key && !dropped.has(link.id)) {
      // Only where it still is: "Forget all" in another tab holds, and a newer link's key stays.
      if (readSaved(opened + link.id)?.key === link.key) keepKey(link.id, link, link.key, until);
      keepTabKey(link.id, link.key, until);
    } else {
      dropKey(link.id);
      dropTabKey(link.id);
    }
    return r;
  } catch (e) {
    if (!signal.aborted && e instanceof HandoffError && e.status === 410) {
      delete link.key;
      dropKey(link.id);
      dropTabKey(link.id);
    }
    throw e;
  }
}

/**
 * Opens the reply with the link. From here on this browser reads with a key of its own. The key is saved before Gather hears of it,
 * so a lost answer costs nothing, even after a reload. One from an older mail stays until this one works.
 */
export async function openLink(link: MailLink, signal: AbortSignal) {
  if (!link.token) throw new HandoffError(410);
  const key = (link.pending ??= toHex(crypto.getRandomValues(new Uint8Array(32)).buffer));
  keepKey(link.id + unsure, link, key, Date.now() + linkLife);
  try {
    const r = (await (await ask('link', key, signal, { token: link.token })).json()) as SharedReply;
    if (signal.aborted) return r;
    if (r.id !== link.id) throw new HandoffError(502);
    // A link opens nothing after its week, however long the report stays.
    const until = linkUntil(r);
    if (until > Date.now() && !dropped.has(link.id)) {
      keepKey(link.id, link, key, until);
      keepTabKey(link.id, key, until);
    } else {
      dropKey(link.id);
      dropTabKey(link.id);
    }
    link.key = key;
    delete link.pending;
    dropKey(link.id + unsure);
    return r;
  } catch (e) {
    if (!signal.aborted && e instanceof HandoffError && e.status === 410) {
      delete link.pending;
      dropKey(link.id + unsure);
    }
    throw e;
  }
}

/** In a browser that opened the link before. Gather may have forgotten its key while the link still works. */
export async function readAgain(link: MailLink, signal: AbortSignal) {
  try {
    return await readShared(link, signal);
  } catch (e) {
    if (!link.token || !(e instanceof HandoffError && e.status === 410)) throw e;
    return openLink(link, signal);
  }
}

/** Another mail with a new link. It only ever goes to the address saved with the report. */
export async function askForLink(link: MailLink, signal: AbortSignal) {
  await ask('link/again', undefined, signal, { id: link.id });
  return undefined;
}
