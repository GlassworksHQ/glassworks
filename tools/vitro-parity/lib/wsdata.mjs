// The data HA's page asked for and got over its own WebSocket (history and statistics for the graphs, a to-do list's
// items, the logbook, the weather forecast, calendar events and a live camera's capabilities), recorded so Vitro's cards can be handed exactly the data HA drew
// (the fixture answers Vitro's same calls with it).
//
// Touches: nothing (in-memory bookkeeping over the frames capture.mjs hands it).

/**
 * The WebSocket commands whose answers a card draws: history streams and periods and long-term statistics (graphs),
 * a to-do list's items, the logbook's stream, the weather forecast and a calendar's events.
 */
/** The add-target picker's reads (#1736): recorded, and kept only for a panel case from the fake HA ([keepCall]). */
const PICKER_TYPES_LIST = ['entity/source', 'config/entity_registry/list_for_display', 'config/device_registry/list', 'config/area_registry/list',
  'config/floor_registry/list', 'config/label_registry/list', 'config_entries/get', 'frontend/get_translations', 'manifest/list'];
const PICKER_TYPES = new Set(PICKER_TYPES_LIST);

export const RECORDED_TYPES = new Set([
  'history/stream',
  'history/history_during_period',
  'recorder/statistics_during_period',
  'recorder/statistic_during_period',
  'recorder/get_statistics_metadata',
  'todo/item/subscribe',
  'timer_list/item/subscribe',
  'logbook/event_stream',
  'weather/subscribe_forecast',
  'calendar/event/subscribe',
  // Not a WebSocket command: HA's REST history (`GET /api/history/period/<start>`), which mini-graph-card reads. The
  // capture records it in the same list (restHistoryCall), and Vitro's fetchHistory is answered from it.
  'rest/history/period',
  // Who a logbook entry's `context_user_id` is: recorded only from the fake HA, whose users are made up, and only for a
  // case with a logbook or a More Info dialog (capture.mjs keepCall). A real HA's user list is never kept.
  'config/auth/list',
  // The devices Home Assistant split into one per integration: a logbook card asks when its target names a device that's
  // gone. Recorded only from the fake HA (device ids), for a logbook card (keepCall).
  'config/device_registry/list_composite_splits',
  // Which streams a live camera offers (`camera_view: live`, ha-camera-stream): Vitro picks its player from the same
  // answer. The stream itself (`camera/stream`, the video) isn't recorded: the video is masked out of the comparison.
  'camera/capabilities',
  // An update's release notes (`more-info-update`): Vitro's sheet draws the same Markdown.
  'update/release_notes',
  // The More Info dialog's entity registry entry: a cover's favorite positions are its options. Recorded only from the
  // fake HA and only for a More Info case (keepCall): a real HA's entry carries its unique ids.
  'config/entity_registry/get',
  // HA's admin tiles: the repairs card's open issues, and the discovered-devices card's config flows in progress.
  'repairs/list_issues',
  'config_entries/flow/subscribe',
  // HA's energy collection (the Home overview's energy summary): its preferences and `energy/info`, before the
  // statistics above.
  'energy/get_prefs',
  'energy/info',
  // The grid energy made from fossil fuel (the energy distribution card's and the low-carbon gauge's).
  'energy/fossil_energy_consumption',
  // The sun's forecast for the solar production chart.
  'energy/solar_forecast',
  // What HA's page reads for the History panel's add-target picker (#1736), kept only for a panel case
  // (keepCall, PICKER_TYPES): the registries, the labels, the config entries and the integrations' titles.
  ...PICKER_TYPES_LIST,
]);

/**
 * The bus events a card subscribes to (`subscribe_events` with that `event_type`) whose subscription is recorded: the
 * repairs card's registry updates (`subscribeRepairsIssueRegistry`). HA's page's own subscriptions to other events aren't.
 */
export const RECORDED_EVENTS = new Set(['repairs_issue_registry_updated']);

/** Whether the page's message [msg] is a call the recorder keeps. */
const recorded = (msg) => RECORDED_TYPES.has(msg.type) || (msg.type === 'subscribe_events' && RECORDED_EVENTS.has(msg.event_type));

