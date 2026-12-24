---
topic: display
evidence: read
---

# The map card in Vitro: could one small web view draw only the map?

**Status (2026-12-23): untested on a panel; measure first, then decide.** A page of our own in a web island, which Vitro
already has, could do it. Home Assistant's own files can't, because they have no way in for a single card. What it
would save on an S1 isn't known yet, and that number decides it.

Device: none, this is a study of the source. Tools: Home Assistant frontend 20261125.5 (source), 20261028.5 and
20261125.6 (built files), Vitro at `59ebd91647`.

## Question

A view with a `map` card opens in Home Assistant's whole page (#3379). Could Vitro draw the rest of that view natively
and leave only the map to a web view? Which page would that be, what does it cost, and how do touch, dark mode and the
token work? A native map engine isn't part of the question.

## How we got here

- Vitro already runs custom cards in *islands*: one GeckoView page for each card, served by a small server inside the app.
- An island has no Home Assistant frontend in it, so it can't draw built-in cards. The question is what we'd have to add.
- The map card is in 10 of the 289 views of our sample, and it's the only thing in the way in 5 of them.

## What we tried

1. **What HA's map needs** (2026-12-23, read). The card is `hui-map-card.ts` (1,223 lines) around `ha-map.ts` (2,101).
   It draws with MapLibre when the browser has WebGL2, and with Leaflet and plain tiles when it doesn't. `ha-map` takes
   its states, settings, texts and connection from the page around it, through seven Lit contexts, not from `hass`.
2. **Whether HA's own files can be loaded alone** (2026-12-23, read and counted). The frontend has five page scripts
   (`app`, `core`, `authorize`, `onboarding`, `custom-panel`) and no script for one card. `custom-panel` loads a custom
   panel's own script; it doesn't bring `ha-map`. The map's files are numbered parts whose names change with each release:

   | Part | 20261028.5 | 20261125.6 | Compressed (20261125.6) |
   |---|---|---|---|
   | MapLibre | `84032.fec7677eff1a435d.js` | `52706.8e05aceb66f254de.js`, 1,103 KB | 298 KB |
   | `app`, which HA's page always loads | 618 KB | 597 KB | 184 KB |

   Loading those parts ourselves would mean finding them anew in every release, and any release could break it.
3. **The token** (2026-12-23, read). Two are involved:
   - *The panel's Home Assistant token* is in today's islands, because custom cards may read it from `hass.auth`
     (`accessToken` in `island-bridge.js`). A map page of ours needs no custom card's script and can leave it out: the
     app's own server adds the token to each request, and sends WebSocket commands over the panel's own connection.
   - *The map tiles' token* has to be in the page. HA hands it out over the WebSocket (`map_tiles/access_token`),
     changes it every 30 minutes, and expects it in each tile's address. An island can already ask for it, and the tiles are under `/api/`,
     which the server already forwards. It opens map tiles and nothing else.
4. **Touch** (2026-12-23, read). HA's map keeps a one-finger drag for itself, so a finger that starts on it moves the map
   and not the page. An island in a scrolling view does the opposite with a vertical drag: it goes to the page
   (`WebIslandCardView.dispatchTouchEvent`). A map would need the island's full-screen rule, where the page keeps every
   drag. That's a small change, and it's what HA does. Pinching isn't covered by the code we read and needs a try.
5. **Dark mode** (2026-12-23, read). `theme_mode` (or the older `dark_mode`) decides, and otherwise the dashboard's own
   dark mode does. An island already gets the theme's variables and is restyled in place when the theme changes. Our page
   would have to switch the map's style too.
6. **Start time and memory on the S1**. **Not measured.** What we have is about other things:

   | | Memory | Restart to dashboard |
   |---|---|---|
   | S1, Vitro, no web view (2026-12-04) | 264 MB | 2.6 s |
   | S1, everything in GeckoView (2026-12-03) | 956 MB | 15 s |
   | One blank island, on a tablet | about 24 MB more | not measured |

   The gap between the first two rows is the most there is to win. How much of it is GeckoView itself, which one small
   map would also start, nobody has measured.

## Result

| | Home Assistant's whole page (today) | An island with HA's own files | An island with a page of ours |
|---|---|---|---|
| Works | Yes | No: no way in for one card | It should, from the code; not built |
| Looks like HA's map | It is HA's map | – | Only as far as we copy it, and again after each HA release |
| Added to the app | Nothing | – | About 300 KB compressed for MapLibre, plus our page. Leaflet alone is much smaller, but draws HA's fallback map, not the one people see |
| Rest of the view | Web | – | Native, with values and scrolling as on other views |
| HA token in the web view's process | Yes, HA's page signs in | – | Not needed, if we build the page without it |
| Work | None | – | The page (markers, zones, clusters, paths from history, fit and zoom, both styles), touch, and comparing it with HA on three releases |

MapLibre is BSD-3-Clause, Leaflet BSD-2-Clause and Home Assistant's frontend Apache-2.0, so all three may be shipped with
their notices. The S1 app is close to its size limit, and raising that is the maintainer's call.

**Recommendation: don't build it yet.** It's the size of a large native card, it has to be kept up with HA, and it frees
5 of 289 views. It's worth it only if a view with one map is clearly lighter than HA's page. The test below answers that
without writing the page.

## How to reproduce

- Source: `home-assistant/frontend` at tag `20261125.5`, `src/components/map/ha-map.ts`,
  `src/panels/lovelace/cards/hui-map-card.ts`, `src/data/map_tiles.ts`, `src/common/map/engines/` and `src/entrypoints/`.
- Sizes: `stat` and `gzip -9` on `hass_frontend/frontend_latest/*.js` in the `home-assistant-frontend` package. MapLibre
  is the file that contains `maplibregl-ctrl-zoom-in`.

Nothing here touches a panel.

## Open questions

1. **What one map costs on the S1.** Open the same view twice and note the time until the map shows, and the memory of all
   of the app's processes after a minute: once in HA's page, and once natively with an `iframe` card on a plain MapLibre
   page in the map's place. That page has to come from another address than Home Assistant's, and one that allows
   framing: with one under `/local/`, Vitro opens the whole view in HA's page, and the test would measure HA against
   itself. Check that the rest of the view is native before measuring. If the second isn't at least a few hundred MB
   lighter, stop there.
2. **Whether the S1's GeckoView has WebGL2.** Without it, HA itself shows the Leaflet map there, and a page of ours needs
   only the small library.
3. **Android 6 panels** run GeckoView 144. HA falls back to Leaflet when WebGL2 is missing, so the same check applies.
4. **How a pinch and a one-finger drag feel** on a map inside a native page that scrolls.
