# Source audits

Vitro's native cards are ports of the cards they draw, not copies of what those cards look like. Each audit here reads
one card family's upstream source at the version Vitro pins, lists every branch the card takes on its config and its
entity's state, and records where Vitro implements each one. The tables are the migration checklist when upstream
changes, and each arm names the parity case or unit test that checks it.

| Family | Upstream, pinned | Audit |
|---|---|---|
| HA's `tile` card, its parts and its features | home-assistant/frontend `20261028.5` (diffed against `20261125.1`, the 2026.12 beta) | [tile.md](tile.md) |
| Mushroom: the shared base, the template and entity cards, the weather chip | piitaya/lovelace-mushroom `5.3.0` | [mushroom.md](mushroom.md) |
| Layout placement: masonry columns, the sections grid, layout-card's grid, and each card's `getCardSize` and `getGridOptions` | home-assistant/frontend `20261125.1` (HA 2026.12; first audited at `20261028.5`), Mushroom `v5.3.0`, stack-in-card `0.2.0`, layout-card `v2.4.7` | [layout.md](layout.md) |

## How to read a table

- **Arm**: one branch of the source: a config option, a state, or a CSS rule that applies only in some cases. The
  source column names the file and the function or selector.
- **Vitro**: the Kotlin that implements the arm, or **missing**.
- **Before** and **after**: whether Vitro matched the arm before this audit's port and after it. **match** means the
  same pixels, text and behavior; **routed** means Vitro doesn't claim the arm, and `native-options.json` sends the card
  to Home Assistant's frontend (a built-in card) or to its island (a custom card), so the panel shows upstream's own
  drawing.
- **Checked by**: the parity case (`engines/engine-vitro/src/test/parity/corpus/<case>.json`) that compares the arm
  with upstream's render, or the unit test for an arm that acts rather than draws (a tap, an animation, a label).
  Parity cases stop CSS animations at their start, so animated arms are checked by unit tests.

## State changes, not only states

A branch table lists configs and states, but a card also has to get from one state to the next: a badge that goes when
the entity comes back, controls that are disabled while it's unavailable, a "not found" card that gives way when the
entity appears. Those arms only fail on a change, which a static parity case can't show. Each audit has a **State
changes** section: unavailable and back, missing and found, and any state the card draws something extra for. Each
change gets a `*-transition-*` parity case ([the harness's `before` key](../../../../tools/vitro-parity/README.md#state-changes))
and a unit test for what it does (a tap, a write).

## When upstream moves

1. Diff the pinned tag against the new one for the files each audit lists under **Sources**.
2. Every changed line maps to an arm in the table, or is a new arm. Port it in the same branch order, with the same
   defaults and CSS values, and add its row.
3. A new option or value that Vitro doesn't draw yet goes in `native-options.json` as unsupported first, so the card
   falls back until the port lands.
