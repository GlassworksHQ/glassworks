"use client";

import { Fragment, useDeferredValue, useEffect, useMemo, useState } from "react";
import { EXPORT_COMMAND, SAMPLE_DASHBOARD, auditDashboard, auditTemplate, isTemplate, type VitroAuditResult } from "@/lib/vitroCompat";
import { summarize, type ViewSummary } from "@/lib/vitroSummary";
import { groupName, groupReason, leadLines, summaryText } from "@/lib/vitroSummaryText";
import { fillTemplate } from "@/lib/vitroTemplateFill";
import { useT } from "@/i18n/client";
import { rich } from "@/i18n/rich";
import { manage as m } from "./Manage";
import s from "./VitroAudit.module.css";

/** The checker's reasons and notes, with their `code` spans shown as code. */
function Ticked({ text }: { text: string }) {
  return (
    <>
      {text.split("`").map((part, i) => (i % 2 === 1 ? <code key={i}>{part}</code> : part))}
    </>
  );
}

/** The text's result, or `busy` while a template is being filled in. */
function useAudit(text: string): VitroAuditResult | "busy" | null {
  const template = useMemo(() => isTemplate(text), [text]);
  const plain = useMemo(() => (text.trim() === "" || template ? null : auditDashboard(text)), [text, template]);
  const [done, setDone] = useState<{ text: string; result: VitroAuditResult } | null>(null);
  useEffect(() => {
    if (!template) return;
    let cancel = () => {};
    // not for every key pressed
    const wait = setTimeout(() => {
      const job = fillTemplate(text);
      cancel = job.cancel;
      void job.result.then((filled) => { setDone({ text, result: auditTemplate(text, filled) }); });
    }, 250);
    return () => {
      clearTimeout(wait);
      cancel();
    };
  }, [text, template]);
  if (!template) return plain;
  return done?.text === text ? done.result : "busy";
}

export function VitroAudit({ featured = false }: { featured?: boolean }) {
  const t = useT();
  const [text, setText] = useState("");
  const deferred = useDeferredValue(text);
  const state = useAudit(deferred);
  const result = state === "busy" ? null : state;

  return (
    <section id="vitro-check" className={featured ? `${s.section} ${s.featured}` : s.section} aria-labelledby="vitro-check-heading">
      <div className={s.head}>
        {!featured && <span className="label">Vitro compatibility check</span>}
        <h2 id="vitro-check-heading">{t("audit.title")}</h2>
        {featured ? (
          <>
            <p>{t("audit.lede")}</p>
            <p className={s.rules}>{rich(t, "audit.rules", { rules: <a href="/vitro-compat.json">{t("audit.rules.link")}</a> })}</p>
          </>
        ) : (
          <p>
            Paste your Lovelace YAML or JSON to see which cards Vitro draws itself, which ones open in a small browser view or in Home Assistant’s own page, and why. It follows the same rules as
            the panel, assuming every custom card and card-mod is installed. Scripts and AI agents can read those rules from{" "}
            <a href="/vitro-compat.json">/vitro-compat.json</a> and check dashboards on their own machine.
          </p>
        )}
        <p className={s.privacy}>
          <span className={s.badge} aria-hidden="true">
            ●
          </span>
          {featured ? t("audit.private") : "Runs 100% in your browser — your dashboard YAML never leaves your device."}
        </p>
      </div>

      <div className={`${m.card} ${s.card}`}>
        {featured && <noscript>{t("audit.noscript")}</noscript>}
        <div className={s.bar}>
          <label htmlFor="vitro-check-input" className={s.label}>
            {t("audit.input")}
          </label>
          <div className={s.actions}>
            <button type="button" className={s.btn} onClick={() => { setText(SAMPLE_DASHBOARD); }}>
              {t("audit.sample")}
            </button>
            {text !== "" && (
              <button type="button" className={s.btn} onClick={() => { setText(""); }}>
                {t("audit.clear")}
              </button>
            )}
          </div>
        </div>
        <textarea
          id="vitro-check-input"
          className={s.input}
          value={text}
          onChange={(e) => { setText(e.target.value); }}
          spellCheck={false}
          autoCapitalize="off"
          autoCorrect="off"
          rows={featured ? 7 : 12}
          placeholder={"views:\n  - title: Home\n    cards:\n      - type: tile\n        entity: light.kitchen"}
        />

        <div className={s.result} role="status" aria-live="polite">
          {state === "busy" && <p className={s.hint}>{t("audit.template.busy")}</p>}
          {!state && <p className={s.hint}>{featured ? t("audit.live") : "Paste a dashboard above, or load the sample. The result shows up as you type."}</p>}

          {result && !result.ok && (result.templateLine || result.template
            ? <TemplateHelp result={result} />
            : <p className={s.error} lang="en">{result.error}</p>)}

          {result?.ok && (
            <>
              {result.filled && <p className={s.hint}>{t("audit.template.filled")}</p>}
              {result.unchecked.length > 0 && <MissingParts result={result} />}
              <Summary result={result} />

              {result.triggers.length > 0 && (
                <details className={s.group}>
                  <summary>{t("audit.every", { count: result.triggers.length })}</summary>
                  <ul className={s.list} lang="en">
                    {result.triggers.map((t, i) => (
                      <li key={`${t.path}-${i}`}>
                        <code>{t.type}</code>
                        <span>{t.path}</span>
                        {t.reasons.length > 0 && (
                          <span className={s.why}>
                            <Ticked text={t.reasons.join("; ")} />
                          </span>
                        )}
                      </li>
                    ))}
                  </ul>
                </details>
              )}

              {result.warnings.length > 0 && (
                <div className={s.group}>
                  <h3>{t("audit.notes")}</h3>
                  <ul className={s.list} lang="en">
                    {result.warnings.map((w, i) => (
                      <li key={`${w}-${i}`}>
                        <span>
                          <Ticked text={w} />
                        </span>
                      </li>
                    ))}
                  </ul>
                </div>
              )}
            </>
          )}
        </div>
      </div>
    </section>
  );
}

