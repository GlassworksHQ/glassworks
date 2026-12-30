#!/usr/bin/env python3
"""What Home Assistant does when a panel reports one wake word id twice (MIT). Host only: no Home Assistant runs.

For docs/research/two-wake-words.md (#5422). It takes the methods below out of Home Assistant's own source, unchanged, and
runs them on small stand-ins for the entity classes around them. Reads files only.

  tools/voice/ha_two_wake_words.py <homeassistant/components directory of a core checkout>
"""
import ast
import sys
from pathlib import Path
from types import SimpleNamespace as NS

NONE = "no_wake_word"
WORDS = [NS(id=i, wake_word=w) for i, w in (("okay_nabu", "Okay Nabu"), ("hey_jarvis", "Hey Jarvis"), ("alexa", "Alexa"))]


def source(root, file, names, extra):
    """The functions called [names] in [file], as Home Assistant wrote them; decorators go, `self` is ours."""
    tree = ast.parse((root / file).read_text())
    found = {n.name: n for n in ast.walk(tree) if isinstance(n, (ast.FunctionDef, ast.AsyncFunctionDef)) and n.name in names}
    missing = set(names) - set(found)
    scope = dict(extra)
    for n in found.values():
        n.decorator_list, n.returns = [], None
        for a in n.args.args + n.args.kwonlyargs:
            a.annotation = None
        exec(compile(ast.Module([n], []), file, "exec"), scope)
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
    return ok


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    sys.exit(0 if main(Path(sys.argv[1])) else 1)
