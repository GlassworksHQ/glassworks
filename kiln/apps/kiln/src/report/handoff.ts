import { gatherService } from './gatherService';
// An install report has its own credential. It is never a Gather room or a public issue.
// Only the receipt id goes in a bookmark. The credential and original backup reference stay in this browser.
import { INSTALLERS } from '@glassworks/frames/catalog';
import { toHex } from '@glassworks/kiln-core';
import { redact } from '../../../../../tools/remote-bench/policy.mjs';
import { reviewedLog } from '../../../../../tools/remote-bench/log-excerpt.mjs';
import {
  cleanReportText,
  describeReport,
  digest,
  evidenceFor,
  hasAllowedReportMark,
  lifetime,
  mailAddress,
  normalizeContact,
  pieceSize,
  reportId,
  validReport,
  week,
  type Receipt,
  type Offers,
  type ReportFacts,
  type SharedReply,
} from '../../../../../gather/worker/public/kiln-report.mjs';
import en from '../i18n/catalogs/kiln/en.json';
import { kilnText as t } from '../i18n/kiln';
import type { Diagnosis, StartupScreen } from '../wizard/diagnosis';
import { sha256, type BootEvidence, type BootRef } from './bootEvidence';

export { hasAllowedReportMark, mailAddress, normalizeContact };
export type { SharedReply, Receipt, ReportFacts, FollowUp, RequestKind } from '../../../../../gather/worker/public/kiln-report.mjs';

export function reportFieldProblems(note = '', contact = ''): { note?: boolean; contact?: boolean } {
  const cleanNote = note.trim() ? redact(note.trim()).slice(0, 600) : '';
  const cleanContact = contact.trim() ? redact(contact.trim()).slice(0, 120) : '';
  return {
    ...(cleanNote && !cleanReportText(cleanNote, 600, true, redact) ? { note: true } : {}),
    ...(cleanContact && !cleanReportText(cleanContact, 120, false, redact) ? { contact: true } : {}),
  };
}

