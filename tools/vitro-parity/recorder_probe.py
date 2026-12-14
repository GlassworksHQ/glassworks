#!/usr/bin/env python3
"""A loopback-only fake HA for RecorderWriteProbe. Only the pinned frontend makes stream calls.
Report which expected selections HA requested, never raw messages or page data."""
import json
from pathlib import Path

import fakehome
import fakeha  # fakehome adds tools/perf to the import path

CORPUS = Path(__file__).resolve().parents[2] / "engines/engine-vitro/src/test/parity"
SEEN = set()


def observe(command, panel, light):
    serve = fakehome.HANDLERS[command]

    def handle(conn, message):
        ids = set(message.get("entity_ids") or [])
        if ids == {light}:
            SEEN.add(panel)
        if ids == {"sensor.outside"}:
            SEEN.add(panel + "-type")
        if ids == {light, "sensor.outside"}:
            SEEN.add(panel + "-cleared")
        if ids == {light, "sensor.spare"}:
            SEEN.add(panel + "-integration")
        if ids == {light, "sensor.outside", "sensor.spare"}:
            SEEN.add(panel + "-all")
        serve(conn, message)

    fakehome.HANDLERS[command] = handle


def main():
    server = fakeha.serve(0, harness=False, home=fakehome)
    fakehome.set_home(json.loads((CORPUS / "home.json").read_text()))
    fakehome.set_case("recorder", {"states": {
        "light.porch": {"state": "on"}, "light.desk": {"state": "off"},
        "sensor.outside": {"state": "12"},
        "sensor.spare": {"state": "23", "attributes": {"device_class": "temperature"}},
    }, "entities": [
        {"ei": "light.porch", "pl": "group"}, {"ei": "light.desk", "pl": "group"},
        {"ei": "sensor.outside", "pl": "demo"}, {"ei": "sensor.spare", "pl": "group"},
    ]}, fakeha.Handler.hub)
    observe("history/stream", "history", "light.porch")
    observe("logbook/event_stream", "logbook", "light.desk")
    serve = fakehome.http_get

    def get(path, query):
        if path == "/vitro-parity/recorder-probe":
            return 200, json.dumps(sorted(SEEN)).encode(), "application/json"
        return serve(path, query)

    fakehome.http_get = get
    print(server.server_address[1], flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
