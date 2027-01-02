// @vitest-environment jsdom
// @vitest-environment-options { "url": "http://127.0.0.1:5174/dahua-vth5341g" }
// The read-only check of an unknown panel version, as its owner meets it: from Connect to a sent report. The real session,
// flow, WebUSB code, page and form, with a made-up 2020 panel on a simulated port and a stand-in for Gather.
import { Blob as NodeBlob } from 'node:buffer';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AssetError, readBackupZip, webRockUsbMaskrom } from '@glassworks/kiln-core';
import { READ_COMMANDS } from '@glassworks/rockusb';
import { VTH_LAYOUT, vthRecipe } from '@glassworks/dahua-vth5341g-installer';
import { madeUpPatch, unknownPanel } from '@glassworks/dahua-vth5341g-installer/unknown-version';
import { kilnFrame } from '@glassworks/dahua-vth5341g-installer/kiln';
import { redact } from '../../../../tools/remote-bench/policy.mjs';
import { longestNote } from '../../../../gather/worker/public/kiln-report.mjs';
import { drafts } from '../src/report/ReportForm';
import { stopHere } from '../src/report/stopHere';
import { forgetTries } from '../src/report/tries';
import { checkNote } from '../src/report/checkNote';
import { Session, type SessionDeps } from '../src/wizard/session';
import { Wizard } from '../src/wizard/Wizard';
import { MaskromPort } from './maskrom-port';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

const WASM = new Uint8Array(readFileSync(join(__dirname, '../../../packages/bootpatch/src/wasm/bootpatch.wasm')));
const sent: { facts: { note: string; contact?: string; browser?: string } }[] = [];
const sessions: Session[] = [];
beforeEach(() => {
  sent.length = 0;
  localStorage.clear();
  forgetTries();
  drafts.clear();
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: q.includes('reduce'), media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
  vi.spyOn(console, 'error').mockImplementation(() => {});
  vi.stubGlobal('fetch', async (url: string, init: RequestInit = {}) => {
    if (String(url).endsWith('.wasm')) return new Response(WASM);
    if (String(url).endsWith('/offers')) return Response.json({ week: true, month: true, every: true, confirms: true, mail: true });
    if (!String(url).includes('/kiln-reports')) return new Response(null, { status: 204 });
    const body = JSON.parse(String(init.body)) as { op: string; facts: (typeof sent)[number]['facts'] & { frame: string; check: string } };
    const key = (new Headers(init.headers).get('authorization') ?? '').slice(7);
    const id = [...new Uint8Array(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(key)))].map((x) => x.toString(16).padStart(2, '0')).join('').slice(0, 32);
    if (body.op === 'create') sent.push(body);
    return Response.json({ id, reference: 'K-7F3R9Q', frame: body.facts.frame, check: body.facts.check, copy: 'none', title: 'Kiln', body: '', note: body.facts.note, items: [], created: Date.now(), expires: Date.now() + 30 * 86_400_000 }, { status: 201 });
  });
});
afterEach(() => { cleanup(); for (const s of sessions.splice(0)) s.close(); vi.unstubAllGlobals(); vi.restoreAllMocks(); });

const wait = (ms = 5) => act(() => new Promise((r) => { setTimeout(r, ms); }));
const until = async (done: () => unknown, ms = 8_000) => { const end = Date.now() + ms; while (!done() && Date.now() < end) await wait(); expect(done()).toBeTruthy(); };
const button = (name: string) => screen.queryByRole<HTMLButtonElement>('button', { name });
const press = async (name: string) => { const b = button(name); expect(b, name).toBeTruthy(); await act(async () => { fireEvent.click(b!); await Promise.resolve(); }); };

async function refused(deps: object = {}, odd: Parameters<typeof unknownPanel>[0] = {}) {
  const panel = await unknownPanel(odd);
  const port = new MaskromPort(panel.device, 'loader', { remembers: true });
  let picker: () => Promise<USBDevice> = async () => port.device;
  const picks = vi.fn(() => picker());
  Object.defineProperty(navigator, 'usb', { configurable: true, get: () => ({ ...port.usb, requestDevice: picks }) });
  const usb = webRockUsbMaskrom(VTH_LAYOUT);
  const saved: { name: string; blob: Blob }[] = [];
  const session = new Session({
    recipe: vthRecipe(), frame: kilnFrame, simulated: false,
    devices: { knownFastboot: usb.knownInstaller, requestFastboot: usb.requestInstaller, knownAdb: async () => undefined, requestAdb: () => new Promise(() => {}) },
    requestFel: (before?: () => Promise<void>) => usb.requestLoader(before), requestReader: usb.requestReader, versionPatch: madeUpPatch,
    asset: async () => new Uint8Array(4), hasAsset: async () => false,
    backups: { save: async () => {}, files: async () => [], original: async () => undefined },
    loadKey: async () => ({ publicKey: 'QAAAAtest kiln@test' }), openTab: () => null, confirm: () => true, download: (name: string, blob: Blob) => { saved.push({ name, blob }); }, ...deps,
  } as unknown as SessionDeps);
  sessions.push(session);
  render(<Wizard session={session} frame={kilnFrame} base="/dahua-vth5341g" />);
  await act(async () => { void session.connectFel(); await Promise.resolve(); });
  await until(() => session.store.state.screen === 'error');
  return { session, port, picks, saved, pick: (p: typeof picker) => { picker = p; } };
}

