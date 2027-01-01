import type { CSSProperties, ReactNode } from "react";
import type { FrameDesign } from "@glassworks/frame-card";
import {
  CLARITY,
  PAGES,
  ROWS,
  TASK_NAME,
  TRANSPORT_NAME,
  cap,
  clarityFor,
  goal,
  levelName,
  lostDecides,
  lostText,
  notGraded,
  measured,
  measuredAlone,
  nextLetter,
  notesFor,
  pageLevel,
  pageName,
  restartText,
  rubric,
  taskFactor,
  taskNumber,
  tone,
  vitroFor,
  vitroMaturity,
  type Clarity,
  type Graded,
} from "@/lib/clarity";
import { said, textFor, type T } from "@/i18n/text";
import { CopySnippet } from "@/components/CopySnippet";
import { manage as m } from "@/components/Manage";
import { SITE, readmeImage } from "@/lib/site";
import { EngineTabs, PageSwitch } from "./EngineTabs";
import s from "./Clarity.module.css";

/*
 * A frame's Clarity grade, worked out from its measurements (src/lib/clarity.ts). The seal is
 * Clarity's mark and the grade in one: the lens ring in the room's light, the letter in the page's
 * ink. Levels and bands are status, so they use the status colours.
 */

/** The Clarity seal. With `live`, the ring draws in, the glint lands and the letter comes into focus, once. */
/** `quiet`: the ring and letter in the page's muted ink, for the grade beside a lit one (the web engine's beside Vitro's). */
export function Seal({ letter, size, live = false, quiet = false, lang = "en", id }: { letter: string | null; size: number; live?: boolean; quiet?: boolean; lang?: string; id: string }) {
  const t = textFor(lang);
  const r = 44;
  const c = 2 * Math.PI * r;
  return (
    <svg
      viewBox="0 0 100 100"
      width={size}
      height={size}
      className={`${s.seal} ${live ? s.live : ""} ${letter ? "" : s.sealOff} ${quiet ? s.quiet : ""}`}
      role="img"
      aria-label={letter ? `${CLARITY} ${letter}` : t("clarity.none", { clarity: CLARITY })}
    >
      <defs>
        <linearGradient id={`${id}-lit`} x1="0" y1="0" x2="1" y2="1">
          <stop offset="0" stopColor="var(--sky)" />
          <stop offset="1" stopColor="var(--violet)" />
        </linearGradient>
        <radialGradient id={`${id}-glass`} cx="30%" cy="25%" r="85%">
          <stop offset="0" stopColor="var(--sky)" stopOpacity=".16" />
          <stop offset=".55" stopColor="var(--violet)" stopOpacity=".06" />
          <stop offset="1" stopColor="var(--violet)" stopOpacity="0" />
        </radialGradient>
        <clipPath id={`${id}-clip`}>
          <circle cx="50" cy="50" r={r - 4} />
        </clipPath>
      </defs>
      {!quiet && <circle cx="50" cy="50" r={r} fill={`url(#${id}-glass)`} />}
      <circle
        cx="50"
        cy="50"
        r={r}
        className={s.ring}
        stroke={letter && !quiet ? `url(#${id}-lit)` : undefined}
        strokeDasharray={letter ? c : "3 5"}
        style={{ "--c": c } as CSSProperties}
        transform="rotate(-90 50 50)"
      />
      {letter && !quiet && <path d="M26 38 A 26 26 0 0 1 44 23" className={s.glint} stroke={`url(#${id}-lit)`} />}
      {live && (
        <g clipPath={`url(#${id}-clip)`}>
          <rect x="-30" y="0" width="16" height="100" className={s.sweep} />
        </g>
      )}
      <text x="50" y="52" textAnchor="middle" dominantBaseline="central" className={`${s.letter} ${(letter ?? "").length > 1 ? s.letterLong : ""}`}>
        {letter ?? "?"}
      </text>
    </svg>
  );
}

