"""python3 -m unittest discover -s tools/vitro-parity/test

The parity harness's home for the fake HA (fakehome.py): fixture times, history, statistics, templates, HA core's
texts and icons, and the WebSocket answers the cards read, without a browser or a download. Also checks the committed
corpus: every case has a fixture that covers the entities its card names, and nothing in it looks real."""
import copy
import datetime
import fnmatch
import json
import os
import re
import sys
import unittest
from unittest import mock
import urllib.parse

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", "..", ".."))
sys.path.insert(0, os.path.dirname(HERE))
os.environ.setdefault("GW_PERF_FRONTEND", os.path.join(ROOT, "tools", "perf", "test", "stub_frontend"))
import fakehome as H  # noqa: E402

CORPUS = os.path.join(ROOT, "engines", "engine-vitro", "src", "test", "parity")
# What a recorded device registry keeps (lib/picker-device-keys.json, which lib/scrub.mjs reads too).
with open(os.path.join(HERE, "..", "lib", "picker-device-keys.json"), encoding="utf-8") as _f:
    PICKER_DEVICE_KEYS = json.load(_f)["keys"]


class Conn:
    """What fakeha's Conn gives a handler: result() and event(), kept here, and its event subscriptions."""

    def __init__(self):
        self.out = []
        self.event_subs = {}        # fakeha's Conn: subscribe_events id -> its event type

    def result(self, mid, result=None, success=True, error=None):
        self.out.append({"id": mid, "type": "result", "success": success, ("result" if success else "error"): result if success else error})

    def event(self, mid, ev):
        self.send({"id": mid, "type": "event", "event": ev})

    def send(self, msg):
        self.out.append(msg)


def load(path):
    with open(path) as f:
        return json.load(f)


def call(msg):
    """The answer fakeha gives: the home's own handler for the command, else Clarity's (a camera's capabilities)."""
    c = Conn()
    h = H.HANDLERS.get(msg["type"])
    if h is None:
        import fakeha  # tools/perf, on the path once fakehome is imported
        fakeha.D = H
        h = fakeha.HANDLERS[msg["type"]]
    h(c, dict(msg, id=1))
    return c.out


