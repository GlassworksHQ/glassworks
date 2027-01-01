"""python3 -m unittest discover -s tools/vitro-parity/test

What an unavailable entity keeps: hacore.py's `unavailable` table (read from HA core's source in the pinned wheel), the
transition cases' unavailable states built from it (transitions.py), and the state matrix's hand-written ones."""
import glob
import json
import os
import sys
import unittest
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import frontend_pin  # noqa: E402
import hacore  # noqa: E402
import matrix  # noqa: E402
import transitions as T  # noqa: E402

SHARED = ["assumed_state", "attribution", "device_class", "entity_picture", "friendly_name", "group_entities", "icon",
          "supported_features", "unit_of_measurement"]
# The default release's (HA core 2026.12.4) capability attributes of the domains the corpus's cases use. A domain
# that isn't here keeps only SHARED: its state attributes all go (an alarm panel's code_format, a lock's changed_by).
DOMAINS = {
    "automation": ["id"],
    "climate": ["fan_modes", "hvac_modes", "max_humidity", "max_temp", "min_humidity", "min_temp", "preset_modes",
                "swing_horizontal_modes", "swing_modes", "target_humidity_step", "target_temp_step", "temperature_unit"],
    "cover": ["closed_tilt_positions", "open_tilt_position", "supported_speeds", "tilt_end_angle", "tilt_start_angle"],
    "device_tracker": ["tracking_type"],
    "event": ["event_types"],
    "fan": ["preset_modes"],
    "humidifier": ["available_modes", "max_humidity", "min_humidity", "target_humidity_step"],
    "input_datetime": ["has_date", "has_time"],
    "light": ["effect_list", "max_color_temp_kelvin", "min_color_temp_kelvin", "supported_color_modes"],
    "media_player": ["sound_mode_list", "source_list"],
    "number": ["max", "min", "mode", "step"],
    "select": ["options"],
    "sensor": ["options", "state_class"],
    # components/siren/entity.py, SirenEntity.capability_attributes: TONES with a non-None list.
    "siren": ["available_tones"],
    "text": ["max", "min", "mode", "pattern"],
    "vacuum": ["fan_speed_list"],
    "water_heater": ["max_temp", "min_temp", "operation_list", "target_temp_step", "temperature_unit"],
    "weather": ["precipitation_unit", "pressure_unit", "temperature_unit", "visibility_unit", "wind_speed_unit"],
}
# Entity domains the corpus uses whose entity class in HA core has no capability attributes.
NONE = {"alarm_control_panel", "alert", "assist_satellite", "binary_sensor", "button", "calendar", "camera", "counter", "date",
        "datetime", "group", "image", "input_boolean", "input_button", "input_number", "input_select", "input_text",
        "lawn_mower", "lock", "notify", "person", "plant", "remote", "scene", "script", "sun", "switch", "time",
        "timer", "timer_list", "todo", "update", "valve", "zone"}


def table(release):
    with open(os.path.join(os.path.dirname(HERE), f"hacore-{frontend_pin.RELEASES[release][2]}.json"), encoding="utf-8") as fh:
        return json.load(fh)["unavailable"]


class CoreTableTest(unittest.TestCase):
    def test_the_default_release_keeps_what_core_writes(self):
        t = table(frontend_pin.DEFAULT)
        self.assertEqual(t["shared"], SHARED)
        self.assertEqual(t["restored"], ["device_class", "friendly_name", "icon", "restored", "supported_features",
                                         "unit_of_measurement"])
        self.assertEqual({d: t["domains"][d] for d in DOMAINS}, DOMAINS)
        for d in NONE:
            self.assertNotIn(d, t["domains"], f"{d} has capability attributes now: add them to DOMAINS")

    def test_every_domain_the_corpus_uses_is_known(self):
        used = set()
        for f in glob.glob(os.path.join(T.CORPUS, "*.json")):
            with open(f, encoding="utf-8") as fh:
                used |= {e.split(".", 1)[0] for e in (json.load(fh).get("fixture") or {}).get("states") or {}}
        # A made-up integration's domain (entities-unlisted-domain), which HA core has nothing of.
        used.discard("brand_new")
        self.assertEqual(sorted(used - set(DOMAINS) - NONE), [], "say what HA core keeps for these domains")

    def test_every_release_table_is_the_wheel_s(self):
        # Needs the wheels in the cache and a Python that parses HA core's source (3.14 for the pinned cores): a check
        # for whoever reruns hacore.py, skipped where the wheels aren't cached (CI).
        if sys.version_info < (3, 12):
            self.skipTest("parsing HA core's source needs Python 3.12+")
        for release, (_, _, core) in frontend_pin.RELEASES.items():
            path = os.path.join(hacore.CACHE, "dl", f"homeassistant-{core}-py3-none-any.whl")
            if not os.path.exists(path) or hacore.sha256(path) != hacore.WHEELS[core][0]:
                self.skipTest(f"{core}'s wheel isn't cached")
            with zipfile.ZipFile(path) as z:
                try:
                    found = hacore.unavailable_attributes(z)
                except SyntaxError as e:
                    # The pinned cores' source (2026.11.3, 2026.12.4) takes Python 3.14 (`except A, B:`): whoever has
                    # the wheel cached is told so.
                    self.fail(f"parsing HA {core}'s source needs Python 3.14: run with ~/py314 or a 3.14 interpreter "
                              f"(Python {sys.version.split()[0]}: {e})")
                self.assertEqual(found, table(release), f"rerun hacore.py for {release}")


