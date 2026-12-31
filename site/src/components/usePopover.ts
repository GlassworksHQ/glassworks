"use client";

import { useCallback, useEffect, useSyncExternalStore } from "react";

/*
 * The bar's menus are HTML popovers: the browser opens and closes them (Enter, Space, a click, Escape, a click
 * outside), puts focus back on the button and draws them above the page, all before the page's JavaScript is there.
 * React only reads the state, for aria-expanded, and closes a menu when the page changes under it. Until React runs the
 * button has no aria-expanded, which would go stale: the browser tells screen readers the popover's own state
 * (https://w3c.github.io/html-aam/#att-popovertarget).
 */

function isOpen(id: string) {
  try {
    return document.getElementById(id)?.matches(":popover-open") ?? false;
  } catch {
    return false; // a browser without popovers doesn't know the selector
  }
}

export function closePopover(id: string) {
  if (isOpen(id)) document.getElementById(id)?.hidePopover();
}

/** Whether the popover [id] is open, undefined on the server. It closes when [path] changes, the back button included. */
export function usePopover(id: string, path: string): boolean | undefined {
  const subscribe = useCallback((changed: () => void) => {
    const el = document.getElementById(id);
    el?.addEventListener("toggle", changed);
    return () => el?.removeEventListener("toggle", changed);
  }, [id]);
  useEffect(() => () => { closePopover(id); }, [id, path]);
  return useSyncExternalStore(subscribe, () => isOpen(id), () => undefined);
}