class Home(unittest.TestCase):
    def setUp(self):
        H.set_home({"now": "2026-11-12T10:08:00", "config": {"time_zone": "America/Chicago"}, "user": {"id": "parity-user", "name": "Parity"}})
        H.CASE.update(id=None, fixture={}, themes={})

    def case(self, fx):
        H.CASE.update(id="t", fixture=fx)

    def test_components_belong_to_one_home_only(self):
        self.case({"components": ["frontend", "light", "lovelace"]})
        self.assertEqual(call({"type": "get_config"})[0]["result"]["components"], ["frontend", "light", "lovelace"])
        self.case({})
        self.assertIn("history", call({"type": "get_config"})[0]["result"]["components"])

    def test_a_plain_script_exposes_its_action_only_in_its_own_fixture(self):
        self.case({"states": {"script.goodnight": {"state": "on"}}, "entities": [{"ei": "script.goodnight"}]})
        self.assertEqual(H.registry_full()[0]["unique_id"], "goodnight")
        self.assertEqual(H.services()["script"]["goodnight"]["fields"], {})
        self.assertIn("turn_off", H.services()["script"])
        self.case({})
        self.assertNotIn("goodnight", H.services()["script"])

    def test_recorded_manifests_only_include_filter_fields(self):
        self.case({"entities": [{"pl": "daylight"}]})
        self.assertEqual(call({"type": "manifest/list"})[0]["result"],
                         [{"domain": "daylight", "name": "Daylight", "integration_type": "hub"}])

    def test_picker_brands_use_the_fake_home_and_distinct_theme_images(self):
        entries = [{"entry_id": "porch", "domain": "daylight"}]
        self.case({"config_entries": entries})
        self.assertEqual(call({"type": "config_entries/get"})[0]["result"], entries)
        self.assertEqual(call({"type": "brands/access_token"})[0]["result"], {"token": H.FAKE_BRANDS_TOKEN})
        H.HOME["fixtures_dir"] = os.path.join(CORPUS, "fixtures")
        images = []
        for name in ["icon.png", "dark_icon.png"]:
            path = "/api/brands/integration/daylight/" + name
            self.assertEqual(H.http_get(path, {})[0], 404)
            status, body, mime = H.http_get(path, {"token": [H.FAKE_BRANDS_TOKEN]})
            self.assertEqual((status, mime), (200, "image/png"))
            images.append(body)
        light, dark = images
        self.assertNotEqual(light, dark)

    def test_now_is_local_time_in_the_homes_zone(self):
        self.assertEqual(H.NOW, datetime.datetime(2026, 11, 12, 16, 8, tzinfo=datetime.timezone.utc).timestamp())

    def test_energy_customizations_are_per_fixture(self):
        settings = {"hidden_cards": ["electricity.energy-distribution"]}
        query = {"type": "frontend/get_system_data", "key": "energy"}
        self.case({"system_data": {"energy": settings}})
        self.assertEqual(call(query)[0]["result"], {"value": settings})
        self.case({})
        self.assertEqual(call(query)[0]["result"], {"value": None})

    def test_home_without_a_legacy_overview(self):
        self.case({"legacy_overview": False, "system_data": {"home": {}, "core": {}}})
        panels = call({"type": "get_panels"})[0]["result"]
        self.assertEqual("home", panels["home"]["component_name"])
        self.assertNotIn("config", panels["lovelace"])
        for key in ("home", "core"):
            self.assertEqual({"value": {}}, call({"type": "frontend/get_system_data", "key": key})[0]["result"])
        self.case({})
        self.assertEqual({"mode": "storage"}, H.panels()["lovelace"]["config"])

    def test_a_home_with_its_energy_set_up_has_the_energy_panel(self):
        self.case({})
        self.assertNotIn("energy", H.panels())
        self.case({"energy_prefs": {"energy_sources": []}})
        self.assertEqual(H.panels()["energy"]["url_path"], "energy")

    def test_calendar_panel_is_listed_only_when_requested(self):
        self.assertNotIn("calendar", H.panels())
        self.case({"panels": ["calendar"]})
        self.assertEqual("calendar", H.panels()["calendar"]["component_name"])
        self.assertFalse(H.panels()["calendar"]["require_admin"])

    def test_todo_panel_is_listed_only_when_the_fixture_requests_it(self):
        self.assertNotIn("todo", H.panels())
        self.case({"panels": ["todo"]})
        self.assertEqual("todo", H.panels()["todo"]["component_name"])
        self.assertFalse(H.panels()["todo"]["require_admin"])

    def test_a_player_is_browsed_folder_by_folder(self):
        self.assertNotIn("media-browser", H.panels())
        self.case({"panels": ["media-browser"], "media": {"media_player.a": {"": {"title": "Root"}, "x/y": {"title": "In"}, "z": "Not now"}}})
        self.assertEqual("media-browser", H.panels()["media-browser"]["component_name"])
        said = []

        class Client:
            def result(self, _id, result, success=True, error=None):
                said.append(result if success else error)
        for ask in ({"entity_id": "media_player.a"}, {"entity_id": "media_player.a", "media_content_id": "x/y"},
                    {"entity_id": "media_player.a", "media_content_id": "z"}, {"entity_id": "media_player.b"}):
            H.HANDLERS["media_player/browse_media"](Client(), {"id": 1, **ask})
        self.assertEqual([{"title": "Root"}, {"title": "In"}, {"code": "unknown_error", "message": "Not now"},
                          {"code": "entity_not_found", "message": "Entity not found"}], said)

    def test_logbook_panel_streams_the_whole_home_or_only_the_picked_entities(self):
        self.assertEqual(H.panels()["logbook"]["component_name"], "logbook")
        self.case({"logbook": [{"entity_id": "light.a", "when": "-30m"}, {"entity_id": "light.b", "when": "-1h"}]})
        msg = {"type": "logbook/event_stream", "start_time": H.iso(H.NOW - 7200), "end_time": H.iso(H.NOW)}
        self.assertEqual([e["entity_id"] for e in call(msg)[1]["event"]["events"]], ["light.b", "light.a"])
        self.assertEqual([e["entity_id"] for e in call(dict(msg, entity_ids=["light.a"]))[1]["event"]["events"]], ["light.a"])

    def test_fixture_times(self):
        self.assertEqual(H.at(-60), H.NOW - 60)
        self.assertEqual(H.at("-2h30m"), H.NOW - 9000)
        self.assertEqual(H.at("+1d"), H.NOW + 86400)
        self.assertEqual(H.resolve("@D+1"), "2026-11-13")
        self.assertEqual(H.resolve("@D-1 09:30"), "2026-11-11T09:30:00-06:00")
        self.assertEqual(H.resolve({"a": ["@0s"]}), {"a": [H.iso(H.NOW)]})
        with self.assertRaises(ValueError):
            H.offset("yesterday")

    def test_states_from_the_fixture(self):
        self.case({"states": {"light.a": {"state": "on", "last_changed": "-1h", "attributes": {"friendly_name": "A"}}}})
        st = H.states()["light.a"]
        self.assertEqual((st["state"], st["last_changed"], st["last_updated"]), ("on", H.NOW - 3600, H.NOW - 3600))
        self.assertEqual(st["attributes"], {"friendly_name": "A"})

    def test_a_state_starting_with_at_is_text_unless_it_is_a_time(self):
        self.case({"states": {"sensor.mode": {"state": "@standby", "attributes": {}},
                              "sensor.next": {"state": "@+3h", "attributes": {"device_class": "timestamp"}}}})
        sts = H.states()
        self.assertEqual(sts["sensor.mode"]["state"], "@standby")
        self.assertEqual(sts["sensor.next"]["state"], H.iso(H.NOW + 3 * 3600))

    def test_a_history_points_time_state_is_served_resolved(self):
        self.case({"states": {"sensor.next": {"state": "@+3h", "attributes": {"device_class": "timestamp"}}},
                   "history": {"sensor.next": {"points": [["-2h", "@+5h"], ["-1h", "@+3h"]]}}})
        self.assertEqual(H.states()["sensor.next"]["state"], H.iso(H.NOW + 3 * 3600))
        rows = H.history(["sensor.next"], H.iso(H.NOW - 86400), None)["sensor.next"]
        self.assertTrue(all(not r["s"].startswith("@") for r in rows), rows)

    def test_an_entitys_history_stream_can_be_rejected(self):
        # An entity's history `{"error": ...}` (#1781): HA's answer when the recorder refuses a history subscription,
        # so HA's graph footer draws its ha-alert and Vitro's can be compared with it. Only a subscription naming that
        # entity is refused: a screen's merged fixtures keep the other cases' graphs.
        self.case({"states": {"sensor.t": {"state": "21", "attributes": {}}, "sensor.u": {"state": "5", "attributes": {}}},
                   "history": {"sensor.t": {"error": {"code": "unknown_error", "message": "Recorder not running"}}}})
        out = call({"type": "history/stream", "entity_ids": ["sensor.t"], "start_time": H.iso(H.NOW - 86400)})
        self.assertEqual(out, [{"id": 1, "type": "result", "success": False,
                                "error": {"code": "unknown_error", "message": "Recorder not running"}}])
        out = call({"type": "history/stream", "entity_ids": ["sensor.u"], "start_time": H.iso(H.NOW - 86400)})
        self.assertTrue(out[0]["success"], out)
        self.assertEqual(H.states()["sensor.t"]["state"], "21")

    def test_history_starts_at_the_window_and_ends_in_the_current_state(self):
        self.case({"states": {"binary_sensor.m": {"state": "off", "last_changed": "-10m", "attributes": {}}},
                   "history": {"binary_sensor.m": {"steps": [["-30h", "off"], ["-3h", "on"], ["-10m", "off"]]}}})
        start = H.iso(H.NOW - 86400)
        rows = H.history(["binary_sensor.m"], start, None)["binary_sensor.m"]
        self.assertEqual([r["s"] for r in rows], ["off", "on", "off"])
        self.assertEqual(rows[0]["lu"], round(H.NOW - 86400, 6))
        self.assertNotIn("a", rows[0])

    def test_a_window_before_the_kept_history_has_no_rows(self):
        self.case({"states": {}, "history": {"sensor.t": {"steps": [["-10d", "20"], ["-1d", "21"]], "kept": "-3d"}}})

        def rows(start, end):
            return H.history(["sensor.t"], H.iso(H.NOW - start * 86400), H.iso(H.NOW - end * 86400)).get("sensor.t")
        self.assertIsNone(rows(7, 4))
        self.assertEqual([r["s"] for r in rows(7, 3)], ["20"], "it ends where the kept history begins")
        self.assertEqual([(r["s"], r["lu"]) for r in rows(7, 0)], [("20", round(H.NOW - 3 * 86400, 6)), ("21", round(H.NOW - 86400, 6))])

    def test_a_wave_is_the_same_every_time_and_keeps_its_quantum(self):
        spec = {"wave": {"min": 1010, "max": 1020, "period": "12h", "step": "10m", "decimals": 1, "quantum": 1}}
        self.case({"states": {}, "history": {"sensor.p": spec}})
        a = H.history(["sensor.p"], H.iso(H.NOW - 86400), None)
        self.assertEqual(a, H.history(["sensor.p"], H.iso(H.NOW - 86400), None))
        vals = [float(r["s"]) for r in a["sensor.p"]]
        self.assertTrue(all(1009 <= v <= 1021 and v == round(v) for v in vals), vals[:5])
        self.assertTrue(all(r["s"].endswith(".0") for r in a["sensor.p"]))

    def test_climate_rows_keep_their_own_attributes(self):
        self.case({"states": {"climate.c": {"state": "off", "last_changed": "-1h", "attributes": {"current_temperature": 18}}},
                   "history": {"climate.c": {"points": [["-5h", "heat", {"current_temperature": 20}], ["-1h", "off", {"current_temperature": 19}]]}}})
        rows = H.history(["climate.c"], H.iso(H.NOW - 6 * 3600), None, no_attributes=False, minimal=True)["climate.c"]
        self.assertEqual([(r["s"], r["a"]["current_temperature"]) for r in rows], [("heat", 20), ("off", 19)])

    def test_statistics_are_hourly_means_of_the_series(self):
        self.case({"states": {"sensor.t": {"state": "21", "attributes": {"state_class": "measurement", "unit_of_measurement": "°C",
                                                                           "device_class": "temperature"}}},
                   "history": {"sensor.t": {"wave": {"min": 20, "max": 22, "period": "24h", "step": "10m"}}}})
        meta = H.statistics_metadata(["sensor.t", "sensor.none"])
        self.assertEqual([(m["statistic_id"], m["has_mean"], m["unit_class"]) for m in meta], [("sensor.t", True, "temperature")])
        out = H.statistics(["sensor.t"], H.iso(H.NOW - 6 * 3600), None, "hour", ["mean", "min", "max"])["sensor.t"]
        self.assertGreaterEqual(len(out), 5)
        self.assertTrue(all(r["min"] <= r["mean"] <= r["max"] and r["end"] - r["start"] == 3600000 for r in out))

    def test_a_statistics_bucket_reads_every_value_it_held(self):
        # A spike in the last minutes of an hour, and a gap: HA's hourly row sees both (12 fixed samples missed the spike).
        self.case({"states": {"sensor.m": {"state": "20", "attributes": {"state_class": "measurement", "unit_of_measurement": "W"}},
                              "sensor.c": {"state": "15", "attributes": {"state_class": "total_increasing", "unit_of_measurement": "kWh"}}},
                   "history": {"sensor.m": {"points": [["-3h08m", "10"], ["-2h11m", "40"], ["-2h08m", "20"],
                                                       ["-1h38m", "unavailable"], ["-1h08m", "20"]]},
                               "sensor.c": {"points": [["-3h08m", "0"], ["-2h10m", "5"], ["-2h08m", "15"]]}}})
        start = H.NOW - 3 * 3600 - 8 * 60     # 7:00, the top of an hour
        m = H.statistics(["sensor.m"], H.iso(start), None, "hour", ["mean", "min", "max"])["sensor.m"]
        # 7:00-8:00: 10 for 57 minutes, then 40 for the last 3 (the change at 8:00 starts the next hour).
        self.assertEqual((m[0]["min"], m[0]["max"], m[0]["mean"]), (10.0, 40.0, round((10 * 57 + 40 * 3) / 60, 6)))
        # 8:00-9:00: 20 for 30 minutes, then unavailable: the mean is over the time it held a number.
        self.assertEqual((m[1]["min"], m[1]["max"], m[1]["mean"]), (20.0, 20.0, 20.0))
        # Two points at one instant: only the last holds (10 straight to 30), so the 0 between them is never read.
        self.case({"states": {"sensor.m": {"state": "30", "attributes": {"state_class": "measurement", "unit_of_measurement": "W"}}},
                   "history": {"sensor.m": {"points": [["-3h08m", "10"], ["-2h38m", "0"], ["-2h38m", "30"]]}}})
        same = H.statistics(["sensor.m"], H.iso(start), None, "hour", ["mean", "min", "max"])["sensor.m"][0]
        self.assertEqual((same["min"], same["max"], same["mean"]), (10.0, 30.0, 20.0))
        # The last at that instant is the value it had before: nothing changed, for the state, history and statistics.
        self.case({"states": {"sensor.m": {"state": "10", "attributes": {"state_class": "measurement", "unit_of_measurement": "W"}}},
                   "history": {"sensor.m": {"points": [["-3h08m", "10"], ["-2h38m", "0"], ["-2h38m", "10"]]}}})
        same = H.statistics(["sensor.m"], H.iso(start), None, "hour", ["mean", "min", "max"])["sensor.m"][0]
        self.assertEqual((same["min"], same["max"], same["mean"]), (10.0, 10.0, 10.0))
        self.assertEqual([r["s"] for r in H.history(["sensor.m"], H.iso(start), None)["sensor.m"]], ["10"])
        self.assertEqual((H.states()["sensor.m"]["state"], H.states()["sensor.m"]["last_changed"]), ("10", H.NOW - 3 * 3600 - 8 * 60))
        # The last in the fixture's order, not the largest state: 30 then 0 at one instant is 0.
        self.case({"states": {"sensor.m": {"state": "0", "attributes": {"state_class": "measurement", "unit_of_measurement": "W"}}},
                   "history": {"sensor.m": {"points": [["-3h08m", "20"], ["-2h38m", "30"], ["-2h38m", "0"]]}}})
        same = H.statistics(["sensor.m"], H.iso(start), None, "hour", ["min", "max"])["sensor.m"][0]
        self.assertEqual((same["min"], same["max"], H.states()["sensor.m"]["state"]), (0.0, 20.0, "0"))
        self.case({"states": {"sensor.c": {"state": "15", "attributes": {"state_class": "total_increasing", "unit_of_measurement": "kWh"}}},
                   "history": {"sensor.c": {"points": [["-3h08m", "0"], ["-2h10m", "5"], ["-2h08m", "15"]]}}})
        c = H.statistics(["sensor.c"], H.iso(start), None, "hour", ["change", "state"])["sensor.c"]
        # The counter's step at 7:58 lands in 7:00-8:00; its step at 8:00 in the next hour.
        self.assertEqual([(r["change"], r["state"]) for r in c[:2]], [(5.0, 5.0), (10.0, 15.0)])

    def test_a_meter_reset_counts_its_new_value_as_the_recorder_does(self):
        start = H.NOW - 3 * 3600 - 8 * 60     # 7:00, the top of an hour
        self.case({"states": {"sensor.e": {"state": "5", "attributes": {"state_class": "total_increasing", "unit_of_measurement": "kWh"}}},
                   "history": {"sensor.e": {"points": [
                       ["-3h08m", "100"], ["-2h38m", "110"],                     # 7:00-8:00: +10
                       ["-2h08m", "0"], ["-1h38m", "10"], ["-1h18m", "4"],     # 8:00-9:00: a reset at 8:00, +10, a reset to 4
                       ["-58m", "3.8"], ["-38m", "5"]]}}})                     # 9:00-10:00: a drop under 10% is no reset
        rows = H.statistics(["sensor.e"], H.iso(start), None, "hour", ["change", "state", "sum"])["sensor.e"]
        self.assertEqual([(r["change"], r["state"], r["sum"]) for r in rows[:3]],
                         [(10.0, 110.0, 10.0), (14.0, 4.0, 24.0), (1.0, 5.0, 25.0)])
        # A total (with last_reset) never resets on a drop: it's a negative change.
        self.case({"states": {"sensor.t": {"state": "4", "attributes": {"state_class": "total", "unit_of_measurement": "kWh"}}},
                   "history": {"sensor.t": {"points": [["-3h08m", "10"], ["-2h38m", "4"]]}}})
        self.assertEqual(H.statistics(["sensor.t"], H.iso(start), None, "hour", ["change"])["sensor.t"][0]["change"], -6.0)

    def test_statistic_during_period_reads_the_window_itself(self):
        # A measurement that drops from 100 to 20 at 9:30 (local): a rolling 30 minutes back from 10:08 holds 20 only.
        self.case({"states": {"sensor.m": {"state": "20", "attributes": {"state_class": "measurement", "unit_of_measurement": "W"}},
                              "sensor.c": {"state": "20", "attributes": {"state_class": "total_increasing", "unit_of_measurement": "kWh"}}},
                   "history": {"sensor.m": {"points": [["-3h", "100"], ["-38m", "20"]]},
                               "sensor.c": {"points": [["-2h08m", "0"], ["-1h08m", "10"], ["-4m", "20"]]}}})
        win = H.statistic_during_period({"statistic_id": "sensor.m", "rolling_window": {"duration": {"minutes": 30}}})
        self.assertEqual((win["mean"], win["max"], win["min"]), (20.0, 20.0, 20.0))
        # A counter's change is its value at the end less at the start: both steps inside the window count.
        out = H.statistic_during_period({"statistic_id": "sensor.c", "fixed_period": {
            "start_time": H.iso(H.NOW - 2 * 3600 - 8 * 60), "end_time": H.iso(H.NOW)}})
        self.assertEqual(out, {"change": 20.0})
        # Time-weighted: 0 held from 8:00 to 9:00, 100 only at its end, is a mean of 0.
        self.case({"states": {"sensor.m": {"state": "100", "attributes": {"state_class": "measurement", "unit_of_measurement": "W"}},
                              "sensor.r": {"state": "10", "attributes": {"state_class": "total_increasing", "unit_of_measurement": "kWh"}},
                              "sensor.c": {"state": "20", "attributes": {"state_class": "total_increasing", "unit_of_measurement": "kWh"}}},
                   "history": {"sensor.m": {"points": [["-3h", "0"], ["-1h08m", "100"]]},
                               "sensor.r": {"points": [["-3h", "100"], ["-2h", "110"], ["-1h", "0"], ["-30m", "10"]]},
                               "sensor.c": {"points": [["-2h08m", "0"], ["-1h08m", "10"], ["-4m", "20"]]}}})
        weighted = H.statistic_during_period({"statistic_id": "sensor.m", "fixed_period": {
            "start_time": H.iso(H.NOW - 2 * 3600 - 8 * 60), "end_time": H.iso(H.NOW - 3600 - 8 * 60)}})
        self.assertEqual(weighted["mean"], 0.0)
        # Between steps: 0 until 10:01, then 100, over 10:00-10:08 is 87.5 (the series' own change, not a 5-minute grid).
        self.case({"states": {"sensor.m": {"state": "100", "attributes": {"state_class": "measurement", "unit_of_measurement": "W"}}},
                   "history": {"sensor.m": {"points": [["-3h", "0"], ["-7m", "100"]]}}})
        between = H.statistic_during_period({"statistic_id": "sensor.m", "fixed_period": {
            "start_time": H.iso(H.NOW - 8 * 60), "end_time": H.iso(H.NOW)}})
        self.assertEqual(between["mean"], 87.5)
        # Unavailable is a boundary held for no mean: 0 for 5 min, unavailable 10 min, 100 for 5 min is 50.
        self.case({"states": {"sensor.m": {"state": "100", "attributes": {"state_class": "measurement", "unit_of_measurement": "W"}}},
                   "history": {"sensor.m": {"points": [["-28m", "0"], ["-23m", "unavailable"], ["-13m", "100"], ["-8m", "100"]]}}})
        gap = H.statistic_during_period({"statistic_id": "sensor.m", "fixed_period": {
            "start_time": H.iso(H.NOW - 28 * 60), "end_time": H.iso(H.NOW - 8 * 60)}})
        self.assertEqual(gap["mean"], 50.0)
        self.case({"states": {"sensor.r": {"state": "10", "attributes": {"state_class": "total_increasing", "unit_of_measurement": "kWh"}},
                              "sensor.c": {"state": "20", "attributes": {"state_class": "total_increasing", "unit_of_measurement": "kWh"}}},
                   "history": {"sensor.r": {"points": [["-3h", "100"], ["-2h", "110"], ["-1h", "0"], ["-30m", "10"]]},
                               "sensor.c": {"points": [["-2h08m", "0"], ["-1h08m", "10"], ["-4m", "20"]]}}})
        # A meter that resets keeps what it counted: 100 -> 110, reset, -> 10 is 20.
        reset = H.statistic_during_period({"statistic_id": "sensor.r", "rolling_window": {"duration": {"hours": 3}}})
        self.assertEqual(reset, {"change": 20.0})
        # The current hour, not the year to date.
        hour = H.statistic_during_period({"statistic_id": "sensor.c", "calendar": {"period": "hour"}})
        self.assertEqual(hour, {"change": 10.0})

    def test_a_meter_skips_negative_readings_and_counts_a_small_dip_as_the_recorder_does(self):
        # HA core 2026.11.0, sensor/recorder.py: reset_detected() is a drop below 0.9 of the reading before; a smaller
        # dip is a decrease, and a negative total_increasing reading is skipped (warn_negative, then `continue`).
        start = H.NOW - 3 * 3600 - 8 * 60     # 7:00, the top of an hour
        self.case({"states": {"sensor.d": {"state": "105", "attributes": {"state_class": "total_increasing", "unit_of_measurement": "kWh"}},
                              "sensor.n": {"state": "110", "attributes": {"state_class": "total_increasing", "unit_of_measurement": "kWh"}}},
                   "history": {"sensor.d": {"points": [["-3h08m", "100"], ["-2h38m", "95"], ["-2h18m", "105"]]},
                               "sensor.n": {"points": [["-3h08m", "100"], ["-2h38m", "-5"], ["-2h18m", "110"]]}}})
        window = {"fixed_period": {"start_time": H.iso(start), "end_time": H.iso(H.NOW)}}
        self.assertEqual(H.statistic_during_period({"statistic_id": "sensor.d", **window}), {"change": 5.0})
        self.assertEqual(H.statistic_during_period({"statistic_id": "sensor.n", **window}), {"change": 10.0})
        rows = H.statistics(["sensor.n"], H.iso(start), None, "hour", ["change", "sum"])["sensor.n"]
        self.assertEqual((rows[0]["change"], rows[0]["sum"]), (10.0, 10.0))
        # A negative reading held across the hour: the next hour opens from the last reading the recorder took (100),
        # so 110 at 8:30 is +10 there, and its state is never the negative one.
        self.case({"states": {"sensor.b": {"state": "110", "attributes": {"state_class": "total_increasing", "unit_of_measurement": "kWh"}}},
                   "history": {"sensor.b": {"points": [["-3h08m", "100"], ["-2h18m", "-5"], ["-1h38m", "110"]]}}})
        rows = H.statistics(["sensor.b"], H.iso(start), None, "hour", ["change", "state", "sum"])["sensor.b"]
        self.assertEqual([(r["change"], r["state"], r["sum"]) for r in rows[:2]], [(0.0, 100.0, 0.0), (10.0, 110.0, 10.0)])
        from_eight = {"fixed_period": {"start_time": H.iso(start + 3600), "end_time": H.iso(H.NOW)}}
        self.assertEqual(H.statistic_during_period({"statistic_id": "sensor.b", **from_eight}), {"change": 10.0})
        # The fixture's own state class (its `statistics` override) is the one read, as in statistics().
        self.case({"states": {"sensor.o": {"state": "105", "attributes": {"unit_of_measurement": "kWh"}}},
                   "statistics": {"sensor.o": {"state_class": "total_increasing"}},
                   "history": {"sensor.o": {"points": [["-3h08m", "100"], ["-2h38m", "10"], ["-2h18m", "15"]]}}})
        self.assertEqual(H.statistic_during_period({"statistic_id": "sensor.o", **window}), {"change": 15.0})

    def test_templates_render_as_ha_does(self):
        self.case({"states": {"sensor.h": {"state": "47.3", "attributes": {"unit_of_measurement": "%"}},
                              "climate.c": {"state": "heat_cool", "attributes": {}}}})
        self.assertEqual(H.render_template("{{ states('sensor.h') | float(0) | round(0) | int }}%"), "47%")
        self.assertEqual(H.render_template("{{ states('sensor.h') | float(0) | round(0) | int }}"), 47)
        # Jinja's own title filter, which HA keeps: an underscore doesn't start a word.
        self.assertEqual(H.render_template("{{ states('climate.c') | title }}"), "Heat_cool")
        self.assertEqual(H.render_template("{{ state_attr('sensor.h', 'unit_of_measurement') }}"), "%")
        self.assertEqual(H.render_template("{{ is_state('sensor.h', '47.3') }}"), True)
        self.assertEqual(H.render_template("{{ states.sensor.h.state }}"), 47.3)
        self.assertEqual(H.render_template("{{ states('sensor.missing') }}"), "unknown")
        self.assertEqual(H.render_template("{{ now().hour }}"), 10)

    def test_the_updates_tile_count_template_counts_as_ha_does(self):
        # The updates tile's template (HomeAdminCards.kt, UPDATE_COUNT_TEMPLATE, read from the source): hui-updates-card's
        # `filterUpdateEntities(states).filter(updateCanInstall)`, the update entities on with the INSTALL feature (1).
        src = open(os.path.join(os.path.dirname(__file__), "..", "..", "..", "engines", "engine-vitro", "src", "main", "java",
                                "dev", "glassworks", "engine", "vitro", "cards", "HomeAdminCards.kt")).read()
        decl = src[src.index("UPDATE_COUNT_TEMPLATE ="):]
        template = "".join(re.findall(r'"([^"]*)"', decl[:decl.index('}}"') + 3]))
        self.assertTrue(template.startswith("{{ states.update"), template)
        self.case({"states": {
            "update.core": {"state": "on", "attributes": {"supported_features": 1}},
            "update.esphome": {"state": "on", "attributes": {"supported_features": 17}},
            "update.installing": {"state": "on", "attributes": {"supported_features": 21, "in_progress": True}},
            "update.skipped": {"state": "off", "attributes": {"supported_features": 1, "skipped_version": "2.0"}},
            "update.firmware": {"state": "on", "attributes": {"supported_features": 0}},
            "update.bare": {"state": "on", "attributes": {}},
            "light.kitchen": {"state": "on", "attributes": {"supported_features": 1}}}})
        # core, esphome and the installing one (in_progress isn't read); not the skipped (off), the one that can't
        # install, the one with no features, nor anything outside the update domain.
        self.assertEqual(H.render_template(template), 3)
        self.case({"states": {"light.kitchen": {"state": "on", "attributes": {}}}})
        self.assertEqual(H.render_template(template), 0)

    def test_render_template_subscription(self):
        self.case({"states": {"sensor.h": {"state": "5", "attributes": {}}}})
        out = call({"type": "render_template", "template": "{{ states('sensor.h') }} W"})
        self.assertEqual(out[0]["success"], True)
        self.assertEqual(out[1]["event"]["result"], "5 W")

    def test_a_templates_answer_is_trimmed_before_it_is_read(self):
        # A block template leaves its line breaks and indents around the answer; core strips them, so an icon is a name.
        self.case({"states": {"input_boolean.demo": {"state": "off", "attributes": {}}}})
        icon = "{% if is_state('input_boolean.demo', 'on') %}\n  mdi:restart-alert\n{% else %}\n  mdi:calendar-clock\n{% endif %}\n"
        self.assertEqual(call({"type": "render_template", "template": icon})[1]["event"]["result"], "mdi:calendar-clock")
        self.assertEqual(H.render_template("\n  plain text \n"), "plain text")
        self.assertEqual(H.render_template("{{ 'two  words' }}\n\n"), "two  words")

    def test_an_answer_written_as_a_python_value_is_that_value(self):
        # Core's _parse_result: what literal_eval reads, but for strings, complex and scientific numbers.
        for text, value in (("\n 5 \n", 5), ("5.50", 5.5), ("-3", -3), (".5", 0.5), ("True", True), ("None", None), ("[1, 'a']", [1, "a"]),
                            ("{'a': 1}", {"a": 1}), ("", ""), ("047", "047"), ("1e3", "1e3"), ("1_000", "1_000"), ("'on'", "'on'"), ("on", "on")):
            got = H.render_template("{{ x }}", {"x": text})
            self.assertEqual((got, type(got)), (value, type(value)), text)
        # A text with no template in it stays one.
        self.assertEqual(H.render_template(" 42 "), "42")

    def test_a_template_that_fails_is_accepted_and_told_only_to_who_asked(self):
        self.case({"states": {"sensor.demo_prices": {"state": "20.43", "attributes": {"today": 35.7}}}})
        # Python's own error, not one of jinja's: a number where the template expects a list.
        length = "{% set today = state_attr('sensor.demo_prices', 'today') %}{{ today | length if today else 'N/A' }}"
        for template in (length, "{{ 1 / 0 }}", "{{ nope("):
            for strict in (False, True):
                msg = {"type": "render_template", "template": template, "strict": strict}
                self.assertEqual(call(dict(msg, report_errors=False)), [{"id": 1, "type": "result", "success": True, "result": None, "no_event": True}])
                ack, told = call(dict(msg, report_errors=True))
                self.assertTrue(ack["success"])
                self.assertNotIn("no_event", ack)
                self.assertEqual(told["event"]["level"], "ERROR")
        self.assertEqual(call({"type": "render_template", "template": length, "report_errors": True})[1]["event"]["error"],
                         "TypeError: object of type 'float' has no len()")

    def test_accepted_strict_template_can_have_no_first_event(self):
        req = {"type": "render_template", "template": "Hi {{ area }}", "strict": True}
        ack, = call(req)
        # `no_event` is for the recorder: HA's own answer doesn't say so, and its page ignores the key.
        self.assertEqual(ack, {"id": 1, "type": "result", "success": True, "result": None, "no_event": True})
        self.assertNotIn("no_event", call(dict(req, strict=False))[0])
        self.assertEqual(call(dict(req, strict=False))[1]["event"]["result"], "Hi")
        self.assertEqual(call(dict(req, variables={"area": "Hall"}))[1]["event"]["result"], "Hi Hall")

    def test_ha_core_texts_and_icons(self):
        tr = H.translations("entity_component", ["humidifier", "alarm_control_panel"])
        self.assertEqual(tr["component.humidifier.entity_component._.state.on"], "On")
        self.assertEqual(tr["component.alarm_control_panel.entity_component._.state.armed_away"], "Armed away")
        self.assertEqual(H.icons("entity_component", ["lock"])["lock"]["_"]["default"], "mdi:lock")
        self.assertTrue(all(k.startswith("component.") for k in H.translations("entity_component")))
        self.assertEqual(H.HACORE["version"], H.HA_VERSION)

    def test_release_notes_answer_in_the_served_releases_shape(self):
        # HA 2026.12: {release_notes, messages}; the 2026.11 release answers the Markdown alone (or null).
        old = os.environ.get("GW_VITRO_PARITY_HA")
        try:
            os.environ["GW_VITRO_PARITY_HA"] = "2026.12"
            self.assertEqual(H._release_notes({"entity_id": "update.none"}), {"release_notes": None, "messages": []})
            os.environ["GW_VITRO_PARITY_HA"] = "2026.11"
            self.assertIsNone(H._release_notes({"entity_id": "update.none"}))
        finally:
            if old is None:
                os.environ.pop("GW_VITRO_PARITY_HA", None)
            else:
                os.environ["GW_VITRO_PARITY_HA"] = old

    def test_translations_in_the_users_language_fall_back_to_english_per_key(self):
        de = H.translations_for("entity_component", ["weather", "light"], "de")
        en = H.translations("entity_component", ["weather", "light"])
        self.assertEqual(de["component.weather.entity_component._.state.partlycloudy"], "Teilweise bewölkt")
        self.assertEqual(de["component.light.entity_component._.state.off"], "Aus")
        # Every English key is there, in German where HA has it (HA core's helpers/translation.py).
        self.assertEqual(set(de), set(en))
        self.assertEqual(H.translations_for("entity_component", ["weather"], "en"), H.translations("entity_component", ["weather"]))
        self.assertEqual(H.translations_for("entity_component", ["weather"], "xx"), H.translations("entity_component", ["weather"]))

    def test_translations_in_russian_and_hebrew(self):
        # Russian has few and many plural forms (#2971's case), Hebrew is right to left (#3000's): HA core's own words.
        ru = H.translations_for("entity_component", ["binary_sensor", "light"], "ru")
        self.assertEqual(ru["component.light.entity_component._.state.off"], "Выключено")
        self.assertEqual(ru["component.binary_sensor.entity_component.door.state.off"], "Закрыто")
        he = H.translations_for("entity_component", ["climate", "light"], "he")
        self.assertEqual(he["component.light.entity_component._.state.off"], "כבוי")
        self.assertEqual(he["component.climate.entity_component._.state_attributes.fan_mode.name"], "מצב מאורר")

    def test_translations_in_spanish(self):
        # The language of a 12-hour time whose "p. m." hangs below its line (#4003's case).
        es = H.translations_for("entity_component", ["light"], "es")
        self.assertEqual(es["component.light.entity_component._.state.off"], "Apagado")

    def test_the_users_profile_is_the_cases(self):
        self.assertIsNone(H.user_data("language"))
        self.case({"user_data": {"language": {"language": "fr", "number_format": "space_comma"}}})
        self.assertEqual(H.user_data("language"), {"language": "fr", "number_format": "space_comma"})
        self.assertIsNone(H.user_data("core"))
        # What the page gets over the socket.
        out = call({"type": "frontend/subscribe_user_data", "key": "language"})
        self.assertEqual(out[1]["event"], {"value": {"language": "fr", "number_format": "space_comma"}})
        out = call({"type": "frontend/get_translations", "category": "entity_component", "integration": ["weather"], "language": "fr"})
        self.assertEqual(out[0]["result"]["resources"]["component.weather.entity_component._.state.cloudy"], "Nuageux")

    def test_the_signed_in_user_is_an_administrator_unless_the_case_says_not(self):
        self.case({})
        me = call({"type": "auth/current_user"})[0]["result"]
        self.assertTrue(me["is_admin"])
        self.assertTrue(me["is_owner"])
        # A case about what HA shows someone who isn't (its error cards' titles): the same user, no administrator.
        self.case({"admin": False})
        me = call({"type": "auth/current_user"})[0]["result"]
        self.assertFalse(me["is_admin"])
        self.assertFalse(me["is_owner"])
        listed = call({"type": "config/auth/list"})[0]["result"][0]
        self.assertEqual((listed["id"], listed["is_admin"], listed["group_ids"]), (me["id"], False, ["system-users"]))

    def test_the_sidebar_counts_the_cases_notifications_and_none_by_default(self):
        # The sidebar's badge (#2999): HA's first event lists every notification by id. None unless the case has some.
        self.case({})
        self.assertEqual(call({"type": "persistent_notification/subscribe"})[1]["event"], {"type": "current", "notifications": {}})
        two = {"a": {"notification_id": "a", "title": "Backup", "message": "Done.", "created_at": "2026-11-12T09:00:00-06:00"},
               "b": {"notification_id": "b", "title": "Update", "message": "Ready.", "created_at": "2026-11-12T09:30:00-06:00"}}
        self.case({"notifications": two})
        out = call({"type": "persistent_notification/subscribe"})
        self.assertTrue(out[0]["success"])
        self.assertEqual(out[1]["event"], {"type": "current", "notifications": two})

    def test_the_harness_dashboard_is_a_sidebar_row_only_when_the_case_says(self):
        # A sidebar with the current panel selected (#2999): the dashboard the case draws on is listed, so it's selected.
        for fx, shown in (({}, False), ({"show_in_sidebar": False}, False), ({"show_in_sidebar": "yes"}, False), ({"show_in_sidebar": True}, True)):
            self.case(fx)
            self.assertIs(call({"type": "get_panels"})[0]["result"][H.DASHBOARD]["show_in_sidebar"], shown, fx)
            self.assertIs(call({"type": "lovelace/dashboards/list"})[0]["result"][0]["show_in_sidebar"], shown, fx)

    def test_the_cards_subscriptions(self):
        self.case({"todo": {"todo.c": [{"summary": "x", "uid": "item-1", "status": "needs_action", "due": "@D+1"}]},
                   "forecast": {"weather.h": {"daily": [{"datetime": "@D+1 12:00", "condition": "sunny"}]}},
                   "calendar": {"calendar.f": [{"summary": "All day", "start": "@D+0", "end": "@D+1"},
                                               {"summary": "Later", "start": "@D+40 09:00", "end": "@D+40 10:00"}]},
                   "logbook": [{"entity_id": "light.a", "state": "on", "when": "-2h"}, {"entity_id": "light.b", "state": "on", "when": "-1h"}]})
        self.assertEqual(call({"type": "todo/item/subscribe", "entity_id": "todo.c"})[1]["event"]["items"][0]["due"], "2026-11-13")
        fc = call({"type": "weather/subscribe_forecast", "entity_id": "weather.h", "forecast_type": "daily"})[1]["event"]
        self.assertEqual((fc["type"], fc["forecast"][0]["datetime"]), ("daily", "2026-11-13T12:00:00-06:00"))
        self.assertFalse(call({"type": "weather/subscribe_forecast", "entity_id": "weather.h", "forecast_type": "hourly"})[0]["success"])
        cal = call({"type": "calendar/event/subscribe", "entity_id": "calendar.f", "start": H.iso(H.NOW - 86400 * 10),
                    "end": H.iso(H.NOW + 86400 * 10)})[1]["event"]["events"]
        self.assertEqual([(e["summary"], e["all_day"]) for e in cal], [("All day", True)])
        log = call({"type": "logbook/event_stream", "start_time": H.iso(H.NOW - 86400), "entity_ids": ["light.a"]})
        self.assertEqual([e["entity_id"] for e in log[1]["event"]["events"]], ["light.a"])
        self.assertTrue(log[1]["event"]["partial"])
        self.assertEqual(log[2]["event"]["events"], [])

    def test_an_opened_logbook_entry_reads_its_context_and_its_trigger(self):
        self.case({"logbook": [{"entity_id": "binary_sensor.m", "state": "on", "when": "-61m"},
                               {"entity_id": "automation.a", "context_id": "c1", "when": "-60m"},
                               {"entity_id": "light.a", "state": "on", "context_id": "c1", "when": "-59m"},
                               {"name": "Backup", "message": "finished", "when": "-10m"}],
                   "traces": {"c1": {"domain": "automation", "item_id": "17", "run_id": "r1"}}})
        ask = {"type": "logbook/get_events", "start_time": H.iso(H.NOW - 7200)}
        ids = lambda **m: [e.get("entity_id") for e in call(dict(ask, **m))[0]["result"]]
        self.assertEqual(ids(context_id="c1"), ["automation.a", "light.a"])
        self.assertEqual(ids(entity_ids=["binary_sensor.m"], end_time=H.iso(H.NOW - 3600)), ["binary_sensor.m"])
        self.assertEqual(ids(entity_ids=["light.a"], end_time=H.iso(H.NOW - 3600)), [])
        self.assertEqual(call({"type": "trace/contexts"})[0]["result"]["c1"]["run_id"], "r1")
        self.case({})
        self.assertEqual(call({"type": "trace/contexts"})[0]["result"], {})

    def test_a_card_gets_an_entry_without_an_entity_too(self):
        self.case({"logbook": [{"entity_id": "light.b", "state": "on", "when": "-20m"}, {"name": "Backup", "message": "finished", "when": "-10m"}]})
        log = call({"type": "logbook/event_stream", "start_time": H.iso(H.NOW - 7200), "entity_ids": ["light.a"]})
        self.assertEqual([e.get("name") for e in log[1]["event"]["events"]], ["Backup"])

    def test_registries_and_users(self):
        self.case({"entities": [{"ei": "light.a", "pl": "zha", "di": "dev-a", "hn": True}], "devices": [{"id": "dev-a", "name": "A"}],
                   "areas": [{"area_id": "kitchen", "name": "Kitchen"}], "users": [{"id": "u2", "name": "Alex"}]})
        self.assertEqual(H.registry()["entities"][0]["ei"], "light.a")
        self.assertEqual((H.devices()[0]["name"], H.devices()[0]["name_by_user"]), ("A", None))
        self.assertEqual(H.areas()[0]["picture"], None)
        self.assertEqual([u["name"] for u in H.users()], ["Parity", "Alex"])
        self.assertTrue(H.user()["is_admin"])

    def test_labels_are_the_fixtures(self):
        # The History panel's add-target picker lists them (#1736); none without the fixture's.
        self.case({})
        self.assertEqual(H.labels(), [])
        self.case({"labels": [{"label_id": "night", "name": "Night", "description": "Lights at night"}]})
        self.assertEqual([(lb["label_id"], lb["name"], lb["icon"], lb["color"]) for lb in H.labels()], [("night", "Night", None, None)])

    def test_an_entrys_options_are_the_full_entrys_alone(self):
        # A cover's favorite positions live in its entry's options: `config/entity_registry/get` has them,
        # `list_for_display` never lists options, and an entry without `op` has none.
        self.case({"entities": [{"ei": "cover.a", "pl": "zha", "op": {"cover": {"favorite_positions": [10, 50]}}},
                                {"ei": "cover.b", "pl": "zha"}]})
        self.assertNotIn("op", H.registry()["entities"][0])
        full = {e["entity_id"]: e for e in H.registry_full()}
        self.assertEqual(full["cover.a"]["options"], {"cover": {"favorite_positions": [10, 50]}})
        self.assertEqual(full["cover.b"]["options"], {})

    def test_one_entry_and_several_name_their_device_classes_as_home_assistant_does(self):
        # Core's extended_dict (`get`, `get_entries`) has them, as_partial_dict (`list`) doesn't. A vacuum's More Info asks
        # which of its device's sensors are batteries, and then for those states alone.
        self.case({"entities": [{"ei": "vacuum.robot", "pl": "roborock"}, {"ei": "sensor.battery", "pl": "roborock"},
                                {"ei": "sensor.own", "pl": "roborock", "original_device_class": "power", "device_class": "energy"},
                                {"ei": "sensor.stateless", "pl": "roborock"}],
                   "states": {"vacuum.robot": {"state": "docked"},
                              "sensor.battery": {"state": "87", "attributes": {"device_class": "battery"}},
                              "sensor.own": {"state": "3", "attributes": {"device_class": "energy"}}}})
        want = {"vacuum.robot": (None, None), "sensor.battery": (None, "battery"), "sensor.own": ("energy", "power"),
                "sensor.stateless": (None, None)}
        several = call({"type": "config/entity_registry/get_entries", "entity_ids": [*want, "sensor.gone"]})[0]["result"]
        self.assertIsNone(several.pop("sensor.gone"))
        self.assertEqual({eid: (e["device_class"], e["original_device_class"]) for eid, e in several.items()}, want)
        for eid in want:
            self.assertEqual(call({"type": "config/entity_registry/get", "entity_id": eid})[0]["result"], several[eid])
        self.assertFalse(call({"type": "config/entity_registry/get", "entity_id": "sensor.gone"})[0]["success"])
        for entry in call({"type": "config/entity_registry/list"})[0]["result"]:
            self.assertFalse({"device_class", "original_device_class"} & entry.keys())

    def test_rest_history_as_mini_graph_reads_it(self):
        self.case({"states": {"sensor.t": {"state": "21.5", "last_changed": "-5m", "attributes": {"unit_of_measurement": "°C"}}},
                   "history": {"sensor.t": {"steps": [["-2d", "20.0"], ["-3h", "21.0"], ["-5m", "21.5"]]}}})
        start = H.iso(H.NOW - 86400).replace("+00:00", "Z")
        code, body, ctype = H.http_get(f"/api/history/period/{start}", {"filter_entity_id": ["sensor.t"], "minimal_response": [""]})
        rows = json.loads(body)[0]
        self.assertEqual((code, ctype), (200, "application/json"))
        self.assertEqual(rows[0]["entity_id"], "sensor.t")
        self.assertEqual([r["state"] for r in rows], ["20.0", "21.0", "21.5"])
        self.assertNotIn("entity_id", rows[1])

    def test_rest_history_as_apexcharts_reads_it(self):
        # apexcharts-card asks for full state objects (no minimal_response or no_attributes) with
        # significant_changes_only=0, and with skip_initial_state when it extends a cached history.
        self.case({"states": {"sensor.t": {"state": "21.5", "last_changed": "-5m", "attributes": {"unit_of_measurement": "°C"}}},
                   "history": {"sensor.t": {"steps": [["-2d", "20.0"], ["-3h", "21.0"], ["-5m", "21.5"]]}}})
        start = H.iso(H.NOW - 86400).replace("+00:00", "Z")
        q = {"filter_entity_id": ["sensor.t"], "end_time": [H.iso(H.NOW)], "significant_changes_only": ["0"]}
        rows = json.loads(H.http_get(f"/api/history/period/{start}", q)[1])[0]
        self.assertEqual([r["state"] for r in rows], ["20.0", "21.0", "21.5"])
        self.assertTrue(all(r["entity_id"] == "sensor.t" and r["attributes"]["unit_of_measurement"] == "°C"
                            and r["last_updated"] == r["last_changed"] for r in rows))
        self.assertEqual(rows[0]["last_changed"], H.iso(H.NOW - 86400))
        # skip_initial_state leaves out the state held at the start, and keeps every change after it.
        skipped = json.loads(H.http_get(f"/api/history/period/{start}", {**q, "skip_initial_state": [""]})[1])[0]
        self.assertEqual(skipped, rows[1:])
        # An entity with no series whose last change is inside the window keeps that change.
        self.case({"states": {"sensor.u": {"state": "3", "last_changed": "-5m", "attributes": {}}}})
        only = json.loads(H.http_get(f"/api/history/period/{start}", {"filter_entity_id": ["sensor.u"], "skip_initial_state": [""]})[1])[0]
        self.assertEqual([r["state"] for r in only], ["3"])

    def test_a_series_is_the_one_timeline_of_state_history_and_statistics(self):
        # The fixture's own state and time say otherwise: the series wins, for the live state too.
        self.case({"states": {"sensor.p": {"state": "999", "last_changed": "-5h", "attributes": {"state_class": "measurement"}},
                              "climate.c": {"state": "heat", "last_changed": "-1m", "attributes": {"current_temperature": 30}}},
                   "history": {"sensor.p": {"wave": {"min": 1010, "max": 1020, "period": "12h", "step": "10m", "decimals": 1, "quantum": 1}},
                               "climate.c": {"points": [["-5h", "heat", {"current_temperature": 20}], ["-2h", "off", {"current_temperature": 19}],
                                                        ["-1h", "off", {"current_temperature": 18.5}]]}}})
        sts = H.states()
        rows = H.history(["sensor.p"], H.iso(H.NOW - 86400), None)["sensor.p"]
        self.assertEqual((sts["sensor.p"]["state"], sts["sensor.p"]["last_changed"]), (rows[-1]["s"], rows[-1]["lu"]))
        stats = H.statistics(["sensor.p"], H.iso(H.NOW - 3 * 3600), None, "hour", ["max", "min"])["sensor.p"]
        last = stats[-1]
        inside = [float(r["s"]) for r in rows if last["start"] / 1000 <= r["lu"] < last["end"] / 1000]
        self.assertTrue(all(last["min"] <= v <= last["max"] for v in inside))
        c = sts["climate.c"]
        self.assertEqual((c["state"], c["last_changed"], c["last_updated"], c["attributes"]["current_temperature"]),
                         ("off", H.NOW - 7200, H.NOW - 3600, 18.5))
        crow = H.history(["climate.c"], H.iso(H.NOW - 6 * 3600), None, no_attributes=False)["climate.c"]
        self.assertEqual([(r["s"], r["a"]["current_temperature"]) for r in crow], [("heat", 20), ("off", 19), ("off", 18.5)])

    def test_templates_cannot_reach_python(self):
        with self.assertRaises(Exception):
            H.render_template("{{ cycler.__init__.__globals__.os.popen('id').read() }}")

    def test_fixture_files_stay_in_the_fixtures_folder(self):
        H.HOME["fixtures_dir"] = os.path.join(CORPUS, "fixtures")
        code, body, ctype = H.http_get("/local/vitro-harness-fixtures/images/album.png", {})
        self.assertEqual((code, ctype), (200, "image/png"))
        self.assertEqual(H.http_get("/local/vitro-harness-fixtures/../home.json", {})[0], 404)
        self.assertIsNone(H.http_get("/lovelace/0", {}))

    def test_a_cases_own_theme_is_served_beside_the_shared_ones_until_the_next_case(self):
        # #3438: capture.mjs reads the shared themes before any case, and posts a themed case's own with the case.
        shared = {"themes": {"Glass": {"primary-color": "red"}}, "default_theme": "default", "default_dark_theme": None}
        old = H.HOME["themes"]
        H.set_home({"themes": copy.deepcopy(shared)})
        import fakeha
        hub, fakeha.Handler.hub = fakeha.Handler.hub, fakeha.Hub()
        try:
            self.assertEqual(call({"type": "frontend/get_themes"})[0]["result"], shared)
            own = {"Parity case c": {"ha-section-grid-row-height": "64px"}}
            H.http_post("/vitro-parity/case", json.dumps({"id": "c", "fixture": {}, "themes": own}))
            got = call({"type": "frontend/get_themes"})[0]["result"]
            self.assertEqual(got["themes"], {**shared["themes"], **own})
            self.assertEqual(got["default_theme"], "default")
            # The shared themes themselves are untouched, and the next case has none of its own.
            self.assertEqual(H.HOME["themes"], shared)
            H.http_post("/vitro-parity/case", json.dumps({"id": "next", "fixture": {}}))
            self.assertEqual(call({"type": "frontend/get_themes"})[0]["result"], shared)
        finally:
            fakeha.Handler.hub = hub
            H.HOME["themes"] = old

    def test_the_held_instant_a_screen_holds_its_pages_at(self):
        # The device run holds a screen's clocks (POST /vitro-parity/held as each engine's screen begins), and HA's page
        # and each island page ask for it before their first script (GET /api/vitro-parity/held, an island through
        # Vitro's proxy); before that, with null, and once the next case is set, there's none.
        H.HELD["now"] = None
        self.assertEqual(json.loads(H.http_get("/api/vitro-parity/held", {})[1]), {})
        self.assertEqual(H.http_post("/vitro-parity/held", json.dumps({"now": 1794499680000}))[0], 200)
        self.assertEqual(json.loads(H.http_get("/api/vitro-parity/held", {})[1]), {"now": 1794499680000})
        H.http_post("/vitro-parity/held", json.dumps({"now": None}))
        self.assertEqual(json.loads(H.http_get("/api/vitro-parity/held", {})[1]), {})
        import fakeha
        hub, fakeha.Handler.hub = fakeha.Handler.hub, fakeha.Hub()
        try:
            H.http_post("/vitro-parity/held", json.dumps({"now": 1794499680000}))
            H.http_post("/vitro-parity/case", json.dumps({"id": "next", "fixture": {}}))
            self.assertEqual(json.loads(H.http_get("/api/vitro-parity/held", {})[1]), {})
        finally:
            fakeha.Handler.hub = hub
        # Garbage holds nothing.
        for bad in ("x", -5, 0, True):
            H.http_post("/vitro-parity/held", json.dumps({"now": bad}))
            self.assertEqual(json.loads(H.http_get("/api/vitro-parity/held", {})[1]), {}, bad)

    def test_a_screens_stylesheets_are_lovelace_resources_until_the_next_case(self):
        # The device run sends a screen's own stylesheets with its case (a case's `resources`): HA's page and Vitro read
        # them from lovelace/resources, after the cards', as a panel lists them. The next case without any drops them,
        # and the host capture (which adds them to its page itself) sends none.
        import fakeha
        hub, fakeha.Handler.hub = fakeha.Handler.hub, fakeha.Hub()
        try:
            cards = call({"type": "lovelace/resources"})[0]["result"]
            sheet = {"type": "css", "url": "/local/vitro-harness-fixtures/fonts/cardmod.css"}
            H.http_post("/vitro-parity/case", json.dumps({"id": "b000", "fixture": {}, "resources": [sheet]}))
            got = call({"type": "lovelace/resources"})[0]["result"]
            self.assertEqual(got[:len(cards)], cards)
            self.assertEqual(got[len(cards):], [{"id": "vitro-parity-case-0", **sheet}])
            H.http_post("/vitro-parity/case", json.dumps({"id": "b001", "fixture": {}}))
            self.assertEqual(call({"type": "lovelace/resources"})[0]["result"], cards)
            script = {"type": "module", "url": "/local/vitro-harness-fixtures/icons/shapes.js"}
            self.assertEqual(H.case_resources([script]), [{"id": "vitro-parity-case-0", **script}])
            # Only a stylesheet or a script under the fixtures folder.
            for bad in ({"type": "module", "url": sheet["url"]}, {"type": "css", "url": script["url"]}, {"type": "js", "url": script["url"]}, {"type": "css", "url": "/local/x.css"},
                        {"type": "css", "url": "/local/vitro-harness-fixtures/../x.css"},
                        {"type": "css", "url": "/local/vitro-harness-fixtures/a.css?v=1"}, "x"):
                with self.assertRaises(ValueError, msg=bad):
                    H.case_resources([bad])
        finally:
            fakeha.Handler.hub = hub
            H.CASE["resources"] = []

    def test_community_cards_are_pinned(self):
        res = {r["url"].split("/")[2] for r in H._cards.resources(H.CARDS)}
        for name in ("lovelace-mushroom", "lovelace-card-mod", "mini-graph-card", "Bubble-Card", "clock-weather-card"):
            self.assertIn(name, res)
        for c in H.CARDS:
            self.assertIn(c["main"], c["files"])
            self.assertTrue(all(re.fullmatch(r"[0-9a-f]{64}", f["sha256"]) for f in c["files"].values()))
            # A copyleft card is served on demand only: no other case's page loads it.
            self.assertIn(c["license"], ("MIT", "Apache-2.0") if not c.get("on_demand") else ("MIT", "Apache-2.0", "AGPL-3.0"))
        # Better Thermostat UI (#885) is pinned, served at /hacsfiles/, and not a Lovelace resource.
        self.assertIn("better-thermostat-ui-card", {c["name"] for c in H.CARDS})
        self.assertNotIn("better-thermostat-ui-card", res)
        self.assertEqual(H.http_get("/hacsfiles/mini-graph-card/not-pinned.js", {})[0], 404)
        self.assertEqual(H.http_get("/hacsfiles/mini-graph-card/../x.js", {})[0], 404)


