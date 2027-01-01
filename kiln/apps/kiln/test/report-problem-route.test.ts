// /api/report's problem kind (src/report/problem.ts): a problem report from any step, checked, scrubbed and escaped as a
// device report is, filed with the bug template's labels; and the contact either report may carry.
import { readFileSync } from 'node:fs';
import { describe, expect, it, vi } from 'vitest';
import { clean, CONTACT_EMAIL, EMPTY, githubUrl, hasEmail, issueOf, MAX_BYTES, problems, type ReportFields } from '../src/report/report';
import { browserLine, cleanProblem, EMPTY_PROBLEM, PROBLEM_LIMITS, problemGithubForm, problemIssueOf, problemProblems, whereLine, type ProblemFields } from '../src/report/problem';
import { credentials, handlePost, HONEYPOT, RateLimit, timeToken, type ReportEnv } from '../src/report/server';

const TOKEN: ReportEnv = { REPORT_GITHUB_TOKEN: 'github_pat_test' };
const T0 = 1_800_000_000_000;
const PROBLEM: ProblemFields = {
  what: 'Connect never finished. My Home Assistant is at 192.168.1.20 and @someone said see #12.',
  steps: '1. Pick the panel\n2. Press Connect',
  where: 'Android device · Connect, stopped',
  browser: 'Chrome 142 on macOS',
  contact: '@octocat',
};

function github() {
  const calls: { url: string; body: string }[] = [];
  const f = vi.fn(async (url: string | URL | Request, init: RequestInit = {}) => {
    calls.push({ url: String(url), body: String(init.body ?? '') });
    return new Response(JSON.stringify({ html_url: 'https://github.com/GlassworksHQ/glassworks/issues/90', number: 90 }), { status: 201 });
  });
  return { calls, fetch: f as unknown as typeof fetch };
}
const deps = (gh = github()) => ({ env: TOKEN, fetch: gh.fetch, now: () => T0 + 60_000, limit: new RateLimit(), gh, log: () => {} });
const post = (body: unknown) => new Request('https://kiln.example/api/report', { method: 'POST', headers: { 'content-type': 'application/json', 'x-forwarded-for': '192.0.2.10' }, body: JSON.stringify(body) });
const token = () => timeToken(credentials(TOKEN)!, T0);

