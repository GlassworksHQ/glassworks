"use client";

import { Fragment, useDeferredValue, useEffect, useMemo, useState } from "react";
import { EXPORT_COMMAND, SAMPLE_DASHBOARD, auditDashboard, auditTemplate, isTemplate, type VitroAuditResult } from "@/lib/vitroCompat";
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
            Paste your Lovelace YAML or JSON to see which cards Vitro draws itself and which ones would start the web engine, and why. It follows the same rules as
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
              {featured ? <CardBreakdown result={result} /> : <TechnicalBreakdown result={result} />}

              {result.triggers.length > 0 && (
                <div className={s.group}>
                  <h3>{featured ? t("audit.why") : "Cards that boot GeckoView"}</h3>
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
                </div>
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

function CardBreakdown({ result }: { result: VitroAuditResult }) {
  const t = useT();
  const { tier1, tier2, tier3 } = result.totals;
  const native = tier1 + tier2;
  if (!result.views.length) return result.unchecked.length > 0 ? null : <p className={s.hint}>{t("audit.noViews")}</p>;
  return (
    <>
      {native + tier3 > 0 && (
        <div className={s.breakdown}>
          <div className={s.meter} aria-hidden="true">
            <span style={{ flex: native }} />
            <span style={{ flex: tier3 }} />
          </div>
          <span>{t("audit.native.count", { count: native })}</span>
          <span>{t("audit.web.count", { count: tier3 })}</span>
        </div>
      )}
      {result.views.some((view) => view.checkOnPanel) && (
        <p className={s.check}>{t("audit.generated")}</p>
      )}
      <ul className={s.views}>
        {result.views.map((view, index) => (
          <li key={`${view.name}-${index}`}>
            <span>{view.name}</span>
            <span>{view.checkOnPanel ? t("audit.onDevice") : view.native ? t("audit.native") : view.tier3 === 0 ? t("audit.partial.view") : t("audit.web.count", { count: view.tier3 })}</span>
          </li>
        ))}
      </ul>
    </>
  );
}

function TechnicalBreakdown({ result }: { result: VitroAuditResult }) {
  const t = useT();
  const partial = result.totals.tier3 === 0 && result.unchecked.length > 0;
  if (partial && !result.views.length) return null;
  return (
    <>
      {!partial && <p className={result.isFullyNative ? s.pass : result.checkOnPanel ? s.check : s.fail}>
        <strong>{result.isFullyNative ? "PASS" : result.checkOnPanel ? "CHECK ON PANEL" : "FAIL"}</strong>
        {result.isFullyNative
          ? " 100% Vitro-native — zero GeckoView triggers"
          : result.checkOnPanel
            ? " — zero static GeckoView triggers, but generated views depend on your Home Assistant entities (check Settings → Home Assistant & dashboard → Vitro details on the panel)"
            : ` ${result.totals.tier3} card${result.totals.tier3 === 1 ? "" : "s"} will boot GeckoView`}
      </p>}
      <p className={s.totals}>
        Tier 1 (core) {result.totals.tier1} · Tier 2 (native HACS) {result.totals.tier2} · Tier 3 (GeckoView) {result.totals.tier3}
      </p>

      {result.views.length > 0 ? (
        <div className={s.tableWrap}>
          <table className={s.table}>
            <thead>
              <tr>
                <th scope="col">View</th>
                <th scope="col">Tier 1</th>
                <th scope="col">Tier 2</th>
                <th scope="col">Tier 3</th>
                <th scope="col">Result</th>
              </tr>
            </thead>
            <tbody>
              {result.views.map((v, i) => (
                <tr key={`${v.name}-${i}`}>
                  <th scope="row">
                    {v.name} <span className={s.faint}>{v.type}</span>
                  </th>
                  <td>{v.tier1}</td>
                  <td>{v.tier2}</td>
                  <td>{v.tier3}</td>
                  <td className={v.native ? s.okInk : v.checkOnPanel || v.tier3 === 0 ? s.checkInk : s.workInk}>
                    {v.native ? "Native" : v.checkOnPanel ? "Check on the panel" : v.tier3 === 0 ? t("audit.partial.view") : "Boots GeckoView"}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ) : (
        <p className={s.hint}>This dashboard has no views yet.</p>
      )}
    </>
  );
}