describe('the check of a version Kiln doesn\'t know', () => {
  it('from the refusal to a sent report: a pick, progress, save first, all of it shown, then sent with its number', async () => {
    const b = await refused();
    const before = b.port.seen.length;
    expect(screen.getByRole('alert').textContent).toContain('It only reads and writes nothing. It usually takes a few minutes');
    expect(b.picks).toHaveBeenCalledTimes(1);
    await press('Check this version');
    expect(b.picks).toHaveBeenCalledTimes(2); // the person says which panel, every time
    await until(() => screen.queryByRole('progressbar'));
    expect(screen.getByRole('heading', { level: 1 }).textContent).toBe('Kiln is looking at your panel');
    expect(document.activeElement).toBe(screen.getByRole('heading', { level: 1 })); // what was pressed is gone, so this is read out
    expect(screen.getByRole('progressbar').getAttribute('aria-valuetext')).toMatch(/^Reading its startup software, \d+%$/);
    const seen = new Set<string>();
    await until(() => { const bar = screen.queryByRole('progressbar'); if (bar) seen.add(bar.getAttribute('aria-valuetext')!); return screen.queryByText('The report is ready'); });
    expect(seen.size).toBeGreaterThan(1);
    expect(document.activeElement?.textContent).toBe('The report is ready');

    // saving comes first, and is the page's one strong button until it is done
    const steps = screen.getAllByRole('listitem').filter((li) => /\*?(Save your|Send the)/.test(li.textContent));
    expect(steps[0]!.textContent).toContain("Save your panel's startup software.");
    expect(steps[1]!.textContent).toMatch(/Send the report\..*it gets a number/);
    expect(steps[1]!.textContent).toContain('serial numbers and personal details it recognizes, so have a quick look'); // no promise: a name nobody knows is quoted
    expect(button('Save it')!.className).toContain('ember');
    expect(button('See the report')!.className).not.toContain('ember');
    await press('Save it');
    await until(() => button('Save it again'));
    expect(button('See the report')!.className).toContain('ember');
    expect(b.saved[0]!.name).toMatch(/^dahua-vth5341g-backup-\d{8}-\d{6}\.zip$/);
    const bytes = await new Promise<ArrayBuffer>((done) => { const r = new FileReader(); r.onload = () => { done(r.result as ArrayBuffer); }; r.readAsArrayBuffer(b.saved[0]!.blob); });
    const zip = await readBackupZip(new NodeBlob([new Uint8Array(bytes)]) as unknown as Blob);
    expect([...zip.files.keys()].sort()).toEqual(['boot', 'gpt']);
    expect(zip.files.get('boot')).toHaveLength(32 * 1024 * 1024);

    await press('See the report');
    const sheet = () => within(screen.getByRole('dialog'));
    // what Kiln found stands by itself, and the person's own field is empty
    expect(sheet().getByRole('region', { name: 'What Kiln found' }).textContent).toContain('Dry run: fits');
    for (const field of sheet().getAllByRole<HTMLTextAreaElement>('textbox')) expect(field.value).toBe('');
    fireEvent.change(sheet().getByLabelText('How can we reach you? (optional)'), { target: { value: 'robin@example.com' } });
    await press('Preview');
    const shown = document.querySelector('.report-parts')!.textContent;
    for (const word of ['has lamy.debug.adbshell.enable: no', "Undo's comparison match", 'robin@example.com', 'sha256:']) expect(shown).toContain(word);
    expect(sent).toEqual([]);
    await until(() => !button('Send private report')?.disabled);
    await press('Send private report');
    await until(() => screen.queryByText('We got your report'));
    expect(screen.getByRole('dialog').textContent).toContain('K-7F3R9Q');
    const { facts } = sent[0]!;
    expect(facts).toMatchObject({ frame: 'dahua-vth5341g', check: 'layout', contact: 'robin@example.com' });
    expect(shown).toContain(facts.note); // what was shown is what was sent, and nothing had to be typed
    expect(facts.note.length).toBeLessThanOrEqual(longestNote);
    expect(facts.note).not.toMatch(/SECRET|\[redacted\]|\[address\]/);

    // and the panel only ever heard questions
    const names = b.port.seen.slice(before).map((s) => s.replace('loader ', ''));
    expect(READ_COMMANDS).toHaveLength(4);
    expect([...new Set(names)].sort()).toEqual(['ReadChipInfo', 'ReadFlashInfo', 'ReadLba']);
  }, 60_000);

  it('their own words go along, and never cost a line of what Kiln found', async () => {
    const b = await refused({}, { tail: true, logs: true });
    await press('Check this version');
    await until(() => screen.queryByText('The report is ready'));
    await press('See the report');
    const sheet = within(screen.getByRole('dialog'));
    const found = sheet.getByRole('region', { name: 'What Kiln found' }).textContent;
    const field = sheet.getByLabelText<HTMLTextAreaElement>(/Anything to add/);
    expect(field.maxLength).toBe(longestNote - found.length - '\n\nWhat Kiln found:\n'.length);
    expect(field.maxLength).toBeGreaterThanOrEqual(300);
    fireEvent.change(field, { target: { value: 'y'.repeat(field.maxLength) } });
    expect(sheet.getByText('0 characters left', { selector: '[role="status"]' })).toBeTruthy();
    // what the field takes counts too, also when the privacy pass makes it shorter
    fireEvent.change(field, { target: { value: '2001:db8:1111:2222:3333:4444:5555:6666 '.repeat(20).slice(0, field.maxLength - 1).padEnd(field.maxLength, 'y') } });
    expect(sheet.getByText('0 characters left', { selector: '[role="status"]' })).toBeTruthy();
    // the exact number for the eye, and only now and then a word for the ear
    fireEvent.change(field, { target: { value: 'y'.repeat(field.maxLength - 37) } });
    expect(sheet.getByText('37 characters left').getAttribute('role')).toBeNull();
    expect(sheet.getByText('50 characters left').getAttribute('role')).toBe('status');
    fireEvent.change(field, { target: { value: 'y'.repeat(field.maxLength) } });
    await press('Preview');
    await until(() => !button('Send private report')?.disabled);
    await press('Send private report');
    await until(() => sent.length);
    const { note } = sent[0]!.facts;
    expect(note).toHaveLength(longestNote);
    expect(note.endsWith(`\n\nWhat Kiln found:\n${found}`)).toBe(true);
    expect(note).toMatch(/Leftover: 1024 bytes at .*Magisk logs: magisk\.log 729 bytes/s);
    expect(b.port.seen.filter((s) => /Write|Reset/.test(s))).toEqual([]);
  }, 60_000);

  it('startup software that was changed before is no way back: nothing to save, and it says what helps', async () => {
    const b = await refused({}, { ours: true });
    await press('Check this version');
    await until(() => screen.queryByText('The report is ready'));
    expect(screen.getByText(/startup software was changed before, maybe by an earlier install/)).toBeTruthy();
    expect(button('Save it')).toBeNull();
    expect(button('See the report')!.className).toContain('ember');
    expect(b.saved).toEqual([]);
  }, 60_000);

  it('one click is one check: the button waits at once, and says what for', async () => {
    const b = await refused();
    let choose: (d: USBDevice) => void = () => {};
    b.pick(() => new Promise((done) => { choose = done; }));
    await press('Check this version');
    expect(button('Check this version')!.disabled).toBe(true);
    expect(screen.getByText(/^Pick .* in your browser's list…$/).getAttribute('role')).toBe('status');
    await act(async () => { fireEvent.click(button('Check this version')!); await Promise.resolve(); });
    expect(b.picks).toHaveBeenCalledTimes(2);
    choose(b.port.device);
    await until(() => screen.queryByText('The report is ready'));
  }, 30_000);

  it('a check right after a stopped one waits until that one has let go of the panel', async () => {
    const b = await refused();
    let slow: () => void = () => {};
    const read = b.port.device.transferIn.bind(b.port.device);
    await press('Check this version');
    await until(() => screen.queryByRole('progressbar'));
    (b.port.device as { transferIn: unknown }).transferIn = async (e: number, n: number) => { const d = await read(e, n); await new Promise<void>((r) => { slow = r; }); return d; };
    await until(() => slow.toString() !== '() => {}');
    await wait(20);
    await press('Stop');
    (b.port.device as { transferIn: unknown }).transferIn = read;
    const closed = b.port.closed, before = b.port.seen.length;
    await press('Check this version');
    await wait(30);
    expect(b.port.seen).toHaveLength(before); // the first is still in its last read
    slow();
    await until(() => screen.queryByText('The report is ready'));
    expect(screen.queryByText('Your panel disconnected')).toBeNull();
    expect(b.port.closed).toBe(closed + 2);
  }, 60_000);

  it('so does the connect step', async () => {
    const b = await refused();
    const read = b.port.device.transferIn.bind(b.port.device), usb = b.port.device as { transferIn: unknown };
    let slow: (() => void) | undefined;
    await press('Check this version');
    await until(() => screen.queryByRole('progressbar'));
    usb.transferIn = async (e: number, n: number) => { const d = await read(e, n); await new Promise<void>((r) => { slow = r; }); return d; };
    await until(() => slow);
    await press('Stop');
    usb.transferIn = read;
    const before = b.port.seen.length;
    await act(async () => { b.session.store.dispatch({ type: 'go', screen: 'connect', flow: 'install' }); void b.session.connectFel(); await Promise.resolve(); });
    await wait(50);
    expect(b.port.seen).toHaveLength(before);
    slow!();
    await until(() => b.session.store.state.screen === 'error');
    expect(b.session.store.state.failure?.partitions).toBeTruthy(); // it read the panel, and nobody closed it meanwhile
  }, 30_000);

  it('a stop while the panel is being opened closes it, and nothing is downloaded', async () => {
    const asked: string[] = [], close = vi.fn(async () => {});
    let opened: (p: object) => void = () => {};
    const b = await refused({ versionPatch: undefined, requestReader: () => new Promise((r) => { opened = r; }), asset: async (n: string) => { asked.push(n); return new Uint8Array(4); } });
    asked.length = 0;
    const stop = new AbortController(), progress = vi.fn();
    const run = b.session.checkVersion(progress, stop.signal);
    stop.abort();
    opened({ close });
    await expect(run).rejects.toThrow();
    expect(close).toHaveBeenCalledTimes(1);
    expect(asked).toEqual([]);
    expect(progress).not.toHaveBeenCalled();
  }, 30_000);

  it('a panel in its boot ROM is sent nothing, and the page says what to do', async () => {
    const b = await refused();
    b.port.replug('rom');
    const before = b.port.seen.length;
    await press('Check this version');
    await until(() => screen.queryByText('Unplug your panel, then start again'));
    expect(screen.getByText(/start it in recovery mode again, then try again/)).toBeTruthy();
    expect(b.port.seen).toHaveLength(before);
    await press('Try again'); // that starts its Loader, which only the connect step does
    expect(b.session.store.state.screen).toBe('connect');
  }, 30_000);

  it('the footer\'s report is the check\'s as soon as there is one', async () => {
    await refused();
    expect(stopHere()!.found).toMatch(/^Chip PX30\. Partitions/);
    await press('Check this version');
    await until(() => screen.queryByText('The report is ready'));
    expect(stopHere()!.found).toContain('Dry run: fits');
  }, 30_000);

  it('saving shows that it works, says when it fails, and a late end changes no newer check', async () => {
    const b = await refused();
    await press('Check this version');
    await until(() => screen.queryByText('The report is ready'));
    const ends: { ok: () => void; fail: (e: Error) => void }[] = [];
    b.session.saveChecked = vi.fn(() => new Promise<void>((ok, fail) => { ends.push({ ok, fail }); }));
    await press('Save it');
    expect(button('Save it')!.disabled).toBe(true);
    ends[0]!.fail(new Error('no room'));
    await until(() => screen.queryByText(/^Kiln couldn't download your backup/));
    expect(button('Save it')!.disabled).toBe(false);
    await press('Save it');
    await press('Check again');
    await until(() => screen.queryByRole('progressbar'));
    ends[1]!.ok();
    await wait(20);
    expect(screen.queryByText('The report is ready')).toBeNull();
    await until(() => screen.queryByText('The report is ready'));
    expect(button('Save it')).toBeTruthy(); // this one isn't saved yet
  }, 60_000);

  it('a new check that doesn\'t begin leaves the finished report where it is', async () => {
    const b = await refused();
    await press('Check this version');
    await until(() => screen.queryByText('The report is ready'));
    await press('Save it');
    await until(() => button('Save it again'));
    b.pick(async () => { throw new DOMException('No device selected.', 'NotFoundError'); });
    await press('Check again');
    await until(() => screen.queryByText('Nothing was picked. Click the button again to open the list.'));
    expect(screen.getByText('The report is ready')).toBeTruthy();
    expect(button('Save it again')).toBeTruthy();
    expect(stopHere()!.found).toContain('Dry run: fits');
    await press('See the report');
    expect(screen.getByRole('region', { name: 'What Kiln found' }).textContent).toContain('Dry run: fits');
    fireEvent.click(screen.getByRole('button', { name: 'Not now' }));
    b.pick(async () => b.port.device);
    await press('Check again');
    expect(screen.queryByText(/^Nothing was picked/)).toBeNull();
    await until(() => screen.queryByRole('progressbar'));
  }, 60_000);

  it('a closed list starts nothing and says so; the next click asks again', async () => {
    const b = await refused();
    const before = b.port.seen.length;
    b.pick(async () => { throw new DOMException('No device selected.', 'NotFoundError'); });
    await press('Check this version');
    await until(() => screen.queryByText('Nothing was picked. Click the button again to open the list.'));
    expect(b.port.seen).toHaveLength(before);
    b.pick(async () => b.port.device);
    await press('Check this version');
    await until(() => screen.queryByRole('progressbar'));
  }, 30_000);

  it('our own files come first: one that can\'t be downloaded ends it before anything of the panel is read', async () => {
    const asked: string[] = [];
    const b = await refused({ versionPatch: undefined, asset: async (n: string) => { asked.push(n); if (n === 'update-sh') throw new AssetError('could not download update-sh: HTTP 503', 'assetDownload', n, 503); return new Uint8Array(4); } });
    asked.length = 0;
    const before = b.port.reads.length;
    await press('Check this version');
    await until(() => screen.queryByText('Kiln couldn\'t download a file'));
    expect(asked).toContain('magisk');
    const reads = b.port.reads.slice(before);
    expect(reads.length).toBeGreaterThan(0);
    expect(reads.filter(([lba, sectors]) => lba + sectors > 64)).toEqual([]); // its table alone
    expect(button('Check this version')).toBeTruthy();
  }, 30_000);

  it('a stop between two downloads starts no other', async () => {
    const asked: string[] = [];
    const ready: (() => void)[] = [];
    const b = await refused({ versionPatch: undefined, asset: (n: string) => { asked.push(n); return new Promise((r) => { ready.push(() => { r(new Uint8Array(4)); }); }); } });
    asked.length = 0;
    await press('Check this version');
    await until(() => asked.length);
    expect(screen.getByRole('progressbar')).toBeTruthy(); // it shows already that it works
    await press('Stop');
    for (const r of ready) r();
    await wait(30);
    expect(asked).toHaveLength(1);
    expect(b.port.device.opened).toBe(false);
  }, 30_000);

  it('Stop ends it, and leaving the page too: nothing more is read', async () => {
    for (const end of [() => press('Stop'), async () => { cleanup(); }]) {
      const b = await refused();
      await press('Check this version');
      await until(() => screen.queryByRole('progressbar'));
      await end();
      await wait(50);
      const then = b.port.seen.length;
      await wait(200);
      expect(b.port.seen).toHaveLength(then);
      cleanup();
    }
  }, 60_000);

  it('the version stays refused: a check lets nothing be installed', async () => {
    const b = await refused();
    await press('Check this version');
    await until(() => screen.queryByText('The report is ready'));
    await act(async () => { b.session.store.dispatch({ type: 'go', screen: 'connect', flow: 'install' }); void b.session.connectFel(); await Promise.resolve(); });
    await until(() => b.session.store.state.screen === 'error');
    expect(b.session.store.state.failure?.partitions).toBeTruthy();
    expect(b.port.seen.filter((s) => /Write|Reset/.test(s))).toEqual([]);
  }, 60_000);

  it('a report from a beta says so, in its first line', () => {
    const facts = { text: 'Read-only check' };
    expect(checkNote(facts, `5760:${'a'.repeat(40)}:dahua-vth5341g`)).toBe('From the Kiln beta of PR 5760.\nRead-only check');
    expect(checkNote(facts, '')).toBe('Read-only check');
  });

  it('nothing in the text is taken out by the report\'s own privacy pass', async () => {
    const b = await refused();
    const facts = await b.session.checkVersion(() => {}, new AbortController().signal);
    expect(redact(facts.text)).toBe(facts.text);
  }, 60_000);
});
