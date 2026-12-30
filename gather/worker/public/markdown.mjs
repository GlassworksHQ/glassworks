// What a chat message says, as blocks and inline pieces for text.mjs to draw. Markdown as people and agents type it,
// but these chats are full of shell commands, so a mark counts only where a command wouldn't have it: when in doubt,
// the text stays as typed. One pass over the lines and one over each line, so a hostile message costs no more than a
// long one.

// ---- inline ----

/** @typedef {{ kind: 'text' | 'code', text: string } | { kind: 'link', href: string, host: string, label: Piece[] | null, text: string } | { kind: 'strong' | 'em' | 's', parts: Piece[] }} Piece */

/** A link the page may open: https, and nobody's name in front of the host, which only makes it look like another one. */
export function safeLink(raw) {
  let url;
  try {
    url = new URL(raw);
  } catch {
    return null;
  }
  if (url.protocol !== 'https:' || url.username || url.password || !url.hostname) return null;
  return { href: url.href, host: url.host };
}
/** Whether words are the host a link goes to, or an address there that spells it out. */
function showsHost(text, host) {
  const typed = text.trim();
  const start = typed.toLowerCase();
  return start === host || (start.startsWith('https://' + host) && safeLink(typed)?.host === host);
}

const isSpace = (c) => c === undefined || /\s/.test(c);
/** Scripts that write without spaces, and emoji: a mark may stand right beside them. */
const isWide = (c) => c !== undefined && c >= '\u2e80';
const isMark = (c) => c === '*' || c === '_' || c === '~';

const beforeOpen = (c) => isSpace(c) || isWide(c) || isMark(c) || '([{"\'“‘«„—–,;'.includes(c);
const afterOpen = (c) => !isSpace(c) && !'/\\.,;:!?)]}|&=->%$'.includes(c);
const beforeClose = (c) => !isSpace(c) && !'/\\|([{=<'.includes(c);
function afterClose(c, next) {
  // `*boot*.img` is a file name, "*boot*." ends a sentence
  if (c !== undefined && '.,;:!?'.includes(c)) return isSpace(next) || isMark(next) || isWide(next) || ')"\'”’'.includes(next);
  return isSpace(c) || isWide(c) || isMark(c) || ')]}"\'”’»…—–'.includes(c);
}

