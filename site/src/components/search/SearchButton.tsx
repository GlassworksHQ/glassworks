"use client";

import { useSyncExternalStore } from "react";
import s from "./Search.module.css";

/** Opens the search dialog (SearchDialog listens for this event, and for ⌘K / Ctrl+K). */
export const openSearch = () => window.dispatchEvent(new Event("gw:search"));

const never = () => () => {};
const shortcutHere = () => (/Mac|iPhone|iPad|iPod/i.test(navigator.platform || navigator.userAgent) ? "⌘K" : "Ctrl K");

const Glass = () => (
  <svg viewBox="0 0 24 24" aria-hidden="true" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round">
    <circle cx="11" cy="11" r="6.5" />
    <path d="m16 16 4.5 4.5" />
  </svg>
);

export function SearchButton({ variant = "side" }: { variant?: "side" | "big" | "icon" }) {
  // the page is built with ⌘K; Ctrl K where there's no ⌘
  const shortcut = useSyncExternalStore(never, shortcutHere, () => "⌘K");

  if (variant === "icon") {
    return (
      <button type="button" className={s.icon} onClick={openSearch} aria-label="Search the docs">
        <Glass />
      </button>
    );
  }
  return (
    <button type="button" className={`${s.btn} ${variant === "big" ? s.big : ""}`} onClick={openSearch}>
      <Glass />
      Search the docs
      <kbd>{shortcut}</kbd>
    </button>
  );
}