describe('a problem report', () => {
  it('opens a bug with Kiln\'s area label, built from the cleaned fields alone', async () => {
    const d = deps();
    const res = await handlePost(post({ kind: 'problem', fields: PROBLEM, token: token(), title: 'Pwned', labels: ['security'] }), d);
    expect(res.status).toBe(201);
    const sent = JSON.parse(d.gh.calls.at(-1)!.body) as { title: string; body: string; labels: string[] };
    expect(sent).toEqual({ ...problemIssueOf(cleanProblem(PROBLEM)), labels: ['bug', 'area: kiln'] });
    expect(sent.title).toBe('Kiln: Android device · Connect, stopped');
    expect(sent.body).toContain('### Area\n\nWeb installer');
    expect(sent.body).toContain('### Where in Kiln\n\nAndroid device · Connect, stopped');
    expect(sent.body).toContain('### Browser and OS (installer problems only)\n\nChrome 142 on macOS');
    // the privacy pass and the escaping, as on a device report
    expect(sent.body).not.toContain('192.168.1.20');
    expect(sent.body).toContain('(removed)');
    expect(sent.body).toContain('`@someone`');
    expect(sent.body).toContain('`#12`');
    // the contact: as typed, in a code block at the end (never an @mention)
    expect(sent.body.endsWith('They left the following contact info on Kiln:\n\n```\n@octocat\n```\n')).toBe(true);
    expect(sent.body.split('@octocat')).toHaveLength(2);
    expect(sent.body).not.toMatch(/Pwned/);
  });

  it('rebuilds the opted-in summary from a known code and refuses arbitrary text', async () => {
    const fields = { ...PROBLEM, diagnostic: 'mismatch' } as const;
    const d = deps();
    for (const diagnostic of ['unexpected text', 'constructor', { log: 'private' }]) {
      expect((await handlePost(post({ kind: 'problem', fields: { ...fields, diagnostic }, token: token() }), d)).status).toBe(400);
    }
    expect(d.gh.calls).toHaveLength(0);
    const res = await handlePost(post({ kind: 'problem', fields: { ...fields, log: 'private' }, token: token() }), d);
    expect(res.status).toBe(201);
    const issue = JSON.parse(d.gh.calls[0]?.body ?? '{}');
    expect(issue.body).toBe(problemIssueOf(cleanProblem(fields)).body);
    expect(issue.body).toContain("The downloaded file didn't pass its check, so Kiln discarded it.");
    expect(issue.body).not.toContain('private');
    expect(new URL(problemGithubForm(fields).url).searchParams.get('what')).toContain("didn't pass its check");
    expect(problemIssueOf(cleanProblem(PROBLEM)).body).not.toContain('Diagnostic summary');
  });

  it('keeps the summary and step when both answers exceed the encoded URL budget', () => {
    const where = 'Download · ' + '字'.repeat(109);
    const form = problemGithubForm({ ...PROBLEM, diagnostic: 'mismatch', where, what: '漢'.repeat(4000), steps: '字'.repeat(4000) });
    const params = new URL(form.url).searchParams;
    expect(form.cut).toBe(true);
    expect(form.url.length).toBeLessThanOrEqual(7500);
    expect(params.get('what')).toMatch(/^漢+/);
    expect(params.get('what')).toContain("Diagnostic summary: The downloaded file didn't pass its check, so Kiln discarded it.");
    expect(params.get('what')).toContain(`Where in Kiln: ${where}`);
    expect(params.get('steps')).toMatch(/^字+/);
  });

  it('needs what happened; the rest can be blank', async () => {
    expect(problemProblems(cleanProblem({ ...EMPTY_PROBLEM }))).toEqual({ what: 'Tell us what happened.' });
    expect(problemProblems(cleanProblem({ ...EMPTY_PROBLEM, what: 'It stopped.' }))).toEqual({});
    const d = deps();
    const res = await handlePost(post({ kind: 'problem', fields: { ...PROBLEM, what: ' ' }, token: token() }), d);
    expect(res.status).toBe(422);
    expect(d.gh.calls).toHaveLength(0);
  });

  it('refuses a kind it doesn\'t know, and a problem\'s fields that aren\'t strings', async () => {
    const d = deps();
    expect((await handlePost(post({ kind: 'admin', fields: PROBLEM, token: token() }), d)).status).toBe(400);
    expect((await handlePost(post({ kind: 'problem', fields: { ...PROBLEM, what: 1 }, token: token() }), d)).status).toBe(400);
    expect(d.gh.calls).toHaveLength(0);
  });

  it('the honeypot and the time token hold for it too', async () => {
    const d = deps();
    expect((await handlePost(post({ kind: 'problem', fields: PROBLEM, token: token(), [HONEYPOT]: 'x' }), d)).status).toBe(400);
    expect((await handlePost(post({ kind: 'problem', fields: PROBLEM, token: 'forged.mac' }), d)).status).toBe(400);
    expect(d.gh.calls).toHaveLength(0);
  });

  it('the longest problem the fields allow fits the route\'s request limit', async () => {
    const wide: ProblemFields = { diagnostic: 'downloading', what: '漢'.repeat(PROBLEM_LIMITS.what), steps: '字'.repeat(PROBLEM_LIMITS.steps), where: 'Ä'.repeat(PROBLEM_LIMITS.where), browser: 'Ö'.repeat(PROBLEM_LIMITS.browser), contact: 'Ü'.repeat(PROBLEM_LIMITS.contact) };
    expect(problemProblems(cleanProblem(wide))).toEqual({});
    const body = JSON.stringify({ kind: 'problem', fields: cleanProblem(wide), token: token(), [HONEYPOT]: '' });
    expect(new TextEncoder().encode(body).length).toBeLessThanOrEqual(MAX_BYTES);
    expect((await handlePost(post(JSON.parse(body)), deps())).status).toBe(201);
  });

  it('GitHub\'s own form: the bug template, its Web installer area, and only fields the template has', () => {
    const yml = readFileSync(new URL('../../../../.github/ISSUE_TEMPLATE/bug.yml', import.meta.url), 'utf8');
    const ids = [...yml.matchAll(/^\s+id: (\w+)/gm)].map((m) => m[1]);
    expect(yml).toContain('- Web installer');
    expect(yml).toContain('labels: ["bug"]');
    const { url, cut } = problemGithubForm(PROBLEM);
    const q = new URL(url).searchParams;
    expect(q.get('template')).toBe('bug.yml');
    expect(q.get('area')).toBe('Web installer');
    expect(q.get('browser')).toBe('Chrome 142 on macOS');
    expect(q.get('what')).toMatch(/^Connect never finished\. My Home Assistant is at \(removed\)/);
    expect(q.get('what')).toMatch(/Where in Kiln: Android device · Connect, stopped$/);
    expect([...q.keys()].filter((k) => k !== 'template' && k !== 'title').every((k) => ids.includes(k))).toBe(true);
    expect(cut).toBe(false);
    const long = problemGithubForm({ ...PROBLEM, what: 'a'.repeat(4000), steps: 'b'.repeat(4000) });
    expect(long.url.length).toBeLessThanOrEqual(7500);
    expect(long.cut).toBe(true);
  });
});

