// What became of each image request HA's page made: the latest outcome per path wins.
//
// Touches: nothing (in-memory bookkeeping; capture.mjs feeds it the page's responses).

/**
 * Per asset path, either the body of its latest successful response (`loaded`) or its latest failure (`failed`).
 * A retry that succeeds clears an earlier failure; a later failure drops an earlier body; a later success
 * replaces an earlier body. The browser's cache means a repeated image may bring no new response, so the
 * tracker lives as long as the page, not one case. `streams` are the paths that answered as an MJPEG stream
 * ([imageResponse]): never a failure for being aborted, as a stream's response only ever ends that way.
 */
export function imageOutcomes() {
  const loaded = new Map();
  const failed = new Set();
  const streams = new Set();
  return {
    loaded,
    failed,
    streams,
    success(paths, body) {
      for (const p of paths) { loaded.set(p, body); failed.delete(p); }
    },
    failure(paths, aborted = false) {
      for (const p of paths) {
        if (aborted && streams.has(p)) continue;
        failed.add(p);
        loaded.delete(p);
      }
    },
    stream(paths) {
      for (const p of paths) { streams.add(p); failed.delete(p); }
    },
  };
}

/**
 * What one image response says about the picture HA's page drew: `failed` for an error or a 2xx that isn't a picture
 * (HA shows nothing there), `stream` for a 2xx `multipart/x-mixed-replace` (HA's MJPEG camera stream: the browser
 * shows each part as the <img>'s picture, and the response never ends), `loaded` for any other 2xx picture, and null
 * otherwise (a redirect: its target answers for it). A 2xx picture this harness can't keep (an /api/…_proxy one) is
 * loaded, not failed: HA drew it, and Vitro drawing nothing there is a gap in the input, not excused.
 */
export function imageResponse(status, contentType) {
  const type = String(contentType || '').trim().toLowerCase();
  if (status >= 400) return 'failed';
  if (status < 200 || status >= 300) return null;
  if (type.startsWith('image/')) return 'loaded';
  if (type.startsWith('multipart/x-mixed-replace')) return 'stream';
  return 'failed';
}

/**
 * The drawn image paths HA's page asked for and didn't get, or got and couldn't decode: Vitro must not get them
 * either (the reference's imagesHaMissing). [drawn] is DRAWN_IMAGES_JS's result (URLs), [onHa] maps a URL to its
 * path on HA's origin. A stream counts as HA's picture once a part has shown; one still blank at the screenshot
 * (`blank`: a drawn <img> with no picture yet) is HA-missing. Another picture still loading is left as it was.
 */
export function haMissing({ drawn = [], broken = [], blank = [] }, images, onHa) {
  return [...new Set([
    ...drawn.map(onHa).filter((p) => p && images.failed.has(p)),
    ...broken.map(onHa).filter(Boolean),
    ...blank.map(onHa).filter((p) => p && images.streams.has(p)),
  ])].sort();
}

/**
 * Records that this run saved [path] with content [digest] into [seen] (path -> digest). Returns an error message
 * when the run already saved that path with other content: one fixture path can't serve two different images to
 * the references that drew them, so the run must say so instead of keeping one.
 */
export function noteSaved(seen, path, digest) {
  const before = seen.get(path);
  if (before !== undefined && before !== digest) return `image ${path} changed during the run: references drew two different images at one path`;
  seen.set(path, digest);
  return null;
}
