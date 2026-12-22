import type { ReactNode } from "react";
import { TextProvider } from "./client";
import { textsIn } from "./text";

/** Gives the client components under it their text in [lang]: the keys that start with one of [ns], separated by spaces. */
export function ClientText({ lang, ns, children }: { lang: string; ns: string; children: ReactNode }) {
  return (
    <TextProvider lang={lang} texts={textsIn(lang, ns.split(" "))}>
      {children}
    </TextProvider>
  );
}