# A glob ("input_boolean.house_*", auto-entities' filter) is a pattern, not an id: GLOB reads it whole.
ID = re.compile(r"\b([a-z_]+\.[a-z0-9_]+)\b(?![*?])")
GLOB = re.compile(r"\b([a-z_]+\.[a-z0-9_]*[*?][a-z0-9_*?]*)")
DOMAINS = set(H._domains())


class Conditions(unittest.TestCase):
    """subscribe_condition as core answers it (websocket_api/commands.py, handle_subscribe_condition): checked on the
    served states, and checked again on each change, with an event only when the answer changes. The frontend shows a
    conditional card or row as core last said, so a transition case's reference depends on it."""

    class Hub:
        def __init__(self):
            import threading
            self.lock, self.states, self.conns = threading.Lock(), {}, set()

    class Conn(Conn):
        def __init__(self, hub):
            super().__init__()
            self.hub, self.entity_subs, self.event_subs, self.webrtc = hub, {}, {}, {}
            hub.conns.add(self)

    def setUp(self):
        H.set_home({"now": "2026-11-12T10:08:00", "config": {"time_zone": "America/Chicago"}, "user": {"id": "parity-user", "name": "Parity"}})
        self.hub = self.Hub()
        H.set_case("t", {"states": {"light.lamp": {"state": "on", "attributes": {"brightness": 200}},
                                    "sensor.temp": {"state": "21.5"}}}, self.hub)
        self.c = self.Conn(self.hub)

    def subscribe(self, mid, cond):
        H.HANDLERS["subscribe_condition"](self.c, {"id": mid, "type": "subscribe_condition", "condition": cond})

    def conditions(self):
        """The condition events sent so far, as (subscription id, event)."""
        return [(o["id"], o["event"]) for o in self.c.out if o["type"] == "event" and o["id"] in (1, 2)]

    def test_subscribe_answers_then_sends_the_check_on_the_served_states(self):
        self.subscribe(1, {"condition": "state", "entity_id": "light.lamp", "state": "on"})
        self.assertEqual(self.c.out, [{"id": 1, "type": "result", "success": True, "result": None},
                                      {"id": 1, "type": "event", "event": {"result": True}}])

    def test_subscribe_checks_the_states_after_a_transition_not_the_fixtures(self):
        H.transition({"light.lamp": {"state": "off"}}, self.hub)
        self.subscribe(1, {"condition": "state", "entity_id": "light.lamp", "state": "on"})
        self.assertEqual(self.conditions(), [(1, {"result": False})])

    def test_transition_filters_additions_and_removals_for_each_subscription(self):
        import fakeha
        subscribe = fakeha.HANDLERS["subscribe_entities"]
        subscribe(self.c, {"id": 3, "entity_ids": ["light.lamp", "switch.new"]})
        subscribe(self.c, {"id": 4, "entity_ids": ["sensor.temp"]})
        subscribe(self.c, {"id": 5})
        subscribe(self.c, {"id": 6, "entity_ids": []})

        def events():
            sent = [(o["id"], list(o["event"].get("a", {})), o["event"].get("r", []))
                    for o in self.c.out if o["type"] == "event"]
            self.c.out.clear()
            return sent

        self.assertEqual(events(), [(3, ["light.lamp"], []), (4, ["sensor.temp"], []),
                                    (5, ["light.lamp", "sensor.temp"], []), (6, ["light.lamp", "sensor.temp"], [])])
        H.transition({"light.lamp": None, "switch.new": {"state": "on"}, "sensor.temp": {"state": "22"}}, self.hub)
        self.assertEqual(events(), [(3, ["switch.new"], ["light.lamp"]), (4, ["sensor.temp"], []),
                                    (5, ["switch.new", "sensor.temp"], ["light.lamp"]),
                                    (6, ["switch.new", "sensor.temp"], ["light.lamp"])])
        H.HANDLERS["unsubscribe_events"](self.c, {"id": 7, "subscription": 3})
        H.transition({"switch.new": None}, self.hub)
        self.assertEqual(events(), [(5, [], ["switch.new"]), (6, [], ["switch.new"])])

    def test_a_transition_that_flips_the_condition_sends_the_new_answer(self):
        self.subscribe(1, {"condition": "state", "entity_id": "light.lamp", "state": "on"})
        self.subscribe(2, {"condition": "numeric_state", "entity_id": "sensor.temp", "above": 20})
        self.c.entity_subs[9] = frozenset()
        H.transition({"light.lamp": {"state": "off"}, "sensor.temp": {"state": "unavailable"}}, self.hub)
        self.assertEqual(self.conditions(), [(1, {"result": True}), (2, {"result": True}),
                                             (1, {"result": False}), (2, {"result": False})])
        # as core: the state event first, then the condition's new answer
        kinds = [o["id"] for o in self.c.out if o["type"] == "event"]
        self.assertEqual(kinds[-3:], [9, 1, 2])

    def test_a_transition_that_keeps_the_answer_sends_nothing(self):
        self.subscribe(1, {"condition": "state", "entity_id": "light.lamp", "state": "on"})
        self.subscribe(2, {"condition": "numeric_state", "entity_id": "sensor.temp", "below": 30})
        H.transition({"light.lamp": {"state": "on", "attributes": {"brightness": 50}}, "sensor.temp": {"state": "25"}}, self.hub)
        self.assertEqual(self.conditions(), [(1, {"result": True}), (2, {"result": True})])

    def test_state_not_hides_a_removed_entity_until_it_returns(self):
        state = {"condition": "state", "entity_id": "light.lamp", "state": "unavailable"}
        self.subscribe(1, {"condition": "not", "conditions": [state]})
        H.transition({"light.lamp": None}, self.hub)
        H.transition({"light.lamp": {"state": "on"}}, self.hub)
        first, missing, back = self.conditions()
        self.assertEqual(first, (1, {"result": True}))
        self.assertIn("unknown entity light.lamp", missing[1]["error"])
        self.assertEqual(back, first)

    def test_disabled_checks_are_skipped_even_inside_not(self):
        disabled = {"condition": "state", "entity_id": "light.gone", "state": "on", "enabled": False}
        self.subscribe(1, {"condition": "not", "conditions": [disabled]})
        self.subscribe(2, {"condition": "or", "conditions": [disabled]})
        H.transition({"light.gone": {"state": "on"}}, self.hub)
        self.subscribe(1, {"condition": "and", "conditions": [disabled]})
        self.subscribe(2, disabled)
        self.assertEqual(self.conditions(), [(1, {"result": True}), (2, {"result": False}),
                                             (1, {"result": True}), (2, {"result": None})])

    def test_a_group_reports_each_change_to_its_missing_entities(self):
        checks = [{"condition": "state", "entity_id": name, "state": "on"} for name in ("light.a", "light.b")]
        self.subscribe(1, {"condition": "and", "conditions": checks})
        H.transition({"light.a": {"state": "on"}}, self.hub)
        H.transition({"light.lamp": {"state": "off"}}, self.hub)
        H.transition({"light.b": {"state": "on"}}, self.hub)
        both, remaining, done = self.conditions()
        self.assertIn("unknown entity light.a", both[1]["error"])
        self.assertIn("unknown entity light.b", both[1]["error"])
        self.assertNotIn("light.a", remaining[1]["error"])
        self.assertIn("unknown entity light.b", remaining[1]["error"])
        self.assertEqual(done, (1, {"result": True}))

    def test_missing_entity_in_a_group_only_matters_if_no_other_check_decides_it(self):
        missing = {"condition": "numeric_state", "entity_id": "sensor.gone", "above": 20}
        yes = {"condition": "state", "entity_id": "light.lamp", "state": "on"}
        no = {**yes, "state": "off"}

        def group(kind, sibling, index):
            checks = [sibling]
            checks.insert(index, missing)
            return {"condition": kind, "conditions": checks}

        for kind, decisive, other, result in (("and", no, yes, False), ("or", yes, no, True), ("not", yes, no, False)):
            for index in (0, 1):
                with self.subTest(kind=kind, missing_index=index):
                    self.subscribe(1, group(kind, decisive, index))
                    self.subscribe(2, {"condition": "not", "conditions": [group(kind, other, index)]})
                    decided, unresolved = self.conditions()[-2:]
                    self.assertEqual(decided, (1, {"result": result}))
                    self.assertIn("unknown entity sensor.gone", unresolved[1]["error"])

    def test_missing_entity_in_a_state_check_is_an_error_unless_all_is_already_false(self):
        state = {"condition": "state", "entity_id": ["light.gone", "light.lamp"]}
        self.subscribe(1, {**state, "state": "off"})
        self.subscribe(2, {**state, "match": "any", "state": "on"})
        decided, unresolved = self.conditions()
        self.assertEqual(decided, (1, {"result": False}))
        self.assertIn("unknown entity light.gone", unresolved[1]["error"])

    def test_any_match_does_not_hide_other_missing_entities(self):
        self.subscribe(1, {"condition": "state", "entity_id": ["light.lamp", "light.a", "light.b"],
                           "match": "any", "state": "on"})
        H.transition({"light.a": {"state": "off"}, "light.b": {"state": "on"}}, self.hub)
        missing, back = self.conditions()
        self.assertIn("unknown entity light.a", missing[1]["error"])
        self.assertIn("unknown entity light.b", missing[1]["error"])
        self.assertEqual(back, (1, {"result": True}))

    def test_an_unsubscribed_condition_is_not_checked_again(self):
        self.subscribe(1, {"condition": "state", "entity_id": "light.lamp", "state": "on"})
        H.HANDLERS["unsubscribe_events"](self.c, {"id": 3, "type": "unsubscribe_events", "subscription": 1})
        self.assertEqual(self.c.out[-1], {"id": 3, "type": "result", "success": True, "result": None})
        H.transition({"light.lamp": {"state": "off"}}, self.hub)
        self.assertEqual(self.conditions(), [(1, {"result": True})])

    def test_a_service_call_that_changes_a_state_checks_again(self):
        import fakeha
        fakeha.D = H
        self.subscribe(1, {"condition": "state", "entity_id": "light.lamp", "state": "on"})
        hub = fakeha.Hub.__new__(fakeha.Hub)
        hub.lock, hub.states, hub.conns = self.hub.lock, self.hub.states, self.hub.conns
        self.c.entities_changed = lambda changes: None
        hub.set_state("light.lamp", "off")
        self.assertEqual(self.conditions(), [(1, {"result": True}), (1, {"result": False})])


