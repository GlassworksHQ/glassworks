#!/usr/bin/env python3
"""What Home Assistant does when a panel reports one wake word id twice (MIT). Host only: no Home Assistant runs.

For docs/research/two-wake-words.md (#5422). It takes the methods below out of Home Assistant's own source, unchanged, and
runs them on small stand-ins for the entity classes around them. Then it makes every sequence of four picks with [Picks], a
copy of libs/voice SelectPicks.kt, on the other end, also with restarts, a panel that is removed and added again, and a
second Home Assistant in between. Reads files only.

  tools/voice/ha_two_wake_words.py <homeassistant/components directory of a core checkout or an unpacked wheel>

The wheel (`pip download --no-deps homeassistant==<version>`) also has the translations, which a checkout hasn't: with them,
the names our Assist page gives the selects are compared too. Those are the newest version's: an older one may differ.
"""
import ast
import functools
import itertools
import json
import sys
from pathlib import Path
from types import SimpleNamespace as NS

NONE = "no_wake_word"
WORDS = [NS(id=i, wake_word=w) for i, w in (("okay_nabu", "Okay Nabu"), ("hey_jarvis", "Hey Jarvis"), ("alexa", "Alexa"))]


@functools.lru_cache(None)
def compiled(path, names):
    """The functions called [names] in [path], as Home Assistant wrote them; decorators go, `self` is ours."""
    found = {n.name: n for n in ast.walk(ast.parse(path.read_text())) if isinstance(n, (ast.FunctionDef, ast.AsyncFunctionDef)) and n.name in names}
    for n in found.values():
        n.decorator_list, n.returns = [], None
        for a in n.args.args + n.args.kwonlyargs:
            a.annotation = None
    return [compile(ast.Module([n], []), path.name, "exec") for n in found.values()], set(names) - set(found)


def source(root, file, names, extra):
    code, missing = compiled(root / file, tuple(names))
    scope = dict(extra)
    for c in code:
        exec(c, scope)
    return scope, missing


def pipeline_loop(root):
    """The loop of handle_pipeline_start that picks the assistant by the phrase."""
    tree = ast.parse((root / "esphome/assist_satellite.py").read_text())
    start = next(n for n in ast.walk(tree) if isinstance(n, ast.AsyncFunctionDef) and n.name == "handle_pipeline_start")
    loop = next(n for n in ast.walk(start) if isinstance(n, ast.While) and "get_wake_word_entity" in ast.unparse(n.test))
    code = compile(ast.Module([loop], []), "handle_pipeline_start", "exec")

    def pick(options, phrase):
        me = NS(_active_pipeline_index=0, get_wake_word_entity=lambda i: i + 1 if i < len(options) else None,
                hass=NS(states=NS(get=lambda e: NS(state=options[e - 1]))))
        exec(code, {"self": me, "maybe_pipeline_index": 0, "wake_word_phrase": phrase})
        return me._active_pipeline_index + 1
    return pick


class HomeAssistant:
    """Its two selects and what they share, driven by its own code."""

    def __init__(self, root, options):
        self.sent = []
        entry, _ = source(root, "esphome/entry_data.py", ["async_assist_satellite_set_wake_word"], {})
        select, _ = source(root, "esphome/select.py", ["async_satellite_config_updated"], {"NO_WAKE_WORD": NONE})
        self.shared = NS(assist_satellite_wake_words={}, assist_satellite_set_wake_words_callbacks=[self.sent.append])
        self.set_word = lambda i, w: entry["async_assist_satellite_set_wake_word"](self.shared, i, w)
        self.updated = select["async_satellite_config_updated"]
        self.selects = [NS(_wake_word_index=i, _attr_current_option=o, _entry_data=self.shared, _wake_words={},
                           async_write_ha_state=lambda: None) for i, o in enumerate(options)]

    def read(self, active, most=2):
        for s in self.selects:
            self.updated(s, NS(available_wake_words=WORDS, active_wake_words=active, max_active_wake_words=most))
        return [s._attr_current_option for s in self.selects]

    def pick(self, index, word):
        """A person picks [word] in select [index]: async_select_option's three lines."""
        s = self.selects[index]
        s._attr_current_option = word
        self.set_word(index, s._wake_words.get(word))
        return self.sent[-1]


