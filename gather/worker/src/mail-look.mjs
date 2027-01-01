// The one file that decides what a mail looks like. Everything in it is a fixed word, one of our own links or,
// about a report, what we wrote: shown as the plain text it is.
//
// Night glass, in light and dark mode alike. Mail apps drop what they don't know, so in this order:
// - every surface has a solid color, as an attribute and a style, and every text its own: readable with nothing else;
// - the glow, round corners and the lamp line are decoration on top (CSS gradients, no picture);
// - <style> only makes phones and dark mode nicer. The headline fits a phone without it.
//
// Proton Mail recolors every mail in dark mode, whatever that mail says about dark mode: light backgrounds, gradients too,
// get dark and dark text gets light, each in a rule that beats the style attribute and any class. So what must stay as it is
// has an id, whose rules win, and its light or glowing colors come from CSS variables, which Proton doesn't change. Gmail and
// Fastmail keep var() but drop the variables, so each one has its color as the fallback too. Proton changes only that.
import { marks } from './mail-marks.mjs';
import { mailWords } from './mail-words.mjs';

export const colors = { page: '#f1f2f5', card: '#0a0b0f', quote: '#15171d', edge: '#2a2d35', title: '#ffffff', text: '#d3d3da', small: '#a9a9b2', foot: '#5f626d', ink: '#14080c', lit: '#fff6ee', night: '#050609', nightFoot: '#8b8d97' };
const looks = {
  report: { mark: 'kiln', name: 'Kiln', a: '#fdba74', b: '#f43f5e', button: '#fb8168', glow: '#fb7a3c' },
  session: { mark: 'gather', name: 'Gather', a: '#5eead4', b: '#38a9f5', button: '#7bdcf0', glow: '#2dd4bf' },
};
const lamplight = (a, lit, b) => `linear-gradient(90deg,${a},${lit} 45%,${lit} 55%,${b})`;
const across = (a, b) => `linear-gradient(110deg,${a},${b})`;
const glow = (a, b) => `radial-gradient(70% 58% at 22% 0%,${a},transparent 70%),radial-gradient(80% 66% at 82% 0%,${b},transparent 72%)`;
const fonts = "Inter,-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif";
/** Finished HTML. Only the `markup` template makes it. */
class Markup {
  constructor(text) {
    this.text = text;
  }
  toString() {
    return this.text;
  }
}
const escaped = (value) => String(value).replace(/[&<>"]/g, (c) => '&#' + c.charCodeAt(0) + ';');
const written = (value) => (value instanceof Markup ? value.toString() : escaped(value));
/** Escapes every value put into it, unless `markup` made that value too. Attributes need double quotes. */
const markup = (parts, ...values) => new Markup(String.raw({ raw: parts }, ...values.map(written)));
const table = (attributes, inside) =>
  markup`<table role="presentation" cellpadding="0" cellspacing="0" border="0" ${attributes}>${inside}</table>`;
/** Text with its line breaks. */
const lines = (text) => text.split('\n').reduce((all, line) => markup`${all}<br>${line}`);
/** The first words of a text in one line, for the list of mails. */
function start(text, length = 140) {
  const line = text.replace(/\s+/g, ' ').trim();
  return line.length <= length ? line : line.slice(0, line.lastIndexOf(' ', length)).slice(0, length).replace(/[\ud800-\udbff]$/, '') + '…';
}
const link = (to, text, style) => markup`<a href="${to}" style="${style}">${text}</a>`;

/**
 * The mail in `language`: `open`, `stop` and `privacy` are links. `kind`: about a report, or about a session. One about a
 * report has our reply or, if `asked`, our question as its `text`, and why we ask as its `reason`; with
 * `answer`, the mail can be replied to. A session's never has any: rooms have private messages. `got` confirms that a report
 * came: { device, reference, idle }, the device's name from our own list, and never a word of whoever typed this address in:
 * it can be somebody else's. `idle`: the report goes after a month without activity.
 */
export function look(kind, language, { open, stop, privacy }, { text, reason: why, asked, answer, got } = {}) {
  const l = looks[kind],
    c = colors,
    all = mailWords(language),
    w =
      kind === 'session'
        ? { ...all, ...all.session }
        : got
          ? { ...all, title: all.got, body: all.gotBody, button: all.see, once: [all.opens, got.idle && all.idle].filter(Boolean).join(' '), why: all.notYou }
        : asked
          ? { ...all, title: all.question, body: all.asks, button: all.answer, once: all.where + ' ' + all.once }
          : { ...all, body: all.wrote, button: all.see, once: all.rest + ' ' + all.once };
  const said = got ? got.device : text;
  const reason = got ? got.reference && w.reference + ' ' + got.reference : why;
  // Whether somebody reads a reply to this mail.
  const byMail = answer ? w.answerMail : w.noReply;
  const font = (size, line, weight = 400) => `font-family:${fonts};font-size:${size}px;line-height:${line};font-weight:${weight};`;

  const lit = { a: l.a, b: l.b, lit: c.lit, ink: c.ink, fill: l.button, glow: l.glow + '70', 'glow-b': l.b + '75' };
  const kept = (name) => `var(--${name},${lit[name]})`;

  const lamp = table(
    markup`width="46%" align="center"`,
    markup`<tr><td id="lamp" height="4" bgcolor="${l.button}" style="height:4px;font-size:0;line-height:0;background-color:${l.button};background-image:${lamplight(l.a, c.lit, l.b)};border-radius:0 0 9px 9px">&nbsp;</td></tr>`,
  );
  const name = table(
    markup``,
    markup`<tr><td style="padding-right:9px"><img src="cid:mark" width="26" height="26" alt="" style="display:block"></td><td style="${font(16, 1.2)}color:${c.title}">Glassworks <b>${l.name}</b></td></tr>`,
  );
  // An app that recolors text leaves the gradient alone. The fill color keeps the label dark on it then.
  const button = table(
    markup``,
    markup`<tr><td id="go" bgcolor="${l.button}" style="background-color:${l.button};background-image:${across(l.a, l.b)};border-radius:999px">${link(open, w.button, `display:inline-block;padding:16px 32px;${font(17, 1.2, 600)}color:${c.ink};-webkit-text-fill-color:${c.ink};text-decoration:none`)}</td></tr>`,
  );
  // Dark by itself, so no app has a reason to recolor it. `dir`: what we wrote can be in any language.
  const quote =
    said &&
    table(
      markup`width="100%"`,
      markup`<tr><td dir="auto" bgcolor="${c.quote}" style="background-color:${c.quote};border:1px solid ${c.edge};border-radius:16px;padding:18px 20px;${font(17, 1.55)}color:${c.title};word-break:break-word;overflow-wrap:anywhere">${lines(said)}${reason ? markup`<div style="padding-top:10px;${font(14.5, 1.55)}color:${c.text}">${reason}</div>` : ''}</td></tr>`,
    );
  // With our words in it, they are what counts, and the headline steps back.
  const top = said ? { space: 40, size: 30, line: 1.15, wide: 'font-size:36px!important;margin-top:48px!important' } : { space: 64, size: 36, line: 1.12, wide: 'font-size:46px!important;line-height:1.08!important;margin-top:78px!important' };
  const card = markup`<td id="card" bgcolor="${c.card}" style="background-color:${c.card};background-image:${glow(lit.glow, lit['glow-b'])};border:1px solid ${c.edge};border-radius:28px">${table(
    markup`width="100%"`,
    markup`<tr><td align="center" style="font-size:0;line-height:0">${lamp}</td></tr><tr><td class="in" style="padding:34px 32px 40px">${name}\
<h1 class="big" style="margin:${top.space}px 0 16px;${font(top.size, top.line, 300)}letter-spacing:-.03em;text-wrap:balance;color:${c.title}">${w.title}</h1>\
<p style="margin:0 0 ${said ? 14 : 30}px;${font(said ? 16 : 18, 1.5)}text-wrap:pretty;color:${c.text}">${w.body}</p>${said ? markup`${quote}<div style="height:26px;line-height:26px;font-size:0">&nbsp;</div>` : ''}${button}\
<p style="margin:32px 0 0;padding-top:22px;border-top:1px solid ${c.edge};${font(14.5, 1.55)}text-wrap:pretty;color:${c.small}">${got ? markup`${byMail}<span style="display:block;padding-top:12px">${w.once}</span>` : answer ? markup`${byMail}<br>${w.once}` : markup`${w.once}<br>${byMail}`}</p></td></tr>`,
  )}</td>`;
  const quiet = 'color:inherit;text-decoration:underline';
  const foot = markup`<td id="foot" style="padding:20px 16px 0;${font(13, 1.55)}text-wrap:pretty;color:${c.foot}">${w.why}<br>${link(stop, w.stop, quiet)} &nbsp;·&nbsp; ${link(privacy, w.privacy, quiet)}</td>`;
  const body = table(
    markup`width="100%" bgcolor="${c.page}" id="page" style="background-color:${c.page}"`,
    markup`<tr><td align="center" style="padding:24px 10px 32px">${table(markup`width="600" style="width:100%;max-width:600px"`, markup`<tr>${card}</tr><tr>${foot}</tr>`)}</td></tr>`,
  );
  const pageHtml = markup`<!doctype html><html lang="${language}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width">\
<meta name="color-scheme" content="light dark"><meta name="supported-color-schemes" content="light dark">\
<title>${w.title}</title><style>:root{color-scheme:light dark}@media(min-width:560px){.in{padding:34px 44px 44px!important}.big{${top.wide}}}\
@media(prefers-color-scheme:dark){#all,#page{background-color:${c.night}!important}#foot{color:${c.nightFoot}!important}}</style>\
<style>:root{${Object.entries(lit).map(([name, color]) => `--${name}:${color}`).join(';')}}\
#card{background-image:${glow(kept('glow'), kept('glow-b'))}!important}#lamp,#go{background-color:${kept('fill')}!important}\
#lamp{background-image:${lamplight(kept('a'), kept('lit'), kept('b'))}!important}#go{background-image:${across(kept('a'), kept('b'))}!important}\
#go a{color:${kept('ink')}!important;-webkit-text-fill-color:${kept('ink')}!important}</style></head>\
<body id="all" style="margin:0;padding:0;background-color:${c.page}"><div style="display:none;max-height:0;overflow:hidden">${got ? w.body : said ? start(said) : w.body}</div>\
${body}</body></html>`;
  // What we wrote stands out as a quote.
  const middle = got ? [said, reason].filter(Boolean).join('\n') : said && [said, ...(reason ? ['', reason] : [])].join('\n').replace(/^/gm, '> ');
  const plain = [w.title, middle ? w.body + '\n\n' + middle : w.body, `${w.button}: ${open}`, ...(answer || got ? [byMail, w.once] : [w.once, byMail]), w.why, `${w.stop}: ${stop}`, `${w.privacy}: ${privacy}`].join('\n\n');
  const pictures = [{ content: marks[l.mark], filename: 'glassworks.png', content_type: 'image/png', content_id: 'mark' }];
  return { subject: w.title, html: pageHtml.toString(), text: plain, pictures };
}
