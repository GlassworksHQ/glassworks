# Vitro refactor tools

The tools for #1417's move-only window: splitting Vitro's phase-named card files into one file per card, and proving
each step changes nothing. The plan, with the move map's reasoning and the order of commits, is
[vitro-card-registry-plan.md](../../docs/research/vitro-card-registry-plan.md). Each tool's header says exactly what it
reads and writes. None of them talks to a device or the network.

| File | What it does |
|---|---|
| `move-map.json` | The plan's move map (section 3.2) as data: every top-level declaration of the nine files the window splits, the file it goes to, and the plan's 19 widenings and 2 renames. `_steps` lists the sources of each step-1 commit |
| `split.py` | Moves each declaration's exact lines to its file, with the parser `tools/vitro-parity/affected.py` uses. It refuses a declaration the map doesn't list, an entry the file doesn't have, and anything that wouldn't compile or could change a call. `--check` prints the plan and writes nothing |
| `classdiff.py` | Compares two compiled trees with `javap` after normalizing what a move changes (source file names, file facades, synthetic accessors, constant pool indexes, offsets, and the map's renames and widenings). Silence means the same bytecode |
| `specs.py` | Step 2b: writes one `CardSpec` per card type next to the view it builds, copying each arm of the per-type `when`s (VitroView's build switch, HaCardSize, HaGridSize, HaConfigErrors, CardCompat's option checks) and the per-type sets as text, and fills CardSpecs' list. `--check` prints each type's file and fields. It reads the tables those arms lived in, so it runs once, on the commit before step 2c removes them |
| `compare_device_runs.py` | Compares two device parity runs card by card: the report's results, verdicts and gates, and hashes of Vitro's screenshot and dump for each batch, with an optional noise list of cards that differ between two runs of the same commit |

## One step of the window

```sh
# Before the step: build the base and keep its classes.
./gradlew :engine-vitro:compileDebugKotlin --no-daemon --max-workers=2
CLASSES=engines/engine-vitro/build/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes
cp -r "$CLASSES" /tmp/b0-classes

# The step: its plan, then the split, then the build.
python3 tools/vitro-refactor/split.py --check --step 1a
python3 tools/vitro-refactor/split.py --step 1a
./gradlew :engine-vitro:compileDebugKotlin --no-daemon --max-workers=2

# The proof: the renames and widenings of the steps applied so far, and nothing else.
python3 tools/vitro-refactor/classdiff.py /tmp/b0-classes "$CLASSES" --map tools/vitro-refactor/move-map.json --through 1a
```

A lane that missed the window re-splits rather than rebasing: run `split.py` with the same map on its own version of the
files. A declaration the lane added makes `split.py` refuse until the map lists it.

The device check, after the whole split and after the registry, against two runs of the base:

```sh
python3 tools/vitro-refactor/compare_device_runs.py b0-run-1 b0-run-2 --write-noise noise.txt
python3 tools/vitro-refactor/compare_device_runs.py b0-run-1 after-run --noise noise.txt
```

## Tests

```sh
python3 -m unittest discover -s tools/vitro-refactor/test
```

`test_split.py`'s last two tests read the engine's card files and check that the map still plans every declaration.
They skip themselves once the files are split.
