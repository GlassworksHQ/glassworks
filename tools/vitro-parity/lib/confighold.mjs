/**
 * What the device run says of the parity extension's config hold (engine-vitro's androidTest
 * parity-extension/content.js, holdDashboardConfig; #1871, #1874, #3777): the web dump's `configHold`, as the page left it.
 *
 * The hook holds HA's `lovelace/config` answer until HA has the texts its cards keep (the `lovelace` strings, and the
 * backend's state words for a dashboard with no strategy), at most 5 s, and then lets it go either way. A hold that ran
 * out of time let HA make its cards without them (an energy chart's legend with an empty name, #3777; `original-states`'
 * helpers card with no title, #1871): a warning, and the screen is drawn once more, then not judged ([textsMissing]).
 * One that ran out of time because its check couldn't run at all (`broken`: `home-assistant` has its `hass`, but
 * `hass.localize` is gone or throws; no `hass` yet is HA still booting, a timeout only) means a frontend moved what the
 * hook reads, and every dashboard now waits 5 s and goes on without its strings: an error, so it's fixed rather than
 * read past.
 *
 * Returns `{ level, line }`, `line` a GitHub annotation, or null when there's nothing to say.
 */
export function configHoldNote(batch, hold) {
  if (!hold) return null;
  if (hold.broken) {
    return {
      level: 'error',
      line: `::error title=Vitro device parity::${batch}: the parity extension's config hold is broken (${hold.broken}): ` +
        `it held HA's dashboard config ${hold.ms} ms and let it go without checking for HA's lovelace strings ` +
        '(engine-vitro androidTest parity-extension/content.js, holdDashboardConfig)',
    };
  }
  if (!hold.timedOut) return null;
  return {
    level: 'warning',
    line: `::warning title=Vitro device parity::${batch}: HA's texts (its lovelace strings, the backend's state words) weren't in after ` +
      `${hold.ms} ms: its cards may have been made without them, and keep an empty or a raw text (#1871, #3777)`,
  };
}

/**
 * Why the run fails, or null: a screen whose hold was broken ([configHoldNote]'s error). [holds] is the run's
 * `configHolds`, by screen, each with its `cases`. A broken hook let every dashboard go on without its strings,
 * so the run's views can't be trusted; a hold that only ran out of time stays a warning.
 */
export function brokenHoldFailure(holds) {
  const broken = Object.entries(holds || {}).filter(([, h]) => h && h.broken);
  if (!broken.length) return null;
  return "device parity: the parity extension's config hold is broken, so this run's views can't be " +
    'trusted (engine-vitro androidTest parity-extension/content.js, holdDashboardConfig): ' +
    broken.map(([batch, h]) => `${batch} (${(h.cases || []).join(', ')}): ${h.broken}`).join('; ');
}

/** Whether HA's page went on without its texts: [dump] is the web dump. Not for a broken hook, which fails the run. */
export function textsMissing(dump) {
  if (dump?.missingStrategyText) return true;
  const hold = dump?.configHold;
  return !!hold && hold.timedOut === true && !hold.broken;
}