const COMMANDS = new Set(
  ('adb am awk busybox cat cd chmod chown cmd cp curl cut dd df diff docker du dumpsys echo exit export fastboot find for ' +
    'getprop git grep gunzip gzip head if input insmod jq kill ln logcat ls magisk md5sum mkdir mknod mount mv nc node npm ' +
    'npx pip pm printf ps python python3 reboot rm scp sed setprop settings sh sha256sum sleep sort ssh strings su sudo ' +
    'svc sync tail tar tee test touch toybox tr umount uname uniq unzip wc wget while wm xargs xxd zip').split(' '),
);
/** Whether a line looks like a command or has one in it. Its single `*` and `_` stay as typed. */
function likeCommand(line) {
  const text = line.trimStart();
  return (
    COMMANDS.has(text.slice(0, 12).split(' ', 1)[0]) ||
    /(?:^|\s)--?[A-Za-z]/.test(text) || // -name, --all
    /(?:^|\s)[.~]{0,2}\/\w/.test(text) || // /sdcard, ./run, ~/dir
    /\*[./]|[./]\*/.test(text) || // *.zip, /data/*
    /\s(?:\||\|\||&&|>>?|2>&?1?)\s?|\$[({A-Za-z_]|;\s*$/.test(text)
  );
}
const isPrompt = (line) => /^\s*\$ /.test(line);

/** Where each run of backticks closes: the next run as long. */
function codeEnds(line) {
  const ends = new Map();
  const runs = [];
  for (let i = 0; i < line.length; i++) {
    if (line[i] !== '`') continue;
    const from = i;
    while (line[i + 1] === '`') i++;
    runs.push([from, i + 1]);
  }
  const next = new Map();
  for (const [from, to] of runs.reverse()) {
    if (next.has(to - from)) ends.set(from, next.get(to - from));
    next.set(to - from, from);
  }
  return ends;
}

/** The end of an address: at a space or a quote, without the sentence's punctuation or a bracket it didn't open. */
function addressEnd(line, from) {
  let to = from;
  let open = 0;
  while (to < line.length && !isSpace(line[to]) && !'<>"\'`'.includes(line[to])) {
    if (line[to] === '(') open++;
    else if (line[to] === ')') open--;
    to++;
  }
  for (; to > from; to--) {
    const c = line[to - 1];
    if (c === ')' && open < 0) open++;
    else if (!'.,;:!?]*'.includes(c)) break;
  }
  return to;
}

/** `[label](https://…)` at `from`, or null. Neither part may have a `[` in it, so no text is read twice. */
function namedLink(line, from) {
  let mid = from + 1;
  while (mid < line.length && line[mid] !== ']' && line[mid] !== '[') mid++;
  if (!line.startsWith('](https://', mid)) return null;
  let to = mid + 2;
  let open = 0;
  for (; to < line.length && !isSpace(line[to]) && !'[<>"`'.includes(line[to]); to++) {
    if (line[to] === '(') open++;
    else if (line[to] === ')' && open-- === 0) {
      const link = safeLink(line.slice(mid + 2, to));
      return link && { ...link, label: line.slice(from + 1, mid), url: line.slice(mid + 2, to), to: to + 1 };
    }
  }
  return null;
}

/** @returns {Piece[]} */
export function inline(line, links = true) {
  if (isPrompt(line)) return [{ kind: 'text', text: line }];
  const ends = codeEnds(line);
  const list = []; // pieces, and marks that may still turn out to be text
  let last = 0;
  let prose = ''; // the line without its code and links
  const upTo = (i) => {
    if (i > last) list.push({ kind: 'text', text: line.slice(last, i) });
    prose += line.slice(last, i);
  };
  for (let i = 0; i < line.length; ) {
    const c = line[i];
    if (c === '`') {
      let to = i;
      while (line[to] === '`') to++;
      const end = ends.get(i);
      if (end === undefined || blank(line.slice(to, end))) i = to;
      else {
        upTo(i);
        let text = line.slice(to, end);
        // `` `x` `` has its spaces only to hold the backticks apart
        if (to - i > 1 && text.trim() && text.startsWith(' ') && text.endsWith(' ')) text = text.slice(1, -1);
        list.push({ kind: 'code', text });
        i = last = end + (to - i);
      }
    } else if (links && c === 'h' && line.startsWith('https://', i)) {
      const to = addressEnd(line, i);
      const text = line.slice(i, to);
      const link = safeLink(text);
      if (link) {
        upTo(i);
        list.push({ kind: 'link', ...link, label: null, text });
        last = to;
      }
      i = Math.max(to, i + 1);
    } else if (links && c === '[') {
      const link = namedLink(line, i);
      if (!link) i++;
      else {
        const image = line[i - 1] === '!' && i - 1 >= last;
        upTo(image ? i - 1 : i);
        // a label nobody can see is none
        const label = /[^\s\p{C}\p{Z}\u115f\u1160\u2800\u3164]/u.test(link.label) ? inline(link.label.trim(), false) : null;
        list.push({ kind: 'link', href: link.href, host: link.host, label, text: label ? link.label.trim() : link.url });
        i = last = link.to;
      }
    } else if (isMark(c)) {
      let to = i;
      while (line[to] === c) to++;
      const size = to - i;
      const known = c === '*' ? size <= 3 : c === '_' ? size === 1 : size === 2;
      const opens = known && beforeOpen(line[i - 1]) && afterOpen(line[to]);
      const closes = known && beforeClose(line[i - 1]) && afterClose(line[to], line[to + 1]) && i > 0;
      if (opens || closes) {
        upTo(i);
        list.push({ kind: 'mark', text: line.slice(i, to), key: c + size, single: size === 1, opens, closes });
        last = to;
      }
      i = to;
    } else i++;
  }
  upTo(line.length);
  return paired(list, likeCommand(prose));
}

const TAGS = { '*1': ['em'], _1: ['em'], '*2': ['strong'], '*3': ['strong', 'em'], '~2': ['s'] };
/** Pairs each closing mark with the nearest open one like it; any other mark is text. */
function paired(list, command) {
  const open = new Map(); // key -> where it opened
  const starts = new Map();
  const stops = new Set();
  list.forEach((piece, at) => {
    if (piece.kind !== 'mark' || (piece.single && command)) return;
    const from = open.get(piece.key);
    if (piece.closes && from !== undefined && from < at - 1) {
      starts.set(from, piece.key);
      stops.add(at);
      for (const [key, i] of open) if (i >= from) open.delete(key);
    } else if (piece.opens) open.set(piece.key, at);
  });
  const root = [];
  const stack = [root];
  const add = (piece) => {
    const parts = stack.at(-1);
    const before = parts.at(-1);
    if (piece.kind === 'text' && before?.kind === 'text') before.text += piece.text;
    else parts.push(piece);
  };
  list.forEach((piece, at) => {
    if (starts.has(at)) {
      const inner = [];
      const wrapped = TAGS[starts.get(at)].reduceRight((parts, kind) => [{ kind, parts }], inner);
      add(wrapped[0]);
      stack.push(inner);
    } else if (stops.has(at)) stack.pop();
    else add(piece.kind === 'mark' ? { kind: 'text', text: piece.text } : piece);
  });
  return root;
}

/** Whether a link has to say where it goes, beside its own words. */
export const hidesHost = (link) => !showsHost(link.text, link.host);

// ---- blocks ----

const LANGUAGES = new Set(
  ('awk bash bat c cmd conf console cpp cs css csv diff dts go html http ini java javascript js json jsonc jsx kotlin kt ' +
    'log lua make makefile markdown md patch plaintext powershell properties ps1 py python rb rs ruby rust sh shell ' +
    'shellsession sql svg swift text toml ts tsx txt typescript xml yaml yml zsh').split(' '),
);
const FENCE = '```';
const blank = (line) => line === undefined || line.trim() === '';
const indentOf = (line) => line.length - line.trimStart().length;

/** How many backticks a line is, with nothing else on it. */
function ticksOnly(line) {
  const text = line.trim();
  let to = 0;
  while (text[to] === '`') to++;
  return to === text.length ? to : 0;
}
/** The backticks a line of words ends with, if it has no ``` before them. */
function ticksBehind(line) {
  const text = line.trimEnd();
  let from = text.length;
  while (text[from - 1] === '`') from--;
  return text.indexOf(FENCE) === from && !isQuote(line) ? text.length - from : 0;
}
/**
 * The line after `at` that closes a block of `size` backticks, or -1: one with only as many, and if there is none,
 * the first one that ends in them. `none` keeps the sizes nothing closes any more, so the rest isn't read again.
 */
function closes(lines, at, size, none) {
  for (const [kind, count] of [['only', ticksOnly], ['behind', ticksBehind]]) {
    if (size >= (none[kind] ?? Infinity)) continue;
    for (let i = at + 1; i < lines.length; i++) if (count(lines[i]) >= size) return i;
    none[kind] = size;
  }
  return -1;
}
/** `line` without as many of its spaces in front as the block's first line has. A tab is the code's own. */
function outdent(line, spaces) {
  let from = 0;
  while (from < spaces && line[from] === ' ') from++;
  return line.slice(from);
}
/** A code block that starts on line `at` (after `before`, words on the same line), or null. */
function fenced(lines, at, none) {
  const line = lines[at];
  const start = line.indexOf(FENCE);
  if (start < 0 || isPrompt(line)) return null;
  const before = line.slice(0, start);
  let ticks = start;
  while (line[ticks] === '`') ticks++;
  const rest = line.slice(ticks);
  const again = rest.indexOf(FENCE);
  if (again >= 0) {
    // all on one line of its own; within a sentence it's inline code
    const text = rest.slice(0, again);
    return blank(before) && blank(rest.slice(again).replaceAll('`', '')) && !blank(text) && !text.includes('`')
      ? { before: '', code: text.trim(), language: '', to: at + 1 }
      : null;
  }
  if (rest.includes('`')) return null;
  const word = rest.trim();
  const language = LANGUAGES.has(word.toLowerCase()) ? word : '';
  // "Run this: ```" opens one, a sentence with ``` somewhere in it doesn't
  if (!blank(before) && word && !language) return null;
  const end = closes(lines, at, ticks - start, none);
  if (end < 0 && !blank(before)) return null;
  const spaces = blank(before) ? before.length - before.replace(/^ +/, '').length : 0;
  const code = lines.slice(at + 1, end < 0 ? lines.length : end).map((text) => outdent(text, spaces));
  if (word && !language) code.unshift(rest.trimStart());
  if (end >= 0 && !ticksOnly(lines[end])) code.push(outdent(lines[end].trimEnd().slice(0, -ticksBehind(lines[end])), spaces));
  if (code.every(blank)) return null;
  while (end < 0 && blank(code.at(-1))) code.pop();
  return { before, code: code.join('\n'), language, to: end < 0 ? lines.length : end + 1 };
}

/** The mark of a list's line: `- x`, `* x`, `1. x`, `1) x`. */
function marker(line) {
  const indent = indentOf(line);
  const text = line.slice(indent);
  const [mark] = /^(?:[-*]|\d{1,3}[.)])(?= )/.exec(text) || [];
  if (!mark) return null;
  const rest = text.slice(mark.length).trimStart();
  if (!rest) return null;
  const number = parseInt(mark, 10);
  if (Number.isNaN(number)) {
    // `* * * * * command` is a crontab's line
    return mark === '*' && rest[0] === '*' && isSpace(rest[1]) ? null : { indent, ordered: false, text: rest, at: line.length - rest.length };
  }
  return String(number).length === mark.length - 1 ? { indent, ordered: true, number, text: rest, at: line.length - rest.length } : null;
}

/** A table's cells: split at each `|` outside `code`, where `\|` stands for one in a cell. */
function cells(line) {
  const text = line.trim();
  const ends = codeEnds(text);
  const row = [''];
  let i = text[0] === '|' ? 1 : 0;
  while (i < text.length) {
    const end = ends.get(i);
    if (end !== undefined) {
      let to = end;
      while (text[to] === '`') to++;
      row[row.length - 1] += text.slice(i, to).replaceAll('\\|', '|');
      i = to;
    } else if (text[i] === '`') {
      while (text[i] === '`') row[row.length - 1] += text[i++];
    } else if (text[i] === '\\' && text[i + 1] === '|') {
      row[row.length - 1] += '|';
      i += 2;
    } else if (text[i] === '|') {
      if (i < text.length - 1) row.push('');
      i++;
    } else row[row.length - 1] += text[i++];
  }
  return row.map((cell) => cell.trim());
}
const MOST_COLUMNS = 8;
const MOST_ROWS = 40;
/** A small table whose rows all fit its head, or null: a cell that has no column would be lost. */
function table(lines, at) {
  if (!lines[at].includes('|') || !lines[at + 1]?.includes('-') || !lines[at + 1].includes('|')) return null;
  const rule = cells(lines[at + 1]);
  if (rule.length < 2 || rule.length > MOST_COLUMNS || !rule.every((cell) => /^:?-+:?$/.test(cell))) return null;
  const head = cells(lines[at]);
  if (head.length !== rule.length) return null;
  const rows = [];
  let to = at + 2;
  for (; to < lines.length && lines[to].includes('|') && !blank(lines[to]); to++) {
    const row = cells(lines[to]);
    if (row.length > head.length || rows.length === MOST_ROWS) return null;
    rows.push(row);
  }
  const align = rule.map((cell) => (cell.endsWith(':') ? (cell.startsWith(':') ? 'center' : 'right') : ''));
  return rows.length ? { kind: 'table', head, rows, align, to } : null;
}

/** `## Findings`, and `# Findings` where it can't be a comment in a script or a root shell's prompt. */
function heading(lines, at) {
  const [all, marks, text] = /^(#{1,6}) +(\S.*)$/.exec(lines[at]) || [];
  if (!all) return null;
  if (marks.length === 1) {
    const next = lines[at + 1];
    const alone = blank(lines[at - 1]) && (blank(next) || !!marker(next) || next.startsWith(FENCE));
    if (!alone || !/^[^a-z$./~\\-]/.test(text) || likeCommand(text)) return null;
  }
  return { kind: 'heading', level: marks.length, text: text.trimEnd() };
}

/** @param {string} text */
export const blocks = (text) => parse(String(text).replaceAll('\r\n', '\n').split('\n'), false);

function parse(lines, quoted) {
  const out = [];
  let list = null; // the open list, whose items go on
  let into = null; // the text that the next line goes on in
  const none = {};
  const words = (line, where) => {
    if (into?.where === where) into.lines.push(line);
    else where.push((into = { kind: 'text', lines: [line], where }));
  };
  /** The item an indented line belongs to, or null. */
  const itemAt = (indent) => {
    if (!list || indent < list.indent + 2) return null;
    const item = list.items.at(-1);
    const inner = item.blocks.at(-1);
    return inner?.kind === 'list' && indent >= inner.indent + 2 ? inner.items.at(-1) : item;
  };
  const start = (mark) => ({ kind: 'list', ordered: mark.ordered, indent: mark.indent, items: [] });
  const item = (where, mark) => {
    const made = { number: mark.number, at: mark.at, blocks: [] };
    where.items.push(made);
    into = null;
    words(mark.text, made.blocks);
  };

  for (let i = 0; i < lines.length; i++) {
    const line = lines[i];
    if (blank(line)) {
      into = null;
      continue;
    }
    const indent = indentOf(line);
    const before = lines[i - 1];
    const afterWords = into !== null && !blank(before);
    // a command that goes on after a `\` is one command
    const goesOn = afterWords && before.endsWith('\\');

    // in a quote it's the quote's
    const code = !goesOn && !isQuote(line) && fenced(lines, i, none);
    if (code) {
      let next = code.to;
      while (next < lines.length && blank(lines[next])) next++;
      const then = next < lines.length ? marker(lines[next]) : null;
      // flush left between two steps it's still the first one's
      const between = list?.ordered && list.items.length > 0 && then?.ordered && then.indent === list.indent && then.number === list.items.at(-1).number + 1;
      const owner = itemAt(indent) || (between ? list.items.at(-1) : null);
      const where = owner ? owner.blocks : out;
      if (!owner) list = null;
      if (!blank(code.before)) words(code.before.trimEnd(), where);
      where.push({ kind: 'code', text: code.code, language: code.language });
      into = null;
      i = code.to - 1;
      continue;
    }

    const mark = goesOn ? null : marker(line);
    // within a paragraph a number may only be a sentence's
    const counts = mark && (!mark.ordered || !afterWords || list || mark.number === 1 || before.trimEnd().endsWith(':'));
    if (counts) {
      if (list && indent >= list.indent + 2) {
        const parent = list.items.at(-1);
        let inner = parent.blocks.at(-1);
        if (inner?.kind !== 'list' || inner.ordered !== mark.ordered) parent.blocks.push((inner = start(mark)));
        item(inner, mark);
      } else {
        if (!list || list.ordered !== mark.ordered) out.push((list = start(mark)));
        item(list, mark);
      }
      continue;
    }

    const owner = itemAt(indent);
    if (owner) {
      words(line.slice(Math.min(indent, owner.at)), owner.blocks);
      continue;
    }
    list = null;

    const title = goesOn ? null : heading(lines, i);
    if (title) {
      out.push(title);
      into = null;
      continue;
    }
    if (/^(-{3,5}|\*{3,5}|_{3,5})\s*$/.test(line) && blank(before) && blank(lines[i + 1])) {
      out.push({ kind: 'rule' });
      into = null;
      continue;
    }
    const grid = goesOn ? null : table(lines, i);
    if (grid) {
      out.push(grid);
      into = null;
      i = grid.to - 1;
      continue;
    }
    // Right under other words, `> ` may be a shell that waits for more.
    if (!quoted && isQuote(line) && (!afterWords || before.trimEnd().endsWith(':')) && !/^> +[~./&]\S*$/.test(line)) {
      let to = i;
      while (to < lines.length && isQuote(lines[to])) to++;
      out.push({ kind: 'quote', blocks: parse(lines.slice(i, to).map((l) => l.slice(l[1] === ' ' ? 2 : 1)), true) });
      into = null;
      i = to - 1;
      continue;
    }
    words(line, out);
  }
  return out;
}
const isQuote = (line) => line === '>' || line.startsWith('> ');
