"use client";

import { useMemo, useState } from "react";
import { manage as m } from "@/components/Manage";
import { adapt, dashboardIds, domain, inventory, suggest } from "@/lib/dashboardEntities";
import s from "../gallery.module.css";

export function EntityMatcher({ slug, yaml }: { slug: string; yaml: string }) {
  const examples = useMemo(() => dashboardIds(yaml), [yaml]);
  const [text, setText] = useState("");
  const [overrides, setOverrides] = useState<Record<string, string>>({});
  const ids = inventory(text);
  const rows = examples.map(example => {
    const options = ids.filter(id => domain(id) === domain(example));
    const matches = suggest(example, options);
    const choice = overrides[example] ?? (matches.length === 1 ? matches[0] : "");
    const status = choice ? (example in overrides ? "Selected" : "Suggested") :
      example in overrides ? "Kept" : matches.length > 1 ? "Several matches" : "No match";
    return { example, options, choice, status };
  });
  const remaining = rows.filter(row => !row.choice).length;

  function download() {
    const choices = Object.fromEntries(rows.map(row => [row.example, row.choice]));
    const file = new Blob([adapt(yaml, choices)], { type: "application/yaml;charset=utf-8" });
    const link = document.createElement("a");
    link.href = URL.createObjectURL(file);
    link.download = `${slug}.yaml`;
    link.click();
    setTimeout(() => URL.revokeObjectURL(link.href), 1000);
  }

  return (
    <div className={s.body}>
      <label htmlFor="entities">
        Paste one entity ID per line from Home Assistant. Names after a space are ignored.
        Your list stays in this tab. Editing it resets your choices.
      </label>
      <textarea id="entities" rows={3} spellCheck={false} autoComplete="off" autoCorrect="off" autoCapitalize="none"
        placeholder={"light.kitchen_ceiling\nsensor.kitchen_temperature"} value={text}
        onChange={event => { setText(event.target.value); setOverrides({}); }} />
      <details>
        <summary>Review {examples.length} entities</summary>
        {rows.map(({ example, choice, options, status }) => (
          <label key={example} className={s.match}>
            <code>{example}</code>
            <small>{status}</small>
            <select value={choice} disabled={!options.length}
              onChange={event => setOverrides({ ...overrides, [example]: event.target.value })}>
              <option value="">Keep example ID</option>
              {options.map(id => <option key={id}>{id}</option>)}
            </select>
            {choice.length > 20 && <code className={s.longId}>{choice}</code>}
          </label>
        ))}
      </details>
      <p aria-live="polite">
        {text.trim() ? `Found ${ids.length} valid ${ids.length === 1 ? "ID" : "IDs"}. Unmatched entities (${remaining} of ${examples.length}) keep their example IDs.` : "Leave the list blank to download the original example."}
        {" "}Replace any missing IDs or remove their controls before use.
      </p>
      <button type="button" className={m.btn} onClick={download}>Download YAML</button>
    </div>
  );
}
