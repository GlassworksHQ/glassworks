// A sentence with markup in it (a bold label, a code line, a link): the whole sentence is one message, and each piece
// of markup is an argument the screen draws.
import type { Args } from '@glassworks/i18n';
import { Fragment, type ReactNode } from 'react';

const MARK = '\u0001';

/**
 * [key]'s text with each of [nodes] drawn where the message names it: `rich(t, 'lan.pair.off.body', { allow: <b>…</b> })` for
 * `"Choose {allow} on…"`. [args] fill the plain ones.
 */
export function rich(t: (key: string, args?: Args) => string, key: string, nodes: Record<string, ReactNode>, args: Args = {}): ReactNode {
  const marks = Object.fromEntries(Object.keys(nodes).map((k) => [k, `${MARK}${k}${MARK}`]));
  const parts = t(key, { ...args, ...marks }).split(MARK);
  // even parts are text, odd ones a node's name
  return parts.map((p, i) => <Fragment key={i}>{i % 2 ? nodes[p] : p}</Fragment>);
}
