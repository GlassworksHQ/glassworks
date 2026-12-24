// The templates Vitro asks Home Assistant for, which run.sh collects before a capture renders them.
//
// Touches: nothing.

/** Whether the config of [c], a corpus case, holds a Jinja template. */
export const hasTemplate = (c) => /\{\{|\{%/.test(JSON.stringify([c.card, c.view_config, c.more_info]));

/**
 * Why [cases] can't be captured with [wanted], the collect step's list of templates by case, or null when they can. The
 * step lists every case it drew, with no templates for one that asks for none (`{{` in a plain heading): a case with a
 * template that isn't in the list was never asked, and its reference would hold no answers.
 */
export function notCollected(cases, wanted) {
  const ids = cases.filter((c) => hasTemplate(c) && !Object.hasOwn(wanted, c.id)).map((c) => c.id);
  if (!ids.length) return null;
  const shown = ids.slice(0, 5).join(', ') + (ids.length > 5 ? ` and ${ids.length - 5} more` : '');
  return `${shown}: the case has templates that Vitro was never asked for, so the reference would hold no answers. `
    + `Capture it with run.sh, which asks first: tools/vitro-parity/run.sh --refresh --cases ${ids.slice(0, 5).join(',')}`;
}
