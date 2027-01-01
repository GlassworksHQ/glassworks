import type { T } from "@/i18n/text";

/** What the theme button says: the theme now (its tooltip), and with what a press does (its name). */
export type ThemeLabels = Record<"system" | "light" | "dark", { title: string; name: string }>;

export const themeLabels = (t: T): ThemeLabels => ({
  system: { title: t("foot.theme.system"), name: t("foot.theme.system.next") },
  light: { title: t("foot.theme.light"), name: t("foot.theme.light.next") },
  dark: { title: t("foot.theme.dark"), name: t("foot.theme.dark.next") },
});