/** Why a dashboard's templates couldn't be filled in, and how to get the finished one from Home Assistant. */
function TemplateHelp({ result }: { result: VitroAuditResult }) {
  const t = useT();
  const { template, templateLine: line = 1 } = result;
  const why = () => {
    if (template?.reason === "slow") return t("audit.template.slow");
    if (template?.reason === "error" || template?.reason === "unreadable") {
      const detail = <code lang="en">{template.detail}</code>;
      if (template.reason === "unreadable") return rich(t, "audit.template.unreadable", { detail });
      if (template.missing.length > 0) return rich(t, "audit.template.needs", { parts: <Parts parts={template.missing.map((what) => ({ what }))} />, detail }, { line });
      return rich(t, "audit.template.error", { detail }, { line });
    }
    return t("audit.template", { line });
  };
  return (
    <div className={s.template}>
      <p className={s.check}>{why()}</p>
      <ExportSteps />
    </div>
  );
}

function Parts({ parts }: { parts: VitroAuditResult["unchecked"] }) {
  const t = useT();
  return parts.map(({ what, line }, i) => (
    <Fragment key={`${what}-${i}`}>
      {i > 0 && ", "}
      <code>{what}</code>
      {line !== undefined && ` (${t("audit.partial.line", { line })})`}
    </Fragment>
  ));
}

/** What the text doesn't have. Without it there's no verdict, whatever the rest gives. */
function MissingParts({ result }: { result: VitroAuditResult }) {
  const t = useT();
  return (
    <div className={s.template}>
      <p className={s.check}>
        <strong>{t("audit.partial")}</strong> {rich(t, "audit.partial.parts", { parts: <Parts parts={result.unchecked} /> })}
      </p>
      <details>
        <summary>{t("audit.partial.how")}</summary>
        <ExportSteps />
      </details>
    </div>
  );
}

function ExportSteps() {
  const t = useT();
  return (
    <>
      <ol>
        <li>{t("audit.template.open")}</li>
        <li>{t("audit.template.console")}</li>
        <li>
          {t("audit.template.run")}
          <pre className={s.command}><code>{EXPORT_COMMAND}</code></pre>
        </li>
        <li>{rich(t, "audit.template.paste", { open: <code>{"{"}</code>, close: <code>{"}"}</code> })}</li>
      </ol>
      <p>{t("audit.template.private")}</p>
    </>
  );
}

