---
topic: method
evidence: read
---

# Vitro: how to split the card files and add one card registry, as a short, move-only window

**Status (2026-12-03): step 0's tools are built and dry-run ([Step 0, built](#step-0-built-2026-12-02)), step 1 is the split in #1446, and step 2 is
done, with what it changed from this plan in [Step 2, done](#step-2-done-2026-12-03).** This is the plan for #1417. Every fact below was read from
`origin/edu/vitro-batch-8-next` at `9e6dc95df` (2026-12-02). Line numbers refer to that commit, and they will shift
once batch 8 merges. The tools proposed here work by declaration name, not by line, so the shift doesn't matter to them.

## Question

#1417 asks for two things before Vitro merges into `main`. The first is to split the phase-named card files
(`CoreCards.kt` is 6,977 lines now) into one file per card. The second is to replace the roughly seven places that
each know about a card type (the 76-case `buildCard` switch among them) with one `CardSpec` per type. Both must be
**behavior-free**. The proof is a host harness whose report doesn't change and a device parity run whose results
match the base run. The work happens in one quiet window between batches. This note answers how to make that window
short and safe: what exactly moves where, in which commits, checked by what, and what can bite.

## How we got here

The first idea was the obvious one: cut the files at class boundaries, fix the compile errors, and run the tests. A
read of the tree showed that this is not enough, because several things outside the Kotlin compiler read these files
by **path** or by **source text**, and a move breaks them without failing the build:

1. **`tools/vitro-parity/affected.py`** decides which device parity cases a PR runs. It parses VitroView's
   `when (card.type)` switch as text (`dispatch()`, `affected.py:321-358`) to map card view classes to card types, and
   exits if it can't find the switch (`affected.py:328-329`). Replacing the switch with a registry lookup breaks every
   later PR's case selection unless `affected.py` learns the registry in the same commit.
2. **The site's checker test** (`site/src/lib/vitroSupportSource.ts:11`) reads `compat/VitroSupport.kt`,
   `model/LovelaceModel.kt` and `cards/HacsParityCards.kt` by path, and requires `CORE_CARD_TYPES`, `HACS_CARD_TYPES`,
   `STACK_TYPES` and the rest to be literal `setOf(…)` initializers. It also requires `cardModSheets` to be a
   `when (type)` with one `"x" -> setOf(…)` per branch (`vitroSupportSource.ts:96-104`). Deleting
   `HacsParityCards.kt` makes `readFileSync` throw. Turning `CORE_CARD_TYPES` into something derived from the
   registry fails the "whole initializer" check.
3. **`tools/ci/changes.py:91`** routes the `web` job on the path `cards/HacsParityCards.kt`, and `test_changes.py:30`
   asserts it. `docs/ci.md:53` is generated from it (`changes.py --table`).
4. **`tools/legacy/api23-baseline.txt:34-37`** keys API 24+ calls **per file**. The plant card's ICU `BreakIterator`
   (`SmallCoreCards.kt:1516-1527`, in `PlantReadingsRow`) is listed under `SmallCoreCards.kt`. Moved to another file,
   CI's `api23` job reports it as a new call.
5. **Two private helpers share one signature but behave differently.**
   `private fun label(ctx, sp, color, weight, cut)` exists in `GraphAndClimateCards.kt:83` and
   `HacsParityCards.kt:63`. The Mushroom one scales `sp` (`ctx.scaledSp`), uses `CutNameText`, and sets `maxLines = 1`
   and an ellipsis. The graph one does none of that. Both are used by cards that land in different files. Widening
   both to `internal` is a compile error (conflicting overloads), and "deduplicating" them would silently change half
   the cards. Both need a **rename** when they widen.
6. **Some config errors bypass `HaConfigErrors`.** `tile`, `entity-button`, `plant-status` and `toggle-group` build
   `HaErrorCardView` inline in the switch (`VitroView.kt:2912,2919,2944,2946`). `statistic`, `date`, `alert`, `iframe`
   and `section` go through `SmallCardConfigs` (`IframeCard.kt:31-95`). Only `HaConfigErrors` feeds sizing
   (`LovelaceModel.kt:1509`, `HaGridLayout.kt:556,628`), so these cards keep their own masonry and grid size even when
   they show the error card. This looks like a bug, but it is today's behavior. The registry must keep it, and fixing
   it is a separate PR with its own parity evidence.
7. **The two "Mushroom base card" sets differ on purpose.** `HaCardSize.MUSHROOM_BASE_CARDS` (`LovelaceModel.kt:1474`)
   has no cover card (Mushroom's cover answers 1) but does have `update-card`. `HaGridSize.MUSHROOM_BASE_CARDS`
   (`HaGridLayout.kt:466`) has both. A registry built from "one Mushroom spec helper" would merge them and move cover
   cards in masonry.
8. **Sizing knows types that Vitro never builds**: `custom:mushroom-update-card` (both Mushroom sets), `map`
   (`HA_CARD_FULL_HEIGHT`, `HEAVY_CARD_TYPES`) and `error` (`intSize`, `ErrorCardView.TYPE` grid arms). A test that
   demands "every spec is a supported type" would fail on them, so the registry needs a "sizing only" kind of spec.
9. **Masonry sizing has two kinds of answer.** Types handled in `HaCardSize.size()` (stacks, grid, `iframe`,
   `entity-filter`, `alarm-panel`, the Mushroom base cards and the template card, `LovelaceModel.kt:1510-1556`) never
   consult an island's recorded `getCardSize`. Every other type does, before `intSize`
   (`IslandCardSizes.size(raw) ?: intSize(card)`, `LovelaceModel.kt:1554`). A native type with an unsupported option
   goes to an island, so this ordering is observable. The spec has to say which kind it is.

Several facts make a move cheap and checkable. Packages can stay as they are, so no import changes anywhere. Nothing
reflects on card classes. R8 is off in both apps. The baseline profile matches by package wildcard. Kotlin compiles
a pure move to the same bytecode, apart from file-facade names and synthetic accessors. That last point turns
"move-only" from a promise into something a script can check in minutes, before any parity run.

## Baseline

| File | Lines at `9e6dc95df` | Top-level declarations |
|---|---|---|
| `cards/CoreCards.kt` | 6,977 | 57 (`TileCardView` alone is lines 471-2945) |
| `cards/HacsParityCards.kt` | 3,286 | 47 |
| `cards/ExtendedCoreCards.kt` | 3,254 | 18 |
| `cards/GraphAndClimateCards.kt` | 2,492 | 22 |
| `cards/HistoryGraphCards.kt` | 2,408 | 46 |
| `cards/SmallCoreCards.kt` | 1,567 | 14 |
| `cards/HacsFastPathCards.kt` | 506 | 3 |
| `ui/VitroView.kt` | 3,446 | the switch is lines 2882-2986, inside `buildCardWithVars` (2855-3013) |

The declaration ranges come from `affected.py`'s own parser (`decls_kinds`). A range owns its KDoc, annotations and
blank lines, so it is the exact unit to move.

## 1. Inventory

### 1.1 The places that know a card type

| # | Where | What it decides | Keyed how |
|---|---|---|---|
| 1 | `compat/VitroSupport.kt:43-56` `CORE_CARD_TYPES`, `:59-69` `HACS_CARD_TYPES` | Tier 1 / Tier 2; read by `CardRouter.tier` (`LovelaceModel.kt:972-977`), `CardCompat` (`:56,67,77,111,131-132,158`), `WebFallback.cardReason` (`:79`) | literal sets, **read by the site** |
| 1b | `VitroSupport.kt:75-83` `CARD_SCRIPTS`, `:86` `STACK_TYPES`, `:221-225` `cardModSheets`, `:237-240` `CARD_MOD_NOT_APPLIED`, `:246-252` `FONT_SIZE_TYPES` | island script files, card-mod sheets | literal sets/maps/`when`, **read by the site** |
| 2 | `ui/VitroView.kt:2882-2986` `when (card.type)` | the builder; the `else` arm is an island | 71 types in arms |
| 2b | `VitroView.kt:2866-2881` prefix | test hook, island routing, `HaConfigErrors`, Mushroom with no entity (`MUSHROOM_ENTITY_CARDS`, `:3261-3267`) | before the switch, order matters |
| 2c | `VitroView.kt:548-554` `isHeavyCard`, `:3314` `HEAVY_CARD_TYPES` | build chunking | set + `entities` row count |
| 2d | `VitroView.kt:3021-3024` `contain` (`conditional`), `:2358` collapsible Mushroom (`HaGridSize.MUSHROOM_BASE_CARDS`), `:1946` pinned full height | guards and grid follow-up | type checks |
| 3 | `model/LovelaceModel.kt:1472-1663` `HaCardSize`: `size()` 1500-1557, `intSize()` 1610-1660, `MUSHROOM_BASE_CARDS` 1474-1480, `mushroomSize` 1562, `mushroomTemplateSize` 1575, `showHeaderToggle` 1593 | masonry `getCardSize` | two `when`s |
| 4 | `ui/HaGridLayout.kt` `HaGridSize`: `minimums()` 554-578, `defaults()` 625-720, `MUSHROOM_BASE_CARDS` 466-472, `mushroomCardHasControls` 496, `mushroomGrid` 529, `mushroomHasControls` 585 | sections grid size | two `when`s + sets |
| 5 | `ui/HaViewLayouts.kt:62-67` `HA_CARD_FULL_HEIGHT` | pinned card height (`VitroView.kt:1946`) | set |
| 6 | `model/HaConfigErrors.kt:64-131` `of(type, raw)` | HA's `setConfig` throws | `when` |
| 6b | `cards/IframeCard.kt:31-95` `SmallCardConfigs` + inline errors in switch arms | config errors that **don't** reach sizing | per arm |
| 7 | `compat/CardCompat.kt:231-253` `checkOptions`, `:300-307` sheet kind, `:94` Bubble, `:176` stack-in-card | island reasons | `when` |
| 8 | `model/LovelaceModel.kt:960-963` `CardRouter.CONTAINER_TYPES`, `:1266-1278` `CARDS_FIELD_TYPES` / `parseCard`, `:966` `FOLLOWS_ALL_TYPES`, `:951` `EXTRA_ENTITY_KEYS`, `:1004,1022,1037` produced cards, `:1340,1352` `AreaCardConfig`, `EntityFilterConfig` | parsing, children, entities | sets, **read by the site** (`CONTAINER_TYPES`, `CARDS_FIELD_TYPES`) |
| 9 | `compat/WebFallback.kt:79-107` | HA-frontend reasons (`shortcut`, `iframe`, `markdown`, `auto-entities`, `entity-filter`) | `if`s |
| 10 | `compat/IslandBudget.kt:66`, `compat/BubbleFallback.kt:22`, `compat/CompatReport.kt:111,135` | island counting, Bubble modules, report | type checks |
| 11 | `src/main/resources/.../compat/native-options.json` `cards` (one entry per type, lines 1194-1914) | the strict compat rule (`NativeOptions`) | JSON, **read by the site** and `affected.py` |

**More Info and a11y have no per-type tables.** More Info is routed by entity **domain** (`cards/MoreInfoRoute.kt`).
A card reaches it through its own `ctx.openMoreInfo` calls and its `ActionConfig` defaults, which live inside each
card class and move with it. Accessibility is likewise per view (`ui/VitroAccess.kt` roles and `contentDescription`
set where each control is built). Both are covered by the class moves, not by the registry.

### 1.2 Per type

Generated from the tree by literal matching (`/tmp/vplan/matrix.py`, read-only). In the **Config error** column,
`entities` is `78` and `entity` is `82`. A bare literal match also hits key names such as `"entity"`, and those hits
are left out here. The `error` row's grid arms are `ErrorCardView.TYPE ->` at `HaGridLayout.kt:569` and `:647`. A
dash means the type takes the default (masonry 1 or an island's answer, grid `12 x auto` / no minimum, not full
height, not heavy, no config error).

| Type | Tier list | `buildCard` arm (VitroView) | Builds (file:line) | Masonry size (LovelaceModel) | Grid min / defaults (HaGridLayout) | Full height (HaViewLayouts) | Heavy (VitroView) | Config error (HaConfigErrors) | Compat (CardCompat) | native-options.json | Fuzz list |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `tile` | CORE | 2912 | `TileCardView` CoreCards.kt:476 / `HaErrorCardView` HacsFastPathCards.kt:49 (inline) | 1624 | 560 / 639 | 66 | — | inline | — | 1194 | yes |
| `entities` | CORE | 2913 | `EntitiesCardView` CoreCards.kt:3729 | 1618 | — / — | 63 | 552 (rows ≥ 10) | 78 | — | 1224 | yes |
| `glance` | CORE | 2916 | `GlanceCardView` CoreCards.kt:4542 | 1631 | — / — | 63 | — | — | — | 1233 | yes |
| `button` | CORE | 2917 | `ButtonCardView` CoreCards.kt:4906 | 1636 | 573 / 664 | 63 | — | — | — | 1245 | yes |
| `heading` | CORE | 2920 | `HeadingCardView` CoreCards.kt:5402 | 1643 | — / 681 | — | — | — | — | 1255 | yes |
| `clock` | CORE | 2921 | `ClockCardView` ClockCard.kt:43 | 1655 | — / 630 | 63 | — | — | 305 | 1430 | yes |
| `sensor` | CORE | 2922 | `EntityCardView` ExtendedCoreCards.kt:113 | 1642 | 565 / 649 | 65 | — | 114 | — | 1267 | yes |
| `history-graph` | CORE | 2923 | `HistoryGraphCardView` HistoryGraphCards.kt:1581 | 1645 | 565 / — | 63 | 3314 | 84 | — | 1294 | yes |
| `gauge` | CORE | 2924 | `GaugeCardView` GraphAndClimateCards.kt:434 | 1648 | — / — | 63 | — | 82 | — | 1338 | yes |
| `thermostat` | CORE | 2925 | `ThermostatCardView` GraphAndClimateCards.kt:826 | 1649 | 567 / 662 | 65 | — | 115 | — | 1354 | yes |
| `weather-forecast` | CORE | 2926 | `WeatherCardView` GraphAndClimateCards.kt:1230 | 1658 | — / 684 | 66 | 3314 | 82 | — | 1370 | yes |
| `markdown` | CORE | 2927 | `MarkdownCardView` CoreCards.kt:5612 | 1639 | — / — | 64 | — | 96 | 304 | 1458 | yes |
| `picture` | CORE | 2928 | `PictureCardView` CoreCards.kt:5811 | 1650 | — / 680 | 64 | — | 98 | — | 1512 | yes |
| `picture-entity` | CORE | 2928 | `PictureCardView` CoreCards.kt:5811 | 1651 | — / 680 | 65 | — | 104 | — | 1520 | yes |
| `picture-glance` | CORE | 2928 | `PictureCardView` CoreCards.kt:5811 | 1651 | — / 680 | 65 | — | 110 | — | 1538 | yes |
| `media-control` | CORE | 2929 | `MediaControlCardView` MediaControlCard.kt:64 | 1651 | — / — | 64 | — | 97 | — | 1429 | yes |
| `grid` | CORE | 2900 | (VitroView `GridCardLayout`) | 1520 | — / — | — | — | 118 | — | 1623 | yes |
| `horizontal-stack` | CORE | 2891 | (VitroView `LinearLayout`) | 1512 | — / — | — | — | 118 | — | 1622 | yes |
| `vertical-stack` | CORE | 2884 | (VitroView `LinearLayout`) | 1511 | — / — | — | — | 118 | — | 1621 | yes |
| `conditional` | CORE | 2905 | (its child, `buildCard`) | 1513 | — / — | — | — | 77 | — | 1634 | yes |
| `entity-filter` | CORE | 2915 | `EntitiesCardView` CoreCards.kt:3729 | 1534 | — / — | — | — | 92 | — | 1247 | yes |
| `entity` | CORE | 2930 | `EntityCardView` ExtendedCoreCards.kt:113 | 1641 | 565 / 649 | 63 | — | 82 | — | 1282 | yes |
| `light` | CORE | 2931 | `LightCardView` ExtendedCoreCards.kt:304 | 1650 | — / 659 | 64 | — | 94 | — | 1412 | yes |
| `alarm-panel` | CORE | 2932 | `AlarmPanelCardView` ExtendedCoreCards.kt:816 | 1550 | — / — | 63 | — | 65 | — | 1422 | yes |
| `todo-list` | CORE | 2933 | `TodoListCardView` ExtendedCoreCards.kt:1345 | 1654 | — / — | 66 | — | 116 | — | 1474 | yes |
| `statistics-graph` | CORE | 2934 | `StatisticsGraphCardView` HistoryGraphCards.kt:2115 | 1646 | 566 / — | 65 | 3314 | 84 | — | 1313 | yes |
| `area` | CORE | 2935 | `AreaCardView` ExtendedCoreCards.kt:2052 | 1626 | — / 654 | — | — | 66 | — | 1557 | yes |
| `picture-elements` | CORE | 2936 | `PictureElementsCardView` ExtendedCoreCards.kt:2377 | 1648 | — / — | 64 | — | 99 | — | 1556 | yes |
| `humidifier` | CORE | 2937 | `HumidifierCardView` ExtendedCoreCards.kt:2717 | 1649 | 567 / 662 | 64 | — | 93 | — | 1362 | yes |
| `calendar` | CORE | 2938 | `CalendarCardView` CalendarCard.kt:63 | 1652 | — / 651 | 63 | 3314 | 67 | — | 1476 | yes |
| `logbook` | CORE | 2939 | `LogbookCardView` ExtendedCoreCards.kt:2773 | 1653 | — / 651 | 64 | 3314 | 95 | — | 1486 | yes |
| `entity-button` | CORE | 2919 | `ButtonCardView` / `HaErrorCardView` (inline) | 1636 | 573 / 664 | 63 | — | inline | — | 1246 | — |
| `shopping-list` | CORE | 2940 | `ShoppingListCardView` IframeCard.kt:342 | 1654 | — / — | — | — | — | — | 1475 | — |
| `section` | CORE | 2941 | `HaErrorCardView` (`SmallCardConfigs`) | 1643 | — / 674 | — | — | `SmallCardConfigs` | — | 1620 | — |
| `statistic` | CORE | 2942 | `StatisticCardView` SmallCoreCards.kt:1017 / error | 1641 | — / 666 | 65 | — | `SmallCardConfigs` | — | 1495 | — |
| `date` | CORE | 2943 | `DateCardView` SmallCoreCards.kt:770 / error | 1656 | — / 668 | — | — | `SmallCardConfigs` | — | 1449 | — |
| `plant-status` | CORE | 2944 | `PlantStatusCardView` SmallCoreCards.kt:1210 / error | 1651 | — / — | 65 | — | inline | — | 1577 | — |
| `toggle-group` | CORE | 2946 | `ToggleGroupCardView` SmallCoreCards.kt:386 / error | 1657 | — / 670 | — | — | inline | — | 1578 | — |
| `shortcut` | CORE | 2948 | `ShortcutCardView` SmallCoreCards.kt:468 | 1657 | — / 670 | — | — | — | — | 1579 | — |
| `alert` | CORE | 2949 | `AlertCardView` SmallCoreCards.kt:518 / error | 1657 | — / 670 | — | — | `SmallCardConfigs` | — | 1591 | — |
| `iframe` | CORE | 2950 | `IframeCardView` IframeCard.kt:98 / error | 1531 (live) | — / 672 | 64 | — | `SmallCardConfigs` | 233 | 1606 | — |
| `custom:mushroom-entity-card` | HACS | 2959 | `TileCardView` | 1474 set | 466 set | — | — | empty w/o entity 3263 | — | 1635 | yes |
| `custom:mushroom-person-card` | HACS | 2959 | `TileCardView` | 1474 set | 466 set | — | — | empty w/o entity 3265 | — | 1655 | yes |
| `custom:mushroom-template-card` | HACS | 2959 | `TileCardView` | 1552 (live) | — / 689 | — | — | — | — | 1671 | yes |
| `custom:mushroom-light-card` | HACS | 2954 | `MushroomLightCardView` HacsParityCards.kt:1304 / `TileCardView` | 1474 set | 466 set | — | — | empty w/o entity 3264 | — | 1656 | yes |
| `custom:mushroom-fan-card` | HACS | 2955 | `MushroomFanCardView` HacsParityCards.kt:1417 / `TileCardView` | 1474 set | 466 set | — | — | empty w/o entity 3263 | — | 1661 | yes |
| `custom:mushroom-cover-card` | HACS | 2956 | `MushroomCoverCardView` HacsParityCards.kt:1463 / `TileCardView` | **not in set** | 466 set | — | — | empty w/o entity 3262 | — | 1666 | yes |
| `custom:mushroom-climate-card` | HACS | 2962 | `MushroomClimateCardView` HacsParityCards.kt:1625 | 1474 set | 466 set | — | — | empty w/o entity 3262 | — | 1710 | yes |
| `custom:mushroom-media-player-card` | HACS | 2968 | `MushroomMediaPlayerCardView` HacsParityCards.kt:790 | 1474 set | 466 set | — | — | empty w/o entity 3265 | — | 1731 | yes |
| `custom:mushroom-lock-card` | HACS | 2969 | `MushroomLockCardView` HacsParityCards.kt:883 | 1474 set | 466 set | — | — | empty w/o entity 3264 | — | 1732 | yes |
| `custom:mushroom-alarm-control-panel-card` | HACS | 2970 | `MushroomAlarmControlPanelCardView` HacsParityCards.kt:927 | 1474 set | 466 set | — | — | empty w/o entity 3262 | — | 1733 | yes |
| `custom:mushroom-vacuum-card` | HACS | 2971 | `MushroomVacuumCardView` HacsParityCards.kt:1016 | 1474 set | 466 set | — | — | empty w/o entity 3265 | — | 1752 | yes |
| `custom:mushroom-humidifier-card` | HACS | 2972 | `MushroomHumidifierCardView` HacsParityCards.kt:1076 | 1474 set | 466 set | — | — | empty w/o entity 3263 | — | 1775 | yes |
| `custom:mushroom-number-card` | HACS | 2973 | `MushroomNumberCardView` HacsParityCards.kt:1131 | 1474 set | 466 set | — | — | empty w/o entity 3266 | — | 1776 | yes |
| `custom:mushroom-select-card` | HACS | 2974 | `MushroomSelectCardView` HacsParityCards.kt:1840 | 1474 set | 466 set | — | — | empty w/o entity 3264 | — | 1796 | yes |
| `custom:mushroom-title-card` | HACS | 2960 | `MushroomTitleCardView` HacsParityCards.kt:3150 | — | — / — | — | — | — | — | 1700 | yes |
| `custom:mushroom-chips-card` | HACS | 2961 | `MushroomChipsCardView` CoreCards.kt:6186 | — | — / — | — | — | — | card-mod gap `VitroSupport:238` | 1709 | yes |
| `custom:mushroom-empty-card` | HACS | 2982 | `EmptyCardView` ui/EmptyCardView.kt:15 | — | — / 678 | — | — | — | — | 1818 | — |
| `custom:bubble-card` | HACS | 2963 | `BubbleCardView` BubbleCard.kt:64 | — | — / — | — | — | 124 | 94 (`BUBBLE`) | 1819 | yes |
| `custom:mini-graph-card` | HACS | 2964 | `SensorGraphCardView` GraphAndClimateCards.kt:96 | — | — / — | — | — | — | — | 1848 | yes |
| `custom:clock-weather-card` | HACS | 2965 | `WeatherCardView` GraphAndClimateCards.kt:1230 | — | — / — | — | — | — | — | 1851 | yes |
| `custom:modern-circular-gauge` | HACS | 2966 | `ModernCircularGaugeCardView` GraphAndClimateCards.kt:1949 | — | — / — | — | — | — | — | 1852 | yes |
| `custom:bar-card` | HACS | 2967 | `BarCardView` GraphAndClimateCards.kt:2255 | — | — / — | — | — | — | — | 1853 | yes |
| `custom:mini-media-player` | HACS | 2975 | `MiniMediaPlayerCardView` HacsParityCards.kt:1944 | — | — / — | — | — | — | — | 1854 | yes |
| `custom:auto-entities` | HACS | 2976 | `AutoEntitiesCardView` HacsParityCards.kt:2470 | — | — / — | — | — | 122 | — | 1856 | yes |
| `custom:stack-in-card` | HACS | 2977 | `StackInCardView` HacsParityCards.kt:2571 | 1515 (live) | — / — | — | — | 120 | 176 | 1878 | yes |
| `custom:vertical-stack-in-card` | HACS | 2978 | `VerticalStackInCardView` HacsParityCards.kt:2647 | 1519 (live) | — / — | — | — | — | — | 1855 | yes |
| `custom:layout-card` | HACS | 2979 | `LayoutCardView` HacsParityCards.kt:2660 | — | — / — | — | — | — | — | 1879 | yes |
| `custom:button-card` | HACS | 2980 | `CustomButtonCardView` ButtonCardView.kt:57 | 1638 | — / 676 | — | — | — | 234 (`ButtonCardCompat`) | — | — |
| `custom:swipe-card` | HACS | 2983 | `SwipeCardView` HacsFastPathCards.kt:58 | — | — / — | — | — | — | 235 | 1903 | — |
| `custom:weather-card` | HACS | 2984 | `LegacyWeatherCardView` HacsFastPathCards.kt:280 | — | — / — | — | — | — | 250 | 1914 | — |
| `custom:mushroom-update-card` | sizing only | — | island | 1474 set | 466 set | — | — | — | — | — | — |
| `map` | sizing only | — | HA's frontend | — | — / — | 64 | 3314 | — | — | — | — |
| `error` | sizing only | — | `ErrorCardView` | 1643 | 569 / 647 | — | — | — | — | — | — |

"Live" marks a masonry answer computed in `size()`, which never takes an island's recorded size (finding 9).

### 1.3 Readers outside the engine's Kotlin

| Reader | What it reads | Breaks on |
|---|---|---|
| `site/src/lib/vitroSupportSource.ts:11` (the `web` job's `vitroCompat.test.ts:28-93`) | `compat/VitroSupport.kt`, `model/LovelaceModel.kt`, `cards/HacsParityCards.kt` **by path**; literal `setOf` sets; `cardModSheets`' `when` form | step 1 (`HacsParityCards.kt` deleted); step 2 if a set or `cardModSheets` stops being literal. Nothing in the test reads `HacsParityCards.kt`'s content any more (it was for `AutoEntitiesFilter.RULE_KEYS`): the include is vestigial |
| `tools/ci/changes.py:91`, `tools/ci/test/test_changes.py:30`, `docs/ci.md:53` | `cards/HacsParityCards.kt` path for the `web` rule | step 1 |
| `tools/legacy/api23-baseline.txt:21-22,34-37` | `cards/SmallCoreCards.kt` keys | step 1 (plant card) |
| `tools/vitro-parity/affected.py:321-358` `dispatch()`, `:366-399` `view_layout_types`, `:402-415` `drawing_lines` | `VitroView.kt`'s `when (card.type)` text, `layoutCard != null -> LayoutCardView(` | step 2 |
| `tools/vitro-parity/affected.py:58-70` `NEVER_DRAWN`, `MORE_INFO_FILES` | `cards/MoreInfo*.kt` glob | only a new file named `MoreInfo*` (none planned) |
| `core/src/test/java/dev/glassworks/VitroSentinelTest.kt:62` | a synthetic stack frame naming `GraphAndClimateCards.kt` | nothing (cosmetic; update the string) |
| `engines/engine-vitro/docs/source-audit/mushroom.md:5-6`, `tile.md:4` | prose paths | docs only |
| `docs/research/vitro-device-*.md`, `vitro-upstream-bugs.md` | prose paths in dated evidence | leave as is: they record what was true then |
| `src/main/baseline-prof.txt` | `dev/glassworks/engine/vitro/cards/**` | nothing while the package stays |

### 1.4 Tests and harness lists that enumerate types

- `HostileConfigFuzzTest.kt:45-60` (its own list of 57 types, not the supported set: `shopping-list`, `section`,
  `statistic`, `date`, `plant-status`, `toggle-group`, `shortcut`, `alert`, `iframe`, `entity-button`,
  `custom:button-card`, `mushroom-empty`, `swipe-card` and `weather-card` are missing). Step 2 should derive it from
  the registry, which widens the fuzz to 71 built types.
- `CompatCheckerTest.kt:53,943,1029-1030`, `LovelaceModelTest.kt:260,287-289,693-701,912-914`,
  `NativeOptionsTest.kt:76`, `WebFallbackTest.kt:1099-1110`, `HacsParityWaveTest.kt:961`,
  `VisualParityWave2Test.kt:213` (`NATIVE_HACS_TYPES.size == 30`), `ButtonCardModelTest.kt:231`,
  `CardModAndOverlayTest.kt:524,549` (`HA_CARD_FULL_HEIGHT`).
- `HaLayoutAnswersTest.kt:55` checks `HaGridSize` against HA's recorded answers (`src/test/parity/layout.json`).
- `HaConfigErrorsTest.kt`, `src/test/resources/.../compat/native-options-cases.json` (shared with the site).
- The host harness (`parity/VitroParityHarnessTest.kt`, corpus `src/test/parity/corpus`, `baseline.json`,
  `open.json`), `ParityRoutesDumpTest.kt`, `VitroA11yCorpusTest.kt` (keys views by `javaClass.simpleName`, gated by
  `a11y-open.json`), and the device run (`androidTest/.../device/VitroDump.kt:254,333` records each view's
  `simpleName`).
- Corpus generators with their own per-type tables, which the refactor doesn't touch: `tools/vitro-parity/sweep.py:83+`,
  `matrix.py:318+`, `combos.py:49+`, `cards.json`.

## 2. The registry

### 2.1 Shape

One immutable class per type, declared next to its view, with lambdas **with receivers**. Each existing `when` arm
then moves into a spec with its body text unchanged: `has("footer")`, `raw`, `titled()`, `truthy("entity")` and
`inDomain(…)` resolve on the receiver exactly as they resolved on the enclosing function's locals. That keeps step 2
mechanical and reviewable as a move too.

```kotlin
// cards/CardSpec.kt
package dev.glassworks.engine.vitro.cards

/** Builds one card's children (a stack's, a container's) in the card's own scope. Was in HacsParityCards.kt. */
typealias CardBuilder = (CardConfig) -> View

/**
 * Everything Vitro knows about one card type, declared next to its view. VitroView builds through [build], the
 * layouts size through [masonry] and [grid], and [CardSpecs] lists every spec. Which types are Tier 1 and Tier 2 stays
 * in VitroSupport's literal sets, which the site publishes; CardSpecsTest holds the two to each other.
 */
class CardSpec(
    val type: String,
    /** Null: Vitro sizes this type but never builds it (an island or HA's frontend draws it). */
    val build: ((CardBuild) -> View)?,
    val masonry: MasonrySize = MasonrySize.Static { 1 },
    val gridDefaults: (GridProbe.() -> HaGridSize)? = null,   // null: HaGridSize(12, null)
    val gridMinimums: (GridProbe.() -> HaGridSize)? = null,   // null: HaGridSize(null, null)
    /** HA_CARD_FULL_HEIGHT: a pinned card of this type fills its slot's height. */
    val fullHeight: Boolean = false,
    /** A card that starts a build chunk of its own (VitroView.isHeavyCard). Null: its children decide. */
    val heavy: ((CardConfig) -> Boolean)? = null,
    /** HA's setConfig throw (HaConfigErrors). Error cards built inside [build] stay there: they don't size as errors. */
    val configError: (ConfigProbe.() -> String?)? = null,
    /** Mushroom's entity cards: no `entity`, an EmptyCardView in the slot (checked after configError, before build). */
    val emptyWithoutEntity: Boolean = false,
    /** CardCompat.checkOptions' per-type arm. */
    val optionCheck: ((JSONObject, MutableSet<String>, MutableSet<String>) -> Unit)? = null,
)

sealed class MasonrySize {
    /** `intSize`: from the config alone. An island's recorded getCardSize wins when it has one (IslandCardSizes). */
    class Static(val size: SizeProbe.() -> Int) : MasonrySize()
    /** `size()`'s own arms: from the state or the cards inside. An island's answer never applies. */
    class Live(val size: LiveSizeProbe.() -> Double) : MasonrySize()
}

/** What one build of one card has to hand: VitroView's state, without VitroView. */
class CardBuild internal constructor(
    val ctx: VitroCardContext,
    val card: CardConfig,
    val fillViewport: Boolean,
    val islandGrid: IslandGrid?,
    /** Builds a child in this card's scope (VitroView's childBuilder). */
    val children: CardBuilder,
    private val host: CardHost,
) {
    val context: Context get() = ctx.context
    fun stateOf(c: CardConfig = card): EntityState? = host.stateForBuild(c)
    fun adopt(key: String): View? = host.adoptIsland(key)
    fun island(): View = host.island(this)
    /** HA's stacks and grid and the conditional card: their code stays in VitroView (it owns their gaps and titles). */
    fun verticalStack(): View = host.verticalStack(this)
    fun horizontalStack(): View = host.horizontalStack(this)
    fun grid(): View = host.grid(this)
    fun conditional(): View = host.conditional(this)
}

internal interface CardHost {
    fun stateForBuild(card: CardConfig): EntityState?
    fun adoptIsland(key: String): View?
    fun island(b: CardBuild): View
    fun verticalStack(b: CardBuild): View
    fun horizontalStack(b: CardBuild): View
    fun grid(b: CardBuild): View
    fun conditional(b: CardBuild): View
}
```

The probes are small classes in the files that own today's helpers, so those helpers stay where they are and stay
private where they are private now:

| Probe | Home | Gives the arm body |
|---|---|---|
| `SizeProbe(card)` | `model/LovelaceModel.kt` next to `HaCardSize` | `card`, `raw`, `has()`, `titled()`, `headerFooter()`, `showHeaderToggle(raw)` |
| `LiveSizeProbe` | same | the above, plus `of(child)`, `innerStateless`, `stateless`, `state(card)`, `sizeOf(inner)` (today's `size(inner, state, shown, stateless)`), `mushroomSize`, `mushroomTemplateSize` |
| `GridProbe(card, state)` | `ui/HaGridLayout.kt` | `card`, `raw`, `state`, `featureRows(raw)`, `buttonHasIconAndText(raw)`, `tileFeatureLayout`, `mushroomGrid` |
| `ConfigProbe(type, raw)` | `model/HaConfigErrors.kt` | `raw`, `truthy`, `str`, `domainOf`, `entityCard`, `inDomain`, `conditionsError`, `entityFilterError`, `logbookError`, `hasImage`, `lengthOf`, `SENSOR_DOMAINS`, `BUBBLE_ENTITY_TYPES` |

A spec, next to its view:

```kotlin
// cards/TileCard.kt (after TileCardView)
internal val TILE_CARD = CardSpec(
    type = "tile",
    // hui-tile-card's setConfig throws without an entity, and HA shows its error card in the tile's place.
    build = { b -> if (b.card.entity != null) TileCardView(b.ctx, b.card) else HaErrorCardView(b.ctx, "Specify an entity") },
    masonry = MasonrySize.Static {
        if (card.entity == null) 1 else 1 + (if (raw.optBoolean("vertical", false)) 1 else 0) + HaGridSize.tileFeatureLayout(raw).second
    },
    gridMinimums = { if (card.entity == null) HaGridSize(6, 1) else { /* minimums' tile arm, unchanged */ } },
    gridDefaults = { if (card.entity == null) HaGridSize(6, 1) else { /* defaults' tile arm, unchanged */ } },
    fullHeight = true,
)
```

Types that share a view get one spec each (`picture`, `picture-entity` and `picture-glance` size differently).
Mushroom's base cards share two named lambdas, `MUSHROOM_BASE_MASONRY` and `MUSHROOM_BASE_GRID`, in
`MushroomShellCard.kt`. Each spec opts in by name, so the cover card visibly doesn't take the masonry one (finding 7).

### 2.2 The registry and the lookups

```kotlin
// cards/CardSpecs.kt
object CardSpecs {
    /** Every spec, one line each, sorted by type. CardSpecsTest checks this list against VitroSupport. */
    private val ALL: List<CardSpec> = listOf(ALARM_PANEL_CARD, ALERT_CARD, AREA_CARD, /* … */ VERTICAL_STACK_CARD, WEATHER_FORECAST_CARD)

    private val byType: Map<String, CardSpec> = HashMap<String, CardSpec>(ALL.size * 2).also { m ->
        for (s in ALL) check(m.put(s.type, s) == null) { "two CardSpecs for ${s.type}" }
    }

    operator fun get(type: String): CardSpec? = byType[type]
    val types: Set<String> get() = byType.keys
    /** The types Vitro builds natively (a non-null build). */
    val built: Set<String> by lazy { ALL.filter { it.build != null }.mapTo(LinkedHashSet()) { it.type } }
}
```

No reflection and no classpath scanning: a plain `listOf` of top-level `val`s, which works on API 23 and under R8
should it ever be turned on. A `HashMap` lookup replaces each `when`. The `when` on strings compiled to a `hashCode`
switch, so lookup cost is about the same.

| Old | New, same order of checks |
|---|---|
| `VitroView.buildCardWithVars` 2866-2986 | `testCards` → island (`card.inIsland(…)`) → `HaConfigErrors.of(card)` → `spec.emptyWithoutEntity && card.entity == null` → `spec?.build?.invoke(CardBuild(…)) ?: island` |
| `HaCardSize.size` 1509-1556 | `HaConfigErrors` → `(spec?.masonry as? Live)?.size` → `IslandCardSizes.size(raw) ?: (spec?.masonry as? Static)?.size ?: 1` |
| `HaGridSize.minimums` / `defaults` | `HaConfigErrors` → `spec?.gridMinimums ?: HaGridSize(null, null)` / `spec?.gridDefaults ?: HaGridSize(12, null)` |
| `HA_CARD_FULL_HEIGHT` | `CardSpecs[type]?.fullHeight == true` (the `val` stays as a derived set for its two test asserts, or the tests move) |
| `isHeavyCard` | `spec?.heavy?.invoke(card) ?: card.childCards.any(::isHeavyCard)` (matches today's: `entities` answers by its rows and never by children) |
| `HaConfigErrors.of(type, raw)` `when` | `CardSpecs[type]?.configError?.invoke(ConfigProbe(type, raw))`; the per-config cache stays |
| `CardCompat.checkOptions` `when` 231-252 | `CardSpecs[card.type]?.optionCheck?.invoke(raw, reasons, notes)` |
| `MUSHROOM_ENTITY_CARDS` | `emptyWithoutEntity = true` on those 13 specs |

**How the three routes read it:**

- **Native**: `CardRouter.tier` keeps reading `VitroSupport.CORE_CARD_TYPES` and `HACS_CARD_TYPES`. Those literal sets
  are the published contract (the site's `vitro-compat.json` and checker, `changes.py`). `CardSpecsTest` makes them
  and the registry agree both ways, which is what #1417 asks for: a type that's supported but has no builder, or a
  builder that isn't listed as supported, fails a test.
- **Island**: unchanged. `CardCompat.inIsland` reads `HACS_CARD_TYPES` and `CARD_SCRIPTS`. The island arm of the
  build is the lookup's fallback (no spec, or a sizing-only spec).
- **HA's frontend**: unchanged. `WebFallback.cardReason` sends a built-in type outside `CORE_CARD_TYPES` there.

**`tier` and card-mod sheets stay out of `CardSpec` in this window**, against the issue's wish list, on purpose:
moving them means making the site's reader (`vitroSupportSource.ts`) parse specs and changing the `web` job in the
same window. That is cross-area churn for no behavior. If the maintainer wants them in the spec, do it as a
follow-up that also teaches the site's reader, with `CardSpecsTest` already guarding the pair.

### 2.3 The test

```kotlin
class CardSpecsTest {
    /** Types the layouts size but Vitro never builds. Adding one here is a decision, so the list is explicit. */
    private val sizingOnly = setOf("custom:mushroom-update-card", "map", ErrorCardView.TYPE)

    @Test fun everySupportedTypeHasABuilder() =
        assertEquals(VitroSupport.CORE_CARD_TYPES + VitroSupport.HACS_CARD_TYPES, CardSpecs.built)
    @Test fun everyOtherSpecIsSizingOnly() = assertEquals(sizingOnly, CardSpecs.types - CardSpecs.built)
    @Test fun containersAreSpecs() {
        assertTrue(CardRouter.CONTAINER_TYPES.all { CardSpecs[it]?.build != null })
        assertTrue(LovelaceParser.CARDS_FIELD_TYPES.all { it in CardRouter.CONTAINER_TYPES })
    }
    @Test fun nativeOptionsNameOnlySpecs() { /* native-options.json `cards` keys ⊆ CardSpecs.built */ }
}
```

`HostileConfigFuzzTest.types` becomes `CardSpecs.built.sorted()`. That adds 14 types to the fuzz, so expect new
findings. Land that change after the window, not inside it: inside the window the suite must stay exactly as it was.

### 2.4 `affected.py` learns the registry (same commit as the switch's removal)

- `dispatch(text)` becomes `dispatch(module)`. It reads every top-level declaration whose initializer is
  `CardSpec(`: the `type = "…"` literal gives its card type, and the `[A-Z]\w*\(` names inside its `build = …` lambda
  give the classes built (as today's arm parsing does). `TileCardView` maps to `tile` and the three Mushroom
  fallbacks, exactly as now.
- A spec declaration is a **root**. A change that reaches it selects its type's cases, and the climb stops there; it
  does not continue to `CardSpecs` and on to VitroView. `CardSpecs`' own declaration is treated as the old switch's
  lines were: a change to the list itself draws everything.
- `VIEW_FILE`'s "outside the switch" set loses the switch range. `buildCardWithVars` is now ordinary VitroView code,
  so a change to it draws everything, as a change outside the switch always did.
- `view_layout_types` keeps working: the `layoutCard != null -> LayoutCardView(` arm is in VitroView's view-layout
  code, not the card switch.
- `test_affected.py` gets cases for these: a spec's lambda changed (selects its type), a view class changed (selects
  every spec that builds it), and `CardSpecs.kt` changed (everything).

## 3. The split

### 3.1 Rules

1. **Same package, flat folder.** Every new file stays in `dev.glassworks.engine.vitro.cards`, in `cards/`. Nothing
   imports anything new. Test, androidTest and deviceParity imports, the baseline profile and `VitroDump`'s class names
   are all untouched. Sub-packages (`cards.mushroom`) would change every fully qualified name and every import, so they
   are not move-only. If wanted, do them later in a commit of their own.
2. **One card class, one file**: `XCardView` goes to `XCard.kt`, the existing convention (`ClockCard.kt`,
   `CalendarCard.kt`). Its private helpers and classes that only it uses go with it.
3. **Shared helpers go to a file named for what they do.** A private helper used by cards in different files becomes
   `internal`, and only if its name is unique among top-level declarations in the module (§3.4).
4. **No class is renamed.** `simpleName` flows into `VitroDump`, the a11y corpus, the host report and log keys.
5. Every new file starts with the source file's license header, `package` line and imports. Imports the file doesn't
   use are pruned, but never one whose last segment is an operator or delegate name (`plus`, `minus`, `times`, `div`,
   `get`, `set`, `contains`, `invoke`, `getValue`, `setValue`, `provideDelegate`, `componentN`, `iterator`), which is
   used without being spelled.

### 3.2 Move map

`P→i` marks a private declaration that becomes `internal`. A bare `P` stays private in its new file. Header ranges
(license, package, imports) are copied, not moved.

**`CoreCards.kt`** (header 1-85; the file is deleted)

| Lines | Declarations | To |
|---|---|---|
| 86-88 | `INTER_SEMIBOLD` (P, unused) | `CardText.kt` |
| 89-129 | `HaMotion` | `HaMotion.kt` |
| 130-137, 236-274 | `applyHaRipple`, `HaRipple` | `HaRipple.kt` |
| 138-195, 296-313 | `CssLinesColumn`, `CssCenterBox` | `CssBoxes.kt` |
| 196-235 | `HaSelectMenuBox` | `HaSelectMenuBox.kt` |
| 275-278 | `holdActionFor` (P→i) | `CardActions.kt` |
| 279-295, 314-323 | `setTextIfChanged`, `textView` (P→i), `cutTextView` (P→i) | `CardText.kt` |
| 324-398 | `isTemplate`, `ENTITY_VARIABLE` (P), `withEntityVariable`, `USER_/AREA_/CONFIG_VARIABLE` (P), `jinjaString` (P), `withTemplateCardVariables`, `templateCardConfigVariable` | `TemplateVariables.kt` |
| 399-470 | `mushIconRadiusPx`, `mushroomDisabledColor`, `mushroomWarningColor`, `mushroomDangerColor`, `mushroomRgb` (P), `MUSHROOM_UNAVAILABLE_BADGE`, `MushroomColors` | `MushroomColors.kt` |
| 471-2945, 6831-6858, 6949-6977 | `TileCardView`, `CircleCropDrawable`, `RoundedCoverDrawable` | `TileCard.kt` |
| 2946-3474 | `SliderAccess`, `HaHorizontalSliderView`, `HaColorTempBarView` | `HaSlider.kt` |
| 3475-3723 | `HaSwitchView` | `HaSwitchView.kt` |
| 3724-4540 | `EntitiesCardView`, `TwoLineLabels` (P), `EntityRowLayout` (P) | `EntitiesCard.kt` |
| 4541-4895 | `GlanceCardView`, `GlanceGrid`, `GlanceLine` | `GlanceCard.kt` |
| 4896-5244 | `ButtonCardView`, `cssWrap` (P) | `ButtonCard.kt` |
| 5245-5256 | `stateColorBrightness` | `HaStateColor.kt` |
| 5257-5603 | `HeadingRow`, `HeadingCardView` | `HeadingCard.kt` |
| 5604-5802 | `MarkdownCardView` | `MarkdownCard.kt` |
| 5803-6177, 6859-6948 | `PictureCardView`, `PictureFooterBoth`, `GlanceBar` (only the picture card uses it) | `PictureCard.kt` |
| 6178-6704, 6718-6739, 6765-6830 | `MushroomChipsCardView`, `weatherChipLabel`, `ChipStyle` | `MushroomChipsCard.kt` |
| 6705-6717 | `brightnessFraction`, `lightSupportsBrightness`, `BRIGHTNESS_MODES` (P) | `LightBrightness.kt` |
| 6740-6764 | `MediaProgressView` (used by mini-media-player alone) | `MiniMediaPlayerCard.kt` |

**`ExtendedCoreCards.kt`** (header 1-79; deleted)

| Lines | Declarations | To |
|---|---|---|
| 80-91 | `extLabel` (P→i) | `CardText.kt` |
| 92-96 | `pillBackground` (P→i) | `CardShapes.kt` |
| 97-104 | `iconColorFor` (P→i) | `HaStateColor.kt` |
| 105-295 | `EntityCardView` (`entity`, `sensor`) | `EntityCard.kt` |
| 296-810 | `LightCardView`, `BrightnessDialView` | `LightCard.kt` |
| 811-1331 | `AlarmPanelCardView` | `AlarmPanelCard.kt` |
| 1332-2041 | `TodoItem`, `TodoListCardView` | `TodoListCard.kt` |
| 2042-2358 | `AreaCardView` | `AreaCard.kt` |
| 2359-2711 | `PictureElement`, `PictureElementsCardView`, `FloorplanLayout` | `PictureElementsCard.kt` |
| 2712-2722 | `HumidifierCardView` | `HumidifierCard.kt` |
| 2723-3254 | `LogbookEntry`, `logbookPath`, `LogbookCardView`, `LogbookNode` | `LogbookCard.kt` |

**`SmallCoreCards.kt`** (header 1-55; deleted)

| Lines | Declarations | To |
|---|---|---|
| 56-61 | `haUi` | `HaUi.kt` |
| 62-81 | `smallText` (P→i), `smallStyle` (P→i) | `CardText.kt` |
| 82-238 | `HaStateColor` | `HaStateColor.kt` |
| 239-380 | `HaTileLikeCardView` | `HaTileLikeCard.kt` |
| 381-462 / 463-510 / 511-763 / 764-1008 / 1009-1202 | toggle-group / shortcut / alert / date / statistic | `ToggleGroupCard.kt` / `ShortcutCard.kt` / `AlertCard.kt` / `DateCard.kt` / `StatisticCard.kt` |
| 1203-1567 | `PlantStatusCardView`, `wraps` (P), `PlantReadingsRow`, `HaDisplayValue` | `PlantStatusCard.kt`, **and `api23-baseline.txt:21-22,34-37` → `PlantStatusCard.kt` in the same commit** |

**`HacsParityCards.kt`** (header 1-55; deleted)

| Lines | Declarations | To |
|---|---|---|
| 56-58 | `CardBuilder` | `CardBuilder.kt` (step 2 folds it into `CardSpec.kt`) |
| 59-62 | `LOCKED_GREEN`, `ALERT_RED`, `PENDING_ORANGE` (P) | `MushroomLockCard.kt` |
| 63-73 | `label` (P→i, **renamed `mushroomLabel`**) | `CardText.kt` |
| 74-76 | `cardHoldAction` (P→i) | `CardActions.kt` |
| 77-98 | `stringList`, `titleCase`, `iconOr` (P→i) | `MushroomParts.kt` |
| 99-146, 197-709, 757-784 | `MushroomAppearance`, `MushroomShellCardView`, `GapRow` | `MushroomShellCard.kt` |
| 147-196 | `MUSHROOM_RGB_DEFAULTS` (P), `mushroomRgbColor`, `mushroomRgbVar` (P) | `MushroomSelectCard.kt` (its only user) |
| 710-756 | `MushroomInputNumberLayout` | `MushroomClimateCard.kt` |
| 785-881 / 882-919 / 920-1011 / 1012-1071 / 1072-1126 / 1127-1245 | media player / lock / alarm / vacuum / humidifier / number | `Mushroom<Name>Card.kt` each |
| 1246-1298 | `MUSH_SEPARATOR` (P→i), `mushroomActive`, `mushroomIconColor`, `mushroomStateLine` | `MushroomState.kt` |
| 1299-1411 | `MushroomLightCardView`, `MushroomSliderRange` | `MushroomLightCard.kt` |
| 1412-1457 / 1458-1619 / 1620-1832 / 1833-1936 | fan / cover / climate / select | `Mushroom<Name>Card.kt` each |
| 1937-2209 | `MiniMediaPlayerCardView`, `mediaProgressFraction` | `MiniMediaPlayerCard.kt` |
| 2210-2563 | `AutoEntitiesFilter`, `AutoEntitiesCardView` | `AutoEntitiesCard.kt`, **plus `vitroSupportSource.ts:10-11`, `changes.py:91`, `test_changes.py:29-30` and `docs/ci.md` (`changes.py --table`) in the same commit** |
| 2564-2653 | `StackInCardView`, `VerticalStackInCardView` | `StackInCard.kt` |
| 2654-3142 | `LayoutCardView` | `LayoutCard.kt` |
| 3143-3286 | `MushroomTitleCardView` | `MushroomTitleCard.kt` |

**`GraphAndClimateCards.kt`** (header 1-71; deleted)

| Lines | Declarations | To |
|---|---|---|
| 72-75 | `holdFor` (P→i) | `CardActions.kt` |
| 76-90 | `spToPx` (P, unused), `label` (P→i, **renamed `graphLabel`**) | `CardText.kt` |
| 91-425 | `SensorGraphCardView` (mini-graph-card), `SparklineCanvasView` (P) | `SensorGraphCard.kt` |
| 426-817 | `GaugeCardView`, `GaugeLevel`, `GaugeCanvasView` (P) | `GaugeCard.kt` |
| 818-1228 | `HEAT_COLOR`, `COOL_COLOR`, `OFF_COLOR` (P), `ThermostatCardView` | `ThermostatCard.kt` |
| 1229-1914 | `WeatherCardView` (`weather-forecast`, clock-weather-card), `WeatherIconView` | `WeatherCard.kt` |
| 1915-1943 | `configColor`, `configNumber`, `formatNumber` (P→i) | `CardNumbers.kt` |
| 1944-2249 | `ModernCircularGaugeCardView`, `GaugeRingView` | `ModernCircularGaugeCard.kt` |
| 2250-2492 | `BarCardView`, `BarFillView` | `BarCard.kt` |

**`HistoryGraphCards.kt`** (header 1-46; deleted)

| Lines | Declarations | To |
|---|---|---|
| 47-480 | `LineState` … `HistoryResult`, `HaHistory`, `HistorySeries`, `HaHistoryLines`, `historyPath` | `HaHistory.kt` |
| 481-503 | `cssText`, `lineBox` (used by about 20 files) | `CssText.kt` |
| 504-685 | `cardHeader`, `CardHeaderRow` | `CardHeader.kt` |
| 686-973 | `LegendItem`, `ChartLegendView` | `ChartLegend.kt` |
| 974-1575 | `ChartText` (P), `ChartLine`, `theme` (P), `timeLabels`, `timeLabelTexts`, `TimeLabel`, `timeLabelLayout`, `inWindow`, `extentIn` (P), `LineChartSpec`, `HaLineChart`, `HaTimelineChart` | `HistoryCharts.kt` (all privates stay private: only these use them) |
| 1576-2053 | `HistoryGraphCardView`, `STATS_WAIT_MS` (P), `historyEntry`, `defaultHistoryChartHeight`, `stateHistoryLineSpec`, `historyWindowStart`, `LineChartHost` | `HistoryGraphCard.kt` |
| 2054-2108 | `scrollingLegend`, `SlotChart`, `hasFixedHeight`, `measureInSlot` | `ChartSlot.kt` |
| 2109-2408 | `StatisticsGraphCardView` | `StatisticsGraphCard.kt` |

**`HacsFastPathCards.kt`** (header 1-44; deleted): 45-50 `HaErrorCardView` → `HaErrorCard.kt`, 51-272 →
`SwipeCard.kt`, 273-506 → `LegacyWeatherCard.kt`.

**Renames and the smaller splits:**

- `ButtonCardView.kt`, which holds `CustomButtonCardView`, is renamed with `git mv` to `CustomButtonCard.kt`.
  Otherwise `ButtonCard.kt` (the built-in button) would sit next to a `ButtonCardView.kt` holding another card.
  `ButtonCardCss.kt`, `ButtonCardGrid.kt` and `ButtonCardModel.kt` keep their names.
- `IframeCard.kt:342-…`: `ShoppingListCardView` moves to `ShoppingListCard.kt`. `SmallCardConfigs` stays in
  `IframeCard.kt` for now, and step 2 moves each of its checks into the build lambda of the spec that calls it.

This yields 76 new files in `cards/`, and the 7 phase-named files go away.

### 3.3 What is not split in this window

- `WebIslandCardView.kt` (4,854), `VitroView.kt` (3,446) and `MoreInfoSheet.kt` (3,098) aren't per-card files. They
  are one class each, and splitting a class isn't a move. Step 2 takes the card switch and the stack, grid and
  conditional builders out of VitroView's way (the builders stay in VitroView behind `CardHost`). The rest is its own
  issue.
- `TileCardView` stays at about 2,470 lines. Splitting it means extracting members, which isn't move-only.

### 3.4 Visibility changes (19 symbols, all compiler-checked)

`holdActionFor`, `textView`, `cutTextView`, `extLabel`, `pillBackground`, `iconColorFor`, `smallText`,
`smallStyle`, `cardHoldAction`, `stringList`, `titleCase`, `iconOr`, `MUSH_SEPARATOR`, `holdFor`, `configColor`,
`configNumber`, `formatNumber`, and the two `label`s, renamed `graphLabel` and `mushroomLabel`.

Every one of them has a name unique among top-level declarations in the module (checked with
`grep -rn '^\(private \|internal \)\?\(fun\|val\|object\|class\) \(<…> \)\?name\b'` on 2026-12-02). None of them is
a stdlib name, and the module has no star imports (`grep '^import .*\.\*$'`: none), so a newly visible
same-package function can't take over a call that resolved elsewhere before. Explicit imports win over same-package
names in Kotlin, and members and locals win over both. The `textView` in `MarkdownRenderer.kt:1236` and the
`formatNumber`s in `GraphAndClimateCards.kt:1856` and `HacsParityCards.kt:1824` are a member and a local, so they keep
winning inside their scopes.

`INTER_SEMIBOLD` and `spToPx` are dead code. Move them as they are and delete them in a later PR, not in the window.

## 4. Execution plan

Base: the `exp/vitro` commit after batch 8 merges (**B0**). Every step below is one commit that compiles and passes
its checks on its own. Run Gradle in WSL on this machine (`--no-daemon --max-workers=2`) and leave the full suites
to CI.

### Step 0: before the window (no lane is blocked, nothing conflicts)

New files only, all under `tools/vitro-refactor/`, each with a header saying what it touches (read-only on the repo
unless told to write; no device).

| Tool | What it does | Effort |
|---|---|---|
| `move-map.json` | §3.2 as data: `{source file: [{decl: name, to: file, visibility?: "internal", rename?: name}]}` | 1.5 h |
| `split.py` | imports `affected.py`'s `decls_kinds` (one parser for both). For each source file it moves each named declaration's exact lines (KDoc and blank lines included) to its target in source order, writes the header, prunes imports (§3.1 rule 5), applies `internal` and the renames (only to call sites inside the moved text, as `\bname\(`), and refuses if a declaration in the file isn't in the map or the map names one that doesn't exist. `--check` prints the plan without writing | 3 h |
| `classdiff.py` | compiles nothing itself: given two `build/tmp/kotlin-classes/debug` trees, runs `javap -c -p -constants` on every class and normalizes: drops `SourceFile`, `LineNumberTable` and `@kotlin.Metadata`, maps every file facade (`*Kt`) owner to `$FACADE`, maps `access$name` to `name` and drops synthetic accessor methods, applies the rename map. Then it compares classes one to one, and facade members as one pooled set. Prints every difference | 3 h |
| `compare_device_runs.py` | two device report folders: `report.json` with `results`, `cards[*].verdict`, `device` gates and `image` compared exactly, and a SHA-256 of every `vitro.png` and Vitro dump. Lists each card that differs | 1.5 h |
| baselines at B0 | the host harness report (`:engine-vitro:testDebugUnitTest --tests '*VitroParityHarnessTest*' -PvitroParityOut=…`, generated cases included), `ParityRoutesDumpTest` (`-PvitroParityRoutes=b0-routes.json`), and **two** full device runs at B0 (the `exp/vitro` push run, plus one re-run), to measure the device noise floor | 1 h of hands-on time; the device runs take CI's wall time |

If the two B0 device runs aren't identical on Vitro's side (`vitro.png` and dump hashes), record which cards flap.
"Byte for byte" then means identical outside that list, and the plan says so in the PR.

### Step 1: the split (window, day 1)

| # | Commit | Size | Checks | Effort |
|---|---|---|---|---|
| 1a | `HacsFastPathCards.kt` → 3 files | small, the dry run of the tooling | compile; `classdiff` B0 vs HEAD empty | 0.5 h |
| 1b | `SmallCoreCards.kt` → 9 files + `api23-baseline.txt` | 1.5 k lines | compile; `classdiff`; `python3 tools/legacy/api23-report.py --check tools/legacy/api23-baseline.txt` (or leave it to CI's `api23`) | 0.5 h |
| 1c | `ExtendedCoreCards.kt` → 11 files | 3.2 k | compile; `classdiff` | 0.5 h |
| 1d | `GraphAndClimateCards.kt` → 9 files (`graphLabel`) | 2.5 k | compile; `classdiff` (with the rename map) | 0.5 h |
| 1e | `HistoryGraphCards.kt` → 8 files | 2.4 k | compile; `classdiff` | 0.5 h |
| 1f | `HacsParityCards.kt` → 21 files (`mushroomLabel`) + site, `changes.py`, `test_changes.py`, `docs/ci.md` | 3.3 k | compile; `classdiff`; `python3 -m unittest tools/ci/test/test_changes.py`; `npm test -w site` (vitroCompat) | 1 h |
| 1g | `CoreCards.kt` → 21 files | 7 k | compile; `classdiff` | 1 h |
| 1h | `git mv ButtonCardView.kt CustomButtonCard.kt`; `ShoppingListCard.kt`; `source-audit/*.md` paths; `VitroSentinelTest` string | small | compile; `classdiff`; `python3 tools/check-doc-links.py` | 0.5 h |

**Order:** smallest first, so the tools are proven on 500 lines before they touch 7,000. Every commit is generated by
`split.py`, plus the small hand edits listed in its row, and **nothing else** goes into it. Review then means
checking the map and the hand edits, not 25,000 moved lines.

**After 1h**, check the whole split:

1. `classdiff` B0 vs 1h is empty. This is the main proof that nothing but the layout changed.
2. CI on the PR: the full unit suite (both `app-tests` shards), `vitro-parity-generated` (three shards), `api23`,
   `web`, `scripts`. Add the **`device-full`** label so `vitro-parity` draws all 12 shards.
3. The host report and `ParityRoutesDumpTest` output equal B0's byte for byte (`cmp`).
4. `compare_device_runs.py` on B0 and 1h: no card differs outside the noise list.

Effort: about 5 h of hands-on work, plus about 2 h of CI wall time.

### Step 2: the registry (window, day 2)

| # | Commit | Checks | Effort |
|---|---|---|---|
| 2a | `CardSpec.kt`, `CardSpecs.kt` (empty list), the four probes, and a **characterization golden**: `CardAnswersGoldenTest` walks every card config in `src/test/parity/corpus` (children included) × {no state, each fixture state of its entities} and records `HaConfigErrors.of`, `HaCardSize.of`, `HaGridSize.minimums/defaults/of`, full height, heavy, `emptyWithoutEntity`, and each card's `checkOptions` reasons into `card-answers.golden.json`, generated from the **old** code | unit tests; the golden is written once and committed | 2 h |
| 2b | specs next to every view (71 built + 3 sizing-only), the arm bodies pasted unchanged into the receiver lambdas (scripted: `tools/vitro-refactor/specs.py` copies each arm's text from the five `when`s by type literal into a generated `val … = CardSpec(…)` after the class). Nothing calls them yet | compile; `CardSpecsTest`; the golden recomputed **through the specs** equals the old code's | 4 h |
| 2c | the callers switch to lookups (§2.2 table) and the old `when`s, `HA_CARD_FULL_HEIGHT`, `HEAVY_CARD_TYPES`, `MUSHROOM_ENTITY_CARDS` and both Mushroom sets' size uses are deleted. **`affected.py` and `test_affected.py` change in this same commit** (§2.4) | full unit suite; the golden test; `python3 -m unittest discover -s tools/vitro-parity/test`; `affected.py --base B0 --head HEAD` prints a full run (expected); a synthetic one-line change to `TILE_CARD` selects only tile-type cases | 4 h |
| 2d | `CardSpecsTest` final, `CardAnswersGoldenTest` and its golden deleted (HA's answers stay guarded by `HaLayoutAnswersTest`, the corpus and parity; a golden of today's answers would make every later size fix a two-file edit), the README's contributor note on adding a card points at `CardSpec` | unit tests | 1 h |

**After 2d**, the same four checks as after step 1, except `classdiff`. The registry really changes bytecode, so the
proof is the golden (2b/2c), the unchanged host report and routes dump, and the device comparison against **B0**,
not against 1h. A full device run on B0 and one on 2d, compared with `compare_device_runs.py`, close the window.

Effort: about 11 h of hands-on work, plus about 2 h of CI wall time.

### What can be scripted, and what can't

| Scripted | By hand |
|---|---|
| every move (`split.py` + `move-map.json`) | the move map itself (§3.2 is its draft) |
| visibility and the two renames | the 4 container builders behind `CardHost` (VitroView privates) |
| import pruning | the probes (each one wraps an existing function's locals) |
| copying arm bodies into specs (`specs.py`) | `affected.py`'s `dispatch` and its tests |
| bytecode equivalence (`classdiff.py`) | reviewing the hand edits listed per commit |
| device run comparison | |

### Effort and the window

| Phase | Hands-on | Wall time |
|---|---|---|
| Step 0 (any day before; new files only) | about 9 h | plus two B0 device runs |
| Step 1 | about 5 h | about 0.5 day with CI |
| Step 2 | about 11 h | about 1 day with CI |
| **The window** | **about 16 h** | **about 2 working days, lanes frozen** |

### Conflicts with in-flight branches

On 2026-12-02, eight branches ahead of `exp/vitro` edit `CoreCards.kt`, `HacsParityCards.kt` and `VitroView.kt`
(`git diff --name-only origin/exp/vitro...<branch>`): `vitro-batch-8-next`, `b8-camera`, `b7-minors`,
`census-fixes-2` (67+/16-), and `pin-apex`, `pin-button-apex`, `census-cases-2`, `census-fixes` (30+/10-). All of them
are part of batch 8. Once it merges, nothing open touches these files, which is the precondition for B0.

A lane that misses the window can't rebase across a split: git's rename detection follows whole files, not
declarations, so every hunk in `CoreCards.kt` conflicts. **Re-split instead of rebasing**: check out the lane, run
`split.py` with the same `move-map.json` on its own version of the files (the map works by declaration name, so the
lane's edits travel with their declarations), commit, then merge `exp/vitro`. Only the hunks both sides really
edited conflict. A lane that adds a new top-level declaration to a split file makes `split.py` refuse. Add it to the
map, then re-run.

Step 2 conflicts with any lane that touches a `when` it deletes. Land step 2 before lanes start, as #1417 says.

## 5. Risks

| Risk | Where | How it's handled |
|---|---|---|
| **Private to internal** | 19 symbols (§3.4) | Widen only when the name is unique in the module, with no star imports and no stdlib clash (checked). The compiler catches the rest: conflicting overloads, an `internal` function exposing a private type. `classdiff` shows any call that now resolves somewhere else, because the owner or name of a call changes |
| **Identical signatures, different bodies** | the two `label`s | renamed `graphLabel` and `mushroomLabel`, never merged. Merging them is a behavior change for a later PR with parity evidence |
| **Shared top-level functions** | `cssText`/`lineBox` (about 20 files), `applyHaRipple` (about 12), `HaStateColor`, `HaMotion`, `textView` | Each goes to one file named for what it does (`CssText.kt`, `HaRipple.kt`, `HaStateColor.kt`, `HaMotion.kt`, `CardText.kt`). The near-duplicate hold helpers (`holdActionFor`, `holdFor`, `cardHoldAction`) and label factories end up side by side in `CardActions.kt` and `CardText.kt`, ready for a later dedupe |
| **Static initialization order** | `CardSpecs.ALL` references every spec `val`, so the first lookup loads every card file's facade class and runs its top-level initializers | Specs never read `CardSpecs` while initializing (only inside lambdas), and no spec reads another file's top-level `val` that reads `CardSpecs`. The cold-start cost is about 75 small facade classes. Check Clarity's first-frame number at B0 against 2d on the S1 (`tools/perf`), and if it moves, give each spec its own holder object |
| **Robolectric and androidTest imports** | `VitroDump.kt:15-26` imports `cards.ChartView`, `EntityRowView`, `LayoutCardView`, `WebIslandCardView` | Same package, same class names: nothing changes. `RepoFiles` path checks don't touch `engine-vitro/src/main` card files (2026-12-02 grep). Tests can use the new `internal` symbols (same module), which is harmless |
| **ProGuard and R8** | `isMinifyEnabled = false` in both apps (`frames/aqara-s1-plus/android/build.gradle.kts:67`, `frames/generic-android/android/build.gradle.kts:71`); no `consumer-rules.pro` or keep rule names a Vitro class | None today. The registry uses no reflection, so it survives R8 if it's ever turned on |
| **Reflection** | none on card classes. `javaClass.simpleName` goes to `VitroDump` (`:254,333`), `VitroA11yCorpusTest:101`, `OutlineClip` and `VitroFailures` log keys; `built.javaClass == View::class.java` at `VitroView.kt:3022` | No class is renamed, so all are unchanged. `VitroFailures`' log key includes the stack frame's file name, which only changes how lines are deduplicated in the log |
| **Generated code** | none in `engine-vitro` (no kapt, KSP or BuildConfig); `R` for `src/main/res/values` | Unaffected. File facades (`CoreCardsKt` → `TileCardKt`, …) are renamed by the compiler. Nothing names them (`grep CardsKt`: no hits) |
| **The API 23 baseline** | `api23-baseline.txt:34-37` | Moved in commit 1b; CI's `api23` job proves it |
| **Path readers** | §1.3 | Each updated in the commit that moves its path (1b, 1f, 1h, 2c) |
| **Parity proof that can't be byte-exact** | device runs may differ run to run on HA's side | Compare Vitro's side by hash, and measure the noise floor with two B0 runs (step 0) |
| **The fuzz list changes behavior** | `HostileConfigFuzzTest.types` | Left alone in the window. Deriving it from `CardSpecs.built` comes after, as its own PR, because it adds 14 types and can find real bugs |
| **Behavior "fixes" sneaking in** | inline error cards that don't size as errors (finding 6), the two Mushroom sets (finding 7), dead code | Each spec keeps today's behavior, including oddities. Note them in the PR as follow-ups and change nothing in the window |

## Open questions for the maintainer

1. Should `tier` and card-mod sheets move into `CardSpec` now, at the cost of changing the site's reader and the
   `web` job in the same window (§2.2)? The plan says not now.
2. Is a flat `cards/` folder of about 120 files acceptable, or do you want sub-packages (`cards.mushroom`,
   `cards.history`) as a separate, non-move commit after the window?
3. Should the vestigial `cards/HacsParityCards.kt` include in `vitroSupportSource.ts` point at `AutoEntitiesCard.kt`
   (the plan's default) or be dropped?
4. Should the characterization golden (2a) be kept after the window? The plan deletes it, because HA's own answers
   are already guarded elsewhere.

**Decided (2026-12-02):** the plan's defaults on all four. `tier` and the card-mod sheets stay in `VitroSupport`, the
`cards/` folder stays flat, the site's include points at `AutoEntitiesCard.kt`, and the golden is deleted after the
window.

## Step 0, built (2026-12-02)

The tools are in `tools/vitro-refactor/` ([README](../../tools/vitro-refactor/README.md)), with 44 unit tests. Every
result below was run on `origin/edu/vitro-batch-8` at `152e83266`. Its card files are line for line the ones this plan
read at `9e6dc95df`.

### What ran

- **`split.py --check` over the whole map plans all 9 files with no refusal (verified, 2026-12-02).** It plans 198
  declarations, 76 new files plus `CustomButtonCard.kt` (moved byte for byte), 19 widenings and 2 renames. Every
  declaration the parser finds is in the map, and every name in §3.2 exists. No declaration that stays private is used
  from another target file, and every widened or renamed name is unique among the module's top-level declarations. The
  module has no star imports.
- **The 1a dry run (verified, 2026-12-02).** On a scratch copy, `split.py --step 1a`, then
  `:engine-vitro:compileDebugKotlin`, then `classdiff.py … --through 1a` printed `No differences.` (1,034 classes on each
  side). 1a moves three classes and no top-level function, so it exercises little of `classdiff`. Hence the next two
  checks.
- **All of step 1 at once (verified, 2026-12-02).** On the same scratch copy, `split.py` over the whole map (1a to 1h)
  compiled on the first try, and `classdiff.py` against the base printed `No differences.` (1,034 classes before, 1,055
  after: the new file facades, pooled). This is the plan's "after 1h" check 1, run ahead of the window.
- **`classdiff` catches a real change (verified, 2026-12-02).** Two mutations were planted in that full split:
  `HEAT_COLOR` one unit off, and `GaugeCardView` calling `mushroomLabel` where it called `graphLabel`. The second is
  exactly the slip §5 fears, since the two have the same signature. Both were reported: the constant in
  `ThermostatCardView.modeColor` and in the facades' static fields, and the call's owner in `GaugeCardView`'s
  constructor.

The scratch copy was a `git archive` of the branch in WSL, and none of the split was committed.

### What the plan got wrong

1. **The class folder (§4, Step 0's `classdiff.py` row).** AGP's built-in Kotlin compiles to
   `engines/engine-vitro/build/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes`. The
   `build/tmp/kotlin-classes/debug` this plan names doesn't exist.
2. **Private to internal is not bytecode-identical (§3.4, §5).** Kotlin adds a null check
   (`Intrinsics.checkNotNullParameter`) for each non-null reference parameter at the top of a non-private function. A
   widened function's `$default` bridge goes from package-private to public, and a widened `const val`'s field from
   private to public (`MUSH_SEPARATOR`, the one widened property). In the full split, 15 of the 18 widened functions
   gained the checks. The other three (`pillBackground`, `configColor`, `formatNumber`) take no non-null reference
   parameter. A Kotlin caller can't pass
   null, so behavior doesn't change, but `classdiff` has to discount exactly that for the map's widened names, and it
   does. Without it, those 15 functions are the only differences in the whole split.
3. **Counts in the baseline table and step 1.** The parser finds 56 top-level declarations in `CoreCards.kt` (the
   table says 57), 40 in `HacsParityCards.kt` (47), 21 in `GraphAndClimateCards.kt` (22) and 40 in
   `HistoryGraphCards.kt` (46). Step 1b writes 10 files (the table says 9), and 1f writes to 22 (21): 20 new, plus
   `CardText.kt` and `CardActions.kt`, which exist by then. The total of 76 new files is right.
4. **Header prose.** Rule 5 copies the licence header, package line and imports. The `//` prose some files carry after
   their imports (for example `HacsParityCards.kt`'s "Tier 2 HACS parity wave") isn't copied, so it goes away with the
   deleted file. `--check` lists it for each file. `HacsFastPathCards.kt`'s MIT header names weather-card and
   swipe-card, and it lands on `HaErrorCard.kt` too, which ports neither. That's harmless over-attribution, and it can
   be trimmed by hand in 1a.
5. **A kept file's imports.** `IframeCard.kt` stays, so `split.py` prunes the 4 imports that only `ShoppingListCardView`
   used. That's an import-only change to a file the window otherwise only shortens.

### Left for later (they edit existing files, so they weren't part of step 0)

- CI doesn't run `tools/vitro-refactor/test` until `pr.yml`'s `scripts` job lists it next to `tools/vitro-parity/test`.
- `tools/AGENTS.md`'s table of tools has no row for `tools/vitro-refactor/`.
- The B0 baselines (step 0's last row) wait for B0 itself: the host report, the routes dump and two device runs at the
  merge of batch 8.

## Step 2, done (2026-12-03)

Steps 2a to 2d landed as four commits on `edu/vitro-1417-registry`, on top of the split (#1446).

### What ran

- **The golden (verified, 2026-12-03).** `CardAnswersGoldenTest` asked 6,309 cards (every card of the corpus, nested
  ones and each again without its `entity`, plus `layout.json`'s, `native-options-cases.json`'s and 23 configs no case
  holds, such as `map`, `error` and swipe-card's Swiper parameters) for their config error, masonry size (no state, the
  case's states, inside a hidden container), grid minimums, defaults and size, full height, heavy, empty without an
  entity, and CardCompat's verdict. Written from the code before the registry (2a), it held through the specs read
  directly (2b), through the lookups after the old tables went (2c), and each spec's `optionCheck` matched
  `checkOptions`' arm card for card. It was deleted in 2d, as decided.
- **`specs.py` wrote the specs (2b).** It copies each arm by its type literals, the first arm winning as in a `when`.
  The only edits to a body are a `return` in a config arm (`return@configError`) and the containers' builds, whose code
  stays in VitroView behind `CardHost`.
- **`affected.py` on the registry (verified, 2026-12-03).** Base B0 against step 2c selects the whole corpus. A
  one-line change to `TileCardSpec`'s build selects only the cases holding a tile.

### What the plan got wrong

1. **A spec is an object, not a top-level `val`.** A top-level `val` lives in its file's facade class, so `CardSpecs`'
   first lookup ran every card file's top-level initializers. `MushroomSelectCard.kt`'s colors call `Color.rgb`, which
   fails in the plain JVM tests that size cards (the first 2b run failed there). Each spec is now
   `internal object <Name>CardSpec : CardSpec(…)`, and the shared Mushroom lambdas sit in `MushroomBaseSizes`. This
   is the plan's own "holder object" fallback (section 5), taken up front.
2. **`optionCheck` has a receiver** (`CardCompat.OptionProbe`), not three plain parameters: swipe-card's arm reads
   CardCompat's private `KNOWN_SWIPER_NAMES`, and the receiver keeps the arm's text.
3. **What stays.** `HaGridSize.MUSHROOM_BASE_CARDS` is still read by VitroView's collapsible-controls check (no size
   reads it). `HA_CARD_FULL_HEIGHT` is a set derived from the specs, for two existing tests. `SmallCardConfigs` stays in
   `IframeCard.kt`: the specs' builds call it, and a test names it, so moving it would change the suite in the window.