class UnavailableStateTest(unittest.TestCase):
    def test_a_select_keeps_its_options(self):
        st = {"state": "Eco", "attributes": {"options": ["Comfort", "Eco", "Away"], "friendly_name": "Heat Pump Mode"}}
        down = T.unavailable("select.heat_pump_mode", st)
        self.assertEqual(down["state"], "unavailable")
        self.assertEqual(down["attributes"], {"options": ["Comfort", "Eco", "Away"], "friendly_name": "Heat Pump Mode"})

    def test_a_climate_keeps_its_modes_and_range_and_drops_its_readings(self):
        st = {"state": "heat", "attributes": {"hvac_modes": ["off", "heat"], "min_temp": 7, "max_temp": 30,
                                              "target_temp_step": 0.5, "current_temperature": 19.5, "temperature": 21,
                                              "hvac_action": "heating", "supported_features": 385,
                                              "friendly_name": "Hallway Thermostat", "icon": "mdi:radiator"}}
        a = T.unavailable("climate.hallway_thermostat", st)["attributes"]
        self.assertEqual(a, {"hvac_modes": ["off", "heat"], "min_temp": 7, "max_temp": 30, "target_temp_step": 0.5,
                             "supported_features": 385, "friendly_name": "Hallway Thermostat", "icon": "mdi:radiator"})

    def test_a_light_drops_its_brightness(self):
        st = {"state": "on", "attributes": {"supported_color_modes": ["brightness"], "color_mode": "brightness",
                                            "brightness": 166, "supported_features": 40}}
        self.assertEqual(T.unavailable("light.desk", st)["attributes"],
                         {"supported_color_modes": ["brightness"], "supported_features": 40})

    def test_the_generated_cases_keep_them(self):
        cases = T.transition_cases()
        sel = cases["t-mushroom-select-available-to-unavailable"]
        (eid, down), = sel["transition"]["states"].items()
        self.assertEqual(down["attributes"]["options"], sel["fixture"]["states"][eid]["attributes"]["options"])
        clim = [c for cid, c in cases.items() if cid.endswith("-available-to-unavailable")
                and next(iter(c["transition"]["states"])).startswith("climate.")]
        self.assertTrue(clim)
        for c in clim:
            (eid, down), = c["transition"]["states"].items()
            self.assertEqual(down["attributes"]["hvac_modes"], c["fixture"]["states"][eid]["attributes"]["hvac_modes"])
        for cid, c in cases.items():
            for eid, st in c["transition"]["states"].items():
                if st and st["state"] == "unavailable":
                    self.assertNotIn("restored", st["attributes"], cid)


class MatrixUnavailableTest(unittest.TestCase):
    def test_the_matrix_keeps_nothing_core_drops(self):
        # The matrix's unavailable states are the entity registry's (`restored`: an entity that isn't loaded): its
        # capabilities and a few shared attributes, never a state attribute.
        t = table(frontend_pin.DEFAULT)
        for domain, d in matrix.DOMAINS.items():
            for variant, (state, attrs, *_) in d["states"].items():
                if state == "unavailable":
                    extra = set(attrs) - set(t["restored"]) - set(t["domains"].get(domain, ()))
                    self.assertEqual(extra, set(), f"{domain} {variant}")


if __name__ == "__main__":
    unittest.main()