export function previewFacts(
  frame: string,
  d: Diagnosis,
  screen: StartupScreen | undefined,
  source: BootEvidence | undefined,
  note = '',
  contact = '',
  excerpt = '',
  stop?: ReportFacts['stop'],
) {
  if (!Object.hasOwn(INSTALLERS, frame)) return;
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
  if (note.trim()) {
    const cleanNote = redact(note.trim()).slice(0, 600);
    if (!cleanReportText(cleanNote, 600, true, redact)) return;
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
  if (!validReport(facts, { [frame]: assets })) return;
  const report = describeReport({ ...facts, copy: 'none' }, en);
  if (copy !== 'none') report.body += '\n' + t(`diagnosis.copy.${copy}`);
  return { facts, ...report };
}

/** No report lives longer, however late a reply moves its end. */
const longest = 14 * lifetime;
/** Gather takes the link in a mail for this long. */
const linkLife = week;

export interface Ticket {
  key: string;
  id: string;
  frame: string;
  expires: number;
  /** When this browser forgets the report: a reply can move the end of one that lives longer than a day. */
  last?: number;
  original?: BootRef;
}

const prefix = 'kiln:private-report:';
export async function newTicket(facts: ReportFacts, source?: BootEvidence): Promise<Ticket> {
  const key = toHex(crypto.getRandomValues(new Uint8Array(32)).buffer);
  const id = (await sha256(new TextEncoder().encode(key))).slice(0, 32);
  return {
    id,
    key,
    frame: facts.frame,
    expires: Date.now() + week,
    ...(facts.copy === 'verified' && source?.ref ? { original: source.ref } : {}),
  };
}
/** The ticket with the end its receipt has now. */
export const follow = (ticket: Ticket, r: Pick<Receipt, 'created' | 'expires'>): Ticket => ({
  ...ticket,
  expires: r.expires,
  ...(extendable(r) ? { last: r.created + longest } : {}),
});
/** Whether a reply can move this report's end. One that lives a day keeps it. */
export const extendable = (r: Pick<Receipt, 'created' | 'expires'>) => r.expires - r.created > lifetime;
/** Until when the report can still be there. */
export const lastDay = (ticket: Ticket) => ticket.last ?? ticket.expires;
export function remember(ticket: Ticket) {
  try {
    localStorage.setItem(prefix + ticket.id, JSON.stringify(ticket));
    window.dispatchEvent(new Event('kiln-receipt'));
    return true;
  } catch {
    return false;
  }
}
export function forget(id: string) {
  try {
    localStorage.removeItem(prefix + id);
    window.dispatchEvent(new Event('kiln-receipt'));
  } catch {
    /* browser storage blocked */
  }
}
export function tickets(): Ticket[] {
  const out: Ticket[] = [];
  try {
    for (let i = localStorage.length - 1; i >= 0; i--) {
      const storageKey = localStorage.key(i);
      if (!storageKey?.startsWith(prefix)) continue;
      try {
        const t = JSON.parse(localStorage.getItem(storageKey) ?? 'null') as Ticket | null;
        if (
          !t || !reportId(t.id) ||
          storageKey !== prefix + t.id ||
          !digest(t.key) ||
          !Object.hasOwn(INSTALLERS, t.frame) ||
          !Number.isSafeInteger(t.expires) ||
          (t.last !== undefined && !Number.isSafeInteger(t.last)) ||
          lastDay(t) <= Date.now()
        ) {
          localStorage.removeItem(storageKey);
        } else out.push(t);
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
    r.expires - r.created < lifetime ||
    r.expires - r.created > longest
  )
    throw new HandoffError(502);
  return r;
}

export async function readReceipt(ticket: Ticket, signal: AbortSignal, action?: object) {
  const result = await request(ticket, signal, action);
  if (!result) throw new HandoffError(502);
  return result;
}

export const nothing: Offers = { week: false, mail: false };
/**
 * What this Gather does, asked before anything is promised. No answer, or a Gather from before the question: a report
 * lives a day and there is no email. Nothing about the person or the report is in the question.
 */
export async function readOffers(signal: AbortSignal): Promise<Offers> {
  try {
    const { week: lives, mail, answers } = (await (await ask('offers', undefined, signal)).json()) as Partial<Offers>;
    const mails = lives === true && mail === true;
    return { week: lives === true, mail: mails, ...(mails && answers === true ? { answers } : {}) };
  } catch {
    return nothing;
  }
}

/** `offers`: what the person was told. With an address and email, they read that mail in `language`. */
export async function submit(ticket: Ticket, signal: AbortSignal, facts: ReportFacts, offers = nothing, language?: string) {
  const mail = offers.mail && mailAddress(facts.contact) && language;
  try {
    return await readReceipt(ticket, signal, { op: 'create', facts, ...(offers.week ? { keep: 'week' } : {}), ...(mail ? { mail } : {}) });
  } catch (error) {
    // The receipt could have been committed before the connection dropped. Never open a second report on retry.
    if (signal.aborted || (error instanceof HandoffError && error.status < 500 && error.status !== 409)) throw error;
    return readReceipt(ticket, signal).catch(() => {
      throw error;
    });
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

/** The link in a mail: the report it is about, its secret, and this browser's own key once it was used here. */
export interface MailLink {
  id: string;
  token: string;
  key?: string;
  /** The key the link was used with when no answer came. Only using the link again tells whether it works. */
  pending?: string;
}
const opened = 'kiln:shared-reply:';
const unsure = ':pending';
/** Which mail a key came with. Too short a piece of the link to open anything. */
const mark = (token: string) => token.slice(-8);

function readSaved(name: string) {
  try {
    return JSON.parse(localStorage.getItem(name) ?? 'null') as { mark?: unknown; key?: unknown; until?: unknown } | null;
  } catch {
    return null;
  }
}
/** This browser's keys to replies that can still be there. All others go. */
function sharedKeys(id: string, token: string): Pick<MailLink, 'key' | 'pending'> {
  const found: Pick<MailLink, 'key' | 'pending'> = {};
  try {
    for (let i = localStorage.length - 1; i >= 0; i--) {
      const name = localStorage.key(i);
      if (!name?.startsWith(opened)) continue;
      const saved = readSaved(name);
      if (!saved || !digest(saved.key) || !(Number(saved.until) > Date.now())) localStorage.removeItem(name);
      // A newer mail has a new link, and this browser keeps the key of the one it opened last.
      else if (saved.mark !== mark(token)) continue;
      else if (name === opened + id) found.key = saved.key;
      else if (name === opened + id + unsure) found.pending = saved.key;
    }
  } catch {
    /* browser storage blocked */
  }
  return found;
}
function keepKey(name: string, link: MailLink, key: string, until: number) {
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

/** The link in the address, if it is one. It leaves the address bar at once, so it isn't bookmarked or shared by accident. */
export function takeLink(): MailLink | undefined {
  const [, token = '', id = ''] = /^#open=(([a-f0-9]{32})[a-f0-9]{48})$/.exec(location.hash) ?? [];
  const keys = sharedKeys(id, token);
  if (!token) return;
  history.replaceState(history.state, '', location.pathname + location.search);
  return { id, token, ...keys };
}

export async function readShared(link: MailLink, signal: AbortSignal) {
  try {
    const r = (await (await ask('link', link.key, signal)).json()) as SharedReply;
    if (r.id !== link.id) throw new HandoffError(502);
    return r;
  } catch (e) {
    if (e instanceof HandoffError && e.status === 410) {
      delete link.key;
      dropKey(link.id);
    }
    throw e;
  }
}

/**
 * Opens the reply with the link. From here on this browser reads with a key of its own. The key is saved before Gather hears of it,
 * so a lost answer costs nothing, even after a reload. One from an older mail stays until this one works.
 */
export async function openLink(link: MailLink, signal: AbortSignal) {
  const key = (link.pending ??= toHex(crypto.getRandomValues(new Uint8Array(32)).buffer));
  keepKey(link.id + unsure, link, key, Date.now() + linkLife);
  try {
    const r = (await (await ask('link', key, signal, { token: link.token })).json()) as SharedReply;
    if (r.id !== link.id) throw new HandoffError(502);
    keepKey(link.id, link, key, extendable(r) ? r.created + longest : r.expires);
    link.key = key;
    delete link.pending;
    dropKey(link.id + unsure);
    return r;
  } catch (e) {
    if (e instanceof HandoffError && e.status === 410) {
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
    if (!(e instanceof HandoffError && e.status === 410)) throw e;
    return openLink(link, signal);
  }
}

/** Another mail with a new link. It only ever goes to the address saved with the report. */
export async function askForLink(link: MailLink, signal: AbortSignal) {
  await ask('link/again', undefined, signal, { id: link.id });
  return undefined;
}
