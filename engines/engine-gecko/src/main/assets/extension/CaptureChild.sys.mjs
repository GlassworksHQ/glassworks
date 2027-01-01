/* global JSWindowActorChild, Services */
/* Glassworks helper (MIT). Gecko's MediaManager and its observers live in the
 * capturing process. This ends local camera and microphone sources, including
 * clones, without touching playback, incoming WebRTC tracks or another window. */
export class GlassworksCaptureChild extends JSWindowActorChild {
  receiveMessage({ name }) {
    if (name === "Stop") {
      Services.obs.notifyObservers(null, "getUserMedia:revoke", String(this.manager.innerWindowId));
    }
  }
}
