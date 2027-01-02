// @vitest-environment jsdom
// Emails about a private report: what is promised before sending, what the receipt says and changes, when a reply counts
// as seen, and what a mail's button opens in a browser that didn't send the report.
import { createHash } from 'node:crypto';
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import Reports from '../src/app/reports/page';
import { ReceiptPanel } from '../src/report/Receipt';
import { ContactField } from '../src/report/ContactField';
import { StoppedInstall } from '../src/report/CheckDetails';
import { drafts } from '../src/report/ReportForm';
import { ReportProblem } from '../src/report/ReportButtons';
import en from '../src/i18n/catalogs/kiln/en.json';
import { describeReport } from '../../../../gather/worker/public/kiln-report.mjs';
import privacy from '../../../../site/src/app/(site)/privacy/page.tsx?raw';
import { dropped, kept, openLink, readOffers, readShared, remember, submit, type MailLink, type Receipt, type ReportFacts, type Ticket } from '../src/report/handoff';

const created = Date.parse('2026-12-29T12:00:00Z'), day = 24 * 3600_000;
const ticket: Ticket = { id: 'a'.repeat(32), key: 'b'.repeat(64), frame: 'aqara-s1-plus', expires: created + 7 * day, last: created + 14 * day };
const base = { id: ticket.id, frame: ticket.frame, title: 'Kiln · aqara-s1-plus', body: 'Kiln stopped.\nTry · 2 tries', created, expires: ticket.expires, items: [] } as unknown as Receipt;
const token = ticket.id + 'c'.repeat(48);
const reply = { text: 'Try the cable of your phone.', at: created + 1 };

const realTick = setImmediate, realNow = Date.now; // hashing takes real time, whatever the pretend clock says
/** Waits for what happens after hashing, however busy the machine is. */
const until = async (done: () => unknown) => { for (const end = realNow() + 4000; !done() && realNow() < end;) await act(async () => { await new Promise((r) => { realTick(r); }); await vi.advanceTimersByTimeAsync(0); }); };
type Call = { path: string; method: string; body: Record<string, unknown> | undefined; key: string | null };
let calls: Call[] = [];
let answer: (call: Call) => Response;
/** What Gather says it does. Undefined: one from before that question. */
let offers: object | undefined;
const all = { week: true, month: true, confirms: true, mail: true }, none = { month: false, mail: false };
/** A report's id, from the key that opens it. */
const id = (key: string | null) => createHash('sha256').update(key!.replace('bearer ', '')).digest('hex').slice(0, 32);
const posted = () => calls.filter((c) => c.method === 'POST').map((c) => c.body);
const settle = () => act(async () => { await vi.advanceTimersByTimeAsync(0); });
const press = async (name: string | RegExp) => { fireEvent.click(screen.getByRole('button', { name })); await settle(); };

beforeEach(() => {
  vi.useFakeTimers({ now: created + 1000 });
  calls = [];
  offers = all;
  vi.stubGlobal('location', { origin: 'https://kiln.glassworks.dev', search: '', pathname: '/reports', hash: '' });
  vi.stubGlobal('fetch', vi.fn(async (url: string, init: RequestInit) => {
    const call = { path: url.replace('https://gather.glassworks.dev/kiln-reports/', ''), method: init.method ?? 'GET', body: init.body ? JSON.parse(String(init.body)) as Call['body'] : undefined, key: new Headers(init.headers).get('authorization') };
    if (call.path === 'offers') {
      expect([call.method, call.body, call.key]).toEqual(['GET', undefined, null]);
      return offers ? Response.json(offers) : new Response('{}', { status: 403 });
    }
    calls.push(call);
    return answer(call);
  }));
  vi.spyOn(history, 'replaceState').mockImplementation((_state, _title, url) => { const to = String(url); location.hash = to.includes('#') ? to.slice(to.indexOf('#')) : ''; });
});
afterEach(() => { drafts.clear(); kept.clear(); dropped.clear(); });
afterEach(() => { cleanup(); localStorage.clear(); sessionStorage.clear(); vi.unstubAllGlobals(); vi.restoreAllMocks(); vi.useRealTimers(); });

