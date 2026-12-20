// HA's camera player in the host capture (#2943): the capture waits for each camera stream to connect, then hides and
// holds the player's controls overlay, as the device run's web probe does (lib/devicepage.mjs pageProbe, #2934/#2940).
// One rule on both sides: the overlay is HA's 3 s timer from the last stream status change, so a shot inside it or not
// was a race (a badge on one capture, none on the next).
//
// Touches: nothing (page functions capture.mjs evaluates in HA's page, self-contained, and a pure rule).

/**
 * Runs in HA's page: each `ha-camera-player` (frontend 20261125.1) with its controls overlay hidden (`_hideControls`)
 * and drawn so (`updateComplete`), and its own `_showControls` (an instance arrow function its constructor sets, which
 * `_statusChanged` calls) held aside until [releaseCameraControls], so a status change before the screenshot can't
 * show it again. The same calls as pageProbe's capture probe; a player without HA's methods is left as it is.
 */
export async function holdCameraControls() {
  const roots = [document];
  for (let i = 0; i < roots.length; i++) {
    for (const el of roots[i].querySelectorAll('*')) if (el.shadowRoot) roots.push(el.shadowRoot);
  }
  const players = [];
  for (const root of roots) for (const p of root.querySelectorAll('ha-camera-player')) players.push(p);
  const held = window.__gwHeldPlayers || (window.__gwHeldPlayers = []);
  for (const p of players) {
    try {
      if (!held.includes(p) && typeof p._showControls === 'function') {
        p.__gwShowControls = p._showControls;
        p._showControls = () => {};
        held.push(p);
      }
      if (p._controlsVisible) {
        p._hideControls();
        await p.updateComplete;
      }
    } catch (e) { /* not HA's player */ }
  }
}

/** Runs in HA's page: each held player gets its own `_showControls` back, as on any page (pageProbe's other probes). */
export function releaseCameraControls() {
  for (const p of (window.__gwHeldPlayers || []).splice(0)) {
    try { p._showControls = p.__gwShowControls; delete p.__gwShowControls; } catch (e) { /* not HA's player */ }
  }
}

/**
 * Runs in HA's page: the camera of each `ha-camera-stream` (shadow roots included) still connecting
 * (`_status.connecting`), by its `stateObj`'s entity id. Not an unavailable camera's: HA never connects its stream,
 * and draws it so (#2943 review).
 */
export function camerasConnecting() {
  const roots = [document];
  for (let i = 0; i < roots.length; i++) {
    for (const el of roots[i].querySelectorAll('*')) if (el.shadowRoot) roots.push(el.shadowRoot);
  }
  const ids = [];
  for (const root of roots) {
    for (const s of root.querySelectorAll('ha-camera-stream')) {
      if (s._status && s._status.connecting === true && s.stateObj?.state !== 'unavailable') ids.push(s.stateObj?.entity_id ?? null);
    }
  }
  return ids;
}

/** How long the capture waits for camera streams to connect: an HLS stream takes 2-3 s (two 1 s segments first). */
export const CAMERA_CONNECT_MS = 10000;

/**
 * Whether the capture's wait for camera streams is over: none is connecting. One still connecting after
 * [CAMERA_CONNECT_MS] throws: the hold would hide its "Connecting" badge with the rest of the overlay, and the ref
 * would be a player that never played (#2943 review).
 */
export function streamWaitDone(connecting, elapsedMs) {
  if (connecting === 0) return true;
  if (elapsedMs >= CAMERA_CONNECT_MS) {
    throw new Error(`${connecting} camera stream(s) still connecting after ${CAMERA_CONNECT_MS / 1000} s: the fake HA's ` +
      '/clarity/cameras says what each served');
  }
  return false;
}

/**
 * Of [ids] (the cameras the page is connecting), those the fake HA streamed (its /clarity/cameras `hls`) in a codec
 * other than VP9, as "camera (CODECS)", each once: the host browser (HeadlessChrome) plays no H.264, so such a stream
 * never plays there (#2943 review). A corpus still with no VP9 rendition falls back to H.264
 * (fakehome.camera_codecs). Other cameras' streams in the fake's record are an earlier case's.
 */
export function streamCodecGaps(cameras, ids, maxIdleS = Infinity) {
  const gaps = (cameras?.hls || [])
    .filter((s) => ids.includes(s.camera) && !(s.idle_s > maxIdleS) && !String(s.codec || '').startsWith('vp09.'))
    .map((s) => `${s.camera} (${s.codec || 'none'})`);
  return [...new Set(gaps)];
}

/**
 * [streamCodecGaps] from the fake HA's /clarity/cameras at [origin], through [fetchFn], of the streams fetched since
 * [since] (this case's settle began: a record an earlier case left is no gap of this one's). Only the fake serves that
 * report ([fake]: a real HA, `--real-ha`, is never asked); one it can't read (a failed fetch, a non-200, a body that
 * isn't JSON, one past what the wait that began at [waitStart] has left) is no gap, so the capture then fails only as
 * [streamWaitDone]'s 10 s rule says (#2943 review).
 */
export async function cameraCodecGaps(fetchFn, origin, ids, { fake, since, waitStart, now = Date.now() }) {
  const left = waitStart + CAMERA_CONNECT_MS - now;
  if (!fake || left <= 0) return [];
  try {
    const r = await fetchFn(origin + '/clarity/cameras', { signal: AbortSignal.timeout(left) });
    return r.ok ? streamCodecGaps(await r.json(), ids, (now - since) / 1000) : [];
  } catch {
    return [];
  }
}