/** What works first, then each view, then what keeps cards from Vitro. All but the views' names can be copied. */
function Summary({ result }: { result: VitroAuditResult }) {
  const t = useT();
  const summary = useMemo(() => summarize(result), [result]);
  const { cards, views, groups, option, overlap } = summary;
  const partial = result.unchecked.length > 0;
  if (!result.views.length) return partial ? null : <p className={s.hint}>{t("audit.noViews")}</p>;
  const [lead, ...more] = leadLines(t, summary, partial);
  const drawn = [
    { key: "vitro", count: cards.vitro, name: t("audit.by.vitro") },
    { key: "browser", count: cards.browser, name: t("audit.by.browser") },
    { key: "page", count: cards.page, name: t("audit.by.page") },
  ].filter(({ count }) => count > 0);
  return (
    <>
      {lead && <p className={s.lead}>{lead}</p>}
      {more.map((line) => <p key={line} className={s.hint}>{line}</p>)}
      {drawn.length > 0 && (
        <div className={s.breakdown}>
          <div className={s.meter} aria-hidden="true">
            {drawn.map(({ key, count }) => <span key={key} data-by={key} style={{ flex: count }} />)}
          </div>
          <ul>
            {drawn.map(({ key, count, name }) => <li key={key} data-by={key}><span>{name}</span> <b>{count}</b></li>)}
          </ul>
        </div>
      )}
      <CopyResult text={summaryText(t, summary, partial)} />
      {result.views.some((view) => view.checkOnPanel) && <p className={s.check}>{t("audit.generated")}</p>}
      <ul className={s.views}>
        {result.views.map((view, index) => (
          <li key={`${view.name}-${index}`}>
            <span>{view.name}</span>
            <ViewResult view={views[index]} />
          </li>
        ))}
      </ul>

      {groups.length > 0 && (
        <div className={s.group}>
          <h3>{t("audit.groups")}</h3>
          <p className={s.hint}>{t("audit.groups.sub")}{overlap && ` ${t("audit.groups.overlap")}`}</p>
          {option && <p className={s.option}>{rich(t, "audit.option", { option: <code>{option.name}</code> }, { count: option.cards })}</p>}
          <ol className={s.groups}>
            {groups.map((g) => (
              <li key={`${g.type}-${g.reason}-${g.wholeView}`}>
                <p>
                  {g.type === null ? <span>{groupName(t, g)}</span> : <code>{g.type}</code>}
                  {g.type !== null && <b>{t("audit.group.count", { count: g.cards })}</b>}
                </p>
                <p className={s.hint} lang={g.reason === null ? undefined : "en"}><Ticked text={groupReason(t, g)} /></p>
                {g.wholeView && g.type !== null && <p className={s.whole}>{t("audit.group.page")}</p>}
              </li>
            ))}
          </ol>
        </div>
      )}
    </>
  );
}

function ViewResult({ view }: { view: ViewSummary }) {
  const t = useT();
  switch (view.drawnBy) {
    case "vitro": return <span>{t("audit.view.vitro")}</span>;
    case "panel": return <span>{t("audit.onDevice")}</span>;
    case "partial": return <span>{t("audit.partial.view")}</span>;
    case "page": return <span>{t("audit.view.page")}{view.most && <small>{t("audit.view.many", { count: view.browser, most: view.most })}</small>}</span>;
    case "browser": return (
      <span>
        {t("audit.view.browser", { count: view.browser })}
        {view.notBelow === 2 && <small>{t("audit.view.memory")}</small>}
        {view.notBelow === 1.5 && <small>{t("audit.view.memory.small")}</small>}
      </span>
    );
  }
}

function CopyResult({ text }: { text: string }) {
  const t = useT();
  const [copied, setCopied] = useState<{ text: string; ok: boolean } | null>(null);
  const state = copied?.text === text ? copied : null;
  useEffect(() => {
    if (!copied?.ok) return;
    const wait = setTimeout(() => { setCopied(null); }, 2200);
    return () => { clearTimeout(wait); };
  }, [copied]);
  const copy = async () => {
    try {
      await navigator.clipboard.writeText(text);
      setCopied({ text, ok: true });
    } catch {
      setCopied({ text, ok: false });
    }
  };
  return (
    <div className={s.copy}>
      <button type="button" className={s.btn} onClick={() => void copy()}>{state?.ok ? t("audit.copied") : t("audit.copy")}</button>
      <span className={s.hint}>{t("audit.copy.private")}</span>
      {state?.ok === false && (
        <label>
          <span className={s.hint}>{t("audit.copy.failed")}</span>
          <textarea className={s.input} readOnly rows={8} value={text} onFocus={(e) => { e.target.select(); }} />
        </label>
      )}
    </div>
  );
}
