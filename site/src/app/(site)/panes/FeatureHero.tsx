import Link from "next/link";
import { MicGlyph, MusicGlyph } from "@/components/Glyphs";
import { linkIn } from "@/i18n/langs";
import { lines } from "@/i18n/rich";
import { textFor } from "@/i18n/text";
import s from "./panes.module.css";

function Porch({ label }: { label: string }) {
  return (
    <svg className={s.porch} viewBox="0 0 460 240" role="img" aria-label={label}>
      <defs>
        <linearGradient id="porch-floor" x2="0" y2="1">
          <stop stopColor="#453780" /><stop offset="1" stopColor="#141538" />
        </linearGradient>
        <radialGradient id="porch-light">
          <stop stopColor="#ffc179" stopOpacity=".8" /><stop offset="1" stopColor="#ea6b65" stopOpacity="0" />
        </radialGradient>
        <linearGradient id="parcel" x2="1" y2="1">
          <stop stopColor="#ffcf8b" /><stop offset="1" stopColor="#ee805d" />
        </linearGradient>
      </defs>
      <path fill="#101237" d="M0 74q44-17 95 4 80-24 132 2 110-35 233-2v92H0Z" />
      <path fill="#544482" d="m204 77 52 0 125 75H80Z" />
      <path fill="url(#porch-floor)" d="M0 122h460v118H0z" />
      <path stroke="#181535" strokeWidth="2" d="M0 133h460M0 156h460M0 192h460M0 233h460M90 132 0 207m365-74 95 84M250 191l18 49" />
      <ellipse fill="url(#porch-light)" cx="206" cy="190" rx="235" ry="94" />
      <g fill="#0b0d2c">
        {[0, 1].map(side => (
          <g key={side} transform={side ? "translate(460) scale(-1 1)" : undefined}>
            <path d="M0 0h40v144H0zM0 69h131v10H0zM119 60h23v75h-23zM50 75h7v51h-7zM73 75h7v51h-7zM96 75h7v51h-7z" />
            <rect x="116" y="56" width="29" height="6" rx="2" fill="#8564ac" />
            <circle cx="130" cy="49" r="35" fill="url(#porch-light)" />
            <rect x="124" y="40" width="13" height="16" rx="3" fill="#ffdf9a" />
            <path d="M97 169Q40 147 55 86q31 19 42 83M91 170q-6-57 41-73-4 40-41 73M83 169q-65 4-78-46 65 4 78 46" />
            <path d="M46 159h78l-10 65H58Z" fill="#1c1a45" />
            <path d="M46 159h78l-1 7H47Z" fill="#4a3367" />
          </g>
        ))}
      </g>
      <path fill="#271732" opacity=".68" d="m179 186 60-35 144 39-140 28Z" />
      <path fill="#ffc58a" d="m169 137 51-23 79 14-55 26Z" />
      <path fill="url(#parcel)" d="m169 137 75 17v63l-75-23Z" />
      <path fill="#a74c52" d="m244 154 55-26v59l-55 30Z" />
      <path fill="#ffe3a6" d="m201 144 53-24 14 3-54 24v18l-13-3Z" />
      <path fill="#ffe8cf" d="m257 158 28-14v15l-28 15Z" />
      <path stroke="#853b58" strokeWidth="2" d="M261 161v7m4-9v7m6-10v7m4-9v7m4-9v7" />
    </svg>
  );
}

export function FeatureHero({ lang }: { lang: string }) {
  const t = textFor(lang);
  return (
    <header className={s.hero}>
      <div className={s.copy}>
        <p className={s.kicker}>{t("nav.panes")}</p>
        <h1>{lines(t("features.title"))}</h1>
        <p>{t("features.lede")}</p>
        <a href="#guide">{t("features.jump")}</a>
      </div>
      <nav className={s.scene} aria-label={t("features.featured")}>
        <Link href={linkIn(lang, "/panes/assist")} className={s.voice}>
          <span className={s.label}><MicGlyph />Assist</span>
          <span className={s.command}>{t("features.voice")}</span>
          <svg viewBox="0 0 300 54" className={s.wave} aria-hidden="true">
            <defs>
              <linearGradient id="sound">
                <stop stopColor="#4cbeff" /><stop offset=".5" stopColor="#c6b0ff" /><stop offset="1" stopColor="#fd92c7" />
              </linearGradient>
            </defs>
            <g fill="none" stroke="url(#sound)" strokeWidth="1.6">
              {Array.from({length: 12}, (_, i) => (
                <path key={i} opacity={.24 + i * .055} d={`M0 27 C70 27 64 ${-18 + 8*i} 116 27 S172 ${-42 + i*10} 206 27 S252 27 300 27`} />
              ))}
            </g>
          </svg>
        </Link>
        <Link href={linkIn(lang, "/panes/sendspin")} className={s.music}>
          <span className={s.art} />
          <span><span className={s.label}><MusicGlyph />{t("features.audio")}</span>{t("features.rooms")}</span>
          <span className={s.bars} aria-hidden="true"><i /><i /><i /><i /><i /></span>
        </Link>
        <Link href="/docs/notifications" className={s.alert}>
          <Porch label={t("features.porch")} />
          <span><span className={s.label}>{t("features.door")}</span>{t("features.rang")}</span>
        </Link>
      </nav>
    </header>
  );
}
