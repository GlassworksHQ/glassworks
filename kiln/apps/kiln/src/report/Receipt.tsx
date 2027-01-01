'use client';
import { useCallback, useEffect, useRef, useState, type ReactNode } from 'react';
import { copy } from '../components/copy';
import { useKilnT } from '../i18n/kiln';
import { inspectEvidence, reopenOriginal, type BootEvidence } from './bootEvidence';
import {
  deleteReceipt,
  drop,
  extendable,
  follow,
  forget,
  HandoffError,
  lastDay,
  normalizeContact,
  readReceipt,
  renews,
  atTime,
  sendOriginal,
  tickets,
  update,
  wasForgotten,
  type FollowUp,
  type Receipt,
  type Ticket,
} from './handoff';
import { CopyReport, ReportPreview } from './CopyReport';
import { ReceiptContact } from './ReceiptContact';
import { REPO } from './report';
import { SheetScroll } from './SheetScroll';
import x from './handoff.module.css';

/** How soon "seen" may be said again after it didn't reach Gather. A mail waits longer than that. */
const sayAgain = 20_000;
type Result = NonNullable<Awaited<ReturnType<typeof inspectEvidence>>>;
const clock = (at: number) => new Date(at).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' });

function Request({
  ask,
  source,
  busy,
  answered,
  paused,
  cancel,
}: {
  ask: FollowUp;
  source?: BootEvidence;
  busy: boolean;
  paused: boolean;
  answered: (result?: Result) => void;
  cancel: () => void;
}) {
  const t = useKilnT();
  const [approved, approve] = useState(false);
  const [checking, check] = useState(false);
  const [result, setResult] = useState<Result>();
  const [missing, markMissing] = useState(!source);
  const file = ask.kind === 'boot';
  const inspect = async () => {
    check(true);
    const value = await inspectEvidence(source, ask).catch(() => undefined);
    check(false);
    if (!value) markMissing(true);
    else setResult(value);
  };
  return (
    <div className={x.request}>
      <strong>{t(`handoff.question.${ask.kind}`)}</strong>
      <p>{t(`handoff.reason.${ask.kind}`)}</p>
      {ask.reference && <code>{ask.reference}</code>}
      {missing && <p role="status">{t('handoff.unavailable')}</p>}
      {result && (
        <div className={x.result}>
          <strong>{t('handoff.previewResult')}</strong>
          {file || ask.kind === 'checksum' ? (
            <>
              <span>{file && result.size ? t('handoff.bytes', { bytes: result.size }) : t('handoff.checksum')}</span>
              <code>{result.value}</code>
            </>
          ) : (
            <span>{t(`handoff.result.${ask.kind}.${result.value}`)}</span>
          )}
          {file && (
            <>
              <p>{t('handoff.unredacted')}</p>
              <label className={x.consent}>
                <input
                  type="checkbox"
                  checked={approved}
                  disabled={busy}
                  onChange={(e) => {
                    approve(e.target.checked);
                  }}
                />
                {t('handoff.consent')}
              </label>
            </>
          )}
        </div>
      )}
      {!busy && (
        <div className={x.actions}>
          {!missing &&
            (result ? (
              <button
                className="btn ember"
                disabled={file && !approved}
                onClick={() => {
                  approve(false);
                  answered(result);
                }}
              >
                {file ? (paused ? t('handoff.resume') : t('handoff.sendFile')) : t('handoff.sendResult')}
              </button>
            ) : (
              <button
                className="btn strong"
                disabled={checking}
                onClick={() => {
                  void inspect();
                }}
              >
                {checking ? t('handoff.checking') : file ? t('handoff.reviewFile') : t('handoff.inspect')}
              </button>
            ))}
          <button
            className="link"
            disabled={checking}
            onClick={() => {
              answered();
            }}
          >
            {t('handoff.decline')}
          </button>
          {paused && (
            <button className="link" onClick={cancel}>
              {t('handoff.cancel')}
            </button>
          )}
        </div>
      )}
    </div>
  );
}