def need_ffmpeg(test, x264=False):
    """Skip a test that needs ffmpeg (with libx264 if `x264`) where there's none. On CI it fails instead, so a missing
    ffmpeg can't hide an encode regression, unless the scripts job says this change can't reach the still video
    (GW_PARITY_FFMPEG=false: pr.yml installs ffmpeg by the same rule, parity_ffmpeg in tools/ci/changes.py)."""
    import still_video as V
    if V.have_ffmpeg(x264):
        return
    what = "ffmpeg with libx264" if x264 else "ffmpeg"
    if os.environ.get("CI") and os.environ.get("GW_PARITY_FFMPEG") != "false":
        test.fail(f"no {what} on CI: the scripts job's ffmpeg step must run for tools/vitro-parity (pr.yml)")
    test.skipTest(f"no {what} here (CI's scripts job has it)")


class Release(unittest.TestCase):
    """The device run starts the fake again for a case of another HA release (#2882, lib/fakerelease.mjs) and checks
    that the fake it then talks to serves that release: the home's reply says which."""

    def tearDown(self):
        H.HOME["fixtures_dir"] = None

    def test_the_home_reply_names_the_release_the_fake_serves(self):
        import frontend_pin
        status, body, _ = H.http_post("/vitro-parity/home", json.dumps({"now": "2026-11-12T10:08:00", "config": {"time_zone": "America/Chicago"}}))
        self.assertEqual(status, 200)
        doc = json.loads(body)
        self.assertEqual((doc["release"], doc["ha"]), (frontend_pin.release(), frontend_pin.HA_VERSION))
        self.assertIn("now", doc)


