import { after, test } from 'node:test';
import assert from 'node:assert/strict';
import { JSDOM } from 'jsdom';
import { blocks } from '../worker/public/markdown.mjs';
import { formatted } from '../worker/public/text.mjs';

const { window } = new JSDOM('', { url: 'https://gather.glassworks.dev/' });
const { document, navigator } = globalThis;
Object.defineProperty(globalThis, 'document', { value: window.document, configurable: true });
after(() => {
  Object.defineProperty(globalThis, 'document', { value: document, configurable: true });
  Object.defineProperty(globalThis, 'navigator', { value: navigator, configurable: true });
  window.close();
});

/** What was drawn, as short text: `{strong}x{/strong}`, a code block as `[sh|adb devices]`. */
const short = (node) => {
  if (node.nodeType === 3) return node.data;
  const inner = [...node.childNodes].map(short).join('');
  const tag = node.localName;
  if (node.className === 'code') return `[${node.querySelector('small')?.textContent ?? ''}|${node.querySelector('pre').textContent}]`;
  if (['bdi', 'span'].includes(tag) || ['text', 'table'].includes(node.className)) return inner;
  const number = tag === 'ol' ? ' ' + node.start : tag === 'li' && node.hasAttribute('value') ? ' ' + node.value : '';
  return `{${tag}${number}}${inner}{/${tag}}`;
};
const draw = (text) => short(formatted(text));
const inline = (text) => draw(text).replace(/^\{p\}|\{\/p\}$/g, '');
const links = (text) => [...formatted(text).querySelectorAll('a')];

test('bold, italic, strikethrough and code', () => {
  assert.equal(inline('**bold** *it* _it_ ~~old~~ `x`'), '{strong}bold{/strong} {em}it{/em} {em}it{/em} {s}old{/s} {code}x{/code}');
  assert.equal(inline('***both*** and **a _b_ c**.'), '{strong}{em}both{/em}{/strong} and {strong}a {em}b{/em} c{/strong}.');
  assert.equal(inline('**`adb`** runs, (*maybe*)'), '{strong}{code}adb{/code}{/strong} runs, ({em}maybe{/em})');
  assert.equal(inline('**Check:** run `getprop -x *a*` *now*'), '{strong}Check:{/strong} run {code}getprop -x *a*{/code} {em}now{/em}');
  assert.equal(inline('``a ` b`` and `` `x` ``'), '{code}a ` b{/code} and {code}`x`{/code}');
  assert.equal(inline('\u8bf7**\u91cd\u542f**\u9762\u677f'), '\u8bf7{strong}\u91cd\u542f{/strong}\u9762\u677f');
});

test('paragraphs keep their single line breaks', () => {
  assert.equal(draw('one\ntwo\n\n\nthree'), '{p}one\ntwo{/p}{p}three{/p}');
});

test('lists, with one level inside and the numbers as typed', () => {
  assert.equal(draw('Do this:\n1. one\n2. two\n   more\n- x\n* y'), '{p}Do this:{/p}{ol 1}{li}one{/li}{li}two\nmore{/li}{/ol}{ul}{li}x{/li}{li}y{/li}{/ul}');
  assert.equal(draw('- a\n  - b\n  - c\n    - d\n- e'), '{ul}{li}a{ul}{li}b{/li}{li}c{/li}{li}d{/li}{/ul}{/li}{li}e{/li}{/ul}');
  assert.equal(draw('3. three\n\n4) four\n9. nine'), '{ol 3}{li}three{/li}{li}four{/li}{li 9}nine{/li}{/ol}');
  assert.equal(draw('1. a\n\n   b\n\nc'), '{ol 1}{li}a{p}b{/p}{/li}{/ol}{p}c{/p}');
});

test('a list goes on after a code block, indented or not', () => {
  const steps = '{ol 1}{li}Run[sh|adb devices]{/li}{li}Then[|adb root]{/li}{li}Done{/li}{/ol}';
  assert.equal(draw('1. Run\n   ```sh\n   adb devices\n   ```\n2. Then\n   ```\n   adb root\n   ```\n3. Done'), steps);
  assert.equal(draw('1. Run\n```sh\nadb devices\n```\n2. Then\n\n```\nadb root\n```\n\n3. Done'), steps);
  assert.equal(draw('1. a\n```\nx\n```\nWords\n2. b'), '{ol 1}{li}a{/li}{/ol}[|x]{p}Words\n2. b{/p}');
  assert.equal(draw('```\nx\n```\n2. b'), '[|x]{ol 2}{li}b{/li}{/ol}');
});

test('headings are bold words, not headings of the page', () => {
  assert.equal(draw('## Findings\ntext'), '{p}{strong}Findings{/strong}{/p}{p}text{/p}');
  assert.equal(draw('# Findings\n\ntext'), '{p}{strong}Findings{/strong}{/p}{p}text{/p}');
  assert.equal(formatted('# A\n\n## B\n\n### C').querySelector('h1, h2, h3, h4, [role=heading]'), null);
});

