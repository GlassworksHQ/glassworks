'use client';
import { useEffect, useRef, useState } from 'react';
import { useKilnT } from '../i18n/kiln';
import { askForLink, HandoffError, openLink, readAgain, type MailLink, type SharedReply as Reply } from './handoff';
import x from './handoff.module.css';

const clock = (at: number) => new Date(at).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' });

/**
 * What the button in a mail opens in a browser that didn't send the report. Nothing is asked of Gather
 * until someone presses the button here: for a mail filter that opens links, even one that runs scripts, nobody has read it.
 */
export function SharedReply({ link }: { link: MailLink }) {
  const t = useKilnT();
  const expired = !link.token && !link.key;
  const [reply, setReply] = useState<Reply>();
  const [state, setState] = useState<'idle' | 'busy' | 'ended' | 'asked' | 'failed'>(expired ? 'ended' : 'idle');
  // Stays known when asking for a new link fails: the old one won't open anything any more.
  const [over, setOver] = useState(expired);
  const op = useRef<AbortController | null>(null);
  // A button that was pressed is gone or disabled afterwards, so what it led to gets the focus and is read out.
  const told = useRef<HTMLHeadingElement & HTMLParagraphElement>(null);
  const pressed = useRef(false);
  useEffect(() => {
    if (state === 'busy' || !pressed.current) return;
    pressed.current = false;
    told.current?.focus();
  }, [state, reply]);
  const press = (...args: Parameters<typeof run>) => {
    pressed.current = true;
    void run(...args);
  };
  const run = async (task: (signal: AbortSignal) => Promise<Reply | undefined>, after: typeof state) => {
    op.current?.abort();
    const controller = new AbortController();
    op.current = controller;
    setState('busy');
    try {
      const got = await task(controller.signal);
      if (controller.signal.aborted) return;
      setReply(got);
      setState(after);
    } catch (e) {
      if (controller.signal.aborted) return;
      const ended = e instanceof HandoffError && e.status === 410;
      if (ended) setOver(true);
      setState(ended ? 'ended' : 'failed');
    }
  };
  // Opened here before: this browser has a key of its own for it.
  useEffect(() => {
    if (link.key) void run((signal) => readAgain(link, signal), 'idle');
    return () => {
      op.current?.abort();
    };
  }, [link]);

  if (reply)
    return (
      <>
        <h1 ref={told} tabIndex={-1}>
          {t('handoff.link.report')}
        </h1>
        <div className={x.details}>
          <div className={x.status}>
            <strong>{reply.title}</strong>
            <span>{reply.stopped}</span>
          </div>
          {reply.reply && (
            <div className={x.reply}>
              <strong>{t('handoff.reply')}</strong>
              <p>{reply.reply.text}</p>
            </div>
          )}
          {reply.asked && (
            <div className={x.request}>
              <strong>{t(`handoff.question.${reply.asked.kind}`)}</strong>
              <p>{t('handoff.link.asked')}</p>
            </div>
          )}
          {!reply.reply && !reply.asked && <p>{t('handoff.link.none')}</p>}
          <p className="small">{t('handoff.link.where')}</p>
          <p className="small">{t('handoff.until', { when: clock(reply.expires) })}</p>
        </div>
      </>
    );
  return (
    <>
      <h1>{t('handoff.link.title')}</h1>
      <p ref={told} tabIndex={-1} role="status">
        {state === 'asked' ? t('handoff.link.sent') : over ? t('handoff.link.ended') : t('handoff.link.once')}
      </p>
      {state === 'failed' && (
        <p role="alert" className="status err">
          {t('handoff.link.failed')}
        </p>
      )}
      <div className={x.actions}>
        {over && state !== 'asked' ? (
          <button
            className="btn ember"
            disabled={state === 'busy'}
            onClick={() => {
              press((signal) => askForLink(link, signal), 'asked');
            }}
          >
            {t('handoff.link.again')}
          </button>
        ) : (
          state !== 'asked' && (
            <button
              className="btn ember"
              disabled={state === 'busy'}
              onClick={() => {
                // With a key that has worked, only reading failed.
                press((signal) => (link.key ? readAgain(link, signal) : openLink(link, signal)), 'idle');
              }}
            >
              {t('handoff.link.open')}
            </button>
          )
        )}
      </div>
    </>
  );
}