class Cameras(unittest.TestCase):
    """A camera shows one still on every path HA's frontend and Vitro take (#1275): its snapshot, its MJPEG stream and
    its HLS stream, so the device run compares the card around one picture instead of two streams' moments."""

    CAM = "camera.clarity_hls_1"
    VIDEO = "camera-still"

    def setUp(self):
        H.set_home({"now": "2026-11-12T10:08:00", "config": {"time_zone": "America/Chicago"}, "fixtures_dir": os.path.join(CORPUS, "fixtures")})
        H.CASE.update(id=None, fixture={})

    def tearDown(self):
        H.HOME["fixtures_dir"] = None

    def with_camera(self):
        H.CASE.update(id="t", fixture={"states": {self.CAM: {"state": "streaming", "attributes": {
            "entity_picture": "/local/vitro-harness-fixtures/images/camera.png"}}}})

    def capabilities(self, cam=None):
        return call({"type": "camera/capabilities", "entity_id": cam or self.CAM})[0]["result"]

    def test_a_camera_is_one_way_hls_unless_its_case_says_otherwise(self):
        # What every camera case's reference recorded before #2880: a case without the key must not move one.
        self.with_camera()
        self.assertEqual(self.capabilities(), {"frontend_stream_types": ["hls"], "two_way_audio": False})

    def test_a_case_gives_its_camera_two_way_audio(self):
        # #2880: HA's dialog and Vitro's sheet offer Talk for a camera whose capabilities say two_way_audio.
        self.with_camera()
        H.CASE["fixture"]["camera_capabilities"] = {self.CAM: {"two_way_audio": True}}
        self.assertEqual(self.capabilities(), {"frontend_stream_types": ["hls"], "two_way_audio": True})
        # Only the camera it names: another keeps HA's default.
        self.assertEqual(self.capabilities("camera.clarity_hls_2"), {"frontend_stream_types": ["hls"], "two_way_audio": False})
        H.CASE["fixture"]["camera_capabilities"] = {self.CAM: {"two_way_audio": False}}
        self.assertEqual(self.capabilities()["two_way_audio"], False)

    @staticmethod
    def read(path):
        with open(path, "rb") as f:
            return f.read()

    def fixture_bytes(self, rel):
        return self.read(os.path.join(CORPUS, "fixtures", rel))

    def video(self):
        import still_video as V
        return V.folder(self.VIDEO)

    def test_the_snapshot_is_the_cameras_fixture_picture(self):
        H.CASE.update(id="t", fixture={"states": {self.CAM: {"state": "streaming", "attributes": {
            "entity_picture": "/local/vitro-harness-fixtures/images/person.png?token=x"}}}})
        self.assertEqual(H.http_get(f"/api/camera_proxy/{self.CAM}", {}), (200, self.fixture_bytes("images/person.png"), "image/png"))

    def test_an_image_entitys_picture_is_its_fixture_picture(self):
        H.CASE.update(id="t", fixture={"states": {"image.door": {"state": "2026-11-12T14:08:00+00:00", "attributes": {
            "entity_picture": "/local/vitro-harness-fixtures/images/album.png"}}}})
        self.assertEqual(H.http_get("/api/image_proxy/image.door", {}), (200, self.fixture_bytes("images/album.png"), "image/png"))

    def test_a_camera_without_a_picture_of_its_own_shows_the_harness_still(self):
        camera = self.fixture_bytes("images/camera.png")
        self.assertEqual(H.http_get(f"/api/camera_proxy/{self.CAM}", {}), (200, camera, "image/png"))
        self.assertEqual(H.http_get("/api/camera_proxy/camera.some%20other", {})[1], camera)
        # A picture outside the fixtures folder isn't served: the harness's still is.
        H.CASE.update(id="t", fixture={"states": {self.CAM: {"attributes": {"entity_picture": "/local/vitro-harness-fixtures/../home.json"}}}})
        self.assertEqual(H.http_get(f"/api/camera_proxy/{self.CAM}", {})[1], camera)

    def test_without_a_fixtures_folder_the_camera_is_claritys(self):
        self.with_camera()
        H.HOME["fixtures_dir"] = None
        self.assertIsNone(H.http_get(f"/api/camera_proxy/{self.CAM}", {}))
        self.assertIsNone(H.camera_mjpeg(self.CAM))
        import camera
        loop, _, size = H.camera_video(self.CAM, "360p")
        self.assertEqual((loop, size), (camera.segments("360p"), None))

    def test_the_mjpeg_stream_is_the_snapshot_again_and_again(self):
        self.with_camera()
        ctype, frames, fps, burst = H.camera_mjpeg(self.CAM)
        self.assertEqual((ctype, frames), ("image/png", [H.camera_still(self.CAM)[0]]))
        self.assertEqual(fps, 1 / H.STILL_MJPEG_INTERVAL_S)     # its cadence: StillStreamCadence
        # Two pictures at once to open (#2938): the host capture's Chromium draws a multipart picture only once the
        # next part has come, so with one it stayed black and "Connecting" for the interval.
        self.assertEqual(burst, 2)

    def test_the_served_stream_sends_its_first_part_at_once_then_one_an_interval(self):
        """fakeha's loop with this home, on a stub clock: the still's first two parts before any wait (#2938: the host
        capture's Chromium draws a multipart picture only once the next part has come), then a whole part after each
        wait of the interval, for as long as the client stays (here, until the stub ends it at the fourth wait, as a
        client gone at its next write would). A stream that stopped writing would leave the client open.

        The stub clock is this thread's alone. `time` is the whole process's, and a fakeha another test served goes on
        sleeping (Hub.ws_seconds): one such sleep taking the fourth wait let this loop run on, up to 124 GB (2026-12-31).
        """
        import io
        import threading
        from unittest import mock
        import fakeha
        self.with_camera()
        still = H.camera_still(self.CAM)[0]
        part = b"--frame\r\nContent-Type: image/png\r\nContent-Length: %d\r\n\r\n" % len(still) + still + b"\r\n"
        writes, waits, clock = [], [], [0.0]
        here, real_sleep, real_clock = threading.current_thread(), fakeha.time.sleep, fakeha.time.monotonic

        class Wire(io.BytesIO):
            def flush(self):  # before each wait, a sleep of another thread's
                other = threading.Thread(target=lambda: fakeha.time.sleep(0))
                other.start()
                other.join()

        class Stub:
            command = "GET"
            wfile = Wire()
            close_connection = False
            def send_response(self, code): writes.append(("status", code))
            def send_header(self, *a): pass
            def end_headers(self): pass
            def send_bytes(self, *a): writes.append(("bytes",) + a)

        def sleep(s):
            if threading.current_thread() is not here:
                return real_sleep(s)
            waits.append((round(s, 6), Stub.wfile.getvalue()))
            if len(waits) == 4:
                raise BrokenPipeError
            clock[0] += s
        hub, fakeha.Handler.hub, d = fakeha.Handler.hub, fakeha.Hub(), fakeha.D
        fakeha.D = H
        try:
            with mock.patch.object(fakeha.time, "sleep", sleep), mock.patch.object(fakeha.time, "monotonic",
                                                                                      lambda: clock[0] if threading.current_thread() is here else real_clock()):
                fakeha.Handler.mjpeg(Stub(), self.CAM)
        finally:
            fakeha.Handler.hub, fakeha.D = hub, d
        self.assertEqual(writes, [("status", 200)])
        # Before the n-th wait, n + 1 whole parts: the first two went out before any wait, and one more after each.
        self.assertEqual([sent for _, sent in waits], [part * n for n in range(2, 6)])
        self.assertEqual([w for w, _ in waits], [H.STILL_MJPEG_INTERVAL_S] * 4)

    def test_an_unknown_cameras_mjpeg_stream_is_not_found(self):
        # HA answers 404 for a camera it doesn't have; fakeha does when the hook gives nothing.
        self.with_camera()
        self.assertIsNone(H.camera_mjpeg("camera.not_in_this_case"))

    def test_the_still_videos_segments_are_an_idr_then_skipped_p_frames(self):
        # Each 1 s segment opens with an IDR at one quantizer, and its P-frames are coded at 51, every block skipped, so
        # each decodes to the IDR's pixels. Not every frame an IDR: Android's software decoder never put out a frame of
        # that (#2880).
        import still_video as V
        a = V.args("still.png")
        self.assertEqual(V.gop(), 15)
        self.assertEqual(a[a.index("-x264-params") + 1], "threads=1:zones=1,14,q=51/16,29,q=51/31,44,q=51/46,59,q=51")
        for flag in (["-loop", "1"], ["-i", "still.png"], ["-c:v", "libx264"], ["-profile:v", "main"], ["-level:v", "3.1"],
                     ["-g", "15"], ["-keyint_min", "15"], ["-qp", "18"], ["-bf", "0"], ["-hls_segment_type", "fmp4"],
                     ["-hls_time", "1"], ["-threads", "1"], ["-fflags", "+bitexact"], ["-flags:v", "+bitexact"],
                     ["-hls_segment_filename", "seg%03d.m4s"], ["-colorspace", "smpte170m"], ["-color_primaries", "smpte170m"],
                     ["-color_trc", "smpte170m"], ["-color_range", "tv"]):
            self.assertTrue(any(a[i:i + 2] == flag for i in range(len(a))), flag)
        self.assertIn("out_color_matrix=bt601:out_range=tv", a[a.index("-vf") + 1])
        self.assertNotIn("testsrc", " ".join(a))
        self.assertNotIn("-b:v", a)                 # no bitrate control: it would code the same picture differently

    def test_the_hls_stream_is_the_committed_video_at_its_own_size(self):
        import hashlib
        import camera
        import still_video as V
        loop, folder, size = H.camera_video(self.CAM, "360p")
        source = V.committed(self.VIDEO)
        self.assertEqual((loop, folder(), size), (H.STILL_LOOP_S, self.video(), "512x288"))
        self.assertEqual(source["sha256"], hashlib.sha256(self.fixture_bytes("images/camera.png")).hexdigest())
        self.assertEqual((source["loop_s"], source["fps"]), (V.LOOP_S, camera.FPS))
        self.assertEqual(V.LOOP_S, H.STILL_LOOP_S)
        self.assertEqual(sorted(os.listdir(self.video())), sorted(V.FILES + ["source.json"]))

    def test_a_still_with_no_committed_video_says_so(self):
        import camera
        H.CASE.update(id="t", fixture={"states": {self.CAM: {"attributes": {
            "entity_picture": "/local/vitro-harness-fixtures/images/person.png"}}}})
        loop, folder, size = H.camera_video(self.CAM, "360p")
        self.assertEqual((loop, size), (H.STILL_LOOP_S, None))
        with self.assertRaisesRegex(camera.Unavailable, "still_video.py"):
            folder()

    def test_over_http_every_path_serves_the_one_still(self):
        import threading
        import urllib.error
        import urllib.request
        import fakeha
        self.with_camera()
        srv = fakeha.serve(0, harness=False, home=H)
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        self.addCleanup(srv.server_close)
        self.addCleanup(srv.shutdown)
        base = f"http://127.0.0.1:{srv.server_address[1]}"
        still = self.fixture_bytes("images/camera.png")
        with urllib.request.urlopen(f"{base}/api/camera_proxy/{self.CAM}", timeout=10) as r:
            self.assertEqual(r.read(), still)
        # MJPEG: its first part at once, the snapshot's bytes with its type (the next comes STILL_MJPEG_INTERVAL_S
        # later: test_the_served_stream_sends_its_first_part_at_once_then_one_an_interval); a camera the case doesn't
        # have is a 404.
        import http.client
        conn = http.client.HTTPConnection("127.0.0.1", srv.server_address[1], timeout=5)
        self.addCleanup(conn.close)
        conn.request("GET", f"/api/camera_proxy_stream/{self.CAM}")
        with conn.getresponse() as r:
            self.assertEqual(r.status, 200)
            self.assertIn("multipart/x-mixed-replace", r.headers["Content-Type"])
            self.assertEqual(r.readline(), b"--frame\r\n")
            head = {}
            while (line := r.readline()) != b"\r\n":
                k, v = line.decode().split(":", 1)
                head[k.strip().lower()] = v.strip()
            self.assertEqual(head["content-type"], "image/png")
            self.assertEqual(r.read(int(head["content-length"])), still)
            self.assertEqual(r.readline(), b"\r\n")
        with self.assertRaises(urllib.error.HTTPError) as e:
            urllib.request.urlopen(f"{base}/api/camera_proxy_stream/camera.not_in_this_case", timeout=10)
        self.assertEqual(e.exception.code, 404)
        # HLS: a stream as camera/stream starts it, its segments already made; the master playlist names the still's
        # size, and the playlist wraps at the still's loop.
        token = fakeha.Handler.hub.new_stream(self.CAM)
        fakeha.Handler.hub.cam_streams[token]["t0"] -= 7
        with urllib.request.urlopen(f"{base}/api/hls/{token}/master_playlist.m3u8", timeout=10) as r:
            self.assertIn('CODECS="avc1.4d401f",RESOLUTION=512x288,', r.read().decode())
        with urllib.request.urlopen(f"{base}/api/hls/{token}/playlist.m3u8", timeout=10) as r:
            playlist = r.read().decode()
        self.assertIn("segment/4.m4s", playlist)
        self.assertEqual(playlist.count("#EXT-X-DISCONTINUITY\n"), 1)
        # The committed files as they are: segment 4 is segment 0 again.
        for name, f in [("init.mp4", "init.mp4")] + [(f"segment/{n}.m4s", f"seg{n % H.STILL_LOOP_S:03d}.m4s") for n in range(6)]:
            with urllib.request.urlopen(f"{base}/api/hls/{token}/{name}", timeout=10) as r:
                self.assertEqual(r.read(), self.read(os.path.join(self.video(), f)), name)

    def test_the_still_videos_width_is_a_multiple_of_64_in_the_pictures_shape(self):
        # GeckoView on the API 29 emulator drew camera.png's 480 px width about 7% too wide; at 512 x 288 it lines up.
        import still_video as V
        self.assertIn("scale=ceil(iw/64)*64:-2:", V.args("still.png")[V.args("still.png").index("-vf") + 1])
        self.assertEqual(V.size(480, 270), (512, 288))
        self.assertEqual(V.size(512, 288), (512, 288))
        self.assertEqual(V.size(100, 75), (128, 96))
        for w, h in [(480, 270), (640, 480), (333, 201), (1, 1)]:
            vw, vh = V.size(w, h)
            self.assertEqual((vw % 64, vh % 2), (0, 0), (w, h))
            self.assertLess(abs(vh / vw - h / w), 2 / vw, (w, h))
        picture = os.path.join(V.FIXTURES, V.STILLS[self.VIDEO])
        self.assertEqual(V.committed(self.VIDEO)["size"], "%dx%d" % V.size(*V.png_size(picture)))
        self.assertEqual(V.committed(self.VIDEO)["size"], "512x288")

    def test_the_committed_still_video_decodes_to_one_picture(self):
        # Every frame of the loop decodes to the same pixels, the ones source.json records (their SHA-256), in H.264 main at level 3.1
        # (fakeha's avc1.4d401f) with BT.601 limited-range tags.
        import subprocess
        import camera
        import still_video as V
        need_ffmpeg(self)
        source = V.committed(self.VIDEO)
        hashes = V.frame_hashes(self.video())
        self.assertEqual(len(hashes), source["loop_s"] * camera.FPS)
        self.assertEqual(set(hashes), {source["frame_sha256"]})
        data = self.read(os.path.join(self.video(), "init.mp4")) + self.read(os.path.join(self.video(), "seg000.m4s"))
        probe = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v", "-show_streams", "-of", "json", "-"],
                               input=data, capture_output=True, check=True).stdout
        s = json.loads(probe)["streams"][0]
        keys = ("codec_name", "profile", "level", "pix_fmt", "color_range", "color_space", "color_transfer", "color_primaries")
        self.assertEqual({k: s.get(k) for k in keys},
                         {"codec_name": "h264", "profile": "Main", "level": 31, "pix_fmt": "yuv420p", "color_range": "tv",
                          "color_space": "smpte170m", "color_transfer": "smpte170m", "color_primaries": "smpte170m"})
        self.assertEqual(f"{s['width']}x{s['height']}", source["size"])

    def test_the_committed_still_video_is_what_still_video_py_makes(self):
        # Made again with ffmpeg, the committed video is the same bytes. x264 writes its version into the stream, so that
        # holds only with the x264 it was made with (CI's ubuntu-24.04 packages): with another one here, the test skips;
        # on CI it fails, as the video must then be made again.
        import still_video as V
        need_ffmpeg(self, x264=True)
        diffs, made = V.check(self.VIDEO)
        want = V.committed(self.VIDEO)["x264"]
        if made["x264"] != want:
            msg = f"this x264 is {made['x264']!r}, the video was made with {want!r}: run tools/vitro-parity/still_video.py"
            if os.environ.get("CI"):
                self.fail(msg)
            self.skipTest(msg)
        self.assertEqual(diffs, [])


