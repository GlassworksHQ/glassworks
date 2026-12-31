// The one file that decides what a mail looks like. Everything in it is a fixed word or one of our own links.
//
// Night glass, in light and dark mode alike. Mail apps drop what they don't know, so in this order:
// - every surface has a solid color, as an attribute and a style, and every text its own: readable with nothing else;
// - the glow, round corners and the lamp line are decoration on top (CSS gradients, no picture);
// - <style> only makes phones and dark mode nicer. The headline fits a phone without it.
import { marks } from './mail-marks.mjs';
import { mailWords } from './mail-words.mjs';

export const colors = { page: '#eceef2', card: '#0a0b0f', edge: '#2a2d35', title: '#ffffff', text: '#d3d3da', small: '#a9a9b2', foot: '#5f626d', ink: '#14080c' };
const looks = {
  report: { mark: 'kiln', name: 'Kiln', a: '#fdba74', b: '#f43f5e', button: '#fb8168', glow: '#fb7a3c' },
  session: { mark: 'gather', name: 'Gather', a: '#5eead4', b: '#38a9f5', button: '#7bdcf0', glow: '#2dd4bf' },
};
const fonts = "Inter,-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif";
const escaped = (s) => s.replace(/[&<>"]/g, (c) => '&#' + c.charCodeAt(0) + ';');
const table = (attributes, inside) =>
  `<table role="presentation" cellpadding="0" cellspacing="0" border="0" ${attributes}>${inside}</table>`;
const link = (to, text, style) => `<a href="${escaped(to)}" style="${style}">${text}</a>`;

/** The mail in `language`: `open`, `stop` and `privacy` are links. `kind`: about a report, or about a session. */
export function look(kind, language, { open, stop, privacy }) {
  const l = looks[kind],
    c = colors,
    all = mailWords(language),
    raw = kind === 'session' ? { ...all, ...all.session } : all;
  const w = Object.fromEntries(['title', 'body', 'button', 'once', 'noReply', 'why', 'stop', 'privacy'].map((k) => [k, escaped(raw[k])]));
  const font = (size, line, weight = 400) => `font-family:${fonts};font-size:${size}px;line-height:${line};font-weight:${weight};`;

  const lamp = table(
    'width="46%" align="center"',
    `<tr><td height="4" bgcolor="${l.button}" style="height:4px;font-size:0;line-height:0;background-color:${l.button};background-image:linear-gradient(90deg,${l.a},#fff6ee 45%,#fff6ee 55%,${l.b});border-radius:0 0 9px 9px">&nbsp;</td></tr>`,
  );
  const name = table(
    '',
    `<tr><td style="padding-right:9px"><img src="cid:mark" width="26" height="26" alt="" style="display:block"></td><td style="${font(16, 1.2)}color:${c.title}">Glassworks <b>${l.name}</b></td></tr>`,
  );
  // An app that recolors text leaves the gradient alone. The fill color keeps the label dark on it then.
  const button = table(
    '',
    `<tr><td bgcolor="${l.button}" style="background-color:${l.button};background-image:linear-gradient(110deg,${l.a},${l.b});border-radius:999px">${link(open, w.button, `display:inline-block;padding:16px 32px;${font(17, 1.2, 600)}color:${c.ink};-webkit-text-fill-color:${c.ink};text-decoration:none`)}</td></tr>`,
  );
  const card = `<td bgcolor="${c.card}" style="background-color:${c.card};background-image:radial-gradient(70% 58% at 22% 0%,${l.glow}70,transparent 70%),radial-gradient(80% 66% at 82% 0%,${l.b}75,transparent 72%);border:1px solid ${c.edge};border-radius:28px">${table(
    'width="100%"',
    `<tr><td align="center" style="font-size:0;line-height:0">${lamp}</td></tr><tr><td class="in" style="padding:34px 32px 40px">${name}` +
      `<h1 class="big" style="margin:64px 0 16px;${font(36, 1.12, 300)}letter-spacing:-.03em;text-wrap:balance;color:${c.title}">${w.title}</h1>` +
      `<p style="margin:0 0 30px;${font(18, 1.5)}text-wrap:pretty;color:${c.text}">${w.body}</p>${button}` +
      `<p style="margin:32px 0 0;padding-top:22px;border-top:1px solid ${c.edge};${font(14.5, 1.55)}text-wrap:pretty;color:${c.small}">${w.once}<br>${w.noReply}</p></td></tr>`,
  )}</td>`;
  const quiet = 'color:inherit;text-decoration:underline';
  const foot = `<td class="foot" style="padding:20px 16px 0;${font(13, 1.55)}text-wrap:pretty;color:${c.foot}">${w.why}<br>${link(stop, w.stop, quiet)} &nbsp;·&nbsp; ${link(privacy, w.privacy, quiet)}</td>`;
  const html =
    `<!doctype html><html lang="${language}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width">` +
    '<meta name="color-scheme" content="light dark"><meta name="supported-color-schemes" content="light dark">' +
    `<title>${w.title}</title><style>:root{color-scheme:light dark}@media(min-width:560px){.in{padding:34px 44px 44px!important}.big{font-size:46px!important;line-height:1.08!important;margin-top:78px!important}}` +
    '@media(prefers-color-scheme:dark){.page{background-color:#050609!important}.foot{color:#8b8d97!important}}</style></head>' +
    `<body class="page" style="margin:0;padding:0;background-color:${c.page}"><div style="display:none;max-height:0;overflow:hidden">${w.body}</div>` +
    table(
      `width="100%" bgcolor="${c.page}" class="page" style="background-color:${c.page}"`,
      `<tr><td align="center" style="padding:24px 10px 32px">${table('width="600" style="width:100%;max-width:600px"', `<tr>${card}</tr><tr>${foot}</tr>`)}</td></tr>`,
    ) +
    '</body></html>';
  const text = [raw.title, raw.body, `${raw.button}: ${open}`, raw.once, raw.noReply, raw.why, `${raw.stop}: ${stop}`, `${raw.privacy}: ${privacy}`].join('\n\n');
  const pictures = [{ content: marks[l.mark], filename: 'glassworks.png', content_type: 'image/png', content_id: 'mark' }];
  return { subject: raw.title, html, text, pictures };
}
