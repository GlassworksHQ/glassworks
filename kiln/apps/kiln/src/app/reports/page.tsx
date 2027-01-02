'use client';
import { useEffect, useState } from 'react';
import { Mark } from '../../components/Mark';
import { useKilnT } from '../../i18n/kiln';
import { drop, frameName, sharedReplies, takeLink, tickets, tidy, type MailLink, type SavedShared, type Ticket } from '../../report/handoff';
import { ReceiptPanel } from '../../report/Receipt';
import { SharedReply } from '../../report/SharedReply';
import x from '../../report/handoff.module.css';
import '../../report/report.css';

export default function Reports() {
  const t = useKilnT();
  const [history, setHistory] = useState<Ticket[]>();
  const [shared, setShared] = useState<SavedShared[]>([]);
  const [id, setId] = useState('');
  const [link, setLink] = useState<MailLink>();
  const [asks, setAsks] = useState(false);
  useEffect(() => {
    const load = () => {
      const known = tickets();
      const mailed = takeLink();
      // The browser that sent the report has its full receipt, and leaves the link unused.
      const own = known.some((item) => item.id === mailed?.id);
      if (mailed && own) window.history.replaceState(window.history.state, '', '#' + mailed.id);
      setHistory(known);
      setShared(sharedReplies().filter((item) => !known.some((k) => k.id === item.id)));
      setLink(own ? undefined : mailed);
      setId(location.hash.slice(1));
    };
    load();
    const op = new AbortController();
    const known = tickets();
    void tidy(known, op.signal).then(() => {
      if (!op.signal.aborted && known.some((item) => item.unsure || item.expires <= Date.now())) setHistory(tickets());
    });
    window.addEventListener('hashchange', load);
    return () => {
      op.abort();
      window.removeEventListener('hashchange', load);
    };
  }, []);
  const ticket = history?.find((item) => item.id === id);
  return (
    <main className={x.page}>
      <a className={x.brand} href="/">
        <Mark />
        {t('diagnosis.product')}
      </a>
      {!link && (
        <>
          <h1>{t('handoff.reports')}</h1>
          <p>{t('handoff.audience')}</p>
        </>
      )}
      {link && (
        <>
          <SharedReply key={link.token ?? link.id} link={link} />
          {!!(history?.length || shared.some((item) => item.id !== link.id)) && (
            <a className="link" href="#">
              {t('handoff.all')}
            </a>
          )}
        </>
      )}
      {history &&
        !link &&
        (ticket ? (
          <>
            <ReceiptPanel key={ticket.id} ticket={ticket} />
            <a className="link" href="#">
              {t('handoff.all')}
            </a>
          </>
        ) : (
          <>
            {id && <p>{t('handoff.elsewhere')}</p>}
            {!history.length && !shared.length && !id && <p>{t('handoff.empty')}</p>}
            {history.map((item) => (
              <a className={x.item} key={item.id} href={'#' + item.id}>
                <b>{frameName(item.frame)}</b>
                <span>{item.expires > Date.now() ? t('handoff.until', { when: new Date(item.expires).toLocaleString() }) : t('handoff.refresh')}</span>
              </a>
            ))}
            {shared.map((item) => (
              <a className={x.item} key={item.id} href={'#shared=' + item.id}>
                <b>{frameName(item.frame)}</b>
                <span>{t('handoff.until', { when: new Date(item.until).toLocaleString() })}</span>
              </a>
            ))}
            {!!(history.length || shared.length) && !asks && <div><button type="button" className="link" onClick={() => { setAsks(true); }}>{t('handoff.forget.all')}</button></div>}
            {!!(history.length || shared.length) && asks && (
              <div className={x.request}>
                <p>{t('handoff.forget.ask')}</p>
                <div className={x.actions}>
                  <button type="button" className="btn strong" onClick={() => { for (const item of [...history, ...shared]) drop(item.id); setHistory([]); setShared([]); setAsks(false); }}>{t('handoff.forget.all')}</button>
                  <button type="button" className="link" onClick={() => { setAsks(false); }}>{t('handoff.keep')}</button>
                </div>
              </div>
            )}
          </>
        ))}
    </main>
  );
}
