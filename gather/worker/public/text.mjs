// Chat formatting: links, `code` and ``` blocks. Builds nodes, never HTML, so
// a message can only ever be text.
const node = (tag, text, className) => {
  const e = document.createElement(tag);
  if (text) e.textContent = text;
  if (className) e.className = className;
  return e;
};
const token = /`([^`\n]+)`|(https:\/\/[^\s<>"'`]+)/g;
function inline(parent, text) {
  let last = 0;
  for (const match of text.matchAll(token)) {
    parent.append(text.slice(last, match.index));
    last = match.index + match[0].length;
    if (match[1]) {
      parent.append(node('code', match[1]));
      continue;
    }
    // Sentence punctuation after a link belongs to the sentence.
    const url = match[2].replace(/[.,;:!?)\]]+$/, '');
    const a = node('a', url);
    a.href = url;
    a.target = '_blank';
    a.rel = 'noreferrer noopener';
    parent.append(a, match[2].slice(url.length));
  }
  parent.append(text.slice(last));
}
export function formatted(text) {
  const box = node('div', '', 'text');
  String(text)
    // eslint-disable-next-line security/detect-unsafe-regex -- one optional run of letters ending in a newline: linear
    .split(/```(?:[a-z]*\n)?/)
    .forEach((part, i) => {
      if (i % 2) {
        if (part.trim()) box.append(node('pre', part.replace(/\n$/, '')));
        return;
      }
      for (const block of part.split(/\n{2,}/)) {
        if (!block.trim()) continue;
        const p = node('p');
        inline(p, block.replace(/^\n+|\n+$/g, ''));
        box.append(p);
      }
    });
  return box;
}
