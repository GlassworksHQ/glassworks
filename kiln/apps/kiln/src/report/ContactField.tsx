'use client';
import { useId, type ReactNode } from 'react';
import { mailAddress } from '../../../../../gather/worker/public/kiln-report.mjs';
import { useKilnT } from '../i18n/kiln';

/** The longest contact a report takes. */
const CONTACT_MAX = 120;

export function Field({ label, error, children }: { label: string; error?: string; children: (id: string) => ReactNode }) {
  const id = useId();
  return (
    <label className="field" htmlFor={id}>
      <span>{label}</span>
      {children(id)}
      {error && <span className="status err" role="alert">{error}</span>}
    </label>
  );
}

/** How to reach the person: an email address, for the reply, or a name on GitHub or Discord. Only maintainers see it. */
export function ContactField({ value, onChange, error, mail = false, confirms = mail, disabled }: {
  value: string;
  onChange: (e: { target: { value: string } }) => void;
  error?: string;
  /** Gather sends emails about a reply. Without that, no word about them. */
  mail?: boolean;
  /** And one when the report came. An older Gather doesn't. */
  confirms?: boolean;
  disabled?: boolean;
}) {
  const id = useId();
  const t = useKilnT();
  return (
    <div className="field">
      {/* in a span, as Field's label words are (.field > span); the line under it stays outside the label */}
      <span><label htmlFor={id}>{t('report.contact.label')}</label></span>
      <input id={id} className="input" value={value} onChange={onChange} disabled={disabled} maxLength={CONTACT_MAX} placeholder={t('handoff.contactHint')} autoComplete="off" autoCapitalize="none" spellCheck={false} aria-invalid={!!error || undefined} aria-describedby={`${id}-why`} />
      <span id={`${id}-why`} className="small">
        {!mail ? t('handoff.contactSeen') : mailAddress(value) ? (confirms ? t('handoff.contactMail') : t('handoff.contactMailReply')) : confirms ? t('handoff.contactWhy') : t('handoff.contactWhyReply')}
      </span>
      {/* in a new tab, so nothing typed is lost */}
      {mail && mailAddress(value) && <a className="link contact-privacy" href="https://www.glassworks.dev/privacy#report-emails" target="_blank" rel="noreferrer">{t('handoff.contactPrivacy')}</a>}
      {error && <span className="status err" role="alert">{error}</span>}
    </div>
  );
}