class StillVideoVp9(unittest.TestCase):
    """The host capture's browser (Playwright's HeadlessChrome) has no H.264: it gets a VP9 rendition of the same still,
    and the device keeps H.264 (#2943). One HLS variant a side, chosen by the home the capture posts (`stream_codec`):
    HA's ha-hls-player sends a one-variant master straight to its media playlist, so the device's path doesn't change."""

    CAM = "camera.clarity_hls_1"
    VIDEO = "camera-still-vp9"

    def setUp(self):
        H.set_home({"now": "2026-11-12T10:08:00", "config": {"time_zone": "America/Chicago"}, "fixtures_dir": os.path.join(CORPUS, "fixtures")})
        H.CASE.update(id="t", fixture={"states": {self.CAM: {"state": "streaming", "attributes": {
            "entity_picture": "/local/vitro-harness-fixtures/images/camera.png"}}}})

    def tearDown(self):
        H.HOME["fixtures_dir"] = None
        H.HOME.pop("stream_codec", None)

    def test_the_vp9_rendition_is_coded_as_the_h264_one_is(self):
        # One quantizer, one thread, bitexact, the same scale and BT.601 tags and the same fMP4 HLS layout as the H.264
        # video. Every frame a key frame: the IDR-then-P segments (#2880) are for Android's decoder, which never gets VP9.
        import still_video as V
        a = V.args("still.png", "vp9")
        for flag in (["-c:v", "libvpx-vp9"], ["-g", "1"], ["-keyint_min", "1"], ["-b:v", "0"], ["-qmin", "10"], ["-qmax", "10"],
                     ["-threads", "1"], ["-row-mt", "0"], ["-tile-columns", "0"], ["-frame-parallel", "0"], ["-lag-in-frames", "0"],
                     ["-auto-alt-ref", "0"], ["-fflags", "+bitexact"], ["-flags:v", "+bitexact"], ["-hls_segment_type", "fmp4"],
                     ["-hls_time", "1"], ["-hls_segment_filename", "seg%03d.m4s"], ["-colorspace", "smpte170m"], ["-color_range", "tv"]):
            self.assertTrue(any(a[i:i + 2] == flag for i in range(len(a))), flag)
        self.assertEqual(a[a.index("-vf") + 1], V.args("still.png")[V.args("still.png").index("-vf") + 1])
        self.assertNotIn("libx264", a)
        self.assertEqual(V.args("still.png"), V.args("still.png", "h264"))
        self.assertEqual(V.CODECS[self.VIDEO], "vp9")
        self.assertEqual(V.STILLS[self.VIDEO], V.STILLS["camera-still"])

    def test_the_committed_vp9_video_decodes_to_one_picture_close_to_the_h264_ones(self):
        # The same picture as the H.264 rendition, within a stated tolerance: YUV PSNR at least 50 dB and SSIM at least
        # 0.995 (made on METIS: 53.1 dB, 0.997), every frame one picture, VP9 profile 0 at the still's size.
        import camera
        import still_video as V
        need_ffmpeg(self)
        source = V.committed(self.VIDEO)
        self.assertEqual((source["codec"], source["codecs"], source["size"]), ("vp9", "vp09.00.21.08", "512x288"))
        hashes = V.frame_hashes(V.folder(self.VIDEO))
        self.assertEqual(len(hashes), source["loop_s"] * camera.FPS)
        self.assertEqual(set(hashes), {source["frame_sha256"]})
        s = V.stream_info(V.folder(self.VIDEO))
        self.assertEqual((s["codec_name"], s["profile"], s["pix_fmt"], s.get("color_range"), s.get("color_space")),
                         ("vp9", "Profile 0", "yuv420p", "tv", "smpte170m"))
        psnr, ssim = V.likeness(V.folder(self.VIDEO), V.folder("camera-still"))
        self.assertGreaterEqual(psnr, 50.0)
        self.assertGreaterEqual(ssim, 0.995)

    def test_the_committed_vp9_video_is_what_still_video_py_makes(self):
        # As the H.264 one: byte for byte with the libvpx it was made with (source.json's `libvpx`, CI's ubuntu-24.04
        # packages); with another one here the test skips, on CI it fails, as the video must then be made again.
        import still_video as V
        need_ffmpeg(self)
        diffs, made = V.check(self.VIDEO)
        want = V.committed(self.VIDEO)["libvpx"]
        if made["libvpx"] != want:
            msg = f"this libvpx is {made['libvpx']!r}, the video was made with {want!r}: run tools/vitro-parity/still_video.py"
            if os.environ.get("CI"):
                self.fail(msg)
            self.skipTest(msg)
        self.assertEqual(diffs, [])

    def test_check_reports_a_byte_that_differs(self):
        # --check compares every file and source.json's record (the pass/fail of the test above). Against a video this
        # libvpx just made, not the committed one, so the one byte is all that differs whichever libvpx is here.
        import still_video as V
        need_ffmpeg(self)
        if not V.libvpx_version():
            self.skipTest("no libvpx-vp9 in this ffmpeg")
        import shutil
        import tempfile
        tmp = tempfile.mkdtemp(prefix="gw-vp9-")
        self.addCleanup(shutil.rmtree, tmp, True)
        os.mkdir(os.path.join(tmp, self.VIDEO))
        V.make(os.path.join(V.FIXTURES, V.STILLS[self.VIDEO]), os.path.join(tmp, self.VIDEO), "vp9")
        with open(os.path.join(tmp, self.VIDEO, "seg002.m4s"), "r+b") as f:
            f.seek(-1, 2)
            last = f.read(1)
            f.seek(-1, 2)
            f.write(bytes([last[0] ^ 1]))
        with mock.patch.object(V, "folder", lambda name: os.path.join(tmp, name)):
            diffs, _ = V.check(self.VIDEO)
        self.assertEqual(diffs, ["seg002.m4s differs"])

    def test_a_codec_still_video_cant_make_is_refused_before_ffmpeg_runs(self):
        # Anything but h264 or vp9 would be coded as H.264 and recorded as one (#2943 review).
        import still_video as V
        with mock.patch.object(V.subprocess, "run", side_effect=AssertionError("ffmpeg ran")):
            with self.assertRaisesRegex(ValueError, "'av1'.*h264, vp9"):
                V.make(os.path.join(V.FIXTURES, V.STILLS[self.VIDEO]), "unused", "av1")

    def test_the_host_capture_gets_vp9_and_every_other_client_h264(self):
        import still_video as V
        loop, folder, size = H.camera_video(self.CAM, "360p")
        self.assertEqual((folder(), H.camera_codecs(self.CAM)), (V.folder("camera-still"), "avc1.4d401f"))
        H.set_home({"stream_codec": "vp9"})
        loop, folder, size = H.camera_video(self.CAM, "360p")
        self.assertEqual((loop, folder(), size), (H.STILL_LOOP_S, V.folder(self.VIDEO), "512x288"))
        self.assertEqual(H.camera_codecs(self.CAM), "vp09.00.21.08")
        # Only a codec the corpus has a video in: anything else is H.264, as without the field.
        H.set_home({"stream_codec": "av1"})
        self.assertEqual((H.camera_video(self.CAM, "360p")[1](), H.camera_codecs(self.CAM)), (V.folder("camera-still"), "avc1.4d401f"))


