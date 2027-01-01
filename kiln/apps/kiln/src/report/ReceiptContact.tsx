'use client';
import { useEffect, useRef, useState } from 'react';
import { useKilnT } from '../i18n/kiln';
import { useLanguage } from '../i18n/I18n';
import { mailAddress, type Receipt } from './handoff';
import { useOffers } from './offers';
import { ContactField } from './ContactField';
import x from './handoff.module.css';

/** What the receipt says about emails, for a contact that is an address. */
function MailState({ mail, confirmed, address }: { mail: Receipt['mail']; confirmed?: boolean; address: string }) {
  const t = useKilnT();
  if (mail === 'on') return confirmed ? t('handoff.mail.confirmed', { address }) : t('handoff.mail.on', { address });
  if (mail === 'sent') return t('handoff.mail.sent', { address });
  if (mail === 'refused') return t('handoff.mail.refused', { address });
  if (mail === 'stopped') return t('handoff.mail.stopped', { address });
  if (mail === 'failed') return t('handoff.mail.failed', { address });
  if (mail === 'off') return t('handoff.mail.off');
  return t('handoff.mail.none', { address });
}

/** Who to write to about this report: what was left with it, and the same field again to add or change it. */
export function ReceiptContact({ receipt, busy, problem, edited, save }: {
  receipt: Receipt;
  busy: boolean;
  /** Gather refused what was entered. */
  problem: boolean;
  /** It is being corrected, so what was wrong with it no longer counts. */
  edited: () => void;
  /** `language`: also mail to it, in that language. `confirm`: and tell it that the report is here, if Gather does that. Resolves to whether the receipt shows what is saved now. */
  save: (contact: string | undefined, language?: string, confirm?: boolean) => Promise<boolean>;
}) {
  const t = useKilnT();
  const { lang } = useLanguage();
  const [value, setValue] = useState<string>();
  const { contact, mail } = receipt;
  // Emails that go out can always be stopped, even if the question about offers got no answer.
  const offers = useOffers();
  const mails = offers.mail || mail === 'on' || mail === 'sent';
  // An address with no word about emails: there are none here right now, or they turned them off themselves.
  const state = mail ?? (offers.asked && !offers.mail && mailAddress(contact) ? 'off' : undefined);
  // The control that was used is gone afterwards. What took its place gets the focus, and is read out.
  const form = useRef<HTMLFormElement>(null);
  const told = useRef<HTMLElement>(null);
  const [moves, move] = useState(0);
  const next = () => {
    move((n) => n + 1);
  };
  useEffect(() => {
    if (moves) (told.current ?? form.current?.querySelector('input'))?.focus();
  }, [moves]);
  const send = async () => {
    const entered = (value ?? '').trim();
    if (await save(entered || undefined, mails && mailAddress(entered) ? lang : undefined, offers.mail)) setValue(undefined);
    next();
  };
  if (mails && (value !== undefined || !contact))
    return (
      <form
        ref={form}
        className={x.contact}
        onSubmit={(event) => {
          event.preventDefault();
          void send();
        }}
      >
        <ContactField
          mail={mails}
          confirms={offers.mail}
          value={value ?? ''}
          error={problem ? t('handoff.badContact') : undefined}
          disabled={busy}
          onChange={(event) => {
            setValue(event.target.value);
            edited();
          }}
        />
        <div className={x.actions}>
          <button className="btn ghost" disabled={busy || (!value?.trim() && !contact)}>
            {t('handoff.mail.save')}
          </button>
          {contact && (
            <button
              type="button"
              className="link"
              disabled={busy}
              onClick={() => {
                setValue(undefined);
                next();
              }}
            >
              {t('handoff.mail.cancel')}
            </button>
          )}
        </div>
      </form>
    );
  if (!contact) return null;
  return (
    <div className={x.status}>
      <strong ref={told} tabIndex={-1} role="status">{state || (offers.asked && mailAddress(contact)) ? <MailState mail={state} confirmed={receipt.confirmed} address={contact} /> : `${t('handoff.contact')} · ${contact}`}</strong>
      <span>{t('handoff.mail.seen')}</span>
      {mails && (
        <div className={x.actions}>
          <button
            className="link"
            disabled={busy}
            onClick={() => {
              setValue(contact);
              next();
            }}
          >
            {t('handoff.mail.change')}
          </button>
          {(mail === 'on' || mail === 'sent') && (
            <button
              className="link"
              disabled={busy}
              onClick={() => {
                void save(contact).then(next);
              }}
            >
              {t('handoff.mail.stop')}
            </button>
          )}
        </div>
      )}
    </div>
  );
}