test('quotes, rules and small tables', () => {
  assert.equal(draw('> a\n> - b\n\nc'), '{blockquote}{p}a{/p}{ul}{li}b{/li}{/ul}{/blockquote}{p}c{/p}');
  assert.equal(draw('You said:\n> yes'), '{p}You said:{/p}{blockquote}{p}yes{/p}{/blockquote}');
  assert.equal(draw('a\n\n---\n\nb'), '{p}a{/p}{hr}{/hr}{p}b{/p}');
  assert.equal(
    draw('| Slot | State |\n|---|:-:|\n| a | **ok** |\n| `x|y` | 1 \\| 2 |'),
    '{table}{thead}{tr}{th}Slot{/th}{th}State{/th}{/tr}{/thead}{tbody}{tr}{td}a{/td}{td}{strong}ok{/strong}{/td}{/tr}' +
      '{tr}{td}{code}x|y{/code}{/td}{td}1 | 2{/td}{/tr}{/tbody}{/table}',
  );
  // a row with more cells than the head would lose one, and a big one is a file's business
  for (const text of ['a | b\n--|--\n1 | 2 | 3', `a | b\n--|--\n${'1 | 2\n'.repeat(41)}x`]) assert.doesNotMatch(draw(text), /\{table\}/);
});

test('code blocks give the exact command', () => {
  const awk = `adb shell "dumpsys meminfo | awk '/TOTAL/ { s += $2 } END { printf \\"%d *_*\\\\n\\", s }'"`;
  const pre = (text) => formatted(text).querySelector('pre').textContent;
  assert.equal(pre('```sh\n' + awk + '\n```'), awk);
  assert.equal(pre('```' + awk + '```'), awk);
  assert.equal(pre('Run this: ```\n' + awk + '\n```'), awk);
  assert.equal(pre('```\nif x; then\n\n  *y*\nfi'), 'if x; then\n\n  *y*\nfi');
  assert.equal(pre('````\n```\nin\n```\n````'), '```\nin\n```');
  // only a language's name is one
  assert.equal(draw('```reboot\nadb root\n```'), '[|reboot\nadb root]');
  assert.equal(draw('```Bash\nls\n```'), '[Bash|ls]');
  assert.equal(draw('a ```x y``` b'), '{p}a {code}x y{/code} b{/p}');
  for (const stray of ['```', 'use ``` here', '``` ```']) assert.equal(formatted(stray).textContent, stray);
});

test('a line of a code block ends it only when it is nothing but backticks', () => {
  const pre = (text) => [...formatted(text).querySelectorAll('pre')].map((e) => e.textContent);
  assert.deepEqual(pre('```sh\necho ```\nls\n```\nafter'), ['echo ```\nls']);
  assert.deepEqual(pre('````\necho ````\n```\n`````'), ['echo ````\n```']);
  // nothing else ends it: people type the backticks right behind the command
  assert.equal(draw('```\nadb devices\nadb root```\nthen this'), '[|adb devices\nadb root]{p}then this{/p}');
});

test('a quote keeps its code block', () => {
  const quoted = '{blockquote}[|adb devices]{/blockquote}';
  assert.equal(draw('> ```\n> adb devices\n> ```'), quoted);
  assert.equal(draw('You said:\n> ```\n> adb devices\n> ```\n\nRun this: ```\nadb root\n```'), `{p}You said:{/p}${quoted}{p}Run this:{/p}[|adb root]`);
  assert.equal(draw('> ```\n\nRun this: ```\nadb root\n```'), '{blockquote}{p}```{/p}{/blockquote}{p}Run this:{/p}[|adb root]');
});

test('an indented code block loses its own spaces, never a tab', () => {
  const pre = (text) => formatted(text).querySelector('pre').textContent;
  assert.equal(pre('1. Save this:\n   ```make\n   all:\n\tcc x.c\n   \tld x.o\n     two\n   ```'), 'all:\n\tcc x.c\n\tld x.o\n  two');
  assert.equal(pre(' ```\n\tcc x.c\n ```'), '\tcc x.c');
});

test('a line with a prompt stays whole', () => {
  for (const text of ['$ echo `date` *a* **b** ~~c~~', '$ curl https://example.com/x', '  $ echo `id`', '$ echo ```\nls\n```'])
    assert.equal(draw(text), `{p}${text}{/p}`);
});

