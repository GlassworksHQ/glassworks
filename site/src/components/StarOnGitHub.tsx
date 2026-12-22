/* A quiet ask to star Glassworks on GitHub, by the places a download or an install starts. Kiln's Done says the
   same words (kiln/apps/kiln/src/components/StarOnGitHub.tsx): one wording everywhere. */
import { StarGlyph } from "./Glyphs";
import { rich } from "../i18n/rich";
import { textFor } from "../i18n/text";
import { links } from "../lib/links";
import s from "./StarOnGitHub.module.css";

/** "Enjoying Glassworks? Star it on GitHub to help others find it." */
export function StarOnGitHub({ className, lang = "en" }: { className?: string; lang?: string }) {
  const t = textFor(lang);
  return (
    <p className={className ? `${s.star} ${className}` : s.star}>
      <StarGlyph className={s.glyph} />
      <span>
        {rich(t, "star.ask", { link: <a href={links.s1}>{t("star.link")}</a> })}
      </span>
    </p>
  );
}
