// A page-world script of the parity extension's content.js, for the end-to-end tests that run it in Chromium.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const CONTENT = fileURLToPath(new URL('../../../engines/engine-vitro/src/androidTest/assets/parity-extension/content.js', import.meta.url));

/** A page-world script content.js injects: [name]'s template, as it is (found by its literal start and end). */
export function pageScript(name) {
  const src = readFileSync(CONTENT, 'utf8');
  const open = `function ${name}() {\n    return \``;
  const start = src.indexOf(open);
  assert.ok(start >= 0, `content.js has ${name}`);
  const from = start + open.length;
  const end = src.indexOf('`;\n  }', from);
  assert.ok(end > from, `content.js's ${name} ends`);
  // The templates have no ${} of their own; a backslash-escaped backtick would be unescaped by the template.
  return src.slice(from, end).split('\\`').join('`');
}