describe('before sending', () => {
  it('says who sees an address, and that we mail to it, only for a whole address', () => {
    const { rerender } = render(<ContactField mail value="" onChange={() => {}} />);
    const says = () => document.querySelector('.small')!.textContent;
    expect(says()).toMatch(/With an email address, you’ll get an email when we have your report and when we reply/);
    for (const name of ['robin', '@robin', 'robin@exam']) {
      rerender(<ContactField mail value={name} onChange={() => {}} />);
      expect(says()).not.toMatch(/We’ll email you/);
    }
    rerender(<ContactField mail value="robin@example.com" onChange={() => {}} />);
    expect(says()).toMatch(/We’ll email you here when we have your report and when we reply\. Your address is never public, and we delete it with the report\.$/);
    // The rest is on the privacy page, in a tab of its own: what was typed stays here.
    const more = screen.getByRole('link', { name: 'More about privacy' });
    expect([more.getAttribute('href'), more.getAttribute('target')]).toEqual(['https://www.glassworks.dev/privacy#report-emails', '_blank']);
    const page = privacy.replace(/\s+/g, ' ');
    for (const words of ['<li id="report-emails">', 'Anyone who can read the mailbox can read what we wrote', 'Resend sends these emails for us and keeps each one, with your address, for up to 30 days', 'of it and no attachments', 'keeps each one whole, with its attachments']) expect(page).toContain(words);
    rerender(<ContactField value="robin@example.com" onChange={() => {}} />); // no email service: who sees it, and no more
    expect(says()).toBe('Leave it blank to check for replies on your receipt.');
    expect(screen.queryByRole('link')).toBeNull();
  });

  it.each([['robin@example.com', 'de'], ['robin on Discord', undefined], [undefined, undefined]])('asks for a mail to %s: %s', async (contact, mail) => {
    answer = () => Response.json(base);
    const facts = { frame: ticket.frame, check: 'installStopped', copy: 'none', ...(contact ? { contact } : {}) } as ReportFacts;
    await submit(ticket, new AbortController().signal, facts, all, 'de');
    expect(posted()).toEqual([{ op: 'create', facts, keep: 'month', ...(mail ? { mail, confirm: true } : {}) }]);
  });

  const dialog = async () => {
    vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} });
    render(<><StoppedInstall frame="generic-android" log={['adb: Connected']} /><ReportProblem where={() => ''} browser={() => ''} /></>);
    fireEvent.click(screen.getByRole('button', { name: 'Report a problem' }));
    const says = () => screen.getByRole('dialog').textContent!;
    const look = () => { fireEvent.click(screen.getByRole('button', { name: 'Preview' })); const text = says(); fireEvent.click(screen.getByRole('button', { name: 'Edit report' })); return text; };
    const before = says() + look();
    await settle();
    fireEvent.change(screen.getByRole('textbox', { name: 'How can we reach you? (optional)' }), { target: { value: 'robin@example.com' } });
    const text = says() + look();
    fireEvent.click(screen.getByRole('button', { name: 'Preview' }));
    answer = () => new Response('{}', { status: 503 });
    fireEvent.click(screen.getByRole('button', { name: 'Send private report' }));
    await until(() => posted().length);
    return { before, text, sent: posted()[0] };
  };

  it('promises a month and an email once Gather says so, and asks for what it said', async () => {
    const { before, text, sent } = await dialog();
    expect(before).toMatch(/deleted 24 hours after/);
    expect(before).not.toMatch(/we can tell you|We’ll email/);
    expect(text).toMatch(/after a month without activity/);
    expect(text).toMatch(/We’ll email you here when we have your report and when we reply/);
    expect(sent).toMatchObject({ op: 'create', keep: 'month', mail: 'en' });
  });

  it.each([['a Gather from before the question', undefined], ['one that knows only a week', { week: true, mail: true }], ['an odd answer', { month: 'yes', mail: 1 }], ['no email service', { week: true, month: true, mail: false }]])('%s: only what holds is said and asked for', async (_name, says) => {
    offers = says;
    const { text, sent } = await dialog();
    const month = _name === 'no email service';
    expect(text).toMatch(month ? /after a month without activity/ : /deleted 24 hours after/);
    expect(text).not.toMatch(/email you|we can tell you|sent emails/);
    expect(sent).toEqual({ op: 'create', facts: expect.objectContaining({ contact: 'robin@example.com' }) as unknown, ...(month ? { keep: 'month' } : {}) });
  });

  it.each([
    ['a day and no email, from an earlier try', { expires: created + day }, [/are deleted .*don’t extend/, /No emails to robin@example.com/]],
    ['a week, but no more emails', { mail: 'off' }, [/up to two weeks in total/, /can’t send emails right now/]],
    ['a week and an email', { mail: 'on' }, [/up to two weeks in total/, /We’ll email you at robin@example.com/]],
  ] as [string, Partial<Receipt>, RegExp[]][])('the receipt says what Gather kept, whatever was offered before: %s', async (_name, kept, says) => {
    await dialog();
    answer = ({ method, key }) => method === 'POST' ? new Response('{}', { status: 409 }) : Response.json({ ...base, id: id(key), frame: 'generic-android', contact: 'robin@example.com', body: describeReport(posted()[0]!.facts as ReportFacts, en, '').body, ...kept });
    fireEvent.click(screen.getByRole('button', { name: 'Send private report' }));
    await until(() => screen.getByRole('dialog').textContent!.includes('We got your report'));
    const text = screen.getByRole('dialog').textContent;
    expect(text).toContain('We got your report');
    for (const words of says) expect(text).toMatch(words);
  });

  it('no answer at all promises nothing', async () => {
    const fetched = fetch;
    vi.stubGlobal('fetch', vi.fn((url: string, init: RequestInit) => url.endsWith('/offers') ? Promise.reject(new TypeError('offline')) : fetched(url, init)));
    expect(await readOffers(new AbortController().signal)).toEqual(none);
    expect((await dialog()).sent).not.toHaveProperty('keep');
  });
});

