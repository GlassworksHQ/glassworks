"use client";

import { usePathname } from "next/navigation";
import { useSyncExternalStore } from "react";
import { splitPath } from "./langs";

const never = () => () => {};

/**
 * The address's language, for an element with [id] that carries it as its `lang`. One 404 page is built, in English, and
 * answers at every address, /de/… too: hydration starts from the language that element's HTML is in, then takes the
 * address's. A page built for its own address is in its language from the start.
 */
export function useAddressLang(id: string): string {
  const [lang] = splitPath(usePathname());
  return useSyncExternalStore(
    never,
    () => lang,
    () => (typeof document === "undefined" ? lang : document.getElementById(id)?.lang || lang),
  );
}
