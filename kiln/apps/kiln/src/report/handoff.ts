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
  type ReportFacts,
  type SharedReply,
} from '../../../../../gather/worker/public/kiln-report.mjs';
import en from '../i18n/catalogs/kiln/en.json';
import { kilnText as t } from '../i18n/kiln';
import type { Diagnosis, StartupScreen } from '../wizard/diagnosis';
import { sha256, type BootEvidence, type BootRef } from './bootEvidence';

export { hasAllowedReportMark, mailAddress };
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

/** `language`: the person was told that we'd mail to the address in it, and reads that mail in this language. */
export async function submit(ticket: Ticket, signal: AbortSignal, facts: ReportFacts, language?: string) {
  const mail = mailAddress(facts.contact) && language;
  try {
    return await readReceipt(ticket, signal, { op: 'create', facts, keep: 'week', ...(mail ? { mail } : {}) });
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

/** The link in a mail: the report it is about, its one-time secret, and this browser's own key once it was used here. */
export interface MailLink {
  id: string;
  token: string;
  key?: string;
}
const opened = 'kiln:shared-reply:';

/** The link in the address, if it is one. It leaves the address bar at once, so it isn't bookmarked or shared by accident. */
export function takeLink(): MailLink | undefined {
  const [, token, id] = /^#open=(([a-f0-9]{32})[a-f0-9]{48})$/.exec(location.hash) ?? [];
  if (!token || !id) return;
  history.replaceState(history.state, '', location.pathname + location.search);
  try {
    const saved = JSON.parse(localStorage.getItem(opened + id) ?? 'null') as { token?: unknown; key?: unknown } | null;
    // A newer mail has a new link, and ends the key the older one gave.
    if (saved?.token === token && digest(saved.key)) return { id, token, key: saved.key };
  } catch {
    /* browser storage blocked, or a damaged entry */
  }
  return { id, token };
}

export async function readShared(link: MailLink, signal: AbortSignal) {
  const r = (await (await ask('link', link.key, signal)).json()) as SharedReply;
  if (r.id !== link.id) throw new HandoffError(502);
  return r;
}

/** Uses the link up: from here on only this browser's new key reads the reply. */
export async function openLink(link: MailLink, signal: AbortSignal) {
  link.key ??= toHex(crypto.getRandomValues(new Uint8Array(32)).buffer);
  const r = (await (await ask('link', link.key, signal, { token: link.token })).json()) as SharedReply;
  if (r.id !== link.id) throw new HandoffError(502);
  try {
    localStorage.setItem(opened + link.id, JSON.stringify({ token: link.token, key: link.key }));
  } catch {
    /* it stays on this page */
  }
  return r;
}

/** Another mail with a new link. It only ever goes to the address saved with the report. */
export async function askForLink(link: MailLink, signal: AbortSignal) {
  await ask('link/again', undefined, signal, { id: link.id });
  return undefined;
}