class Picks:
    """What the panel makes of Home Assistant's lists: libs/voice SelectPicks.kt, line for line."""

    def __init__(self, places, most):
        """The panel starts with what it stored."""
        self.most, self.places = most, list(places)
        first, second = places
        if first and first == second:
            ways = [((0, first),), ((1, first),), ((0, first), (1, first))]
        elif first and second:
            ways = [((0, first), (1, second)), ((1, first), (0, second))]
        else:
            ways = [tuple((s, w) for s, w in enumerate(places) if w)]
        self.possible = self.with_other_order(ways)

    @staticmethod
    def with_other_order(ways):
        return list(dict.fromkeys(ways + [w[::-1] for w in ways if len(w) == 2]))

    def after(self, way, ids):
        had = [w for _, w in way]
        if len(ids) == len(had):
            changed = [i for i in range(len(ids)) if ids[i] != had[i]]
            return [tuple((s, ids[i]) for i, (s, _) in enumerate(way))] if len(changed) == 1 or (not changed and len(ids) != 1) else []
        if len(ids) == len(had) + 1:
            return [way + ((s, ids[-1]),) for s in ([1 - way[0][0]] if way else [0, 1])] if ids[:-1] == had else []
        rests = [way[:i] + way[i + 1:] for i in range(len(way))] if len(ids) == len(had) - 1 else []
        return [r for r in rests if [w for _, w in r] == ids]

    def fresh(self, ids):
        if len(ids) < 2:
            return [((0, ids[0]),), ((1, ids[0]),)] if ids else [()]
        ways = [((0, ids[0]), (1, ids[1])), ((1, ids[0]), (0, ids[1]))]
        return sorted(ways, key=lambda way: -sum(self.places[s] == w for s, w in way))

    def accept(self, ids):
        ways = list(dict.fromkeys(w for way in self.possible for w in self.after(way, ids))) or self.fresh(ids)
        ways = self.with_other_order(ways)
        if self.most < 2 and len(set(ids)) > 1:
            now = self.places[0]
            keep = now if now in ids and not self.places[1] else next(i for i in ids if i != now)
            ways = list(dict.fromkeys(tuple(p for p in way if p[1] == keep) for way in ways))
        self.possible = ways
        words = list(dict.fromkeys(w for way in ways for _, w in way))
        if len(words) == 2:
            self.places = [dict(ways[0]).get(s, "") for s in (0, 1)]
        elif not words:
            self.places = ["", ""]
        else:
            selects = {tuple(s for s, _ in way) for way in ways}
            self.places = [words[0], ""] if selects == {(0,)} else ["", words[0]] if selects == {(1,)} and self.most > 1 else words * 2

    def active(self):
        """VoiceEngine.activeIds."""
        first, second = self.places
        return [i for i in (first or second, second) if i]


PANEL, RESTART, ADDED, OTHER = "panel restarts", "Home Assistant restarts", "panel added again", "the other Home Assistant"


def every_pick(root, most, between=(), length=4):
    """
    Every sequence of [length] picks and what happens [between] them, from a panel with one word and from one with none:
    how many picks, how many the selects didn't keep, how many of those only because the first select shows the word picked
    in the second too, and how many the panel labels the other way round.
    """
    ids = {w.wake_word: w.id for w in WORDS} | {NONE: ""}
    steps = [(s, w) for s in (0, 1) for w in ids] + list(between)
    count = lost = both = swapped = 0
    for start, sequence in itertools.product(("okay_nabu", ""), itertools.product(steps, repeat=length)):
        homes = [HomeAssistant(root, [NONE, NONE]), HomeAssistant(root, [NONE, NONE])]
        panel = Picks([start, ""], most)
        shown = list(homes[0].read(panel.active(), most))
        for step in sequence:
            if step == PANEL:
                panel = Picks(panel.places, most)
            elif step == RESTART:
                homes[0] = HomeAssistant(root, shown)  # the selects remember what they showed, the list starts over
            elif step == ADDED:
                homes[0] = HomeAssistant(root, [NONE, NONE])
            elif step == OTHER:
                homes.reverse()
            if step in between:
                shown = list(homes[0].read(panel.active(), most))  # it connects again
                continue
            select, word = step
            if shown[select] == word:
                continue
            want = list(shown)
            want[select] = word
            panel.accept(list(homes[0].pick(select, word)))
            shown = list(homes[0].read(panel.active(), most))
            count += 1
            if most > 1:
                lost += shown != want
                both += shown != want and select == 1 and want == [NONE, word] and shown == [word, word]
                swapped += "" not in panel.places and len(set(panel.places)) == 2 and panel.places != [ids[w] for w in want]
            else:
                lost += (select == 0 and shown[0] != word) or any(ids[w] not in panel.active() for w in shown if w != NONE)
    return count, lost, both, swapped


def names(root):
    """The selects as Home Assistant calls them in our languages against assist.second.* of the Assist page; None without translations."""
    ours = Path(__file__).resolve().parents[2] / "panes/assist/src/main/resources/dev/glassworks/i18n/assist"
    theirs = root / "esphome/translations"
    if not theirs.is_dir():
        return None
    english = json.loads((theirs / "en.json").read_text())["entity"]["select"]
    wrong = []
    for file in sorted(ours.glob("*.json")):
        texts = json.loads(file.read_text())
        own = theirs / file.name
        select = json.loads(own.read_text()).get("entity", {}).get("select", {}) if own.is_file() else {}
        word, assistant = ((select.get(k, {}).get("name") or english[k]["name"]).replace("{index}", "2") for k in ("wake_word_n", "pipeline_n"))
        first = (select.get("wake_word", {}).get("name") or english["wake_word"]["name"]).replace("'", "’")
        for key, name in (("none", word), ("none", assistant), ("one", word), ("one", first)):
            if name not in texts[f"assist.second.{key}"].replace(word if name == first else "\0", ""):
                wrong.append(f"{file.stem} {key}: {name}")
    return wrong


