// How the device parity run (device.mjs) packs corpus cases into screens: many cards per screenshot, each card in a
// section of its own, so one app start and one settle draws a whole batch.
//
// Touches: nothing (pure functions over parsed corpus cases and their references).
//
// A screen holds at most 6 community cards (`custom:`): Vitro draws many in islands, each its own GeckoView page.
//
// The rules that keep a batch's cards from changing each other:
//   - One card per section, one section per row: a Sections view of `max_columns: span` whose every section spans
//     every column. Each card is as wide as in its own case's view (the host capture's, `max_columns: span` too), and
//     nothing reflows around it. A case of another span, theme, color scheme, profile or user goes to another batch.
//   - One fixture per batch: the cases' fixtures merged. A case joins a batch only when everything it shares with the
//     batch is identical (an entity in the same state, a device with the same name); otherwise the next batch.
//   - A whole view (`view_config`), a More Info case, a case with its own stylesheets, one HA's frontend draws
//     (route frontend) and a transition (`t-*`) are never packed: a view is its own screen, and the others aren't run
//     on the device yet.

/** Fixture keys that hold one value per entity id (merged key by key). */
const BY_ID = ['states', 'history', 'todo', 'forecast', 'calendar', 'release_notes'];
/** Registry lists, merged by their id field. */
const LISTS = { entities: 'ei', devices: 'id', areas: 'area_id', floors: 'floor_id', users: 'id', persons: 'id' };

const same = (a, b) => JSON.stringify(a) === JSON.stringify(b);

/** Why [c] isn't drawn on the device (yet), or null when it is. */
export function skipReason(c) {
  if (c.more_info) return 'a More Info case: the device run compares cards only';
  if (c.resources) return 'a case with its own stylesheets: the device run serves no fixture resources';
  if (c.route === 'frontend') return "HA's frontend draws it with Vitro on too: nothing to compare";
  if (c.compare === 'route') return 'compared by route only';
  // The device run draws a case's fixture, which for a transition is the states before its change: it pushes no
  // change, so it would compare the card before the change under the transition's name (#1114). The static cases
  // compare those states, and the host harness compares the change itself.
  if (c.transition) return 'a transition case: the device run draws no state change yet';
  return null;
}

/** What must be equal for two cases to share a screen. */
export function batchKey(c) {
  if (c.view_config) return `view:${c.id}`;
  const fx = c.fixture || {};
  return JSON.stringify({
    span: c.span || 1, dark: c.dark !== false, theme: c.theme || null,
    user_data: fx.user_data ?? null, admin: fx.admin ?? null,
  });
}

/**
 * Merges [fx] into [into] (a merged fixture), or returns false and leaves [into] alone when they disagree on
 * anything they share. `logbook` (a list of entries the cards filter) must be identical or absent on one side.
 */
export function mergeFixture(into, fx) {
  fx = fx || {};
  for (const k of Object.keys(fx)) {
    if (k === 'user_data' || k === 'admin') continue; // in the batch key
    if (BY_ID.includes(k)) {
      for (const [id, v] of Object.entries(fx[k] || {})) if (into[k] && id in into[k] && !same(into[k][id], v)) return false;
    } else if (k in LISTS) {
      const key = LISTS[k];
      const have = new Map((into[k] || []).map((e) => [e[key] ?? JSON.stringify(e), e]));
      for (const e of fx[k] || []) {
        const id = e[key] ?? JSON.stringify(e);
        if (have.has(id) && !same(have.get(id), e)) return false;
      }
    } else if (k in into && !same(into[k], fx[k])) {
      return false;
    }
  }
  for (const k of Object.keys(fx)) {
    if (BY_ID.includes(k)) into[k] = { ...(into[k] || {}), ...fx[k] };
    else if (k in LISTS) {
      const key = LISTS[k];
      const seen = new Set((into[k] || []).map((e) => e[key] ?? JSON.stringify(e)));
      into[k] = [...(into[k] || []), ...(fx[k] || []).filter((e) => !seen.has(e[key] ?? JSON.stringify(e)))];
    } else into[k] = fx[k];
  }
  return true;
}

/**
 * The batches for one frame: [{id, key, cases: [id], fixture, view, height}], in a stable order. [heightOf](case) is
 * the case's height in CSS px (its reference's crop), [budget] the screen's CSS height, [maxCards] the most cards on
 * one screen. A case taller than the budget gets a screen of its own.
 */
