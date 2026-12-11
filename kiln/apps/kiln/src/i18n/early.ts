// Runs in <head> before the first paint: when the browser's language (or the one picked here) isn't English, it hides
// the page until that language has loaded (I18n.tsx shows it again), at most PENDING_MS. The same choice as
// browserLanguage() and pickLanguage(), written out because it runs before any bundle; test/i18n-early.test.ts keeps
// them agreeing.
import { AVAILABLE, LANG_KEY, PENDING_ATTR } from './available';

/** How long the page may stay hidden if the language never loads. */
export const PENDING_MS = 2500;

export function earlyScript(): string {
  return `(function(){try{var a=${JSON.stringify(AVAILABLE)},s=null;try{s=localStorage.getItem(${JSON.stringify(LANG_KEY)})}catch(e){}`
    + `var p=s?[s]:(navigator.languages&&navigator.languages.length?navigator.languages:[navigator.language]),l='en';`
    + `function b(t){return String(t).toLowerCase().split('-')[0]}`
    + `for(var i=0;i<p.length;i++){var w=p[i];if(!w)continue;var m=null;`
    + `for(var j=0;j<a.length;j++)if(a[j].toLowerCase()===String(w).toLowerCase()){m=a[j];break}`
    + `if(!m)for(j=0;j<a.length;j++)if(b(a[j])===b(w)){m=a[j];break}if(m){l=m;break}}`
    + `if(l!=='en'){var h=document.documentElement;h.setAttribute(${JSON.stringify(PENDING_ATTR)},'');`
    + `setTimeout(function(){h.removeAttribute(${JSON.stringify(PENDING_ATTR)})},${PENDING_MS})}}catch(e){}})();`;
}