PLAYER_KT = os.path.join(ROOT, "engines", "engine-vitro", "src", "main", "java", "dev", "glassworks", "engine", "vitro", "net", "MjpegStreamPlayer.kt")
RUN_KT = os.path.join(ROOT, "engines", "engine-vitro", "src", "androidTest", "java", "dev", "glassworks", "engine", "vitro", "device", "DeviceParityRun.kt")


def kotlin_number(path, pattern):
    """The number [pattern]'s group matches in the Kotlin source at [path] (`15_000L` reads 15000)."""
    with open(path, encoding="utf-8") as f:
        m = re.search(pattern, f.read())
    if not m:
        raise AssertionError(f"{os.path.basename(path)} no longer says {pattern!r}: read the constant again")
    return int(m.group(1).replace("_", ""))


class StillStreamCadence(unittest.TestCase):
    """The still's MJPEG parts, one each STILL_MJPEG_INTERVAL_S (#2862). GeckoView repaints every part, and at a
    non-integer scale it repaints an identical part a few pixels differently: on METIS (2026-12-16) every camera More
    Info case at narrow and compact had 3 parts land between each pair of the device run's 16 screenshots and never
    settled, and with one part the compact still settled. Read from source, so neither side can move alone: the
    interval leaves the settle loop the rounds it needs without a part, and Vitro's player a part before it drops."""

    # The longest settle round past its gap that the device run took on METIS (2026-12-16, the dialog's 1620x8100
    # screen): its two frozen probes and its screenshot.
    ROUND_PAST_GAP_S = 3.2
    # A part's way to the panel through adb reverse (#2862 review: no less than 2 s).
    HEADROOM_S = 2.0

    def test_vitros_player_gets_a_part_before_it_drops_the_stream(self):
        no_frame = kotlin_number(PLAYER_KT, r"const val NO_FRAME_MS = ([\d_]+)L")
        read_timeout = kotlin_number(PLAYER_KT, r"const val READ_TIMEOUT_MS = ([\d_]+)")
        self.assertLessEqual(H.STILL_MJPEG_INTERVAL_S + self.HEADROOM_S, min(no_frame, read_timeout) / 1000)

    def test_no_part_lands_in_a_settle(self):
        # A web page settles on `need` matching screenshots after the first one past a part: need + 1 rounds, the
        # first of which can start up to a round after the part.
        need = kotlin_number(RUN_KT, r"val need = if \(webSurface\(\)\) (\d+) else")
        gap = kotlin_number(RUN_KT, r"val gap = if \(webSurface\(\)\) (\d+)L else") / 1000
        self.assertGreaterEqual(H.STILL_MJPEG_INTERVAL_S, (need + 1) * (gap + self.ROUND_PAST_GAP_S))


SERVICE_NAME = re.compile(r"^[a-z0-9_]+\.[a-z0-9_]+$")


def without_action_names(v):
    """[v] without its actions' literal service names (`perform_action: light.turn_on`, or a picture-elements service
    button's `action: light.turn_off`): a service is no entity. An action type (`action: more-info`) has no dot, so it
    never reads as one. A template there (button-card's `[[[ … ]]]`) stays, with the entities it reads."""
    if isinstance(v, dict):
        return {k: without_action_names(x) for k, x in v.items()
                if not (k in ("perform_action", "service", "action") and isinstance(x, str) and SERVICE_NAME.match(x))}
    if isinstance(v, list):
        return [without_action_names(x) for x in v]
    return v


class ActionNamesTest(unittest.TestCase):
    def test_a_literal_service_is_no_entity_and_a_templates_entities_stay(self):
        card = {"tap_action": {"perform_action": "light.turn_on", "service": "light.toggle"},
                "hold_action": {"service": "[[[ return states['light.kitchen'].state === 'on' ? 'light.turn_off' : 'light.turn_on'; ]]]"}}
        named = set(ID.findall(json.dumps(without_action_names(card))))
        self.assertEqual(without_action_names(card)["tap_action"], {})
        self.assertIn("light.kitchen", named)
        # A service button's `action` is a service too; an action type stays (it names no entity).
        button = {"type": "service-button", "action": "light.turn_off", "tap_action": {"action": "more-info"}}
        self.assertEqual(without_action_names(button), {"type": "service-button", "tap_action": {"action": "more-info"}})