/** `close`: in a sheet, what closes it. Then the receipt scrolls and its buttons stay below. */
export function ReceiptPanel({ ticket, initial, local, close }: { ticket: Ticket; initial?: Receipt; local?: BootEvidence; close?: ReactNode }) {
  const t = useKilnT();
  const [receipt, setReceipt] = useState(initial);
  const [gone, setGone] = useState(() => wasForgotten(ticket.id));
  const [confirm, setConfirm] = useState<'delete' | 'forget'>();
  const [forgotten, setForgotten] = useState(gone);
  const [copied, setCopied] = useState(false);
  const [busy, setBusy] = useState(false);
  const [fraction, progress] = useState<number>();
  const [status, error] = useState<number | 'contact' | 'meanwhile'>();
  const [badContact, setBadContact] = useState(false);
  const running = useRef<AbortController | null>(null);
  /** What runs is the background refresh: a click takes its place. */
  const polling = useRef(false);
  const [saved] = useState(() => tickets().some((item) => item.id === ticket.id));
  const end = useRef(ticket.expires);
  /** The ticket as it is now: its end moves with what happens to the report. */
  const latest = useRef(ticket);
  /** Someone asked for this receipt just now, so they see what it says. */
  const here = useRef(false);
  const [source] = useState(
    () => local ?? (ticket.original?.frame === ticket.frame ? reopenOriginal(ticket.original) : undefined),
  );

  const remove = useCallback(() => {
    running.current?.abort();
    running.current = null;
    forget(ticket.id);
    setGone(true);
    setReceipt(undefined);
  }, [ticket.id]);

  const perform = useCallback(
    // `contact`: for a change of the contact, what is wrong with it once it failed and this is what Gather has.
    async (task: (signal: AbortSignal) => Promise<Receipt | null>, quiet = false, contact?: (latest: Receipt, code: number) => 'contact' | 'meanwhile' | undefined) => {
      if (running.current && (quiet || !polling.current)) return;
      running.current?.abort();
      if (lastDay(latest.current) <= Date.now()) {
        remove();
        return;
      }
      const op = new AbortController();
      running.current = op;
      polling.current = quiet;
      if (!quiet) {
        setBusy(true);
        error(undefined);
      }
      try {
        const updated = await task(op.signal);
        if (op.signal.aborted) return;
        if (updated) {
          here.current = !quiet;
          setReceipt(updated);
          // A reply can move the end. Keep the key to the report as long as that.
          if (saved && updated.expires !== end.current) {
            end.current = updated.expires;
            latest.current = follow(ticket, updated);
            update(latest.current);
          }
        } else remove();
        error(undefined);
      } catch (e) {
        if (op.signal.aborted) return;
        if (e instanceof HandoffError && e.status === 410) remove();
        else {
          const code = e instanceof HandoffError ? e.status : 0;
          // A lost response can mean a successful send. Resolve the current state before inviting a retry.
          if (!quiet) {
            const latest = await readReceipt(ticket, op.signal).catch(() => undefined);
            if (running.current !== op) return;
            if (latest) setReceipt(latest);
            if (contact) error(latest ? contact(latest, code) : 'contact');
            else if (!latest || latest.request) error(code);
          }
        }
      } finally {
        if (running.current === op) {
          running.current = null;
          setBusy(false);
          progress(undefined);
        }
      }
    },
    [ticket, remove, saved],
  );
  const refresh = useCallback(
    (quiet = false) => perform((signal) => readReceipt(ticket, signal), quiet),
    [perform, ticket],
  );

  useEffect(() => {
    if (gone) return;
    if (!initial) void refresh();
    const stopExpiry = atTime(lastDay(ticket), remove);
    const timer = setInterval(() => {
      if (document.visibilityState === 'visible' && !running.current) void refresh(true);
    }, 20_000);
    return () => {
      stopExpiry();
      clearInterval(timer);
      running.current?.abort();
      running.current = null;
    };
  }, [ticket, initial, gone, refresh, remove]);

  // Forgotten in another tab: it goes from this one too.
  useEffect(() => {
    const look = () => {
      if (!wasForgotten(ticket.id)) return;
      setForgotten(true);
      remove();
    };
    window.addEventListener('storage', look);
    return () => { window.removeEventListener('storage', look); };
  }, [ticket.id, remove]);

  const ask = receipt?.request;
  // Gather mails about a reply nobody has seen. An open tab alone doesn't count: only someone who is using it.
  const news = receipt && (ask?.at ?? receipt.reply?.at);
  // Also when the last one failed: one about a later message may still go out.
  const mails = ['on', 'sent', 'failed'].includes(receipt?.mail ?? '');
  useEffect(() => {
    if (!news || !mails) return;
    const op = new AbortController();
    const events = ['pointermove', 'pointerdown', 'keydown', 'wheel', 'touchstart'];
    let pause: ReturnType<typeof setTimeout> | undefined;
    // Which message: a newer one that isn't on this page yet still gets its mail.
    const seen = () => {
      stop();
      readReceipt(ticket, op.signal, { op: 'seen', at: news }).catch(() => {
        if (!op.signal.aborted) pause = setTimeout(listen, sayAgain);
      });
    };
    const listen = () => {
      for (const e of events) window.addEventListener(e, seen, { passive: true });
    };
    const stop = () => {
      for (const e of events) window.removeEventListener(e, seen);
    };
    if (here.current) seen();
    else listen();
    return () => {
      stop();
      clearTimeout(pause);
      op.abort();
    };
  }, [news, mails, ticket]);

  async function saveContact(contact: string | undefined, mail?: string, confirm?: boolean) {
    let done = false;
    const wrong = (latest: Receipt, code: number) => {
      const mails = !!latest.mail && latest.mail !== 'stopped';
      const saved = latest.contact === (contact && normalizeContact(contact)) && mails === !!mail;
      // 409: a newer change from another tab, or from an email. That is what counts now, so it is what they see.
      done = saved || code === 409;
      return saved ? undefined : code === 409 ? 'meanwhile' : 'contact';
    };
    setBadContact(false);
    await perform(async (signal) => {
      try {
        const updated = await readReceipt(ticket, signal, { op: 'contact', ...(contact ? { contact } : {}), ...(mail ? { mail, ...(confirm ? { confirm } : {}) } : {}) });
        done = true;
        return updated;
      } catch (e) {
        if (!(e instanceof HandoffError && e.status === 400)) throw e;
        setBadContact(true);
        return receipt ?? null;
      }
    }, false, wrong);
    return done;
  }
  function answer(result?: Result) {
    if (!ask) return;
    if (!result) {
      void perform((signal) => readReceipt(ticket, signal, { op: 'decline', request: ask.id }));
    } else if (ask.kind === 'boot' && source) {
      progress(0);
      void perform((signal) => sendOriginal(ticket, source, ask.id, result.value, signal, progress));
    } else {
      void perform((signal) => readReceipt(ticket, signal, { op: 'answer', request: ask.id, value: result.value }));
    }
  }
  function stop() {
    if (!ask) return;
    running.current?.abort();
    running.current = null;
    progress(undefined);
    void perform((signal) => readReceipt(ticket, signal, { op: 'cancel', request: ask.id }));
  }
  if (gone) return <><p role="status">{forgotten ? t('handoff.forgotten') : t('handoff.gone')}</p>{close && <div className="report-foot">{close}</div>}</>;
  const link = '/reports#' + ticket.id;
  // In the order it was written. An answer by email can be newer than our last reply.
  const talk: NonNullable<Receipt['messages']> = [...(receipt?.messages ?? []), ...(receipt?.reply ? [{ id: 'reply', from: 'team' as const, ...receipt.reply }] : [])].sort((a, b) => a.at - b.at);
  const content = (
    <div className={x.details}>
      {receipt && (
        <>
          <div className={x.status}>
            <strong>{receipt.title}</strong>
            <span>{t('handoff.arrived', { when: clock(receipt.created) })}{receipt.reference && ` · ${t('handoff.reference', { reference: receipt.reference })}`}</span>
            {receipt.issue && (receipt.issue.number ? <a className="link" href={`https://github.com/${REPO}/issues/${receipt.issue.number}`} rel="noreferrer" target="_blank">{t('handoff.public.link', { number: String(receipt.issue.number) })}</a> : <span>{t('handoff.public.waits')}</span>)}
            <span>{receipt.opened ? t('handoff.opened', { when: clock(receipt.opened) }) : t('handoff.waiting')}</span>
          </div>
          {talk.map(({ id, from, text, cut, files }) => (
            <div key={id} className={from === 'owner' ? x.mailed : x.reply}>
              <strong>{from === 'owner' ? t('handoff.mailed') : t('handoff.reply')}</strong>
              {text && <p>{text}</p>}
              {cut && <p className="small">{t('handoff.mailed.cut')}</p>}
              {!!files && <p className="small">{t('handoff.mailed.files', { count: files })}</p>}
            </div>
          ))}
          {ask && (
            <Request
              key={ask.id}
              ask={ask}
              source={source}
              busy={busy}
              paused={!!receipt.upload}
              answered={answer}
              cancel={stop}
            />
          )}
          {fraction !== undefined && (
            <>
              <progress value={fraction} max={1} aria-label={t('handoff.upload')} />
              <button type="button" className="link" onClick={stop}>
                {t('handoff.cancel')}
              </button>
            </>
          )}
          {receipt.items.map((item) => (
            <div key={item.id} className={x.item}>
              <b>{t(`handoff.kind.${item.kind}`)}</b>
              <span>
                {item.declined
                  ? t('handoff.declined')
                  : item.gone
                    ? t('handoff.fileGone')
                  : item.kind === 'boot' && item.size
                    ? t('handoff.bytes', { bytes: item.size })
                    : item.kind === 'checksum'
                      ? item.value
                      : t(`handoff.result.${item.kind}.${item.value}`)}
              </span>
            </div>
          ))}
          <ReceiptContact receipt={receipt} busy={busy} problem={badContact} edited={() => { setBadContact(false); }} save={saveContact} />
          <details>
            <summary>{t('handoff.show')}</summary>
            <ReportPreview title={receipt.title} body={receipt.body} />
            {receipt.excerpt && (
              <>
                <h4>{t('handoff.log.title')}</h4>
                <pre className={x.logText}>{receipt.excerpt}</pre>
              </>
            )}
            {receipt.note && <p className={x.note}>{receipt.note}</p>}
            <CopyReport title={receipt.title} body={receipt.body} />
          </details>
          <p className="small">{renews(receipt) ? t('handoff.expiresMonth', { when: clock(receipt.expires) }) : extendable(receipt) ? t('handoff.expiresWeek', { when: clock(receipt.expires) }) : t('handoff.expires', { when: clock(receipt.expires) })}</p>
          {saved ? (
            <div className={x.links}>
              <a className="link" href={link} rel="noreferrer" target="_blank">
                {t('handoff.open')}
              </a>
              <button
                className="link"
                onClick={() => {
                  void copy(location.origin + link).then(setCopied);
                }}
              >
                {copied ? t('handoff.copied') : t('handoff.copyLink')}
              </button>
              {confirm !== 'forget' && <button type="button" className="link" onClick={() => { setConfirm('forget'); }}>{t('handoff.forget')}</button>}
              <p className="small">{t('handoff.sameBrowser')}</p>
            </div>
          ) : (
            <p className="small">{t('handoff.keepOpen')}</p>
          )}
        </>
      )}
      {status !== undefined && (
        <p role="alert" className="status err">
          {status === 'contact' ? t('handoff.contactFailed') : status === 'meanwhile' ? t('handoff.contactMeanwhile') : status === 422 ? t('handoff.changed') : t('handoff.error')}
        </p>
      )}
    </div>
  );
  // The question takes the place of what asked it, so its answers are where the eye already is.
  const buttons = confirm ? (
    <div className={x.request}>
      <p>{confirm === 'forget' ? t('handoff.forget.ask') : t('handoff.confirm')}</p>
      <div className={x.actions}>
        {confirm === 'forget' ? (
          <button type="button" className="btn strong" onClick={() => { drop(ticket.id); setForgotten(true); remove(); }}>{t('handoff.forget')}</button>
        ) : (
          <button type="button" className="btn strong" disabled={busy} onClick={() => { void perform((signal) => deleteReceipt(ticket, signal)); }}>
            {t('handoff.deleteNow')}
          </button>
        )}
        <button type="button" className="link" disabled={busy} onClick={() => { setConfirm(undefined); }}>
          {t('handoff.keep')}
        </button>
      </div>
    </div>
  ) : (
    <div className={close ? 'report-foot' : x.actions}>
      <button type="button" className="btn ghost" disabled={busy} onClick={() => { void refresh(); }}>
        {t('handoff.refresh')}
      </button>
      {receipt && (
        <button type="button" className="link" disabled={busy} onClick={() => { setConfirm('delete'); }}>
          {t('handoff.delete')}
        </button>
      )}
      {close}
    </div>
  );
  return close ? <><SheetScroll>{content}</SheetScroll>{buttons}</> : <div className={x.details}>{content}{buttons}</div>;
}
