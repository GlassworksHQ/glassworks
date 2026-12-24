// HA's own lists of card types and of domains with an entities row, from its frontend's source, against Vitro's
// (branches.mjs --check runs it). Vitro draws HA's error card for a card type on neither of its lists, and HA's simple
// row for a domain HA has no row for: a type or a domain a new frontend adds has to be put on them.

/** Where [source] declares the `const` or `let` [name] (a longer name that starts with it isn't it), or -1. */
function declaration(source, name) {
  for (const start of [`const ${name}`, `let ${name}`]) {
    for (let at = source.indexOf(start); at >= 0; at = source.indexOf(start, at + 1)) {
      if (!/\w/.test(source.charAt(at + start.length))) return at;
    }
  }
  return -1;
}

/** The strings of the `new Set([...])` named [name], or the keys of the object of that name. */
function names(source, name) {
  const at = declaration(source, name);
  if (at < 0) throw new Error(`typelists.mjs: no ${name} in the source`);
  const body = source.slice(source.indexOf('=', at));
  if (/^=\s*new Set/.test(body)) return [...body.slice(0, body.indexOf(']')).matchAll(/"([^"]+)"/g)].map((m) => m[1]);
  return [...body.slice(0, body.indexOf('\n};')).matchAll(/^ {2}"?([\w-]+)"?:/gm)].map((m) => m[1]);
}

export const cardTypes = (source) => [...new Set([...names(source, 'ALWAYS_LOADED_TYPES'), ...names(source, 'LAZY_LOAD_TYPES')])].sort();

export const rowDomains = (source) => names(source, 'DOMAIN_TO_ELEMENT_TYPE').filter((d) => d !== '_domain_not_found').sort();

/** HA's row type for each of those domains. */
export function rowTypes(source) {
  const body = source.slice(source.search(/const DOMAIN_TO_ELEMENT_TYPE\b/));
  return Object.fromEntries([...body.slice(0, body.indexOf('\n};')).matchAll(/^ {2}"?(\w+)"?: "([\w-]+)"/gm)].map((m) => [m[1], m[2]]).filter(([d]) => d !== '_domain_not_found'));
}

/** What HA has that Vitro's [manifest] (site/public/vitro-compat.json) doesn't know of, one line each. */
export function unknownToVitro(cardSource, rowSource, manifest) {
  const types = new Set([...manifest.nativeCoreTypes, ...manifest.haOnlyCoreTypes]);
  const own = manifest.nativeOptions.defs.rowConfig.own;
  const rows = rowTypes(rowSource);
  return [
    ...cardTypes(cardSource).filter((t) => !types.has(t))
      .map((t) => `card type "${t}": draw it, or put it in HA_ONLY_CARD_TYPES (VitroSupport.kt, the site's haOnlyCoreTypes, the audit)`),
    ...rowDomains(rowSource).filter((d) => !Object.hasOwn(own, d) || own[d] !== rows[d])
      .map((d) => `entities row domain "${d}": HA draws it as "${rows[d]}": draw that row, then put it in rowConfig's \`own\``),
  ];
}
