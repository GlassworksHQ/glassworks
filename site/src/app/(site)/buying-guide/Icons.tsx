import type { IconName } from "@/lib/buyingGuide";
import s from "./finder.module.css";

export function ChoiceIcon({ name }: { name: IconName }) {
  switch (name) {
    case "flag-us":
      return (
        <svg className={s.flag} viewBox="0 0 36 24" fill="none" aria-hidden="true">
          <rect width="36" height="24" rx="3" fill="#fff" />
          <path fill="#dc2626" d="M0 0h36v3H0zm0 6h36v3H0zm0 6h36v3H0zm0 6h36v3H0z" />
          <rect width="16" height="13" fill="#1d4ed8" />
          <circle cx="4.5" cy="4" r="1" fill="#fff" />
          <circle cx="8" cy="4" r="1" fill="#fff" />
          <circle cx="11.5" cy="4" r="1" fill="#fff" />
          <circle cx="6.2" cy="6.8" r="1" fill="#fff" />
          <circle cx="9.8" cy="6.8" r="1" fill="#fff" />
          <circle cx="4.5" cy="9.6" r="1" fill="#fff" />
          <circle cx="8" cy="9.6" r="1" fill="#fff" />
          <circle cx="11.5" cy="9.6" r="1" fill="#fff" />
        </svg>
      );
    case "flag-ca":
      return (
        <svg className={s.flag} viewBox="0 0 36 24" fill="none" aria-hidden="true">
          <rect width="36" height="24" rx="3" fill="#fff" />
          <rect width="9" height="24" fill="#dc2626" />
          <rect x="27" width="9" height="24" fill="#dc2626" />
          <path d="M18 5.5l1.6 3.7 2.9-.8-1.1 3.3 2.3 1.4-2.8.8.4 2.1h-2.5v2.7h-1.6V16h-2.5l.4-2.1-2.8-.8 2.3-1.4-1.1-3.3 2.9.8z" fill="#dc2626" />
        </svg>
      );
    case "flag-eu":
      return (
        <svg className={s.flag} viewBox="0 0 36 24" fill="none" aria-hidden="true">
          <rect width="36" height="24" rx="3" fill="#1e3a8a" />
          <g fill="#facc15">
            <circle cx="18" cy="5.5" r="1.1" />
            <circle cx="21.3" cy="6.4" r="1.1" />
            <circle cx="23.6" cy="8.7" r="1.1" />
            <circle cx="24.5" cy="12" r="1.1" />
            <circle cx="23.6" cy="15.3" r="1.1" />
            <circle cx="21.3" cy="17.6" r="1.1" />
            <circle cx="18" cy="18.5" r="1.1" />
            <circle cx="14.7" cy="17.6" r="1.1" />
            <circle cx="12.4" cy="15.3" r="1.1" />
            <circle cx="11.5" cy="12" r="1.1" />
            <circle cx="12.4" cy="8.7" r="1.1" />
            <circle cx="14.7" cy="6.4" r="1.1" />
          </g>
        </svg>
      );
    case "flag-uk":
      return (
        <svg className={s.flag} viewBox="0 0 36 24" fill="none" aria-hidden="true">
          <rect width="36" height="24" rx="3" fill="#1e3a8a" />
          <path d="M0 0l36 24M36 0L0 24" stroke="#fff" strokeWidth="4.5" />
          <path d="M0 0l36 24M36 0L0 24" stroke="#dc2626" strokeWidth="2" />
          <path d="M18 0v24M0 12h36" stroke="#fff" strokeWidth="6.5" />
          <path d="M18 0v24M0 12h36" stroke="#dc2626" strokeWidth="3.6" />
        </svg>
      );
    case "flag-au":
      return (
        <svg className={s.flag} viewBox="0 0 36 24" fill="none" aria-hidden="true">
          <rect width="36" height="24" rx="3" fill="#1e3a8a" />
          <path d="M0 0h17v11H0z" fill="#1e3a8a" />
          <path d="M0 0l17 11M17 0L0 11" stroke="#fff" strokeWidth="2.2" />
          <path d="M8.5 0v11M0 5.5h17" stroke="#fff" strokeWidth="3.2" />
          <path d="M8.5 0v11M0 5.5h17" stroke="#dc2626" strokeWidth="1.6" />
          <circle cx="9" cy="17.5" r="2" fill="#fff" />
          <circle cx="27" cy="7" r="1.3" fill="#fff" />
          <circle cx="30.5" cy="11.5" r="1.3" fill="#fff" />
          <circle cx="27.5" cy="16.8" r="1.4" fill="#fff" />
          <circle cx="23" cy="11.5" r="1.2" fill="#fff" />
        </svg>
      );
    case "flag-world":
      return (
        <svg className={s.flag} viewBox="0 0 36 24" fill="none" aria-hidden="true">
          <rect width="36" height="24" rx="3" fill="#e2e8f0" />
          <circle cx="18" cy="12" r="8" stroke="#0369a1" strokeWidth="1.6" />
          <ellipse cx="18" cy="12" rx="3.8" ry="8" stroke="#0369a1" strokeWidth="1.4" />
          <path d="M10.5 9.5h15M10.5 14.5h15" stroke="#0369a1" strokeWidth="1.4" />
        </svg>
      );
    case "place-inwall":
      return (
        <svg viewBox="0 0 48 48" fill="none" aria-hidden="true">
          <rect x="10" y="7" width="28" height="34" rx="4" stroke="currentColor" strokeWidth="2.2" />
          <rect x="15" y="12" width="18" height="24" rx="2" fill="currentColor" opacity=".12" stroke="currentColor" strokeWidth="1.5" />
          <path d="M4 24h6M38 24h6" stroke="currentColor" strokeWidth="2" strokeLinecap="round" />
        </svg>
      );
    case "place-surface":
      return (
        <svg viewBox="0 0 48 48" fill="none" aria-hidden="true">
          <path d="M8 9v30" stroke="currentColor" strokeWidth="2.4" strokeLinecap="round" opacity=".45" />
          <rect x="14" y="11" width="26" height="20" rx="3.5" fill="currentColor" opacity=".12" stroke="currentColor" strokeWidth="2.2" />
          <path d="M27 31v7h-8" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" />
        </svg>
      );
    case "place-table":
      return (
        <svg viewBox="0 0 48 48" fill="none" aria-hidden="true">
          <rect x="9" y="10" width="30" height="20" rx="3.5" fill="currentColor" opacity=".12" stroke="currentColor" strokeWidth="2.2" />
          <path d="M19 30l-3 7h16l-3-7M8 37h32" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" />
        </svg>
      );
    case "box-us1":
      return (
        <svg viewBox="0 0 48 48" fill="none" aria-hidden="true">
          <rect x="15" y="7" width="18" height="30" rx="2.5" stroke="currentColor" strokeWidth="2.2" fill="currentColor" fillOpacity=".08" />
          <circle cx="24" cy="10.5" r="1.6" fill="currentColor" />
          <circle cx="24" cy="33.5" r="1.6" fill="currentColor" />
          <path d="M9 7v30M7 7h4M7 37h4" stroke="currentColor" strokeWidth="1.4" opacity=".6" />
          <text x="24" y="45" textAnchor="middle" fontSize="7.5" fill="currentColor" fontWeight="600">51×76 mm</text>
        </svg>
      );
    case "box-us2":
      return (
        <svg viewBox="0 0 48 48" fill="none" aria-hidden="true">
          <rect x="7" y="8" width="34" height="28" rx="2.5" stroke="currentColor" strokeWidth="2.2" fill="currentColor" fillOpacity=".08" />
          <line x1="24" y1="8" x2="24" y2="36" stroke="currentColor" strokeWidth="1.2" strokeDasharray="2.5 2.5" opacity=".5" />
          <circle cx="15.5" cy="11.5" r="1.5" fill="currentColor" />
          <circle cx="15.5" cy="32.5" r="1.5" fill="currentColor" />
          <circle cx="32.5" cy="11.5" r="1.5" fill="currentColor" />
          <circle cx="32.5" cy="32.5" r="1.5" fill="currentColor" />
          <text x="24" y="45" textAnchor="middle" fontSize="7.5" fill="currentColor" fontWeight="600">102×76 mm</text>
        </svg>
      );
    case "box-eu60":
      return (
        <svg viewBox="0 0 48 48" fill="none" aria-hidden="true">
          <circle cx="24" cy="21" r="13.5" stroke="currentColor" strokeWidth="2.2" fill="currentColor" fillOpacity=".08" />
          <circle cx="13.5" cy="21" r="1.8" fill="currentColor" />
          <circle cx="34.5" cy="21" r="1.8" fill="currentColor" />
          <path d="M13.5 27h21" stroke="currentColor" strokeWidth="1.3" strokeDasharray="2 2" opacity=".65" />
          <text x="24" y="45" textAnchor="middle" fontSize="7.5" fill="currentColor" fontWeight="600">Ø68 · 60 mm</text>
        </svg>
      );
    case "box-86":
      return (
        <svg viewBox="0 0 48 48" fill="none" aria-hidden="true">
          <rect x="10" y="7" width="28" height="28" rx="2.5" stroke="currentColor" strokeWidth="2.2" fill="currentColor" fillOpacity=".08" />
          <circle cx="13.5" cy="21" r="1.8" fill="currentColor" />
          <circle cx="34.5" cy="21" r="1.8" fill="currentColor" />
          <text x="24" y="45" textAnchor="middle" fontSize="7.5" fill="currentColor" fontWeight="600">86×86 mm</text>
        </svg>
      );
    case "box-intercom":
      return (
        <svg viewBox="0 0 48 48" fill="none" aria-hidden="true">
          <rect x="12" y="9" width="24" height="26" rx="3" stroke="currentColor" strokeWidth="2.2" fill="currentColor" fillOpacity=".08" />
          <path d="M19 19h10v8h-3v2h-4v-2h-3z" stroke="currentColor" strokeWidth="1.7" strokeLinejoin="round" />
          <path d="M21 19v3M24 19v3M27 19v3" stroke="currentColor" strokeWidth="1.3" />
          <text x="24" y="45" textAnchor="middle" fontSize="7.5" fill="currentColor" fontWeight="600">Intercom</text>
        </svg>
      );
    case "box-unsure":
      return (
        <svg viewBox="0 0 48 48" fill="none" aria-hidden="true">
          <rect x="10" y="8" width="28" height="28" rx="6" stroke="currentColor" strokeWidth="2" strokeDasharray="4 3" fill="currentColor" fillOpacity=".06" />
          <path d="M20.5 18.5a3.7 3.7 0 1 1 5.2 3.4c-1.1.5-1.7 1.2-1.7 2.4v.7" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" />
          <circle cx="24" cy="29.5" r="1.4" fill="currentColor" />
        </svg>
      );
    case "wire-yes":
      return (
        <svg viewBox="0 0 48 48" fill="none" aria-hidden="true">
          <path d="M12 16h24M12 24h24M12 32h24" stroke="currentColor" strokeWidth="2.4" strokeLinecap="round" />
          <circle cx="36" cy="24" r="3" fill="currentColor" />
        </svg>
      );
    case "wire-no":
      return (
        <svg viewBox="0 0 48 48" fill="none" aria-hidden="true">
          <path d="M12 18h24M12 30h24" stroke="currentColor" strokeWidth="2.4" strokeLinecap="round" />
          <path d="M14 24h20" stroke="currentColor" strokeWidth="1.6" strokeDasharray="3 3" opacity=".45" />
        </svg>
      );
    case "wire-unsure":
      return (
        <svg viewBox="0 0 48 48" fill="none" aria-hidden="true">
          <circle cx="24" cy="24" r="14" stroke="currentColor" strokeWidth="2" strokeDasharray="4 3" fill="currentColor" fillOpacity=".06" />
          <path d="M20.5 20a3.7 3.7 0 1 1 5.2 3.4c-1.1.5-1.7 1.2-1.7 2.4v.7" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" />
          <circle cx="24" cy="31" r="1.4" fill="currentColor" />
        </svg>
      );
    case "job-switch":
      return (
        <svg viewBox="0 0 48 48" fill="none" aria-hidden="true">
          <rect x="13" y="8" width="22" height="32" rx="4" stroke="currentColor" strokeWidth="2.2" fill="currentColor" fillOpacity=".08" />
          <rect x="19" y="15" width="10" height="18" rx="2" stroke="currentColor" strokeWidth="2" />
          <line x1="24" y1="19" x2="24" y2="23" stroke="currentColor" strokeWidth="2" strokeLinecap="round" />
        </svg>
      );
    case "job-dash":
      return (
        <svg viewBox="0 0 48 48" fill="none" aria-hidden="true">
          <rect x="8" y="11" width="32" height="26" rx="4" stroke="currentColor" strokeWidth="2.2" fill="currentColor" fillOpacity=".08" />
          <rect x="13" y="16" width="9" height="7" rx="1.5" fill="currentColor" opacity=".5" />
          <rect x="25" y="16" width="10" height="7" rx="1.5" fill="currentColor" opacity=".25" />
          <rect x="13" y="26" width="22" height="6" rx="1.5" fill="currentColor" opacity=".35" />
        </svg>
      );
    case "job-big":
      return (
        <svg viewBox="0 0 48 48" fill="none" aria-hidden="true">
          <rect x="5" y="11" width="38" height="26" rx="4" stroke="currentColor" strokeWidth="2.2" fill="currentColor" fillOpacity=".08" />
          <rect x="10" y="16" width="12" height="16" rx="2" fill="currentColor" opacity=".45" />
          <rect x="25" y="16" width="13" height="7" rx="1.5" fill="currentColor" opacity=".3" />
          <rect x="25" y="25" width="13" height="7" rx="1.5" fill="currentColor" opacity=".2" />
        </svg>
      );
    case "job-cal":
      return (
        <svg viewBox="0 0 48 48" fill="none" aria-hidden="true">
          <rect x="8" y="11" width="32" height="28" rx="4" stroke="currentColor" strokeWidth="2.2" fill="currentColor" fillOpacity=".08" />
          <path d="M8 19h32M16 7v7M32 7v7" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" />
          <rect x="13" y="23" width="6" height="5" rx="1" fill="currentColor" opacity=".5" />
          <rect x="21" y="23" width="6" height="5" rx="1" fill="currentColor" opacity=".3" />
          <rect x="29" y="23" width="6" height="5" rx="1" fill="currentColor" opacity=".3" />
        </svg>
      );
    case "job-mirror":
      return (
        <svg viewBox="0 0 48 48" fill="none" aria-hidden="true">
          <rect x="14" y="5" width="20" height="38" rx="3.5" stroke="currentColor" strokeWidth="2.2" fill="currentColor" fillOpacity=".08" />
          <path d="M19 14l10-5M19 22l10-5" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" opacity=".45" />
          <rect x="18" y="29" width="12" height="4" rx="1.2" fill="currentColor" opacity=".4" />
          <rect x="18" y="35" width="8" height="3" rx="1" fill="currentColor" opacity=".25" />
        </svg>
      );
    case "job-intercom":
      return (
        <svg viewBox="0 0 48 48" fill="none" aria-hidden="true">
          <rect x="10" y="10" width="28" height="28" rx="4" stroke="currentColor" strokeWidth="2.2" fill="currentColor" fillOpacity=".08" />
          <circle cx="24" cy="20" r="4" stroke="currentColor" strokeWidth="2" />
          <path d="M16 32c1.8-3.4 4.4-5 8-5s6.2 1.6 8 5" stroke="currentColor" strokeWidth="2" strokeLinecap="round" />
        </svg>
      );
  }
}

export function NeutralTabletArt() {
  return (
    <div className={s.tablet}>
      <svg viewBox="0 0 140 98" fill="none" aria-hidden="true">
        <defs>
          <linearGradient id="guideTabletBg" x2="1" y2="1">
            <stop stopColor="#0ea5e9" />
            <stop offset="1" stopColor="#1e293b" />
          </linearGradient>
        </defs>
        <rect width="140" height="98" rx="6" fill="url(#guideTabletBg)" />
        <path d="M0 78Q60 22 140 58V98H0" fill="#38bdf8" opacity=".45" />
        <text x="12" y="26" fontSize="16" fill="white">21:42</text>
        <g fill="white" opacity=".86">
          <rect x="12" y="34" width="34" height="2" rx="1" />
          <rect x="64" y="12" width="64" height="28" rx="6" opacity=".32" />
          <rect x="12" y="50" width="54" height="34" rx="6" opacity=".42" />
          <rect x="72" y="50" width="56" height="34" rx="6" opacity=".88" />
        </g>
        <circle cx="88" cy="67" r="7" fill="#34d399" />
      </svg>
    </div>
  );
}
