import { linkIn } from "@/i18n/langs";
import { textFor } from "@/i18n/text";
import type { Clarity } from "@/lib/clarity";
import c from "./ClarityChart.module.css";

/** One frame's row: its name, its page, and its grade on each engine (null: not shown for that engine) */
export type ChartRow = { id: string; name: string; web: Clarity; vitro: Clarity | null };

/**
 * Every frame on the grade's scale, E to A+, the web engine's grade a hollow dot and Vitro's a lit one, joined: how far
 * Vitro moves each frame. A frame with no grade on an engine has no dot there. Drawn on the server, so it needs no
 * script; each row links to the frame's page and names both grades for screen readers.
 */
export function ClarityChart({ rows, letters, lang }: { rows: ChartRow[]; letters: string[]; lang: string }) {
  const t = textFor(lang);
  // the scale left to right, worst to best (letters come best first)
  const scale = [...letters].reverse();
  const W = 520;
  const L = 178;
  const R = 500;
  const top = 34;
  const rh = 50;
  const x = (l: string) => L + ((R - L) * scale.indexOf(l)) / (scale.length - 1);
  const letter = (k: Clarity | null) => (k?.state === "graded" && k.grade.grade && scale.includes(k.grade.grade) ? k.grade.grade : null);
  const H = top + rh * rows.length;
  return (
    <figure className={c.chart}>
      <figcaption className={c.legend}>
        <span>
          <i className={c.keyWeb} aria-hidden="true" />
          {t("clarity.web")}
        </span>
        <span>
          <i className={c.keyVitro} aria-hidden="true" />
          Vitro
        </span>
      </figcaption>
      <svg viewBox={`0 0 ${W} ${H}`} role="list" aria-label={t("clarity.chart")}>
        <defs>
          <linearGradient id="chart-lit" x1="0" y1="0" x2="1" y2="1">
            <stop offset="0" stopColor="var(--sky)" />
            <stop offset="1" stopColor="var(--violet)" />
          </linearGradient>
        </defs>
        <g className={c.grid} aria-hidden="true">
          {scale.map((l) => (
            <g key={l}>
              <line x1={x(l)} x2={x(l)} y1={top - 8} y2={H - 12} />
              <text x={x(l)} y={top - 16} textAnchor="middle">
                {l}
              </text>
            </g>
          ))}
        </g>
        {rows.map((r, i) => {
          const y = top + rh * i + 16;
          const w = letter(r.web);
          const v = letter(r.vitro);
          const none = t("clarity.notGraded");
          const said = r.vitro ? t("clarity.row.both", { name: r.name, web: w ?? none, vitro: v ?? none }) : t("clarity.row", { name: r.name, web: w ?? none });
          return (
            <a key={r.id} href={linkIn(lang, `/frames/${r.id}`)} className={c.row} role="listitem" aria-label={said}>
              <title>{said}</title>
              <rect className={c.bg} x="0" y={y - 22} width={W} height="44" rx="10" />
              <text className={c.name} x="10" y={y + 4}>
                {r.name}
              </text>
              {w && v && w !== v && (
                <line className={c.span} x1={x(w) + (x(v) > x(w) ? 7 : -7)} x2={x(v) + (x(v) > x(w) ? -9 : 9)} y1={y} y2={y} />
              )}
              {w && (
                <>
                  <circle className={c.web} cx={x(w)} cy={y} r="6" />
                  <text className={c.labWeb} x={x(w)} y={y + 21} textAnchor="middle">
                    {w}
                  </text>
                </>
              )}
              {v && (
                <>
                  <circle className={c.vitro} cx={x(v)} cy={y} r="8" fill="url(#chart-lit)" />
                  <text className={c.labVitro} x={x(v)} y={y + 23} textAnchor="middle">
                    {v}
                  </text>
                </>
              )}
            </a>
          );
        })}
      </svg>
    </figure>
  );
}
