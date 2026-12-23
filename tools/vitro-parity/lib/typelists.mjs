// HA's own lists of card types and of domains with an entities row, from its frontend's source, against Vitro's
// (branches.mjs --check runs it). Vitro draws HA's error card for a card type on neither of its lists, and HA's simple
// row for a domain HA has no row for: a type or a domain a new frontend adds has to be put on them.

/** The strings of the `new Set([...])` named [name], or the keys of the object of that name. */
function names(source, name) {
  const at = source.search(new RegExp(`(?:const|let) ${name}\\b`));
  if (at < 0) throw new Error(`typelists.mjs: no ${name} in the source`);
  const body = source.slice(source.indexOf('=', at));
  if (/^=\s*new Set/.test(body)) return [...body.slice(0, body.indexOf(']')).matchAll(/"([^"]+)"/g)].map((m) => m[1]);
  return [...body.slice(0, body.indexOf('\n};')).matchAll(/^ {2}"?([\w-]+)"?:/gm)].map((m) => m[1]);
}

export const cardTypes = (source) => [...new Set([...names(source, 'ALWAYS_LOADED_TYPES'), ...names(source, 'LAZY_LOAD_TYPES')])].sort();

export const rowDomains = (source) => names(source, 'DOMAIN_TO_ELEMENT_TYPE').filter((d) => d !== '_domain_not_found').sort();

/** What HA has that Vitro's [manifest] (site/public/vitro-compat.json) doesn't know of, one line each. */
export function unknownToVitro(cardSource, rowSource, manifest) {
  const types = new Set([...manifest.nativeCoreTypes, ...manifest.haOnlyCoreTypes]);
  const domains = new Set(manifest.nativeOptions.defs.rowEntity.haRows);
  return [
    ...cardTypes(cardSource).filter((t) => !types.has(t))
      .map((t) => `card type "${t}": draw it, or put it in HA_ONLY_CARD_TYPES (VitroSupport.kt, the site's haOnlyCoreTypes, the audit)`),
    ...rowDomains(rowSource).filter((d) => !domains.has(d))
      .map((d) => `entities row domain "${d}": HA has a row of its own for it: draw it, or put it in rowEntity's \`except\`; and in its \`haRows\``),
  ];
}
