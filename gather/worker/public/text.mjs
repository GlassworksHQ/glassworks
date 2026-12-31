// Draws a chat message (markdown.mjs). It makes nodes, never HTML, so a message can only ever be text.
import { blocks, hidesHost, inline } from './markdown.mjs';

const node = (tag, text, className) => {
  const e = document.createElement(tag);
  if (text) e.textContent = text;
  if (className) e.className = className;
  return e;
};
/** Its own direction, so its letters can't turn the ones after it around. */
const apart = (...parts) => {
  const e = node('bdi');
  e.append(...parts);
  return e;
};
function link(to) {
  const { href, host, label, text } = to;
  const a = node('a');
  a.href = a.title = href;
  a.target = '_blank';
  a.rel = 'noreferrer noopener';
  a.append(apart(...(label ? label.map(piece) : [text])));
  // Messages come from strangers: other words never hide where a link goes.
  if (hidesHost(to)) {
    const where = node('span', '', 'host');
    where.append('(', apart(host), ')');
    a.append(' ', where);
  }
  return a;
}
function piece(p) {
  if (p.kind === 'text') return p.text;
  if (p.kind === 'code') return node('code', p.text);
  if (p.kind === 'link') return link(p);
  const e = node(p.kind);
  e.append(...p.parts.map(piece));
  return e;
}
/** Lines of text, broken where they were typed. */
function write(e, lines) {
  lines.forEach((line, i) => {
    if (i) e.append('\n');
    e.append(...inline(line).map(piece));
  });
  return e;
}

function code({ text, language }) {
  const box = node('div', '', 'code');
  const pre = node('pre', text);
  const copy = node('button', 'Copy', 'quiet');
  copy.type = 'button';
  copy.setAttribute('aria-label', 'Copy code');
  copy.onclick = async () => {
    let said = 'Copied';
    try {
      await navigator.clipboard.writeText(text);
    } catch {
      getSelection().selectAllChildren(pre);
      said = 'Selected';
    }
    copy.textContent = said;
    copy.setAttribute('aria-label', said === 'Copied' ? 'Code copied' : 'Code selected, copy it yourself');
    setTimeout(() => {
      copy.textContent = 'Copy';
      copy.setAttribute('aria-label', 'Copy code');
    }, 2500);
  };
  const side = node('div', '', 'side');
  if (language) side.append(node('small', language));
  side.append(copy);
  box.append(pre, side);
  return box;
}

function list({ ordered, items }) {
  const e = node(ordered ? 'ol' : 'ul');
  if (ordered) {
    e.start = items[0].number;
    if (items.some((item) => item.number > 99)) e.className = 'wide';
  }
  items.forEach((item, i) => {
    const li = node('li');
    // the numbers stay as typed
    if (ordered && i && item.number !== items[i - 1].number + 1) li.value = item.number;
    li.append(...item.blocks.map((b, n) => (b.kind === 'text' && !n ? write(node('span'), b.lines) : block(b))));
    e.append(li);
  });
  return e;
}

function table({ head, rows, align }) {
  const grid = node('table');
  const line = (cells, tag) => {
    const tr = node('tr');
    head.forEach((_, i) => {
      const cell = write(node(tag, '', align[i]), [cells[i] ?? '']);
      if (tag === 'th') cell.scope = 'col';
      tr.append(cell);
    });
    return tr;
  };
  const top = node('thead');
  top.append(line(head, 'th'));
  const body = node('tbody');
  body.append(...rows.map((row) => line(row, 'td')));
  grid.append(top, body);
  const box = node('div', '', 'table');
  box.append(grid);
  return box;
}

function block(b) {
  switch (b.kind) {
    case 'code':
      return code(b);
    case 'list':
      return list(b);
    case 'table':
      return table(b);
    case 'rule':
      return node('hr');
    case 'quote': {
      const e = node('blockquote');
      e.append(...b.blocks.map(block));
      return e;
    }
    case 'heading': {
      // Bold, but no heading of the page: it's something somebody said.
      const e = node('p', '', b.level < 3 ? 'title' : '');
      e.append(write(node('strong'), [b.text]));
      return e;
    }
    default:
      return write(node('p'), b.lines);
  }
}

export function formatted(text) {
  const box = node('div', '', 'text');
  box.append(...blocks(text).map(block));
  return box;
}
