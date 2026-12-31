"""The template that Home Assistant lists its media players with (panes/assist, speakers.jinja), rendered with its engine, Jinja.

CI runs it in the parity tools' environment, which has jinja2 (tools/vitro-parity/requirements.txt).
"""

import ast
import unittest
from pathlib import Path
from types import SimpleNamespace

from jinja2.sandbox import SandboxedEnvironment

TEMPLATE = Path(__file__).parents[2] / "panes/assist/src/main/resources/dev/glassworks/assist/speakers.jinja"
OWN = "media_player.this_panel"
GROUP = "media_player.everywhere"
OWN_MAC = "02:00:00:00:00:01"
MEDIA = 1 << 9


class States(dict):
    """Home Assistant's `states`: by entity ID, or a whole domain as an attribute."""

    @property
    def media_player(self):
        return iter(self.values())


def listed(players, esphome, **others):
    """What the panel gets for [players], a dict of entity ID to attributes, in that order."""
    states = States({e: SimpleNamespace(entity_id=e, name=e.partition(".")[2], attributes=a) for e, a in players.items()})
    env = SandboxedEnvironment()
    text = env.from_string(TEMPLATE.read_text(encoding="utf-8")).render(
        states=states,
        integration_entities=lambda domain: {"esphome": esphome, **others}.get(domain, []),
        state_attr=lambda e, name: states[e].attributes.get(name) if e in states else None,
        device_attr=lambda e, name: {("connections", OWN): {("mac", OWN_MAC)}, ("model", OWN): "Wall panel (Glassworks)"}.get((name, e)),
        area_name=lambda e: None,
    )
    return {p[0]: p for p in ast.literal_eval(text.strip())}


class SpeakersTemplateTest(unittest.TestCase):
    def test_a_very_big_home_keeps_this_panel_so_a_group_with_it_is_known(self):
        players = {GROUP: {"supported_features": MEDIA, "entity_id": ["media_player.speaker_1", OWN]}}
        players |= {f"media_player.speaker_{i}": {"supported_features": MEDIA} for i in range(298)}
        players[OWN] = {"supported_features": MEDIA}
        self.assertEqual(300, len(players))
        # ESPHome has entities that aren't players, and may have one without a state.
        got = listed(players, ["light.this_panel", "media_player.disabled", OWN])
        self.assertEqual(250, len(got))
        self.assertIn(OWN, got, "this panel's own player")
        self.assertEqual([OWN, "this_panel", "", True, "Wall panel (Glassworks)", [OWN_MAC], MEDIA, [], ""], got[OWN])
        self.assertIn(OWN, got[GROUP][7], "its members lead to the panel, so TestedSpeakers.comesBack leaves the group out")
        self.assertFalse(got[GROUP][3])

    def test_a_sonos_and_music_assistants_players_are_told_apart(self):
        players = {f"media_player.{n}": {"supported_features": MEDIA} for n in ("one", "two", "three")}
        got = listed(players, [], sonos=["media_player.one", "switch.one"], music_assistant=["media_player.two"])
        self.assertEqual({"one": "sonos", "two": "music_assistant", "three": ""}, {p[1]: p[8] for p in got.values()})


if __name__ == "__main__":
    unittest.main()
