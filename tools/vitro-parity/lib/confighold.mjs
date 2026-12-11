/**
 * What the device run says of the parity extension's config hold (engine-vitro's androidTest
 * parity-extension/content.js, holdStrategyConfig; #1871, #1874): the web dump's `configHold`, as the page left it.
 *
 * The hook holds HA's `lovelace/config` answer for a strategy dashboard until `hass.localize` has the `lovelace`
 * strings, at most 5 s, and then lets it go either way. A hold that ran out of time let HA generate the view without
 * them (`original-states`' helpers card with no title, #1871), so the screen's web side may not be the view a panel
 * draws: a warning. One that ran out of time because its check couldn't run at all (`broken`: `home-assistant` has its
 * `hass`, but `hass.localize` is gone or throws; no `hass` yet is HA still booting, a timeout only) means a frontend
 * moved what the hook reads, and every strategy dashboard now waits 5 s and goes on without its strings: an error, so
 * it's fixed rather than read past.
 *
 * Returns `{ level, line }`, `line` a GitHub annotation, or null when there's nothing to say.
 */
export function configHoldNote(batch, hold) {
  if (!hold) return null;
  if (hold.broken) {
    return {
      level: 'error',
      line: `::error title=Vitro device parity::${batch}: the parity extension's strategy config hold is broken (${hold.broken}): ` +
        `it held HA's dashboard config ${hold.ms} ms and let it go without checking for HA's lovelace strings ` +
        '(engine-vitro androidTest parity-extension/content.js, holdStrategyConfig)',
    };
  }
  if (!hold.timedOut) return null;
  return {
    level: 'warning',
    line: `::warning title=Vitro device parity::${batch}: HA's lovelace strings weren't in after ${hold.ms} ms: the strategy ` +
      "dashboard's config went on without them, so HA may have generated its view without them (original-states' helpers " +
      'card with no title, #1871)',
  };
}

/**
 * Why the run fails, or null: a screen whose hold was broken ([configHoldNote]'s error). [holds] is the run's
 * `configHolds`, by screen, each with its `cases`. A broken hook let every strategy dashboard go on without its strings,
 * so the run's strategy views can't be trusted; a hold that only ran out of time stays a warning.
 */
export function brokenHoldFailure(holds) {
  const broken = Object.entries(holds || {}).filter(([, h]) => h && h.broken);
  if (!broken.length) return null;
  return "device parity: the parity extension's strategy config hold is broken, so this run's strategy views can't be " +
    'trusted (engine-vitro androidTest parity-extension/content.js, holdStrategyConfig): ' +
    broken.map(([batch, h]) => `${batch} (${(h.cases || []).join(', ')}): ${h.broken}`).join('; ');
}