test('commands, paths and file names stay as typed', () => {
  for (const text of [
    'adb_keys_file',
    '*.zip and *.img',
    'ls *.zip *.img',
    'snake_case_name and _private',
    '1080*1920*3',
    '2 * 3 * 4 = 24, 2**8**2',
    '~/dir and ~/other~',
    'a > b, a >= b, x >> log',
    'cat a | grep b | wc -l',
    'C:\\Users\\me\\*.img and \\*not\\*',
    'rm *a* b',
    'toybox ls *a* b',
    'cmd package list *a* _b_',
    'find . -name *boot* -print',
    'files *boot*.img and *recovery*.img',
    'src/**/*.js and **/build/**',
    'f(*args, **kw) g(**a, **b)',
    '$ echo **hi** *there* _you_',
    '* * * * * /system/bin/sync',
    '*/5 * * * * /data/x_y_z.sh',
    '#!/system/bin/sh',
    '#5 and #hash',
    '# id',
    '# Check the slot\nadb shell getprop ro.boot.slot',
    'for i in 1 2; do\n> echo $i\n> done',
    'adb shell am start \\\n  - n \\\n> x',
    'a | b\nc | d',
    '--- a/x\n+++ b/x',
    '----------',
    '-n and -x',
    '1.5 GB\n2.0 GB',
    '2026. It was a good year',
    'The version is\n14. Then it stopped',
    'SELECT * FROM a WHERE b_c = "*"',
    '<b>bold</b> <img src=x onerror=alert(1)> &amp;',
    '[ -f /x ] && y[0]=1',
    '[x] [ ] [a](b) ![a](b.png)',
  ])
    assert.equal(draw(text), `{p}${text}{/p}`);
});

