// HA's camera player in the host capture (#2943): the capture waits for each camera stream to connect, then hides and
// holds the player's controls overlay, as the device run's web probe does (lib/devicepage.mjs pageProbe, #2934/#2940).
//
// Touches: nothing (page functions capture.mjs evaluates in HA's page, and a pure rule).

/** Skeleton (#2943). */
export async function holdCameraControls() {}

/** Skeleton (#2943). */
export function releaseCameraControls() {}

/** Skeleton (#2943). */
export function camerasConnecting() { return 0; }

/** Skeleton (#2943). */
export const CAMERA_CONNECT_MS = 0;

/** Skeleton (#2943). */
export function streamWaitDone(connecting, elapsedMs) { return true; }