/** The full report's link, when the summary gives one as a URL (a relative path can't be followed from here) */
const reportUrl = (sum: { report?: string | null }) => (sum.report && /^https?:\/\//.test(sum.report) ? sum.report : null);

/** grade.ts's "heavy.updates" as "heavy live updates" */
const missingName = (m: string) => {
  const [page, task] = m.split(".");
  return task ? `${pageName(page).toLowerCase()} ${TASK_NAME[task]?.toLowerCase() ?? task}` : m === "start" ? "restart" : m;
};

/** What a missing task is in a sentence, and whether the words are plural (report.py's settled_note says the same) */
const MISSING_WORDS: Record<string, [string, boolean]> = {
  tap: ["taps", true],
  scroll: ["scrolling", false],
  updates: ["live updates", true],
  load: ["opening the view", false],
  camera: ["cameras", true],
  blocking: ["blocking", false],
  dialog: ["more-info dialogs", true],
};
const missingWords = (task: string): [string, boolean] => MISSING_WORDS[task] ?? [task, false];
const and = (words: string[]) => (words.length < 2 ? words.join("") : `${words.slice(0, -1).join(", ")} and ${words[words.length - 1]}`);

/**
 * What wasn't measured, when it can't change the letter (grade.ts missing_settled_by), and why: "Cameras on heavy
 * weren't measured fully, but that can't change the letter: heavy already falls short on blocking."
 */
function settledNote(g: Graded["grade"]): string | null {
  const by = g.missing_settled_by;
  const missing = g.missing ?? [];
  if (!by || !missing.length) return null;
  const named = missing.map((m): [string, boolean] => {
    if (m === "start") return ["the restart", false];
    const [page, task] = m.split(".");
    const [word, plural] = missingWords(task);
    return [`${word} on ${pageName(page).toLowerCase()}`, plural];
  });
  const plural = named.length > 1 || named[0][1];
  const top = rubric.grade.letters.find((l) => l.letter === g.grade);
  const why = by.capped_by_start
    ? `a slow restart already caps it at ${rubric.grade.start_cap.letter}`
    : by.limits.length
      ? by.limits.map((x) => `${pageName(x.page).toLowerCase()} already falls short on ${and(x.tasks.map((t) => missingWords(t)[0]))}`).join("; ")
      : top
        ? `${top.letter} needs only ${and(Object.keys(top.needs).map((p) => pageName(p).toLowerCase()))}`
        : "the letter doesn't rest on it";
  return `${cap(and(named.map(([n]) => n)))} ${plural ? "weren't" : "wasn't"} measured fully, but that can't change the letter: ${why}.`;
}

function Levels({ c, lang }: { c: Graded; lang: string }) {
  return (
    <span className={s.levels}>
      {PAGES.map((p) => {
        const lv = pageLevel(c.grade, p);
        return (
          <span key={p} className={`${s.level} ${s[tone(lv)]}`}>
            <span className={s.levelName}>{said(lang, pageName(p))}</span>{" "}
            <span className={s.levelValue}>{said(lang, levelName(lv))}</span>
          </span>
        );
      })}
    </span>
  );
}

/** The details: every task on every page, with what holds the grade back said in plain words */
function Detail({ c }: { c: Graded }) {
  const g = c.grade;
  const up = nextLetter(g.grade);
  const held = new Map((g.limits ?? []).flatMap((l) => l.tasks.map((t) => [`${l.page}.${t}`, l.needs] as const)));
  /** One row's cell: each of its tasks with its own band (the open and the blocking share one), and what holds it back */
  const cell = (p: string, tasks: string[]) => {
    const page = c.summary.pages?.[p];
    const parts = tasks.map((t) => {
      const band = g.bands?.[p]?.[t] ?? null;
      const need = held.get(`${p}.${t}`);
      return { t, band, need, goal: need && up ? goal(t, need, page) : null };
    });
    // A page lost in most runs says so once, not once for the open and again for the blocking
    const shown = lostDecides(page) ? parts.slice(0, 1) : parts;
    return {
      value: shown.map(({ t, band }, i) => (
        <span key={t} className={parts.length > 1 ? s.line : undefined}>
          <span className={`${s.dot} ${s[tone(band)]}`} aria-hidden="true" />
          {notGraded(band) ? levelName(band) : (measured(page, t) ?? (i ? `${TASK_NAME[t].toLowerCase()} not measured` : "Not measured"))}
          {!notGraded(band) && <span className="visually-hidden">, {levelName(band)}</span>}
          {i < shown.length - 1 && !notGraded(band) && ","}
        </span>
      )),
      held: parts.some((x) => x.need),
      note: parts.map(
        ({ t, goal: gl }) =>
          gl && (
            <span key={t} className={s.note}>
              <b>For {up}:</b> {gl.want}
              {gl.now !== "not measured" && <span className={s.now}> · now {gl.now}</span>}
            </span>
          ),
      ),
    };
  };
  return (
    <>
      <table className={s.table}>
        <thead>
          <tr>
            <th scope="col">
              <span className="visually-hidden">Task</span>
            </th>
            {PAGES.map((p) => (
              <th key={p} scope="col">
                {pageName(p)}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {ROWS.map((r) => (
            <tr key={r[0]}>
              <th scope="row">{TASK_NAME[r[0]]}</th>
              {PAGES.map((p) => {
                const x = cell(p, r);
                return (
                  <td key={p} className={x.held ? s.held : undefined}>
                    {x.value}
                    {x.note}
                  </td>
                );
              })}
            </tr>
          ))}
        </tbody>
      </table>
      <div className={s.list}>
        {PAGES.map((p) => (
          <dl key={p} className={s.listPage}>
            <dt className={s.listHead}>{pageName(p)} dashboard</dt>
            {ROWS.map((r) => {
              const x = cell(p, r);
              return (
                <dd key={r[0]} className={`${s.listRow} ${x.held ? s.held : ""}`}>
                  <span className={s.listTask}>{TASK_NAME[r[0]]}</span>
                  <span>{x.value}</span>
                  {x.note}
                </dd>
              );
            })}
          </dl>
        ))}
      </div>
    </>
  );
}

function Facts({ c }: { c: Graded }) {
  const { summary: sum, grade: g } = c;
  const peak = sum.ram?.peak_app_pss_kb;
  const idle = sum.ram?.idle_app_pss_kb;
  const apks = (sum.apk ?? []).filter((a) => a.bytes != null);
  const mb = (kb: number) => `${Math.round(kb / 1024)} MB`;
  return (
    <dl className={s.facts}>
      <div>
        <dt>Restart</dt>
        <dd>
          {sum.restart_ms == null ? "Not measured" : restartText(sum.restart_ms)}
          {g.capped_by_start && <span className={s.sub}> caps the grade at {rubric.grade.start_cap.letter}</span>}
        </dd>
      </div>
      {peak != null && (
        <div>
          <dt>RAM, peak</dt>
          <dd>
            {mb(peak)}
            {idle != null && <span className={s.sub}> {mb(idle)} idle</span>}
          </dd>
        </div>
      )}
      {apks.map((a) => (
        <div key={a.file ?? a.abis?.join()}>
          <dt>App size</dt>
          <dd>
            {`${Math.round(a.bytes! / 1048576)} MB`}
            {a.abis?.length ? <span className={s.sub}> {a.abis.join(", ")}</span> : null}
          </dd>
        </div>
      ))}
    </dl>
  );
}

function Meta({ c }: { c: Graded }) {
  const sum = c.summary;
  const report = reportUrl(sum);
  const transport = c.grade.transport ? (TRANSPORT_NAME[c.grade.transport] ?? `camera video over ${c.grade.transport}`) : null;
  const bits = [
    sum.measured_on && `Measured ${sum.measured_on}`,
    sum.app_version && `app ${sum.app_version}`,
    sum.runs?.attempted != null && `${sum.runs.graded ?? 0} of ${sum.runs.attempted} runs`,
    transport,
    `${CLARITY} v${sum.clarity}, protocol ${sum.protocol_version}, rules v${rubric.version}`,
    sum.test_home && `test home ${sum.test_home}`,
  ].filter(Boolean);
  return (
    <div className={s.meta}>
      {c.grade.provisional && (
        <p className={s.provNote}>
          <span className={s.prov}>Provisional</span>
          {[
            ...(sum.gaps ?? []),
            // What is missing makes it provisional only when it could change the letter; else it is said below.
            ...((c.grade.missing ?? []).length && !c.grade.missing_settled_by
              ? [`not measured: ${c.grade.missing!.map(missingName).join(", ")}`]
              : []),
          ].join("; ")}
        </p>
      )}
      {settledNote(c.grade) && <p>{settledNote(c.grade)}</p>}
      {PAGES.filter((p) => lostText(sum.pages?.[p])).map((p) => (
        <p key={p}>
          {pageName(p)}: {lostText(sum.pages?.[p])}. Every task on it counts as failed in those runs.
        </p>
      ))}
      {c.grade.transport_caveat && (
        <p>
          {cap(c.grade.transport_caveat)}. Letters measured over different camera paths aren&apos;t comparable.
        </p>
      )}
      <p>
        {bits.join(" · ")}
        {report && (
          <>
            {" · "}
            <a href={report}>Full report</a>
          </>
        )}
      </p>
    </div>
  );
}

/** The README badge for the frame's repo folder: the site works the letter out, the README only links it */
function BadgeSnippet({ frameId }: { frameId: string }) {
  const base = `${SITE}/frames/${frameId}`;
  const code = readmeImage({ href: `${base}#clarity`, src: `${base}/clarity`, alt: `${CLARITY} grade`, size: 'height="30"' });
  return (
    <div className={s.badge}>
      {/* eslint-disable-next-line @next/next/no-img-element -- the badge itself, as a README shows it */}
      <img src={`/frames/${frameId}/clarity-on-light.svg`} alt="" height={30} className={s.badgeLight} />
      {/* eslint-disable-next-line @next/next/no-img-element */}
      <img src={`/frames/${frameId}/clarity-on-dark.svg`} alt="" height={30} className={s.badgeDark} />
      <CopySnippet code={code} label="README badge" />
    </div>
  );
}

/** Why a frame has no letter on an engine, in words */
function whyNot(c: Exclude<Clarity, Graded>) {
  return c.state === "none"
    ? "Not measured yet"
    : c.state === "re-measure"
      ? `Re-measure: ${(c.grade.why ?? "measured with another protocol").replace(/:\s*re-measure\.?$/i, "")}`
      : (c.grade.why ?? "Not comparable");
}

const ABOUT = `${CLARITY} grades a frame as a wall panel, from A+ to E: how fast taps answer, how smoothly it scrolls, how quickly
changes reach the screen, how long a view takes to draw and how long it stays blocked after that, and how cameras play, on a
light dashboard, a typical one without and with a camera, and a heavy one.`;

/** An engine's details: the notes, every task on every page, the facts and where the numbers come from */
function EngineBody({ c }: { c: Clarity }) {
  if (c.state !== "graded") {
    return (
      <div className={s.engineBody}>
        <p className={s.about}>{ABOUT}</p>
        {c.state !== "none" && reportUrl(c.summary) && (
          <p className={s.meta}>
            <a href={reportUrl(c.summary)!}>Full report</a>
          </p>
        )}
      </div>
    );
  }
  return (
    <div className={s.engineBody}>
      {notesFor(c.summary) && <p className={s.about}>{notesFor(c.summary)}</p>}
      <Detail c={c} />
      <Facts c={c} />
      <Meta c={c} />
    </div>
  );
}

/**
 * The frame page's Clarity panel: the seal and the levels, and the details when opened. With Vitro published for the
 * frame (frame.json's engines), both engines' seals side by side, and tabs for what Vitro changes and each engine's
 * details; without, the frame's grade alone, as before Vitro. The head is in [lang]; the measurements under it are in
 * English, like the report they come from.
 */
export function ClarityPanel({ frame, lang = "en", vitroHref, checkHref }: { frame: FrameDesign; lang?: string; vitroHref?: string; checkHref?: string }) {
  const c = clarityFor(frame.id);
  const v = vitroFor(frame);
  if (v) return <TwoEngines frame={frame} lang={lang} web={c} vitro={v} vitroHref={vitroHref} checkHref={checkHref} />;
  const frameId = frame.id;
  if (c.state !== "graded") {
    return (
      <section className={s.section} aria-labelledby="clarity">
        <details id="clarity-panel" className={`glass ${s.panel}`}>
          <summary className={s.summary}>
            <span className={s.head}>
              <Seal letter={null} size={72} lang={lang} id="panel" />
              <span className={s.headText}>
                <span id="clarity" className={s.word}>
                  {CLARITY}
                </span>
                <span className={s.emptyText}>{said(lang, whyNot(c))}</span>
              </span>
            </span>
            <More lang={lang} />
          </summary>
          <div className={s.body} lang="en">
            <p className={s.about}>{ABOUT}</p>
            {c.state !== "none" && reportUrl(c.summary) && (
              <p className={s.meta}>
                <a href={reportUrl(c.summary)!}>Full report</a>
              </p>
            )}
            <BadgeSnippet frameId={frameId} />
          </div>
        </details>
      </section>
    );
  }
  const g = c.grade;
  return (
    <section className={s.section} aria-labelledby="clarity">
      <details id="clarity-panel" className={`glass ${s.panel}`}>
        <summary className={s.summary}>
          <span className={s.head}>
            <Seal letter={g.grade} size={120} live lang={lang} id="panel" />
            <span className={s.headText}>
              <span id="clarity" className={s.word}>
                {CLARITY}
              </span>
              <span className={s.meaning}>
                {said(lang, cap(g.meaning ?? ""))}
                {g.provisional && <span className={s.prov}>{said(lang, "Provisional")}</span>}
              </span>
              <Levels c={c} lang={lang} />
            </span>
          </span>
          <More lang={lang} />
        </summary>
        <div className={s.body} lang="en">
          {notesFor(c.summary) && <p className={s.about}>{notesFor(c.summary)}</p>}
          <Detail c={c} />
          <Facts c={c} />
          <Meta c={c} />
          <BadgeSnippet frameId={frameId} />
        </div>
      </details>
    </section>
  );
}

/** Vitro's mark (public/brand/vitro.svg), beside its name */
export function VitroMark({ size = 16 }: { size?: number }) {
  // eslint-disable-next-line @next/next/no-img-element -- the brand's own SVG, drawn as is
  return <img src="/brand/vitro.svg" alt="" width={size} height={size} className={s.mark} />;
}

/**
 * A frame's Vitro grade as a chip, lit beside the frame's own: "Vitro A+", or "Vitro, not graded yet" while it is
 * published but not measured. Null when Vitro isn't published for the frame.
 */
export function VitroChip({ c, t }: { c: Clarity | null; t: T }) {
  if (!c) return null;
  return (
    <span className={`${m.chip} ${c.state === "graded" ? s.vitroChip : s.vitroChipOff}`}>
      <VitroMark size={14} />
      {c.state === "graded" ? (
        <>
          Vitro <b>{c.grade.grade}</b>
        </>
      ) : (
        t("clarity.vitroNotGraded")
      )}
    </span>
  );
}

/** One engine's seal and words in the panel's head: its name and tag, what the letter means, the levels */
function EngineHead({ c, lang, id, name, tag, lit, cta }: { c: Clarity; lang: string; id: string; name: ReactNode; tag?: string; lit?: boolean; cta?: ReactNode }) {
  const graded = c.state === "graded";
  return (
    <span className={`${s.engine} ${lit ? s.engineLit : ""}`}>
      <Seal letter={graded ? c.grade.grade : null} size={104} live={graded && lit} quiet={!lit} lang={lang} id={id} />
      <span className={s.headText}>
        <span className={s.engineName}>
          {name}
          {tag && <span className={`${s.tag} ${lit ? s.tagLit : ""}`}>{tag}</span>}
        </span>
        {graded ? (
          <>
            <span className={s.meaning}>
              {said(lang, cap(c.grade.meaning ?? ""))}
              {c.grade.provisional && <span className={s.prov}>{said(lang, "Provisional")}</span>}
            </span>
            <Levels c={c} lang={lang} />
          </>
        ) : (
          <span className={s.emptyText}>{said(lang, whyNot(c))}</span>
        )}
        {cta}
      </span>
    </span>
  );
}

/** The frame's grade on the web engine, its default, beside its grade on Vitro: both the same size, Vitro's lit */
function TwoEngines({ frame, lang, web, vitro, vitroHref, checkHref }: { frame: FrameDesign; lang: string; web: Clarity; vitro: Clarity; vitroHref?: string; checkHref?: string }) {
  const maturity = vitroMaturity(frame);
  const both = web.state === "graded" && vitro.state === "graded";
  const views = [
    ...(both
      ? [
          {
            id: "compare",
            label: (
              <>
                <VitroMark /> What Vitro changes
              </>
            ),
            panel: <Compare web={web} vitro={vitro} />,
          },
        ]
      : []),
    { id: "vitro", label: "Vitro", panel: <EngineBody c={vitro} /> },
    { id: "web", label: "Web engine", panel: <EngineBody c={web} /> },
  ];
  return (
    <section className={s.section} aria-labelledby="clarity">
      <details id="clarity-panel" className={`glass ${s.panel}`}>
        <summary className={s.summary}>
          <span className={s.twoHead}>
            <span id="clarity" className={s.word}>
              {CLARITY}
            </span>
            <span className={s.engines}>
              <EngineHead c={web} lang={lang} id="panel-web" name={said(lang, "Web engine")} tag={said(lang, "Default")} />
              <EngineHead
                c={vitro}
                lang={lang}
                id="panel-vitro"
                lit
                name={
                  <>
                    <VitroMark /> Vitro
                  </>
                }
                tag={maturity === "stable" ? undefined : maturity === "beta" ? "Beta" : "Labs"}
                cta={
                  (vitroHref || checkHref) && (
                    <span className={s.ctas}>
                      {vitroHref && (
                        <a href={vitroHref} className={s.cta}>
                          {said(lang, "Turn on Vitro")} <span aria-hidden="true">→</span>
                        </a>
                      )}
                      {checkHref && (
                        <a href={checkHref} className={s.cta}>
                          {said(lang, "Check your YAML")} <span aria-hidden="true">→</span>
                        </a>
                      )}
                    </span>
                  )
                }
              />
            </span>
          </span>
          <More lang={lang} />
        </summary>
        <div className={s.body} lang="en">
          <EngineTabs views={views} />
          <BadgeSnippet frameId={frame.id} />
        </div>
      </details>
    </section>
  );
}

/** "3.2× faster", "About the same", or null when either engine wasn't measured; with its tone */
function change(task: string, f: number | null): { text: string; tone: "ok" | "bad" | "none" } | null {
  if (f == null) return null;
  const x = (n: number) => `${n >= 10 ? Math.round(n) : +n.toFixed(1)}×`;
  if (f >= 1.1) return { text: `${x(f)} ${task === "scroll" ? "the frames" : "faster"}`, tone: "ok" };
  if (f <= 1 / 1.1) return { text: `${x(1 / f)} ${task === "scroll" ? "fewer frames" : "slower"}`, tone: "bad" };
  return { text: "About the same", tone: "none" };
}

/** One page's tasks on both engines, with the change from the web engine to Vitro */
function CompareTable({ web, vitro, page }: { web: Graded; vitro: Graded; page: string }) {
  const wp = web.summary.pages?.[page];
  const vp = vitro.summary.pages?.[page];
  const value = (c: Graded, pg: typeof wp, t: string) => {
    const band = c.grade.bands?.[page]?.[t] ?? null;
    return (
      <>
        <span className={`${s.dot} ${s[tone(band)]}`} aria-hidden="true" />
        {notGraded(band) ? levelName(band) : (measuredAlone(pg, t) ?? "Not measured")}
        {!notGraded(band) && <span className="visually-hidden">, {levelName(band)}</span>}
      </>
    );
  };
  return (
    <table className={s.cmp}>
      <thead>
        <tr>
          <th scope="col">
            <span className="visually-hidden">Task</span>
          </th>
          <th scope="col">Web engine</th>
          <th scope="col">Vitro</th>
          <th scope="col" className={s.cmpChange}>
            Change
          </th>
        </tr>
      </thead>
      <tbody>
        {ROWS.flat().map((t) => {
          const skip = notGraded(web.grade.bands?.[page]?.[t]) && notGraded(vitro.grade.bands?.[page]?.[t]);
          const ch = skip ? null : change(t, taskFactor(t, taskNumber(wp, t), taskNumber(vp, t)));
          return (
            <tr key={t}>
              <th scope="row">{TASK_NAME[t]}</th>
              <td className={s.cmpWeb}>{value(web, wp, t)}</td>
              <td className={s.cmpVitro}>{value(vitro, vp, t)}</td>
              <td className={s.cmpChange}>{ch && <span className={`${s.gain} ${s[ch.tone]}`}>{ch.text}</span>}</td>
            </tr>
          );
        })}
      </tbody>
    </table>
  );
}

/** What Vitro changes on this frame: every task, a dashboard at a time, and the facts beside each other */
function Compare({ web, vitro }: { web: Graded; vitro: Graded }) {
  const mb = (kb: number) => `${Math.round(kb / 1024)} MB`;
  const pair = (a: string | null, b: string | null) =>
    a && b ? (
      <>
        <s className={s.was}>{a}</s> {b}
      </>
    ) : (
      (b ?? a ?? "Not measured")
    );
  const restart = (c: Graded) => (c.summary.restart_ms == null ? null : restartText(c.summary.restart_ms));
  const peak = (c: Graded) => (c.summary.ram?.peak_app_pss_kb == null ? null : mb(c.summary.ram.peak_app_pss_kb));
  const legend = (
    <span className={s.legend}>
      <span>
        <i className={s.legendWeb} aria-hidden="true" />
        Web engine
      </span>
      <span>
        <i className={s.legendVitro} aria-hidden="true" />
        Vitro
      </span>
    </span>
  );
  return (
    <div className={s.engineBody}>
      <PageSwitch
        views={PAGES.map((p) => ({ id: p, label: pageName(p), panel: <CompareTable web={web} vitro={vitro} page={p} /> }))}
        initial={PAGES[PAGES.length - 1]}
        legend={legend}
      />
      <dl className={s.facts}>
        <div>
          <dt>Restart</dt>
          <dd>{pair(restart(web), restart(vitro))}</dd>
        </div>
        <div>
          <dt>RAM, peak</dt>
          <dd>{pair(peak(web), peak(vitro))}</dd>
        </div>
        <div>
          <dt>Measured</dt>
          <dd>
            Web engine {web.summary.measured_on ?? "—"} · Vitro {vitro.summary.measured_on ?? "—"}
          </dd>
        </div>
      </dl>
    </div>
  );
}

function More({ lang }: { lang: string }) {
  return (
    <span className={s.more} aria-hidden="true">
      <span className={s.open}>{said(lang, "Details")}</span>
      <span className={s.close}>{said(lang, "Hide")}</span>
      <svg viewBox="0 0 24 24" className={s.chev}>
        <path d="m6 9 6 6 6-6" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" />
      </svg>
    </span>
  );
}