describe('the contact', () => {
  const FIELDS: ReportFields = { ...EMPTY, model: 'Lenovo Tab M10', android: '10', osKind: 'stock', flow: 'usb', worked: 'All of it.', didnt: 'Nothing so far.' };

  it.each([['octocat', 'octocat'], ['  octo.cat  ', 'octo.cat'], ['Discord: octo#1234', 'Discord: octo#1234'], ['https://github.com/octocat', 'https://github.com/octocat'], ['a\nb', 'a b'], ['`x`', '\'x\''], ['', '']])('%s is kept as %s, free-form and unscrubbed', (typed, kept) => {
    expect(clean({ ...FIELDS, contact: typed }).contact).toBe(kept);
    expect(cleanProblem({ ...PROBLEM, contact: typed }).contact).toBe(kept);
    expect(problems(clean({ ...FIELDS, contact: typed }))).toEqual({});
  });

  it('a contact over the limit says so', () => {
    const long = 'a'.repeat(PROBLEM_LIMITS.contact + 1);
    expect(problems(clean({ ...FIELDS, contact: long })).contact).toMatch(/Keep this under 120 characters/);
    expect(problemProblems(cleanProblem({ ...PROBLEM, contact: long })).contact).toMatch(/Keep this under 120 characters/);
  });

  it('goes in a code block, so GitHub neither links, mails nor notifies anything in it', () => {
    const { body } = issueOf(clean({ ...FIELDS, contact: 'i am @alex on Discord <b>hi</b> ```x```' }));
    expect(body).toContain("They left the following contact info on Kiln:\n\n```\ni am @alex on Discord <b>hi</b> '''x'''\n```\n");
    expect(body.match(/```/g)).toHaveLength(2);
  });

  it('a device report carries it the same way, after "Sent from Kiln, without a GitHub account"', () => {
    const { body } = issueOf(clean({ ...FIELDS, contact: 'GitHub: @octocat' }));
    expect(body.endsWith('---\n\n_Sent from Kiln, without a GitHub account._\n\nThey left the following contact info on Kiln:\n\n```\nGitHub: @octocat\n```\n')).toBe(true);
    expect(issueOf(clean(FIELDS)).body).not.toContain('contact info');
    expect(issueOf(clean(FIELDS)).body.endsWith('_Sent from Kiln, without a GitHub account._\n')).toBe(true);
  });
});

describe('an email address in a public contact', () => {
  const DEVICE: ReportFields = { ...EMPTY, model: 'Lenovo Tab M10', android: '10', osKind: 'stock', flow: 'usb', worked: 'All of it.', didnt: 'Nothing so far.' };
  const ADDRESSES = [
    'robin@example.com', '  Robin <robin.b+kiln@mail.example.co.uk>', 'mailto:robin@example.com', 'mail: robin@example.com, or @robin', 'robin\u200b@example.com',
    'robin＠example．com', 'jörg@exämple.de', 'robin @ example.com', 'robin@ example.com', 'robin(at)example.com', 'robin [at] example [dot] com', 'robin (@) example.com',
    'robin at at example dot com', 'robin {at}@example.com', 'robin at (at) example.com',
    'robin@example.technology', 'robin ( @ ) mail [.] example DOT info', 'robin @ example.co.uk', 'robin AT example DOT 123',
    'robin@example dot com', 'robin@example(dot)com', 'Robin at example dot com', 'robin at mail dot example dot com',
  ];
  const NAMES = [
    '', 'octocat', '@name', 'user#1234', 'Discord: octo#1234', '@robin.smith', 'Discord @robin.smith', 'Discord:@robin.smith', 'Discord @ robin.smith', 'octo.cat', 'octocat on GitHub, @octo.cat on Discord',
    'robin at example (dot) com', 'robin @ example.com2', 'robin [at] example.company', 'robin @ example.c', 'robin @example.com',
    'robin at github.com', 'find me at github.com/octocat', 'https://github.com/octocat', 'https://example.com/@robin.smith', '@robin:example.org', 'Robin @ GitHub', 'robin@home', 'at dot', 'Jörg (Discord)',
  ];

  it.each(ADDRESSES)('%s is one', (contact) => { expect(hasEmail(contact)).toBe(true); });
  it.each(NAMES)('"%s" is a name', (contact) => { expect(hasEmail(contact)).toBe(false); });

  it.each(ADDRESSES)('the route refuses a report with %s, of both kinds, and opens nothing', async (contact) => {
    const d = deps();
    for (const body of [{ kind: 'problem', fields: { ...PROBLEM, contact } }, { kind: 'device', fields: { ...DEVICE, contact } }, { fields: { ...DEVICE, contact } }]) {
      const res = await handlePost(post({ ...body, token: token() }), d);
      expect(res.status).toBe(422);
      const said = await res.text();
      expect(JSON.parse(said)).toEqual({ error: 'invalid', problems: { contact: CONTACT_EMAIL } });
      expect(said).not.toMatch(/robin|jörg/i);
    }
    expect(d.gh.calls).toHaveLength(0);
    // none of them counted against the address: once it's a name, the report goes through
    expect((await handlePost(post({ kind: 'problem', fields: { ...PROBLEM, contact: '@robin' }, token: token() }), d)).status).toBe(201);
    expect(d.gh.calls).toHaveLength(1);
  });

  it('never reaches GitHub\'s own form, from the contact or from an answer', () => {
    const urls = [
      githubUrl({ ...DEVICE, contact: 'robin@example.com', worked: 'Write to robin@example.com', didnt: 'robin@example.com' }),
      problemGithubForm({ ...PROBLEM, contact: 'robin@example.com', what: 'Write to robin@example.com', steps: 'robin@example.com' }).url,
    ];
    for (const url of urls) expect(decodeURIComponent(url)).not.toMatch(/robin|example\.com/);
  });

  it('is found quickly in the longest request', () => {
    const t = performance.now();
    for (const s of ['a@'.repeat(15_000), 'a at a dot '.repeat(2_500) + '!', 'a@a.'.repeat(7_000), 'a (at) a dot '.repeat(2_000), '(['.repeat(15_000), 'a '.repeat(15_000)]) hasEmail(s);
    expect(performance.now() - t).toBeLessThan(2_000);
  });
});

describe('what Kiln fills in', () => {
  it.each([
    ['Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36', 'Chrome 142 on macOS'],
    ['Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36 Edg/142.0.0.0', 'Edge 142 on Windows'],
    ['Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36', 'Chrome 142 on Android'],
    ['Mozilla/5.0 (X11; Linux x86_64; rv:140.0) Gecko/20100101 Firefox/140.0', 'Firefox 140 on Linux'],
    ['Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Mobile/15E148 Safari/604.1', 'Safari 18 on iOS'],
    ['Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.2 Safari/605.1.15', 'Safari 18 on macOS'],
    ['Mozilla/5.0 (X11; CrOS x86_64 14541.0.0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36', 'Chrome 142 on ChromeOS'],
  ])('the browser by name and major version: %s', (ua, want) => {
    expect(browserLine(ua)).toBe(want);
  });

  it('where Kiln is: the page\'s name and the rail\'s step, and whether it stopped', () => {
    expect(whereLine('Android device · Kiln', 'Connect')).toBe('Android device · Connect');
    expect(whereLine('Your turn · Android device · Kiln', 'Install', true)).toBe('Android device · Install, stopped');
    expect(whereLine('', '')).toBe('');
  });
});
