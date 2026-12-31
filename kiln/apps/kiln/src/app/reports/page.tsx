'use client';
import { useEffect, useState } from 'react';
import { Mark } from '../../components/Mark';
import { useKilnT } from '../../i18n/kiln';
import { tickets, type Ticket } from '../../report/handoff';
import { ReceiptPanel } from '../../report/Receipt';
import x from '../../report/handoff.module.css';
import '../../report/report.css';

export default function Reports() {
  const t = useKilnT();
  const [history, setHistory] = useState<Ticket[]>();
  const [id, setId] = useState('');
  useEffect(() => {
    const load = () => {
      setHistory(tickets());
      setId(location.hash.slice(1));
    };
    load();
    window.addEventListener('hashchange', load);
    return () => {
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
      <h1>{t('handoff.reports')}</h1>
      <p>{t('handoff.audience')}</p>
      {history &&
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
            {!history.length && !id && <p>{t('handoff.empty')}</p>}
            {history.map((item) => (
              <a className={x.item} key={item.id} href={'#' + item.id}>
                <b>{item.frame}</b>
                <span>{item.expires > Date.now() ? t('handoff.until', { when: new Date(item.expires).toLocaleString() }) : t('handoff.refresh')}</span>
              </a>
            ))}
          </>
        ))}
    </main>
  );
}
