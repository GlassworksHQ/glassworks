// What became of each image request HA's page made: the latest outcome per path wins.
//
// Touches: nothing (in-memory bookkeeping; capture.mjs feeds it the page's responses).

/**
 * Per asset path, either the body of its latest successful response (`loaded`) or its latest failure (`failed`).
 * A retry that succeeds clears an earlier failure; a later failure drops an earlier body; a later success
 * replaces an earlier body. The browser's cache means a repeated image may bring no new response, so the
 * tracker lives as long as the page, not one case.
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
      for (const p of paths) { failed.add(p); loaded.delete(p); }
    },
    stream(paths) {
      for (const p of paths) { failed.add(p); loaded.delete(p); }
    },
  };
}

/**
 * What one image response says about the picture HA's page drew. Skeleton (#2948 review).
 */
export function imageResponse(status, contentType) {
  const type = String(contentType || '').trim().toLowerCase();
  const ok = status >= 200 && status < 300;
  if (status >= 400 || (ok && !type.startsWith('image/'))) return 'failed';
  return ok ? 'loaded' : null;
}

/**
 * The drawn image paths HA's page asked for and didn't get, or got and couldn't decode. Skeleton (#2948 review).
 */
export function haMissing({ drawn = [], broken = [] }, images, onHa) {
  return [...new Set([
    ...drawn.map(onHa).filter((p) => p && images.failed.has(p)),
    ...broken.map(onHa).filter(Boolean),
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