/**
 * Subscriptions whose first answer is what the card draws: the capture waits for it. The logbook sends its history
 * in parts (`partial: true`), so it waits for the part that ends it.
 */
const FIRST_EVENT = new Set(['render_template', 'todo/item/subscribe', 'timer_list/item/subscribe', 'logbook/event_stream', 'weather/subscribe_forecast', 'calendar/event/subscribe', 'config_entries/flow/subscribe']);

// HA accepts a render without report_errors and sends no event when the template fails. Only the fake HA knows
// that no event will come, and says so on its answer (`no_event`, fakehome.py): a wait here couldn't tell it from a slow
// result. Kept beside the calls, out of the recording.
const noEventComes = new WeakSet();

/** The subscriptions in [calls] still waiting for the event a card draws, by type. */
export const pendingFirstEvents = (calls) =>
  calls.filter((c) => FIRST_EVENT.has(c.request?.type) && !('error' in c) &&
    !noEventComes.has(c) &&
    !(c.events || []).some((ev) => c.request.type !== 'logbook/event_stream' || !(ev && ev.partial)))
    .map((c) => c.request.type);

// Even a field that reads no card variables can differ from the ordinary text map under strict
// rendering. Keep every title and template chip subscription, only from the fake home.
function mushroomRender(msg) {
  const type = msg.variables?.config?.type;
  return msg.type === 'render_template' && (type === 'template' || type === 'custom:mushroom-title-card');
}

/**
 * The page's recorder. `socket()` gives each WebSocket its own `sent(msg)` / `received(msg)` pair (message ids are
 * per connection, so an answer on one socket never matches a request made on another); `calls` lists what the page
 * asked for since the last `reset()`, from every socket, in order: `{ request, result?, error?, events }`, the request
 * without its id. `reset()` starts a new case: answers to an earlier case's ids are dropped from then on.
 */
export function wsRecorder({ fake = false } = {}) {
  const sockets = new Set();
  let calls = [];
  return {
    get calls() { return calls; },
    /** A call made outside the WebSocket (REST history): recorded as is, its answer set on it later. */
    push(call) { calls.push(call); return call; },
    reset() {
      for (const byId of sockets) byId.clear();
      calls = [];
    },
    socket() {
      const byId = new Map();
      sockets.add(byId);
      return {
        sent(msg) {
          if (!msg || typeof msg !== 'object') return;
          // Remember only the id. Never record a brands credential, even in memory.
          if (msg.type === 'brands/access_token' && typeof msg.id === 'number') {
            byId.set(msg.id, 'brands/access_token');
            return;
          }
          if (typeof msg.id !== 'number' || !(recorded(msg) || (fake && mushroomRender(msg)))) return;
          const { id, ...request } = msg;
          const call = { request, events: [] };
          byId.set(id, call);
          calls.push(call);
        },
        received(msg) {
          if (!msg || typeof msg !== 'object') return;
          const call = byId.get(msg.id);
          if (!call) return;
          if (call === 'brands/access_token') {
            byId.delete(msg.id);
            if (msg.type === 'result' && msg.success && msg.result?.token === 'fixture') {
              calls.push({ request: { type: call }, result: { token: 'fixture' }, events: [] });
            }
            return;
          }
          if (msg.type === 'result') {
            if (msg.success) {
              call.result = msg.result ?? null;
              if (msg.no_event) noEventComes.add(call);
            } else call.error = msg.error ?? { code: 'unknown' };
          } else if (msg.type === 'event') {
            call.events.push(msg.event ?? null);
          }
        },
      };
    },
  };
}

/** The commands answered by one result (everything recorded but the subscriptions). */
const ONE_SHOT = new Set([...PICKER_TYPES_LIST, 'history/history_during_period', 'recorder/statistics_during_period', 'recorder/statistic_during_period', 'recorder/get_statistics_metadata', 'rest/history/period', 'config/auth/list', 'config/device_registry/list_composite_splits', 'update/release_notes', 'repairs/list_issues', 'energy/get_prefs', 'energy/info', 'energy/fossil_energy_consumption', 'energy/solar_forecast']);