class Corpus(unittest.TestCase):
    """The committed corpus: each case's fixture serves what its card shows, and is made up."""

    def cases(self):
        d = os.path.join(CORPUS, "corpus")
        for f in sorted(os.listdir(d)):
            if f.endswith(".json"):
                with open(os.path.join(d, f)) as fh:
                    yield f[:-5], json.load(fh)

    def test_every_case_has_a_fixture_with_the_entities_its_card_names(self):
        # An entity whose object id starts with "missing" is one HA doesn't have, on purpose (HA's "Entity not found").
        missing = []
        for cid, doc in self.cases():
            fx = doc.get("fixture")
            if not isinstance(fx, dict):
                missing.append(f"{cid}: no fixture")
                continue
            # An action's name (`perform_action: light.turn_on`, the Lights panel's heading badges) is a service, no entity.
            # A panel case (`panel`, #1736) names its entities in its URL: decoded, as its page reads them.
            subject = doc.get("card") or doc.get("view_config") or urllib.parse.unquote(doc.get("panel") or "")
            named = {m for m in ID.findall(json.dumps(without_action_names(subject))) if m.split(".")[0] in DOMAINS and not m.startswith("sun.") and not m.split(".", 1)[1].startswith("missing")}
            named = {m for m in named if not re.match(r"^(todo|calendar|person)\.(item|event)", m)}
            # A transition case (transitions.py): its states before, then its change; what it expects is the state after.
            change = (doc.get("transition") or {}).get("states") or {}
            fx = dict(fx, states={k: v for k, v in dict(fx.get("states") or {}, **change).items() if v is not None})
            named -= {k for k, v in change.items() if v is None} | {k for k in change if k not in (doc["fixture"].get("states") or {})}
            # A state change (`before`): an entity only its first states have is removed by the change, on purpose.
            named -= set((doc.get("before") or {}).get("states") or {})
            for e in sorted(named - set(fx.get("states") or {})):
                missing.append(f"{cid}: {e} has no state")
            # A panel's charts span the URL's own dates: each entity it names has a series there, fixed at NOW, so its
            # reference doesn't move with the clock.
            if (doc.get("panel") or "").split("?")[0] == "/history":
                for e in sorted(named - set(fx.get("history") or {})):
                    missing.append(f"{cid}: the panel's {e} has no history series")
            # A glob of a domain the fake serves must match at least one of the case's states.
            card_text = json.dumps(doc.get("card") or doc.get("view_config"))
            for g in sorted({g for g in GLOB.findall(card_text) if g.split(".")[0] in DOMAINS}):
                if not fnmatch.filter(fx.get("states") or {}, g):
                    missing.append(f"{cid}: {g} matches no state")
            for e in sorted(set(doc.get("expect") or {}) - set(fx.get("states") or {})):
                missing.append(f"{cid}: expects {e}, which has no state")
            for e, want in (doc.get("expect") or {}).items():
                # `expect` names a served state that doesn't move with the clock ("on"); an "@" time is served
                # resolved, so neither this check nor capture's (unmetExpectations) could ever match it. A literal
                # state that merely starts with "@" ("@standby") is served as written and compared as any other.
                if H.resolve_state(want) != want:
                    missing.append(f"{cid}: expects {e} {want}: a time marker, not a state HA serves")
                    continue
                got = (fx.get("states") or {}).get(e, {}).get("state")
                if got is not None and got != want:
                    missing.append(f"{cid}: expects {e} {want}, the fixture says {got}")
        self.assertEqual(missing, [])

    def test_every_cases_language_has_ha_cores_texts_in_each_release(self):
        # A case in a language hacore.py doesn't take gets HA core's English state words and attribute names in that
        # language's frontend, which HA never shows. Each release's committed hacore-<version>.json has every one of them.
        import frontend_pin
        import hacore
        wrong = []
        for cid, doc in self.cases():
            lang = (((doc.get("fixture") or {}).get("user_data") or {}).get("language") or {}).get("language")
            if lang and lang != "en" and lang not in hacore.LANGUAGES:
                wrong.append(f"{cid}: {lang} isn't in hacore.py's LANGUAGES")
        for release, (_, _, core) in sorted(frontend_pin.RELEASES.items()):
            with open(os.path.join(HERE, "..", f"hacore-{core}.json"), encoding="utf-8") as fh:
                localized = json.load(fh)["localized"]
            for lang in hacore.LANGUAGES:
                if not localized.get(lang):
                    wrong.append(f"hacore-{core}.json has no {lang} texts: rerun hacore.py for {release}")
        self.assertEqual(wrong, [])

    def test_every_camera_shows_a_drawn_still(self):
        # A camera's every path serves its fixture picture (fakehome.camera_still, #1275): one fixture_images.py draws,
        # so the still is made up and both engines draw that one picture.
        wrong = []
        for cid, doc in self.cases():
            for eid, st in ((doc.get("fixture") or {}).get("states") or {}).items():
                if not eid.startswith("camera."):
                    continue
                pic = str((st.get("attributes") or {}).get("entity_picture") or "").split("?")[0]
                if not pic.startswith(H.FIXTURE_PREFIX + "images/") or not os.path.isfile(os.path.join(CORPUS, "fixtures", pic[len(H.FIXTURE_PREFIX):])):
                    wrong.append(f"{cid}: {eid} has no drawn still ({pic or 'no entity_picture'})")
                    continue
                # ... and a committed HLS video of it (still_video.py), so the device job's fake never needs ffmpeg.
                with open(os.path.join(CORPUS, "fixtures", pic[len(H.FIXTURE_PREFIX):]), "rb") as f:
                    data = f.read()
                fixtures, H.HOME["fixtures_dir"] = H.HOME.get("fixtures_dir"), os.path.join(CORPUS, "fixtures")
                try:
                    H.still_video(data)
                except Exception as e:
                    wrong.append(f"{cid}: {eid}: {e}")
                finally:
                    H.HOME["fixtures_dir"] = fixtures
        self.assertEqual(wrong, [])

    def test_no_cameras_still_is_one_flat_fill(self):
        # The device run takes a camera dialog's stream box as unpainted while it is one fill on the screenshot, every
        # pixel within 24 of the first, red, green and blue summed (ScreenReadiness.streamUnpainted, #2846). Each still
        # a case's camera shows (its drawn picture, else the harness's) must then have more in it than one fill, or its
        # screen would end as not ready.
        import struct
        import zlib

        def rgb(path):
            # fixture_images.png's own format: 8-bit RGB, one IDAT, filter 0 on every row.
            with open(path, "rb") as f:
                data = f.read()
            w, h, depth, kind = struct.unpack(">IIBB", data[16:26])
            self.assertEqual((depth, kind), (8, 2), path)
            raw = zlib.decompress(data[data.index(b"IDAT") + 4:data.index(b"IEND") - 8])
            rows = [raw[y * (3 * w + 1):(y + 1) * (3 * w + 1)] for y in range(h)]
            self.assertTrue(all(r[0] == 0 for r in rows), path)
            return [tuple(r[1 + 3 * x:4 + 3 * x]) for r in rows for x in range(w)]

        flat = []
        stills = set()
        for _cid, doc in self.cases():
            for eid, st in ((doc.get("fixture") or {}).get("states") or {}).items():
                if eid.startswith("camera."):
                    pic = str((st.get("attributes") or {}).get("entity_picture") or "").split("?")[0]
                    stills.add(pic[len(H.FIXTURE_PREFIX):] if pic.startswith(H.FIXTURE_PREFIX) else H.CAMERA_STILL)
        for rel in sorted(stills | {H.CAMERA_STILL}):
            px = rgb(os.path.join(CORPUS, "fixtures", rel))
            first = px[0]
            if all(sum(abs(a - b) for a, b in zip(p, first)) <= 24 for p in px):
                flat.append(rel)
        self.assertEqual(flat, [])

    # The device run draws each case on an emulator whose clock is set back to the fake's instant every 20 s, and takes
    # HA's capture and Vitro's a few seconds apart. A card that shows an active timer's time left ("12:34") or the
    # seconds of a clock reads that clock, so its text would move between the two captures and the case would be
    # "unsettled". The run holds both sides' clocks at the instant for every case (lib/batches.mjs holdsClock), so an
    # active timer counts down nowhere, unless its case keeps the running clock (`"freeze_clock": false`).
    def test_no_active_timer_runs_on_a_live_clock(self):
        counting = []
        for cid, doc in self.cases():
            if doc.get("freeze_clock") is not False:
                continue
            states = dict((doc.get("fixture") or {}).get("states") or {}, **((doc.get("transition") or {}).get("states") or {}))
            for eid, st in states.items():
                if st and eid.startswith("timer.") and st.get("state") == "active":
                    counting.append(f"{cid}: {eid} is active on the running clock: its time left counts down between HA's "
                                    "capture and Vitro's. Hold the case's clock, or pause the timer as heading-badges-options does")
        self.assertEqual(counting, [])

    def test_the_heading_badges_options_timer_is_paused_with_a_fixed_time_left(self):
        doc = dict(self.cases())["heading-badges-options"]
        timer = doc["fixture"]["states"]["timer.laundry"]
        # HA's own paused timer: `remaining` holds the time left and `finishes_at` is gone (`Timer.async_pause` clears
        # `_end`), so HA's page and Vitro both read "12:34 (Paused)" whatever second each capture lands in.
        self.assertEqual(timer["state"], "paused")
        self.assertEqual(timer["attributes"]["remaining"], "0:12:34")
        self.assertNotIn("finishes_at", timer["attributes"])
        self.assertEqual(doc["expect"]["timer.laundry"], "paused")
        H.set_home(load(os.path.join(CORPUS, "home.json")))
        H.CASE.update(id="heading-badges-options", fixture=doc["fixture"])
        served = H.states()["timer.laundry"]
        self.assertEqual((served["state"], served["attributes"]["remaining"]), ("paused", "0:12:34"))
        self.assertNotIn("finishes_at", served["attributes"])
        # The badge is one of the card's four, and it keeps its own option: the icon hidden.
        timer_badge = [b for b in doc["card"]["badges"] if b["entity"] == "timer.laundry"]
        self.assertEqual(timer_badge, [{"type": "entity", "entity": "timer.laundry", "show_icon": False}])

    def test_the_fixtures_times_and_series_resolve(self):
        H.set_home(load(os.path.join(CORPUS, "home.json")))
        for cid, doc in self.cases():
            H.CASE.update(id=cid, fixture=doc["fixture"])
            sts = H.states()
            for eid in (doc["fixture"].get("history") or {}):
                self.assertTrue(H.history([eid], H.iso(H.NOW - 7 * 86400), None).get(eid), f"{cid}: {eid} has no history")
            self.assertEqual(set(sts), set(doc["fixture"].get("states") or {}))

    def test_each_fixture_is_on_one_timeline(self):
        """A state with a history series says what the series says at now (fakehome.py sync writes it)."""
        self.assertEqual(H.sync_fixtures(CORPUS, check=True), [], "run: python3 tools/vitro-parity/fakehome.py sync")

    def test_each_reference_holds_what_its_fixture_serves(self):
        """A fixture edited without a new capture is caught here, with no browser: each committed reference's states
        and recorded WebSocket answers are what the fake serves for that fixture now."""
        H.set_home(load(os.path.join(CORPUS, "home.json")))
        cases = dict(self.cases())
        stale = []
        release = os.environ.get("GW_VITRO_PARITY_HA")
        self.addCleanup(lambda: os.environ.pop("GW_VITRO_PARITY_HA", None) if release is None
                        else os.environ.__setitem__("GW_VITRO_PARITY_HA", release))
        refs = os.path.join(CORPUS, "refs")
        for frame in sorted(os.listdir(refs)):
            if not os.path.isdir(os.path.join(refs, frame)):
                continue
            for f in sorted(os.listdir(os.path.join(refs, frame))):
                cid = f[:-5]
                if not f.endswith(".json") or cid not in cases:
                    continue
                ref = load(os.path.join(refs, frame, f))
                fx = cases[cid]["fixture"]
                release_key = cases[cid].get("ha") or H._frontend.DEFAULT
                if not H.oracle_patches.fresh(H.ORACLES, fx, H._frontend.RELEASES[release_key][0], ref):
                    stale.append(f"{frame}/{cid}: frontend patch changed, recapture this case")
                change = (cases[cid].get("transition") or {}).get("states")
                if change:
                    # a transition case's reference holds the states after its change (fakehome.transition)
                    sts = {k: v for k, v in dict(fx.get("states") or {}, **change).items() if v is not None}
                    fx = dict(fx, states={k: dict(v, last_changed=v.get("last_changed", -60)) for k, v in sts.items()})
                H.CASE.update(id=cid, fixture=fx)
                # The fake answers as the release that drew the reference (a case's `ha`, else the default).
                os.environ["GW_VITRO_PARITY_HA"] = release_key
                if ref.get("now") != round(H.NOW * 1000):
                    stale.append(f"{frame}/{cid}: drawn at {ref.get('now')}, home.json says {round(H.NOW * 1000)}")
                    continue
                sts = H.states()
                for eid, st in ref.get("states", {}).items():
                    if change and change.get(eid) is not None:
                        # what the transition pushed, as fakehome.transition serves it (a history series doesn't move it)
                        if st["s"] != str(H.resolve_state(change[eid]["state"])):
                            stale.append(f"{frame}/{cid}: {eid}")
                        continue
                    want = sts.get(eid)
                    same_time = want is not None and abs(st.get("lc", 0) - want["last_changed"]) < 1e-3 and \
                        abs(st.get("lu", st.get("lc", 0)) - want["last_updated"]) < 1e-3
                    if want is None or (st["s"], st["a"]) != (want["state"], want["attributes"]) or not same_time:
                        stale.append(f"{frame}/{cid}: {eid}")
                # a transition case's recorded answers came after its change, from states its fixture doesn't hold
                for c in ([] if change else ref.get("ws", [])):
                    req = c["request"]
                    if req["type"] == "rest/history/period":
                        query = {"filter_entity_id": [",".join(req["entity_ids"])]}
                        if req.get("end_time"):
                            query["end_time"] = [req["end_time"]]
                        for flag in ("minimal_response", "no_attributes", "skip_initial_state"):
                            if req.get(flag):
                                query[flag] = [""]
                        code, body, _ = H.http_get(f"/api/history/period/{req['start_time']}", query)
                        if code != 200 or json.loads(body) != c.get("result"):
                            stale.append(f"{frame}/{cid}: {req['type']}")
                        continue
                    out = call(dict(req))
                    if req["type"] == "config/device_registry/list" and out[0].get("success"):
                        # the capture keeps only what the picker reads of a device (lib/scrub.mjs pickerDeviceKeys)
                        out[0]["result"] = [{k: d[k] for k in PICKER_DEVICE_KEYS if k in d} for d in out[0]["result"]]
                    if "error" in c:
                        ok = not out[0]["success"]
                    elif not c.get("events"):        # a one-shot command: its result
                        ok = out[0].get("result") == c.get("result")
                    else:
                        ok = [m["event"] for m in out[1:]][:len(c["events"])] == c["events"]
                    if not ok:
                        stale.append(f"{frame}/{cid}: {req['type']}")
        self.assertEqual(stale, [], "references out of date with their fixtures: recapture them (tools/vitro-parity/run.sh --refresh --cases ...)")



class OversizedFixtureTest(unittest.TestCase):
    """#1783: `<name>.oversized.png` is `<name>.png` padded past Vitro's in-memory image cap, made on request."""

    def test_an_oversized_fixture_is_its_picture_padded_to_13_mib(self):
        import struct
        import tempfile
        import zlib
        with tempfile.TemporaryDirectory() as d:
            os.makedirs(os.path.join(d, "images"))
            ihdr = struct.pack(">IIBBBBB", 2, 1, 8, 2, 0, 0, 0)

            def chunk(kind, data):
                return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)
            png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(b"\0\1\2\3\4\5\6")) + chunk(b"IEND", b"")
            with open(os.path.join(d, "images", "a.png"), "wb") as f:
                f.write(png)
            saved = dict(H.HOME)
            try:
                H.HOME["fixtures_dir"] = d
                big = H.oversized_fixture("images/a.oversized.png")
                self.assertEqual(len(big), 13 << 20)
                self.assertTrue(big.startswith(png[:-12]), "the picture's own chunks first")
                self.assertTrue(big.endswith(png[-12:]), "its IEND last")
                self.assertEqual(big[len(png) - 12 + 4:len(png) - 12 + 8], b"vtPd")
                self.assertIsNone(H.oversized_fixture("images/b.oversized.png"), "no picture to make it from")
                self.assertIsNone(H.oversized_fixture("images/a.png"))
                self.assertIsNone(H.oversized_fixture("../a.oversized.png"), "never outside the fixtures")
                H.HOME["fixtures_dir"] = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "..", "engines", "engine-vitro", "src", "test", "parity", "fixtures")
                import hashlib
                # The same bytes as the capture's (lib/fixtures.mjs) and the host's (ParityFixtures.kt).
                self.assertEqual(hashlib.sha256(H.oversized_fixture("images/banner.oversized.png")).hexdigest(), "731eb2ecca7d38c194bb85a6b1d0ea937e8753a9626d88bf67228d6fa3fd5f03")
            finally:
                H.HOME.clear()
                H.HOME.update(saved)


class CaseDashboardOverrideTest(unittest.TestCase):
    """#2211: chrome cases pass a per-case dashboard so header title/tabs never depend on other batches in the shard."""

    def test_post_case_dashboard_overrides_lovelace_until_next_case(self):
        import fakeha
        saved_home = dict(H.HOME)
        saved_case = dict(H.CASE)
        hub, fakeha.Handler.hub = fakeha.Handler.hub, fakeha.Hub()
        try:
            H.HOME["dashboard"] = {"title": "Shard", "views": [{"path": "b000"}, {"path": "b001"}]}
            custom = {"title": "Chrome", "views": [{"path": "b000", "title": "Living room", "cards": []}]}
            H.http_post("/vitro-parity/case", json.dumps({"id": "b000", "fixture": {}, "dashboard": custom}).encode())
            self.assertEqual(H.lovelace(H.DASHBOARD), custom)
            H.http_post("/vitro-parity/case", json.dumps({"id": "b001", "fixture": {}}).encode())
            self.assertEqual(H.lovelace(H.DASHBOARD), H.HOME["dashboard"])
        finally:
            fakeha.Handler.hub = hub
            H.HOME.clear()
            H.HOME.update(saved_home)
            H.CASE.clear()
            H.CASE.update(saved_case)

if __name__ == "__main__":
    unittest.main()
