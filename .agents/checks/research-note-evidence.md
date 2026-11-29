---
files:
  - "docs/research/**/*.md"
  - "frames/*/research/**/*.md"
  - "!docs/research/README.md"
  - "!docs/research/TEMPLATE.md"
---

# Research notes claim only what their evidence shows

Research notes (`docs/research/`, `frames/*/research/`) are the project's record of break-in and
bring-up work, and the next person builds on them without redoing the test. `AGENTS.md` ("Document the
break-in work") asks for each claim's confidence: **verified** (ran it, with the date), **read** (from
source or a binary, with the file and offset) or **untested**. A note that says more than was tested
sends someone to flash, ship or debug on a wrong premise.

A change to a note breaks this when it:

- states a new finding about hardware, firmware, a protocol, Android or a vendor binary as fact with
  no evidence level, or marks it **verified** with no date and no command or measurement behind it;
- lets one test stand for another path: a run on one backend, device, Android version, firmware or
  frame is presented as confirming the others, or a result read from source is presented as observed;
- moves a claim to "settled" or the Status line to "working" while the same note still lists it as
  open, or while the evidence is only **read**;
- sets the front matter's `evidence:` higher than the strongest level the note's answer reaches
  (the site labels notes by it), or changes the Status line without updating its date;
- records a result without the exact command and the redacted output, so nobody can repeat it.

It's satisfied when each new claim sits next to its level and evidence, a measurement names exactly
what it ran on, and anything not run is labeled **read** or **untested**, with the next test in
"Open questions". User docs and READMEs are out of scope: they must not carry dated lab detail at all.

## Example

From #1065's review of `frames/aqara-s1-plus/research/bases.md`. Incorrect: a run on the UART backend
is credited to both backends, inside a list headed "Still needs a mounted base":

```markdown
- The unit of `0.13.85` (energy) is settled: Wh (host-integrated — the app on the UART backend,
  `ha_master` through the LocalService — so it follows from the power unit; a real base confirmed it
  2026-11-28).
```

Correct: each backend gets its own evidence level, and only the tested one is verified:

```markdown
- `0.13.85` (energy) is Wh on the UART backend (**verified** 2026-11-28 on a mounted base: the
  counter climbed ~1 unit per Wh at 4.4 W and 15 W). Through the LocalService, `ha_master` integrates
  it host-side in Wh (**read**: `base-protocol.md`, "Host behaviour"; not tested on a base).
```

#988's review asked the same of `frames/lululemon-mirror/research/gatt-handles-android6.md`: the
steps named the probes but not the commands, so the verified comparison couldn't be repeated.