/** The calls whose answers describe the home itself (its repairs, its discovered devices): only the fake HA's are kept. */
// A home's energy preferences and `energy/info` name its meters: as private as its repairs.
const PRIVATE_TYPES = new Set(['render_template', 'repairs/list_issues', 'config_entries/flow/subscribe', 'energy/get_prefs', 'energy/info', 'energy/fossil_energy_consumption', 'energy/solar_forecast']);
const PRIVATE_EVENTS = new Set(['repairs_issue_registry_updated']);

/**
 * Whether a recorded call belongs in a reference: the user list only from the fake HA ([fake]) and only for a case
 * whose panel or card shows a logbook ([config]) or that opens a More Info dialog ([moreInfo]), whose Activity section is one;
 * its split devices only from the fake HA and for a logbook card;
 * a home's repairs and discovered devices only from the fake HA; every other recorded call always.
 */
export function keepCall(call, fake, config, moreInfo) {
  const type = call?.request?.type;
  // The picker's reads name a home's devices, areas and labels: only the fake HA's, and only on a panel's page.
  if (type === 'brands/access_token' || PICKER_TYPES.has(type)) return Boolean(fake) && Boolean(config?.panel);
  if (type === 'config/entity_registry/get') {
    return Boolean(fake) && (Boolean(moreInfo) ||
      /"(?:cover-position-favorite|cover-tilt-favorite|valve-position-favorite)"/.test(JSON.stringify(config ?? null)));
  }
  // A home's repairs and the devices it discovered name its integrations, hosts and devices: only the fake HA's
  // fixtures go into a reference, never a real home's.
  if (PRIVATE_TYPES.has(type)) return Boolean(fake);
  if (type === 'subscribe_events' && PRIVATE_EVENTS.has(call?.request?.event_type)) return Boolean(fake);
  const card = JSON.stringify(config ?? null).includes('"logbook"');
  if (type === 'config/device_registry/list_composite_splits') return Boolean(fake) && card;
  if (type !== 'config/auth/list') return true;
  return Boolean(fake) && (Boolean(moreInfo) || /^\/logbook(?:[/?#]|$)/.test(config?.panel) ||
    card);
}

/**
 * The entities the page's energy collection read by the home's energy preferences, not the card's config: its meters, its
 * batteries' charge and the CO2 signal. A card shows their states and registry entries (a battery's charge, a unit).
 */
export function energyEntities(calls) {
  const ids = new Set();
  const walk = (v) => {
    if (typeof v === 'string') { if (/^[a-z0-9_]+\.[a-z0-9_]+$/.test(v)) ids.add(v); }
    else if (v && typeof v === 'object') Object.values(v).forEach(walk);
  };
  for (const c of calls) {
    if (c.request?.type === 'energy/get_prefs') walk(c.result);
    if (c.request?.type === 'energy/fossil_energy_consumption') walk(c.request.co2_statistic_id);
  }
  return ids;
}

/**
 * The request a REST history URL stands for (`/api/history/period/<start>?filter_entity_id=a,b&end_time=..`), as a
 * recorded call's `request`, or null for another URL. Times as the page sent them.
 */
export function restHistoryRequest(url) {
  let u;
  try { u = new URL(url); } catch { return null; }
  const prefix = '/api/history/period';
  if (!u.pathname.startsWith(prefix)) return null;
  const start = decodeURIComponent(u.pathname.slice(prefix.length).replace(/^\//, '')) || null;
  const q = u.searchParams;
  return {
    type: 'rest/history/period',
    entity_ids: (q.get('filter_entity_id') || '').split(',').filter(Boolean),
    start_time: start,
    end_time: q.get('end_time'),
    minimal_response: q.has('minimal_response'),
    no_attributes: q.has('no_attributes'),
    significant_changes_only: q.has('significant_changes_only') ? q.get('significant_changes_only') !== '0' : true,
    skip_initial_state: q.has('skip_initial_state'),
  };
}

/** The one-shot calls in [calls] still waiting for their result or error, by type. */
export const pendingOneShots = (calls) =>
  calls.filter((c) => ONE_SHOT.has(c.request?.type) && !('result' in c) && !('error' in c)).map((c) => c.request.type);

/** A deep copy of [calls] that later frames can't change: what the screenshot showed. */
export const snapshotCalls = (calls) => JSON.parse(JSON.stringify(calls));