/**
 * How many community cards (`custom:`) a case draws, nested ones included. Vitro draws many of them in islands, each its
 * own browser page, and a screen of a dozen islands over HA's own page ran an API 29 emulator out of memory.
 */
export function customCards(c) {
  return (JSON.stringify(c.card || c.view_config || {}).match(/"type":\s*"custom:/g) || []).length;
}

/**
 * The entity ids [c]'s card names that its own fixture doesn't have (a case about a missing entity), among [domains]
 * (the domains any fixture has, so a file name or an icon isn't taken for an entity).
 */
export function absentEntities(c, domains) {
  const own = new Set(Object.keys(c.fixture?.states || {}));
  const ids = JSON.stringify(c.card || c.view_config || {}).match(/"([a-z_]+\.[a-z0-9_]+)"/g) || [];
  return new Set(ids.map((q) => q.slice(1, -1)).filter((id) => domains.has(id.split('.')[0]) && !own.has(id)));
}

export function planBatches(cases, { heightOf, budget, maxCards = 50, maxCustom = 6, gap = 24, prefix = 'b' }) {
  const open = []; // {key, cases, fixture, height, custom, absent}
  const out = [];
  const domains = new Set(cases.flatMap((c) => Object.keys(c.fixture?.states || {}).map((id) => id.split('.')[0])));
  const sorted = [...cases].sort((a, b) => (a.id < b.id ? -1 : a.id > b.id ? 1 : 0));
  for (const c of sorted) {
    const key = batchKey(c);
    const h = heightOf(c) + gap;
    if (c.view_config) {
      out.push({ key, cases: [c], fixture: mergeIn({}, c.fixture), height: h, custom: customCards(c) });
      continue;
    }
    let placed = false;
    for (const b of open) {
      if (b.key !== key || b.cases.length >= maxCards || (b.height + h > budget && b.cases.length)) continue;
      if (b.custom + customCards(c) > maxCustom && b.cases.length) continue;
      // A case that leaves an entity out must not find it in another case's fixture, either way round.
      const absent = absentEntities(c, domains);
      if ([...absent].some((id) => id in (b.fixture.states || {})) || Object.keys(c.fixture?.states || {}).some((id) => b.absent.has(id))) continue;
      const trial = structuredClone(b.fixture);
      if (!mergeFixture(trial, c.fixture)) continue;
      b.fixture = trial;
      b.cases.push(c);
      b.height += h;
      b.custom += customCards(c);
      for (const id of absentEntities(c, domains)) b.absent.add(id);
      placed = true;
      break;
    }
    if (!placed) {
      const b = { key, cases: [c], fixture: mergeIn({}, c.fixture), height: h, custom: customCards(c), absent: absentEntities(c, domains) };
      open.push(b);
      out.push(b);
    }
  }
  // Each batch's fixture keeps the profile and user its key holds.
  return out.map((b, i) => {
    const first = b.cases[0];
    const fx = b.fixture;
    if (first.fixture && 'user_data' in first.fixture) fx.user_data = first.fixture.user_data;
    if (first.fixture && 'admin' in first.fixture) fx.admin = first.fixture.admin;
    const id = `${prefix}${String(i).padStart(3, '0')}`;
    return { id, key: b.key, cases: b.cases.map((c) => c.id), fixture: fx, view: batchView(id, b.cases), height: b.height };
  });
}

function mergeIn(into, fx) {
  mergeFixture(into, fx);
  return into;
}

/**
 * The batch's view: a whole view case as written; otherwise one Sections view whose sections each hold one case's card
 * and span every column, so each card has its own row at its own case's width.
 */
export function batchView(id, cases) {
  if (cases.length === 1 && cases[0].view_config) return { ...cases[0].view_config, title: id, path: id };
  const c0 = cases[0];
  const span = c0.span || 1;
  return {
    title: id,
    path: id,
    type: 'sections',
    max_columns: span,
    ...(c0.theme ? { theme: c0.theme } : {}),
    sections: cases.map((c) => ({ type: 'grid', ...(span > 1 ? { column_span: span } : {}), cards: [c.card] })),
  };
}

/** Splits [cases] in two halves for a retry (a crash or a timeout): the culprit ends up alone. */
export function halves(cases) {
  const m = Math.ceil(cases.length / 2);
  return [cases.slice(0, m), cases.slice(m)].filter((h) => h.length);
}

/** Shard [i] of [n] (0-based): every n-th batch, so each shard gets a mix of light and heavy screens. */
export function shard(batches, i, n) {
  return batches.filter((_, k) => k % n === i);
}
