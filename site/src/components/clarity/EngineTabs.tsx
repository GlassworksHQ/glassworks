"use client";

import { useId, useState, type ReactNode } from "react";
import s from "./Clarity.module.css";

/** One view to switch to: its button's label and what it shows. The panels are rendered on the server. */
export type View = { id: string; label: ReactNode; panel: ReactNode };

/**
 * Tabs over a frame's Clarity per engine: what Vitro changes, Vitro, the web engine. Arrow keys move between tabs.
 * Without JavaScript the first view shows.
 */
export function EngineTabs({ views }: { views: View[] }) {
  const [on, setOn] = useState(views[0]?.id);
  const base = useId();
  const move = (i: number) => {
    const v = views[(i + views.length) % views.length];
    setOn(v.id);
    document.getElementById(`${base}-tab-${v.id}`)?.focus();
  };
  return (
    <div>
      <div className={s.tabs} role="tablist" aria-label="Engine">
        {views.map((v, i) => (
          <button
            key={v.id}
            id={`${base}-tab-${v.id}`}
            type="button"
            role="tab"
            aria-selected={on === v.id}
            aria-controls={`${base}-panel-${v.id}`}
            tabIndex={on === v.id ? 0 : -1}
            className={s.tab}
            onClick={() => setOn(v.id)}
            onKeyDown={(e) => {
              if (e.key === "ArrowRight") move(i + 1);
              else if (e.key === "ArrowLeft") move(i - 1);
            }}
          >
            {v.label}
          </button>
        ))}
      </div>
      {views.map((v) => (
        <div
          key={v.id}
          id={`${base}-panel-${v.id}`}
          role="tabpanel"
          aria-labelledby={`${base}-tab-${v.id}`}
          hidden={on !== v.id}
          className={s.tabPanel}
        >
          {v.panel}
        </div>
      ))}
    </div>
  );
}

/** The dashboards to compare on, as a row of pressed buttons; the heaviest shows first, where engines differ most. */
export function PageSwitch({ views, initial, legend }: { views: View[]; initial: string; legend: ReactNode }) {
  const [on, setOn] = useState(initial);
  return (
    <div>
      <div className={s.cmpBar}>
        <div className={s.pages} role="group" aria-label="Dashboard">
          {views.map((v) => (
            <button key={v.id} type="button" aria-pressed={on === v.id} className={s.page} onClick={() => setOn(v.id)}>
              {v.label}
            </button>
          ))}
        </div>
        {legend}
      </div>
      {views.map((v) => (
        <div key={v.id} hidden={on !== v.id}>
          {v.panel}
        </div>
      ))}
    </div>
  );
}