test('never loses or moves a letter, whatever the marks', () => {
  let seed = 7;
  const next = (n) => (seed = (seed * 48271) % 2147483647) % n;
  // in a code block, not a space or a tab either
  const inside = ['\t', ' ', '  ', '\n', 'ab', '*', '`', '> ', '- ', '# ', '|', '$ '];
  for (let i = 0; i < 2000; i++) {
    const code = 'x' + Array.from({ length: next(20) }, () => inside[next(inside.length)]).join('') + 'y';
    if (/^[^\S\n]*`{3,}[^\S\n]*$/m.test(code)) continue;
    assert.equal(formatted('```\n' + code + '\n```').querySelector('pre').textContent, code, JSON.stringify(code));
  }
  const bits = ['*', '**', '***', '_', '__', '~~', '~', '`', '``', '```', '#', '## ', '> ', '- ', '* ', '|', '|-|', '\\', '[', '](', ')', '!', ' ', '  ', '\n', '\n\n', '    ', 'ab', 'qq', 'De', 'fgh', '.', '/', '$ ', ':'];
  const letters = (s) => s.replace(/[^A-Za-z]/g, '');
  for (let i = 0; i < 4000; i++) {
    const text = Array.from({ length: 2 + next(24) }, () => bits[next(bits.length)]).join('');
    const box = formatted(text);
    for (const side of box.querySelectorAll('.side')) side.remove();
    assert.equal(letters(box.textContent), letters(text), JSON.stringify(text));
  }
});

test('links open https only, and always say where they go', () => {
  assert.equal(inline('See **https://example.com/a_b_c**, ok.'), 'See {strong}{a}https://example.com/a_b_c{/a}{/strong}, ok.');
  assert.equal(inline('(https://en.wikipedia.org/wiki/A_(b)).'), '({a}https://en.wikipedia.org/wiki/A_(b){/a}).');
  assert.equal(inline('[your bank](https://evil.example/login)'), '{a}your bank (evil.example){/a}');
  assert.equal(inline('[https://bank.example](https://evil.example)'), '{a}https://bank.example (evil.example){/a}');
  assert.equal(inline('[https://bank.example/](https://bank.example.evil.example)'), '{a}https://bank.example/ (bank.example.evil.example){/a}');
  // a name and a port in front of another host
  assert.equal(inline('[https://evil.example:443@bank.example](https://evil.example)'), '{a}https://evil.example:443@bank.example (evil.example){/a}');
  assert.equal(inline('[https://evil.example:8443/](https://evil.example)'), '{a}https://evil.example:8443/ (evil.example){/a}');
  assert.equal(inline('[https://example.com:443/a](https://example.com/b)'), '{a}https://example.com:443/a{/a}');
  assert.equal(inline('[example.com](https://example.com/x) [**b** `c`](https://example.com)'), '{a}example.com{/a} {a}{strong}b{/strong} {code}c{/code} (example.com){/a}');
  assert.equal(inline('![a panel](https://example.com/x.png)'), '{a}a panel (example.com){/a}');
  assert.equal(inline('![](https://example.com/x.png)'), '{a}https://example.com/x.png{/a}');
  const [a] = links('[docs](https://example.com/x)');
  assert.deepEqual([a.href, a.title, a.target, a.rel], ['https://example.com/x', 'https://example.com/x', '_blank', 'noreferrer noopener']);
  assert.equal(formatted('![a](https://example.com/x.png)').querySelector('img'), null);
});

test('a hostile link stays text or shows its real host', () => {
  for (const text of [
    '[x](javascript:alert(1))',
    '[x](JaVaScRiPt:alert(1))',
    '[x](data:text/html,<script>alert(1)</script>)',
    '[x](http://example.com)',
    '[x](//example.com)',
    '[x](https://bank.example@evil.example/)',
    'https://bank.example@evil.example/',
    'https://bank.example:pw@evil.example/',
    '[x](https:// bank.example)',
    'https://',
    'http://example.com',
  ]) {
    assert.equal(links(text).length, 0, text);
    assert.equal(formatted(text).textContent, text);
  }
  // letters that only look like the bank's
  assert.equal(inline('https://b\u0430nk.example'), '{a}https://b\u0430nk.example (xn--bnk-6cd.example){/a}');
  assert.equal(inline('[bank.example](https://xn--bnk-6cd.example)'), '{a}bank.example (xn--bnk-6cd.example){/a}');
  // a label of nothing, or one that turns the text around it
  assert.equal(inline('[\u200b \u2800](https://evil.example)'), '{a}https://evil.example{/a}');
  const [turned] = links('[\u202ebank](https://evil.example)');
  assert.deepEqual([...turned.querySelectorAll('bdi')].map((e) => e.textContent), ['\u202ebank', 'evil.example']);
  // the backslash is a slash to a browser: this one goes to bank.example
  assert.equal(new URL(links('https://bank.example\\@evil.example')[0].href).host, 'bank.example');
});

test('a hostile message costs no more than a long one', () => {
  const full = (s) => s.repeat(Math.ceil(4000 / s.length)).slice(0, 4000);
  // An ordinary message with as many parts to draw.
  const plain = full('a `b` *c*\n\n');
  const once = (text) => {
    const from = performance.now();
    formatted(text);
    return performance.now() - from;
  };
  // Side by side, the best of each, so a slow or busy computer changes nothing. What is slow itself stays so in every round.
  const times = (text) => {
    let long = Infinity,
      took = Infinity;
    for (let i = 0; i < 25 && (i < 3 || took >= long * 3); i++) {
      long = Math.min(long, once(plain));
      took = Math.min(took, once(text));
    }
    return took / long;
  };
  times(plain);
  for (const s of ['*', '**', '* ', '*a', '*a ', ' *a**b', '_', '_a ', '~~', '~~a ', '[', '[a](', '[a](https://', '![', '](', '`', '` ', '``` ', '```\n', 'a```sh\n', 'a````sh\n', '````\n', '````a\n', '````x\ny```\n', '```x\ny```\n', 'a`````\n', '> ```\n', '`a', '#', '# ', '> ', '>\n', '- ', '- a\n', '  - a\n', '1. a\n', '|', '|-', 'a|b\n-|-\n', '\\', '\n', ' ', 'https://', 'https://)', 'https://a(', ')', '.', '; ', '--- ']) {
    const many = times(full(s));
    assert.ok(many < 3, `${JSON.stringify(s)} took ${many.toFixed(1)} times as long`);
  }
});

test('blocks that nothing closes are looked for once, whatever their length', () => {
  const time = (line) => {
    const text = line.repeat(2000);
    let best = Infinity;
    for (let i = 0; i < 7; i++) {
      const from = performance.now();
      blocks(text);
      best = Math.min(best, performance.now() - from);
    }
    return best;
  };
  const three = time('a```sh\n');
  // against three, so a slow computer changes nothing: reading the rest for each line took 25 times as long
  for (const line of ['a````sh\n', 'a``````sh\n']) assert.ok(time(line) < three * 6, `${time(line)} ms, three take ${three} ms`);
});

test('a code block copies its own text, or selects it', async () => {
  const written = [];
  const set = (writeText) => Object.defineProperty(globalThis, 'navigator', { value: { clipboard: { writeText } }, configurable: true });
  const block = formatted('```sh\nadb shell "a  *b*"\n```').querySelector('.code');
  window.document.body.append(block);
  const button = block.querySelector('button');
  assert.deepEqual([button.type, button.textContent, button.getAttribute('aria-label')], ['button', 'Copy', 'Copy code']);
  set(async (text) => written.push(text));
  await button.onclick();
  assert.deepEqual(written, ['adb shell "a  *b*"']);
  assert.equal(button.textContent, 'Copied');
  globalThis.getSelection = () => window.getSelection();
  set(async () => { throw Error('no'); });
  await button.onclick();
  delete globalThis.getSelection;
  assert.equal(button.textContent, 'Selected');
  assert.equal(window.getSelection().toString(), 'adb shell "a  *b*"');
});
