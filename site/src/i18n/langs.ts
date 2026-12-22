// Which languages the site has, and where a page is in each. No catalog is imported here, so client code can use it.
import { LANGUAGES } from "@glassworks/i18n";

/** The languages a page can be in: Kiln's and the panel's list (kiln/packages/i18n). English is the source. */
export const LANGS: readonly string[] = LANGUAGES.map((l) => l.tag);
/** The ones with an address of their own, /de/…: English has none. */
export const OTHER_LANGS = LANGS.filter((l) => l !== "en");

/** Where a picked language is remembered on this browser. */
export const LANG_KEY = "site.lang";

/** The pages that exist in every language. The docs, the blog and the rest are in English only. */
const TRANSLATED = "^/(?:(?:frames|panes|shards)(?:/[^/]+)?|vitro)?$";
const translated = new RegExp(TRANSLATED);

/** [path], an English address, has a page in the other languages too. */
export const isTranslated = (path: string) => translated.test(path);

/** An address as its language and its English address: "/de/frames" is ["de", "/frames"]. */
export function splitPath(path: string): [lang: string, path: string] {
  const [, first = ""] = path.split("/");
  if (!OTHER_LANGS.includes(first)) return ["en", path];
  return [first, path.slice(first.length + 1) || "/"];
}

/** Where [href] (an English address, with any #hash) is in [lang]: itself when it's in English only or off the site. */
export function linkIn(lang: string, href: string): string {
  if (lang === "en" || !href.startsWith("/")) return href;
  const path = href.split(/[?#]/, 1)[0]!;
  if (!isTranslated(path)) return href;
  return `/${lang}${path === "/" ? "" : path}${href.slice(path.length)}`;
}

/**
 * Runs in <head> before the first paint. On a page in another language it sets <html lang>, which the shared root
 * layout can't know. On an English page that has translations it opens the reader's own: the language they picked here,
 * else the browser's, the same choice as Kiln's (pickLanguage, kiln/packages/i18n). i18n.test.ts keeps the two agreeing.
 */
export const LANG_SCRIPT =
  `(function(){try{var a=${JSON.stringify(LANGS)},c=location.pathname.split('/')[1];` +
  `if(c!=='en'&&a.indexOf(c)>0){document.documentElement.lang=c;return}` +
  `if(!new RegExp(${JSON.stringify(TRANSLATED)}).test(location.pathname))return;` +
  `var s=null;try{s=localStorage.getItem(${JSON.stringify(LANG_KEY)})}catch(e){}` +
  `var p=s?[s]:(navigator.languages&&navigator.languages.length?navigator.languages:[navigator.language]),l='en';` +
  `function b(t){return String(t).toLowerCase().split('-')[0]}` +
  `for(var i=0;i<p.length;i++){var w=p[i];if(!w)continue;var m=null,j;` +
  `for(j=0;j<a.length;j++)if(a[j].toLowerCase()===String(w).toLowerCase()){m=a[j];break}` +
  `if(!m)for(j=0;j<a.length;j++)if(b(a[j])===b(w)){m=a[j];break}if(m){l=m;break}}` +
  `if(l!=='en')location.replace('/'+l+(location.pathname==='/'?'':location.pathname)+location.search+location.hash)}catch(e){}})();`;
