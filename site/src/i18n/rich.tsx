// A sentence with markup in it (a link, a bold name): the whole sentence is one message, and each piece of markup is an
// argument the page draws. The same as Kiln's (kiln/apps/kiln/src/i18n/rich.tsx).
import { Fragment, type ReactNode } from "react";
import type { T } from "./text";

const MARK = "\u0001";

export function rich(t: T, key: string, nodes: Record<string, ReactNode>, args: Record<string, string | number> = {}): ReactNode {
  const marks = Object.fromEntries(Object.keys(nodes).map((k) => [k, `${MARK}${k}${MARK}`]));
  // even parts are text, odd ones a node's name
  return t(key, { ...args, ...marks })
    .split(MARK)
    .map((part, i) => <Fragment key={i}>{i % 2 ? nodes[part] : part}</Fragment>);
}

/** A title that breaks where its text does. */
export const lines = (text: string): ReactNode =>
  text.split("\n").map((line, i) => <Fragment key={i}>{i > 0 && <>{" "}<br /></>}{line}</Fragment>);
