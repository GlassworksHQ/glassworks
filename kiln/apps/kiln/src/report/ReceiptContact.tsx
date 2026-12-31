'use client';
import { useState } from 'react';
import { useKilnT } from '../i18n/kiln';
import { useLanguage } from '../i18n/I18n';
import { mailAddress, type Receipt } from './handoff';
import { ContactField } from './ReportDialog';
import x from './handoff.module.css';

/** What the receipt says about emails, for a contact that is an address. */
function MailState({ mail, address }: { mail: NonNullable<Receipt['mail']>; address: string }) {
  const t = useKilnT();
  if (mail === 'on') return t('handoff.mail.on', { address });
  if (mail === 'sent') return t('handoff.mail.sent', { address });
  if (mail === 'bounced') return t('handoff.mail.bounced', { address });
  if (mail === 'stopped') return t('handoff.mail.stopped', { address });
  if (mail === 'failed') return t('handoff.mail.failed', { address });
  return t('handoff.mail.off');
}

/** Who to write to about this report: what was left with it, and the same field again to add or change it. */
export function ReceiptContact({ receipt, busy, problem, save }: {
  receipt: Receipt;
  busy: boolean;
  /** Gather refused what was entered. */
  problem: boolean;
  /** `language`: also mail to it, in that language. Resolves to whether it was saved. */
  save: (contact: string | undefined, language?: string) => Promise<boolean>;
}) {
  const t = useKilnT();
  const { lang } = useLanguage();
  const [value, setValue] = useState<string>();
  const { contact, mail } = receipt;
  const editing = value !== undefined || !contact;
  const send = async () => {
    const entered = (value ?? '').trim();
    if (await save(entered || undefined, mailAddress(entered) ? lang : undefined)) setValue(undefined);
  };
  if (editing)
    return (
      <form
        className={x.contact}
        onSubmit={(event) => {
          event.preventDefault();
          void send();
        }}
      >
        <ContactField
          audience="private"
          value={value ?? ''}
          error={problem ? t('handoff.badContact') : undefined}
          disabled={busy}
          onChange={(event) => {
            setValue(event.target.value);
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
              }}
            >
              {t('handoff.mail.cancel')}
            </button>
          )}
        </div>
      </form>
    );
  return (
    <div className={x.status}>
      <strong role="status">{mail ? <MailState mail={mail} address={contact} /> : `${t('handoff.contact')} · ${contact}`}</strong>
      <span>{t('handoff.mail.seen')}</span>
      <div className={x.actions}>
        <button
          className="link"
          disabled={busy}
          onClick={() => {
            setValue(contact);
          }}
        >
          {t('handoff.mail.change')}
        </button>
        {(mail === 'on' || mail === 'sent') && (
          <button
            className="link"
            disabled={busy}
            onClick={() => {
              void save(contact);
            }}
          >
            {t('handoff.mail.stop')}
          </button>
        )}
      </div>
    </div>
  );
}
