import type { ReactNode } from "react";
import type { FrameDesign } from "@glassworks/frame-card";
import { FrameCard } from "./FrameCard";
import { frameIn, textFor } from "@/i18n/text";
import { Chip } from "./Manage";
import { CLARITY, clarityFor, vitroFor } from "@/lib/clarity";
import { VitroChip } from "./clarity/Clarity";
import s from "./FrameGrid.module.css";

/** The frames as 3D cards under a section head. `children` are more grid items, such as "Your panel". */
export function FrameGrid({ id, title, aside, frames, installNotes, lang, children }: {
  lang: string;
  id: string;
  title: ReactNode;
  aside?: ReactNode;
  frames: FrameDesign[];
  installNotes?: Record<string, string>;
  children?: ReactNode;
}) {
  return (
    <section className={s.section} aria-labelledby={id}>
      <div className={s.head}>
        <h2 id={id}>{title}</h2>
        {aside}
      </div>
      <ul className={s.grid}>
        {frames.map((f) => <FrameItem key={f.id} f={f} lang={lang} note={installNotes?.[f.id]} />)}
        {children}
      </ul>
    </section>
  );
}

/** A grid item that links out: a plus, a name and a line. */
export function AddCard({ href, title, children }: { href: string; title: string; children: ReactNode }) {
  return (
    <li className={s.wide}>
      <a href={href} className={`glass ${s.add}`}>
        <span className={s.plus} aria-hidden="true">
          +
        </span>
        <span>
          <b>{title}</b>
          <span>{children}</span>
        </span>
      </a>
    </li>
  );
}

export function FrameItem({ f, note, lang }: { f: FrameDesign; note?: string; lang: string }) {
  const c = clarityFor(f.id);
  const v = vitroFor(f);
  return (
    <li>
      <FrameCard f={frameIn(f, lang)}>
        {(c.state === "graded" || v) && (
          <span className={s.line}>
            {c.state === "graded" && (
              <Chip>
                <b>
                  {CLARITY} {c.grade.grade}
                </b>
              </Chip>
            )}
            <VitroChip c={v} t={textFor(lang)} />
          </span>
        )}
        {note && <p className={s.installNote}>{note}</p>}
      </FrameCard>
    </li>
  );
}
