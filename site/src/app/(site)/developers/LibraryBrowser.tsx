"use client";

import { useState } from "react";
import Link from "next/link";
import { CopySnippet } from "../../../components/CopySnippet";
import s from "./developers.module.css";

type Library = {
  name: string;
  description: string;
  platform: string;
  href: string;
  status?: string;
  api?: string;
  install?: string;
};

export function LibraryBrowser({ packages }: { packages: Library[] }) {
  const [query, setQuery] = useState("");
  const [platform, setPlatform] = useState("All");
  const term = query.trim().toLowerCase();
  const results = packages.filter((lib) => (platform === "All" || platform === lib.platform)
    && [lib.name, lib.description, lib.platform].some((value) => value.toLowerCase().includes(term)));

  return (
    <section id="libraries" className={s.libraries} aria-labelledby="library-title">
      <div className={s.heading}>
        <h2 id="library-title">Standalone libraries</h2>
        <Link href="/docs/libraries">All library docs →</Link>
      </div>
      <p>Use these MIT libraries in your own project, with or without Glassworks.</p>
      <div className={s.browser}>
        <div className={s.toolbar}>
          <input type="search" placeholder="Find a library…" aria-label="Search libraries" value={query} onChange={(event) => { setQuery(event.target.value); }} />
          <div role="group" aria-label="Filter by language">
            {["All", "Kotlin", "TypeScript"].map((item) => (
              <button key={item} type="button" aria-pressed={platform === item} onClick={() => { setPlatform(item); }}>{item}</button>
            ))}
          </div>
        </div>
        <div role="status" className={s.count}>{results.length} {results.length === 1 ? "library" : "libraries"}</div>
        {results.length === 0 && (
          <button type="button" className={s.reset} onClick={() => { setQuery(""); setPlatform("All"); }}>Clear search and filters</button>
        )}
        <ul className={s.packages}>
          {results.map((lib) => (
            <li key={lib.name}>
              <div className={s.row}>
                <Link href={lib.href}>
                  <code>{lib.name}</code>
                  {lib.status && <small>{lib.status}</small>}
                  <p>{lib.description}</p>
                </Link>
                <div className={s.references}>
                  {lib.name === "esphome-api" && <Link href={`${lib.href}#use`}>Example →</Link>}
                  {lib.api && <a href={lib.api} aria-label={`${lib.name} API reference`}>API {lib.api.startsWith("/") ? "→" : "↗"}</a>}
                </div>
              </div>
              {lib.install && (
                <details>
                  <summary>Install <span>{lib.platform === "Kotlin" ? "Gradle" : "npm"}</span></summary>
                  <CopySnippet code={lib.install} label={lib.platform === "Kotlin" ? "build.gradle.kts" : "Terminal"} />
                </details>
              )}
            </li>
          ))}
        </ul>
      </div>
    </section>
  );
}
