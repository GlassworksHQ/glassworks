# Reference-only frontend patches

Use a patch only for a confirmed Home Assistant logic bug. Keep visual quirks in the comparison. Store each proposed fix as a separate JSON file here, with the Glassworks **Upstream Bug** issue, the introducing frontend PR or commit, and the exact pinned build. For example, a definition for a synthetic build would have this shape.

```json
{
  "issue": "#123",
  "introduced_by": "home-assistant/frontend#456",
  "version": "test",
  "chunks": {
    "/frontend_latest/sample.js": {
      "sha256": "SHA-256 of the original chunk",
      "before": "const value = 1",
      "after": "const value = 2"
    }
  }
}
```

Include the matching `/frontend_es5/` edit when the fix affects both builds. The fake checks every listed chunk before switching cases. Each original fragment must occur exactly once. Only the in-memory response changes.

Set `"oracle_patch": "#123"` inside each affected case's `fixture`. Cases without it use stock HA. A device batch can share only one patch. Vitro itself always gets stock HA, including its islands. Recapture the cases and check `oraclePatch` in the host reference JSON and the device's `web.json` and `batch.json`. Keep WebSocket matching exact.

The fake stamps `oraclePatchSha256` alongside the issue ID. It hashes the full definition as compact UTF-8 JSON with sorted keys. Editing a fix requires a fresh capture even if its issue number stays the same.

At each [pin bump](../../../docs/vitro-frontend-pin.md), retire a fix only for releases that include it. Keep older affected cases on their matching definition.