def main(root):
    def check(what, got, want):
        print(("ok   " if got == want else "FAIL ") + what + f": {got}")
        return got == want

    ok = True
    pick = pipeline_loop(root)

    # Only select 2 is set. One id: select 1 takes the word over. Twice: both stay as the person left them.
    once = HomeAssistant(root, [NONE, "Okay Nabu"])
    ok &= check("one id, selects", once.read(["okay_nabu"]), ["Okay Nabu", "Okay Nabu"])
    ok &= check("one id, assistant", pick(once.read(["okay_nabu"]), "Okay Nabu"), 1)
    twice = HomeAssistant(root, [NONE, "Okay Nabu"])
    for n in range(3):
        ok &= check(f"twice, read {n + 1}, selects", twice.read(["okay_nabu", "okay_nabu"]), [NONE, "Okay Nabu"])
    ok &= check("twice, assistant", pick(twice.read(["okay_nabu", "okay_nabu"]), "Okay Nabu"), 2)
    # What it sends next is right too: it kept select 2's word, once.
    ok &= check("then select 1 picked, sent", twice.pick(0, "Hey Jarvis"), ["okay_nabu", "hey_jarvis"])
    ok &= check("then select 1 cleared, sent", twice.pick(0, NONE), ["okay_nabu"])
    ok &= check("then select 2 cleared, sent", twice.pick(1, NONE), [])

    # The same word in both selects sends it twice itself.
    both = HomeAssistant(root, ["Okay Nabu", NONE])
    both.read(["okay_nabu"])
    ok &= check("same word in both, sent", both.pick(1, "Okay Nabu"), ["okay_nabu", "okay_nabu"])
    ok &= check("same word in both, assistant", pick(["Okay Nabu", "Okay Nabu"], "Okay Nabu"), 1)

    # A panel that listens for one word (max_active_wake_words 1): select 2 is there, and a second pick goes back at the next read.
    single = HomeAssistant(root, ["Okay Nabu", NONE])
    ok &= check("one-word panel, selects", single.read(["okay_nabu"], most=1), ["Okay Nabu", NONE])
    ok &= check("one-word panel, select 2 picked, sent", single.pick(1, "Hey Jarvis"), ["okay_nabu", "hey_jarvis"])
    ok &= check("one-word panel, select 2 picked, read", single.read(["okay_nabu"], most=1), ["Okay Nabu", NONE])
    ok &= check("0 words, options", [len(s._attr_options) for s in single.selects if single.read(["okay_nabu"], most=0)], [1, 1])

    # A follow-up question: without the phrase it goes to the first assistant.
    ok &= check("no phrase, assistant", pick(["Okay Nabu", "Hey Jarvis"], ""), 1)
    ok &= check("second phrase, assistant", pick(["Okay Nabu", "Hey Jarvis"], "Hey Jarvis"), 2)

    # The wake word check: asked for only if every active word can be checked. 2026.10 has no check.
    asked = []
    support = NS(async_verifies_wake_word=lambda _h, w: asked.append(w) or w in ("Okay Nabu", "Hey Jarvis"))
    scope, missing = source(root, "esphome/assist_satellite.py", ["_wake_word_audio_wanted"], {"voice_support": support})
    if missing:
        print("--   no wake word check in this version")
    else:
        def wanted(active):
            return scope["_wake_word_audio_wanted"](NS(hass=None, _satellite_config=NS(active_wake_words=active, available_wake_words=WORDS)))
        ok &= check("check wanted, id twice", wanted(["okay_nabu"] * 2), True)
        ok &= check("check wanted, with a word it can't check", wanted(["okay_nabu", "alexa"]), False)

    # The panel's own bookkeeping on the other end.
    for most in (2, 1):
        for name, between in (("", ()), (" with restarts", (PANEL, RESTART)), (" with a panel added again", (PANEL, ADDED)),
                              (" with two Home Assistants", (PANEL, OTHER))):
            count, lost, both, swapped = every_pick(root, most, between)
            ok &= check(f"{count} picks{name}, {most} word{'s' * (most > 1)}, picks lost", lost - both, 0)
            if most > 1:
                print(f"--   the second select's word shows in the first too: {both}; labeled the other way round on the panel: {swapped}")

    wrong = names(root)
    if wrong is None:
        print("--   no translations here: the select names aren't compared")
    else:
        ok &= check("select names our Assist page has wrong", wrong, [])
    return ok


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    sys.exit(0 if main(Path(sys.argv[1])) else 1)