describe('the receipt', () => {
  const show = async (more: Partial<Receipt>) => {
    let now = { ...base, ...more };
    answer = ({ body }) => {
      if (body?.op === 'contact') now = { ...now, contact: body.contact as string | undefined, mail: body.mail ? 'on' : undefined };
      return Response.json(now);
    };
    remember(ticket);
    render(<ReceiptPanel ticket={ticket} initial={now} />);
    await settle();
  };

  it.each([
    ['on', /We’ll email you at robin@example.com/], ['sent', /We emailed robin@example.com/], ['failed', /didn’t go out/],
    ['refused', /We can’t email robin@example.com/], ['stopped', /No more emails/], ['off', /can’t send emails right now/],
  ] as const)('says what became of the emails: %s', async (mail, words) => {
    await show({ contact: 'robin@example.com', mail });
    expect(screen.getByText(words)).toBeTruthy();
    expect(!!screen.queryByRole('button', { name: 'Stop emails' })).toBe(mail === 'on' || mail === 'sent');
  });

  it('stops the emails and keeps the contact, and takes a new address', async () => {
    await show({ contact: 'robin@example.com', mail: 'on' });
    await press('Stop emails');
    expect(screen.getByText('No emails to robin@example.com. Check back here for replies.')).toBeTruthy();
    await press('Change');
    fireEvent.change(screen.getByRole('textbox'), { target: { value: ' kim@example.com ' } });
    await press('Save');
    expect(screen.getByText(/We’ll email you at kim@example.com/)).toBeTruthy();
    expect(posted()).toEqual([{ op: 'contact', contact: 'robin@example.com' }, { op: 'contact', contact: 'kim@example.com', mail: 'en', confirm: true }]);
  });

  it('says that a confirmation went out only when it did', async () => {
    await show({ contact: 'robin@example.com', mail: 'on', confirmed: true });
    expect(screen.getByText('We sent a confirmation to robin@example.com, and we’ll email you there when we reply.')).toBeTruthy();
    cleanup();
    offers = { week: true, month: true, confirms: true, mail: false };
    await show({ contact: 'robin@example.com' });
    expect(screen.getByText('We can’t send emails right now. Check back here for replies.')).toBeTruthy();
  });

  it.each([429, 500, 0])('says so when stopping or changing the address didn’t work: %s', async (status) => {
    await show({ contact: 'robin@example.com', mail: 'on' });
    const good = answer;
    const fail = () => { if (!status) throw new TypeError('offline'); return new Response('{}', { status }); };
    answer = (call) => call.method === 'POST' ? fail() : good(call);
    await press('Stop emails');
    expect(screen.getByRole('alert').textContent).toBe('That change wasn’t saved. Please try again in a minute.');
    expect(screen.getByText(/We’ll email you at robin@example.com/)).toBeTruthy();
    await press('Change');
    fireEvent.change(screen.getByRole('textbox'), { target: { value: 'kim@example.com' } });
    await press('Save');
    expect(screen.getByRole('alert').textContent).toMatch(/wasn’t saved/);
    expect(screen.getByRole<HTMLInputElement>('textbox').value).toBe('kim@example.com');
    // Saved after all, and only the answer got lost.
    answer = (call) => { if (call.method !== 'POST') return good(call); good(call); return fail(); };
    await press('Save');
    expect(screen.queryByRole('alert')).toBeNull();
    expect(screen.getByText(/We’ll email you at kim@example.com/)).toBeTruthy();
  });

  it('moves on to what took the place of the button that was used', async () => {
    await show({ contact: 'robin@example.com', mail: 'on' });
    const at = () => document.activeElement?.textContent;
    await press('Change');
    expect(document.activeElement).toBe(screen.getByRole('textbox'));
    await press('Cancel');
    expect(at()).toMatch(/We’ll email you at robin/);
    await press('Change');
    fireEvent.change(screen.getByRole('textbox'), { target: { value: 'kim@example.com' } });
    await press('Save');
    expect(at()).toMatch(/We’ll email you at kim/);
    await press('Stop emails');
    expect(at()).toBe('No emails to kim@example.com. Check back here for replies.');
    await press('Change');
    fireEvent.change(screen.getByRole('textbox'), { target: { value: '' } });
    await press('Save');
    expect(document.activeElement).toBe(screen.getByRole('textbox'));
  });

  it.each([
    ['nothing left', {}, undefined], ['a name', { contact: 'robin on Discord' }, 'How to reach you · robin on Discord'],
    ['a failed email', { contact: 'robin@example.com', mail: 'failed' }, /didn’t go out/], ['a refused address', { contact: 'robin@example.com', mail: 'refused' }, /We can’t email/],
    ['stopped emails', { contact: 'robin@example.com', mail: 'stopped' }, /No more emails/], ['emails off', { contact: 'robin@example.com', mail: 'off' }, /can’t send emails right now/],
  ] as [string, Partial<Receipt>, string | RegExp | undefined][])('offers no change of the contact while no emails go out: %s', async (_name, more, says) => {
    offers = { week: true, mail: false };
    await show(more);
    if (says) expect(screen.getByText(says)).toBeTruthy();
    expect(screen.queryByRole('textbox')).toBeNull();
    for (const name of ['Change', 'Save', 'Stop emails']) expect(screen.queryByRole('button', { name })).toBeNull();
  });

  it('an older Gather takes a changed address too, and nobody is told of a confirmation it doesn’t send', async () => {
    for (offers of [undefined, { week: true, mail: true }]) {
      calls = [];
      await show({ contact: 'robin@example.com', mail: 'on' });
      await press('Change');
      const says = () => document.querySelector('.field .small')?.textContent;
      expect(says()).toBe('We’ll email our reply here. Your address is never public, and we delete it with the report.');
      fireEvent.change(screen.getByRole('textbox'), { target: { value: '' } });
      expect(says()).toMatch(/^With an email address, you’ll get an email when we reply\./);
      fireEvent.change(screen.getByRole('textbox'), { target: { value: 'kim@example.com' } });
      const before = answer;
      // It refuses what it doesn't know.
      answer = (call) => (call.body && 'confirm' in call.body ? new Response('{}', { status: 409 }) : before(call));
      await press('Save');
      expect(posted()).toEqual([{ op: 'contact', contact: 'kim@example.com', mail: 'en' }]);
      expect(screen.getByText(/We’ll email you at kim@example.com/)).toBeTruthy();
      cleanup();
    }
  });

  it('can stop emails that go out, whatever became of the question about offers', async () => {
    offers = undefined;
    await show({ contact: 'robin@example.com', mail: 'sent' });
    await press('Stop emails');
    expect(posted()).toEqual([{ op: 'contact', contact: 'robin@example.com' }]);
  });

  it('shows what is saved now when the contact was changed somewhere else meanwhile', async () => {
    await show({ contact: 'robin@example.com', mail: 'on' });
    const good = answer;
    answer = (call) => call.method === 'POST' ? new Response('{}', { status: 409 }) : Response.json({ ...base, contact: 'new@example.com', mail: 'on' });
    await press('Change');
    fireEvent.change(screen.getByRole('textbox'), { target: { value: 'kim@example.com' } });
    await press('Save');
    expect(screen.getByRole('alert').textContent).toBe('This was changed somewhere else meanwhile. Here’s what’s saved now.');
    expect(screen.queryByRole('textbox')).toBeNull();
    expect(screen.getByText(/We’ll email you at new@example.com/)).toBeTruthy();
    answer = good;
    await press('Stop emails');
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('adds a name later without a promise, and keeps what was typed when it is refused', async () => {
    await show({});
    const fill = (value: string) => { fireEvent.change(screen.getByRole('textbox'), { target: { value } }); };
    expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Save' }).disabled).toBe(true);
    const good = answer;
    answer = () => Response.json({ field: 'contact' }, { status: 400 });
    fill('robin on Discord');
    await press('Save');
    expect(screen.getByRole('alert').textContent).toMatch(/special characters/);
    expect(screen.getByRole<HTMLInputElement>('textbox').value).toBe('robin on Discord');
    fill('robin on Discor');
    expect(screen.queryByRole('alert')).toBeNull();
    fill('robin on Discord');
    answer = good;
    await press('Save');
    expect(posted().at(-1)).toEqual({ op: 'contact', contact: 'robin on Discord' });
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('a reply that arrives in an open tab counts as seen once someone is there', async () => {
    await show({ contact: 'robin@example.com', mail: 'on' });
    answer = () => Response.json({ ...base, contact: 'robin@example.com', mail: 'on', reply });
    await act(async () => { await vi.advanceTimersByTimeAsync(20_000); });
    expect(screen.getByText(reply.text)).toBeTruthy();
    expect(posted()).toEqual([]);
    fireEvent.pointerMove(window);
    fireEvent.pointerMove(window);
    await settle();
    expect(posted()).toEqual([{ op: 'seen', at: reply.at }]);
  });

  it('says again that a reply was seen when that didn’t reach Gather, but not with every move', async () => {
    await show({ contact: 'robin@example.com', mail: 'on', reply });
    const good = answer;
    answer = (call) => { if (call.method === 'POST') throw new TypeError('offline'); return good(call); };
    const moves = async () => { for (let i = 0; i < 5; i++) { fireEvent.pointerMove(window); await settle(); } };
    await moves();
    expect(posted()).toHaveLength(1);
    answer = good;
    // Nobody is there: an open tab alone says nothing.
    await act(async () => { await vi.advanceTimersByTimeAsync(60_000); });
    expect(posted()).toHaveLength(1);
    await moves();
    expect(posted()).toEqual([{ op: 'seen', at: reply.at }, { op: 'seen', at: reply.at }]);
    await act(async () => { await vi.advanceTimersByTimeAsync(60_000); });
    await moves();
    expect(posted()).toHaveLength(2);
  });

  it('a reply counts as seen also when the last email failed, because a later one may still go out', async () => {
    await show({ contact: 'robin@example.com', mail: 'failed', reply });
    fireEvent.pointerMove(window);
    await settle();
    expect(posted()).toEqual([{ op: 'seen', at: reply.at }]);
  });

  it('a reply someone asked for counts at once, and without emails nothing is sent', async () => {
    await show({ contact: 'robin@example.com', mail: 'sent' });
    answer = () => Response.json({ ...base, contact: 'robin@example.com', mail: 'sent', reply });
    await press('Check for replies');
    expect(posted()).toEqual([{ op: 'seen', at: reply.at }]);
    cleanup();
    calls = [];
    await show({ reply });
    fireEvent.pointerMove(window);
    await settle();
    expect(posted()).toEqual([]);
  });

  it('shows what was answered by email between our replies, and says the newest was seen', async () => {
    await show({
      contact: 'robin@example.com', mail: 'sent', reply: { ...reply, at: created + 3 }, request: undefined,
      messages: [
        { id: 'a', from: 'team', at: created, text: 'Our first reply' },
        { id: 'b', from: 'owner', at: created + 1, text: '<b>My answer</b>\nline two', cut: true, files: 2 },
        { id: 'c', from: 'owner', at: created + 2, files: 1 },
      ],
    });
    const text = document.body.textContent;
    const order = ['Our first reply', 'Your answer by email', '<b>My answer</b>\nline two', 'Only the beginning was kept.', '2 attachments weren’t kept', '1 attachment wasn’t kept', reply.text];
    expect(order.map((part) => text.indexOf(part))).toEqual(order.map((part) => text.indexOf(part)).sort((a, b) => a - b));
    for (const part of order) expect(text).toContain(part);
    cleanup();
    calls = [];
    // A question after our reply: that is what they have to have seen.
    const request = { id: '0'.repeat(8) + '-0000-4000-8000-' + '0'.repeat(12), kind: 'logo' as const, at: reply.at + 5 };
    await show({ contact: 'robin@example.com', mail: 'sent', reply, request });
    fireEvent.pointerMove(window);
    await settle();
    expect(posted()).toEqual([{ op: 'seen', at: request.at }]);
  });

  it('shows an answer by email below the reply it came after', async () => {
    const texts = () => ['First reply', reply.text, 'My answer'].map((part) => document.body.textContent.indexOf(part));
    await show({
      contact: 'robin@example.com', mail: 'sent', reply, request: undefined,
      messages: [{ id: 'a', from: 'team', at: created, text: 'First reply' }, { id: 'b', from: 'owner', at: reply.at + 1, text: 'My answer' }],
    });
    expect(texts().every((at) => at >= 0)).toBe(true);
    expect(texts()).toEqual(texts().sort((a, b) => a - b));
    cleanup();
    // A Gather from before answers has no list of messages.
    await show({ reply, request: undefined });
    expect(screen.getByText(reply.text)).toBeTruthy();
  });

  it('says a boot image is gone after its day', async () => {
    await show({ items: [{ id: 'x', kind: 'boot', at: created, size: 4096, gone: true }] });
    expect(screen.getByText('Deleted 24 hours after you sent it')).toBeTruthy();
  });
});

describe('the button in a mail', () => {
  const shared = { id: ticket.id, frame: ticket.frame, title: base.title, stopped: 'Kiln stopped.', created, expires: ticket.expires, reply };
  const visit = async () => { location.hash = '#open=' + token; render(<Reports />); await settle(); };

  it('uses nothing up until it is pressed, then reads with a key of this browser', async () => {
    answer = () => Response.json(shared);
    await visit();
    expect(calls).toEqual([]);
    expect(location.hash).toBe('');
    await press('Open the report');
    expect(screen.getByText(reply.text)).toBeTruthy();
    expect(screen.getByText(/on another device/)).toBeTruthy();
    expect(document.activeElement).toBe(screen.getByRole('heading', { name: 'Your Kiln report' }));
    expect(calls).toMatchObject([{ path: 'link', method: 'POST', body: { token } }]);
    expect(calls[0]!.key).toMatch(/^bearer [a-f0-9]{64}$/);
    // The same mail again, in the same browser: its own key, and the link stays out of it.
    cleanup();
    const { key } = calls[0]!;
    calls = [];
    await visit();
    expect(calls).toMatchObject([{ path: 'link', method: 'GET', key }]);
    expect(screen.getByText(reply.text)).toBeTruthy();
  });

  it('keeps no more than its own key, and only while the reply can be there', async () => {
    const kept = () => Object.entries({ ...localStorage }).filter(([name]) => name.startsWith('kiln:shared-reply:')) as [string, string][];
    answer = () => Response.json(shared);
    await visit();
    await press('Open the report');
    expect(kept()).toHaveLength(1);
    expect(kept()[0]![1]).not.toContain(token.slice(32));
    // Gather says it's over.
    cleanup();
    answer = () => new Response('{}', { status: 410 });
    await visit();
    expect(kept()).toEqual([]);
    expect(screen.getByRole('button', { name: 'Email me a new link' })).toBeTruthy();
    // Nobody asked again before the last day.
    cleanup();
    answer = () => Response.json(shared);
    await visit();
    await press('Open the report');
    cleanup();
    localStorage.setItem('kiln:shared-reply:' + 'd'.repeat(32), '{damaged');
    vi.setSystemTime(created + 14 * day);
    location.hash = '';
    render(<Reports />);
    await settle();
    expect(kept()).toEqual([]);
  });

  it('tries a lost answer again with the same key', async () => {
    answer = () => { throw new TypeError('offline'); };
    await visit();
    await press('Open the report');
    expect(screen.getByRole('alert').textContent).toMatch(/Check your connection/);
    answer = () => Response.json(shared);
    await press('Open the report');
    expect(calls[1]!.key).toBe(calls[0]!.key);
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('still opens the reply after a reload when Gather’s answer got lost', async () => {
    let reader: string | null = null;
    // As a Gather from before 2027: the first key that uses the link is the only one that reads.
    answer = ({ method, key }) => {
      if (method === 'POST') reader ??= key;
      return key === reader ? Response.json(shared) : new Response('{}', { status: 410 });
    };
    const good = answer;
    answer = (call) => { good(call); throw new TypeError('offline'); };
    await visit();
    await press('Open the report');
    expect(screen.getByRole('alert').textContent).toMatch(/Check your connection/);
    cleanup();
    answer = good;
    calls = [];
    await visit();
    // It isn't known whether that key works, so nothing is asked before the button.
    expect(calls).toEqual([]);
    await press('Open the report');
    expect(calls).toMatchObject([{ method: 'POST', body: { token }, key: reader }]);
    expect(screen.getByText(reply.text)).toBeTruthy();
    // From now on it is this browser's key like any other, and the only one kept.
    expect(Object.keys({ ...localStorage }).filter((name) => name.startsWith('kiln:shared-reply'))).toHaveLength(1);
    cleanup();
    calls = [];
    await visit();
    expect(calls).toMatchObject([{ method: 'GET', key: reader }]);
  });

  it('the key from an older mail works until a newer link did', async () => {
    const newer = ticket.id + 'd'.repeat(48);
    const go = async (link: string) => { cleanup(); calls = []; location.hash = '#open=' + link; render(<Reports />); await settle(); };
    answer = () => Response.json(shared);
    await go(token);
    await press('Open the report');
    const { key } = calls[0]!;
    answer = () => { throw new TypeError('offline'); };
    await go(newer);
    await press('Open the report');
    expect(calls[0]!.key).not.toBe(key);
    answer = () => Response.json(shared);
    await go(token);
    expect(calls).toMatchObject([{ method: 'GET', key }]);
    await go(newer);
    await press('Open the report');
    await go(token);
    expect(calls).toEqual([]);
  });

  it('reads again with its own key when reading failed, and leaves the link alone', async () => {
    answer = () => Response.json(shared);
    await visit();
    await press('Open the report');
    cleanup();
    calls = [];
    answer = () => { throw new TypeError('offline'); };
    await visit();
    expect(screen.getByRole('alert').textContent).toMatch(/Check your connection/);
    // By now the link itself is over.
    answer = ({ method }) => method === 'POST' ? new Response('{}', { status: 410 }) : Response.json(shared);
    await press('Open the report');
    expect(screen.getByText(reply.text)).toBeTruthy();
    expect(calls.map((c) => c.method)).toEqual(['GET', 'GET']);
  });

  it('uses the link again when Gather has forgotten this browser', async () => {
    answer = () => Response.json(shared);
    await visit();
    await press('Open the report');
    cleanup();
    const old = calls[0]!.key;
    calls = [];
    answer = ({ method }) => method === 'GET' ? new Response('{}', { status: 410 }) : Response.json(shared);
    await visit();
    expect(screen.getByText(reply.text)).toBeTruthy();
    expect(calls).toMatchObject([{ method: 'GET', key: old }, { method: 'POST', body: { token } }]);
    expect(calls[1]!.key).not.toBe(old);
  });

  it('offers a new link when this one has ended, and never asks for an address', async () => {
    answer = ({ path }) => path === 'link/again' ? new Response(null, { status: 202 }) : new Response('{}', { status: 410 });
    await visit();
    await press('Open the report');
    expect(screen.queryByRole('textbox')).toBeNull();
    await press('Email me a new link');
    expect(calls.at(-1)).toMatchObject({ path: 'link/again', body: { id: ticket.id }, key: null });
    expect(document.activeElement).toBe(screen.getByText('If we can send a new link, it’ll arrive by email. That can take a while.'));
  });

  it('can ask for a new link again when asking failed, and doesn’t go back to the ended one', async () => {
    let again: () => Response = () => new Response('{}', { status: 429 });
    answer = ({ path }) => path === 'link/again' ? again() : new Response('{}', { status: 410 });
    await visit();
    await press('Open the report');
    const ended = 'This link has ended, and the report may be gone too. If it’s still there, we may be able to email a new link to the address saved with it.';
    for (const next of [() => { throw new TypeError('offline'); }, () => new Response(null, { status: 202 })]) {
      await press('Email me a new link');
      expect(screen.getByRole('alert').textContent).toMatch(/try again/);
      expect(screen.getByText(ended)).toBeTruthy();
      expect(screen.queryByRole('button', { name: 'Open the report' })).toBeNull();
      again = next;
    }
    await press('Email me a new link');
    expect(screen.queryByRole('alert')).toBeNull();
    expect(screen.getByText('If we can send a new link, it’ll arrive by email. That can take a while.')).toBeTruthy();
    expect(screen.queryByRole('button')).toBeNull();
    expect(calls.map((c) => c.path).slice(1)).toEqual(['link/again', 'link/again', 'link/again']);
  });

  it('shows a question, to be answered where the report came from', async () => {
    answer = () => Response.json({ ...shared, reply: undefined, asked: { kind: 'logo', at: created } });
    await visit();
    await press('Open the report');
    expect(screen.getByText('Is there a second startup logo?')).toBeTruthy();
    expect(screen.queryByRole('button')).toBeNull();
  });

  it('opens the full receipt in the browser that sent the report, and leaves the link unused', async () => {
    remember(ticket);
    answer = () => Response.json({ ...base, reply });
    await visit();
    expect(screen.getByText(reply.text)).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Delete report' })).toBeTruthy();
    expect(calls.every((c) => c.path === 'mine')).toBe(true);
  });

  it('stays open after a reload in this tab via sessionStorage without #shared=, and only until the link ends', async () => {
    const ends = Date.now() + 40 * 60_000; // before the tab's own hour is over
    const shortShared = { ...shared, expires: ends };
    const replaceSpy = vi.spyOn(history, 'replaceState');
    answer = () => Response.json(shortShared);
    await visit();
    expect(location.hash).toBe('');
    await press('Open the report');
    const key = calls.at(0)?.key;
    expect(key).toBeTruthy();
    expect(screen.getByText(reply.text)).toBeTruthy();
    // No #shared= or token in the address, history, localStorage or sessionStorage.
    expect(location.hash).toBe('');
    for (const [, , url] of replaceSpy.mock.calls) {
      expect(String(url ?? '')).not.toContain(token.slice(32));
      expect(String(url ?? '')).not.toContain('#shared=');
    }
    for (const value of [...Object.values({ ...localStorage }), ...Object.values({ ...sessionStorage })]) {
      expect(value).not.toContain(token.slice(32));
    }
    // Reload the same tab: sessionStorage keeps the id and reader key.
    cleanup();
    calls = [];
    render(<Reports />);
    await settle();
    expect(calls).toMatchObject([{ path: 'link', method: 'GET', key }]);
    expect(screen.getByText(reply.text)).toBeTruthy();
    // Another tab has no sessionStorage and sees no list of opened replies and no "ended" button.
    const tabSaved = sessionStorage.getItem('kiln:shared-reply:tab') ?? '';
    sessionStorage.clear();
    cleanup();
    calls = [];
    render(<Reports />);
    await settle();
    expect(calls).toEqual([]);
    expect(screen.queryByText(reply.text)).toBeNull();
    expect(screen.queryByRole('link', { name: /Aqara S1 Plus/i })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Email me a new link' })).toBeNull();
    expect(screen.getByText(/There are no active reports in this browser/)).toBeTruthy();
    // Back in the original tab: still works right before the link's own expiry, and clears right after without showing "ended".
    sessionStorage.setItem('kiln:shared-reply:tab', tabSaved);
    cleanup();
    calls = [];
    vi.setSystemTime(ends - 60_000);
    render(<Reports />);
    await settle();
    expect(calls).toMatchObject([{ path: 'link', method: 'GET', key }]);
    expect(screen.getByText(reply.text)).toBeTruthy();
    cleanup();
    calls = [];
    vi.setSystemTime(ends + 1);
    render(<Reports />);
    await settle();
    expect(calls).toEqual([]);
    expect(sessionStorage.getItem('kiln:shared-reply:tab')).toBeNull();
    expect(localStorage.getItem('kiln:shared-reply:' + ticket.id)).toBeNull();
    expect(screen.queryByRole('button', { name: 'Email me a new link' })).toBeNull();
    expect(screen.getByText(/There are no active reports in this browser/)).toBeTruthy();
  });

  it('a reload shows the reply for an hour after it was last read, then the normal page', async () => {
    const minute = 60_000;
    answer = () => Response.json(shared);
    await visit();
    await press('Open the report');
    const reload = async (at: number) => {
      cleanup();
      calls = [];
      vi.setSystemTime(at);
      render(<Reports />);
      await settle();
    };
    const opened = Date.now();
    await reload(opened + 59 * minute);
    expect(calls).toMatchObject([{ path: 'link', method: 'GET' }]);
    expect(screen.getByText(reply.text)).toBeTruthy();
    // That reading counts anew.
    await reload(opened + (59 + 59) * minute);
    expect(screen.getByText(reply.text)).toBeTruthy();
    await reload(opened + (59 + 59 + 61) * minute);
    expect(calls).toEqual([]);
    expect(screen.queryByText(reply.text)).toBeNull();
    expect(screen.queryByText(/This link has ended/)).toBeNull();
    expect(screen.queryByRole('button', { name: 'Email me a new link' })).toBeNull();
    expect(screen.getByText(/There are no active reports in this browser/)).toBeTruthy();
    expect(sessionStorage.getItem('kiln:shared-reply:tab')).toBeNull();
  });

  it('reading a reply doesn’t bring back a key that was forgotten in another tab', async () => {
    answer = () => Response.json(shared);
    await visit();
    await press('Open the report');
    const saved = 'kiln:shared-reply:' + ticket.id;
    const { key } = JSON.parse(localStorage.getItem(saved) ?? '{}') as { key?: string };
    expect(key).toBeTruthy();
    await readShared({ id: ticket.id, token, key }, new AbortController().signal);
    expect(localStorage.getItem(saved)).toContain(key);
    // "Forget all" in the other tab.
    localStorage.removeItem(saved);
    await readShared({ id: ticket.id, token, key }, new AbortController().signal);
    expect(localStorage.getItem(saved)).toBeNull();
  });

  it('a wrong or expired key on reload shows ended once, then returns to no link on the next reload', async () => {
    answer = () => Response.json(shared);
    await visit();
    await press('Open the report');
    // Gather turns the browser's key away (410): drops it from both storages and shows the ended state.
    cleanup();
    calls = [];
    answer = () => new Response('{}', { status: 410 });
    render(<Reports />);
    await settle();
    expect(calls).toMatchObject([{ path: 'link', method: 'GET' }]);
    expect(localStorage.getItem('kiln:shared-reply:' + ticket.id)).toBeNull();
    expect(sessionStorage.getItem('kiln:shared-reply:tab')).toBeNull();
    expect(screen.getByText(/This link has ended/)).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Email me a new link' })).toBeTruthy();
    // Reloading again after the key is gone shows the normal no-link page, never "ended" with a mail button.
    cleanup();
    calls = [];
    render(<Reports />);
    await settle();
    expect(calls).toEqual([]);
    expect(screen.queryByRole('button', { name: 'Email me a new link' })).toBeNull();
    expect(screen.getByText(/There are no active reports in this browser/)).toBeTruthy();
  });

  it('keeps the latest of two links opened in the same tab, and Forget all clears it too', async () => {
    const secondId = 'e'.repeat(32);
    const secondToken = secondId + 'f'.repeat(48);
    const secondShared = { id: secondId, frame: 'sonoff-nspanel-pro-120', title: 'Kiln · sonoff-nspanel-pro-120', stopped: 'Kiln stopped.', created, expires: ticket.expires, reply: { text: 'Second reply text.', at: created + 2 } };
    const byKey = new Map<string, typeof shared>();
    answer = ({ method, body, key }) => {
      if (method === 'POST') {
        const next = body?.token === token ? shared : secondShared;
        byKey.set(key ?? '', next);
        return Response.json(next);
      }
      const found = byKey.get(key ?? '');
      return found ? Response.json(found) : new Response('{}', { status: 410 });
    };
    await visit();
    await press('Open the report');
    expect(screen.getByText(reply.text)).toBeTruthy();
    cleanup();
    location.hash = '#open=' + secondToken;
    render(<Reports />);
    await settle();
    await press('Open the report');
    expect(screen.getByText('Second reply text.')).toBeTruthy();
    // Reloading keeps the second one open, with no #shared= in the address.
    cleanup();
    render(<Reports />);
    await settle();
    expect(location.hash).toBe('');
    expect(screen.getByText('Second reply text.')).toBeTruthy();
    // With an own report saved, "Forget all" clears both localStorage shared keys and the tab's sessionStorage key.
    const ownTicket: Ticket = { id: '9'.repeat(32), key: '8'.repeat(64), frame: 'aqara-s1-plus', expires: created + 7 * day };
    remember(ownTicket);
    cleanup();
    location.hash = '#' + ownTicket.id;
    answer = () => Response.json({ ...base, id: ownTicket.id });
    render(<Reports />);
    await settle();
    fireEvent.click(screen.getByRole('link', { name: 'All reports in this browser' }));
    location.hash = '';
    cleanup();
    sessionStorage.setItem('kiln:shared-reply:tab', JSON.stringify({ id: secondId, key: '7'.repeat(64), until: ticket.expires }));
    // Navigate via All reports link from the shared view so the tab returns to the own list, then Forget all.
    answer = () => Response.json(secondShared);
    render(<Reports />);
    await settle();
    fireEvent.click(screen.getByRole('link', { name: 'All reports in this browser' }));
    await settle();
    // Put a tab key back to prove Forget all itself clears sessionStorage as well as localStorage.
    sessionStorage.setItem('kiln:shared-reply:tab', JSON.stringify({ id: secondId, key: '7'.repeat(64), until: ticket.expires }));
    await press('Forget all on this computer');
    await press('Forget all on this computer');
    expect(sessionStorage.getItem('kiln:shared-reply:tab')).toBeNull();
    expect(Object.keys({ ...localStorage }).filter((name) => name.startsWith('kiln:shared-reply:'))).toEqual([]);
  });

  it('stores nothing when an open or read is aborted in flight', async () => {
    let finish!: () => void;
    const origFetch = fetch;
    vi.stubGlobal('fetch', vi.fn((url: string, init: RequestInit) => {
      if (!String(url).endsWith('/link')) return origFetch(url, init);
      return new Promise<Response>((resolve) => {
        finish = () => { resolve(Response.json(shared)); };
      });
    }));
    const openAc = new AbortController();
    const link: MailLink = { id: ticket.id, token };
    const p1 = openLink(link, openAc.signal);
    openAc.abort();
    finish();
    await p1;
    expect(sessionStorage.getItem('kiln:shared-reply:tab')).toBeNull();
    expect(localStorage.getItem('kiln:shared-reply:' + ticket.id)).toBeNull();
    expect(location.hash).toBe('');

    const readAc = new AbortController();
    const link2: MailLink = { id: ticket.id, key: 'b'.repeat(64) };
    const p2 = readShared(link2, readAc.signal);
    readAc.abort();
    finish();
    await p2;
    expect(sessionStorage.getItem('kiln:shared-reply:tab')).toBeNull();
    expect(localStorage.getItem('kiln:shared-reply:' + ticket.id)).toBeNull();
    expect(location.hash).toBe('');
  });

  it('takes nothing else for a link', async () => {
    for (const hash of ['#open=' + token.slice(1), '#open=' + token + '0', '#open=', '#shared=', '#shared=' + ticket.id, '#shared=' + ticket.id.slice(1), '#shared=' + token, '#' + ticket.id]) {
      location.hash = hash;
      render(<Reports />);
      await settle();
      expect(screen.queryByRole('button', { name: 'Open the report' })).toBeNull();
      expect(screen.queryByRole('button', { name: 'Email me a new link' })).toBeNull();
      cleanup();
    }
  });
});
