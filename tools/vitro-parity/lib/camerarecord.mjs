// What the fake HA's camera transports served (fakeha `/clarity/cameras`), as an engine's result in the device run
// keeps it (#2880, device.mjs `/result`): each HLS stream's token, camera and how many playlists and segments were
// fetched, each MJPEG stream's frames, each WebRTC session. The fake keeps a stream for 5 minutes after its last fetch,
// so a screen's record can hold an earlier screen's streams too (their `idle_s` says how long ago): the web side's
// record taken first, a token only in Vitro's is Vitro's. Diagnosis only: nothing judges it.

/** The record for one result, or null when the fake served no camera stream (most screens: their results stay as before). */
export function cameraRecord(cameras) {
  const hls = cameras?.hls || [];
  const mjpeg = cameras?.mjpeg || [];
  const webrtc = cameras?.webrtc || [];
  if (!hls.length && !mjpeg.length && !webrtc.length) return null;
  return { hls, mjpeg, webrtc };
}
