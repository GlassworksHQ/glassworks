# SPDX-License-Identifier: MIT
"""Core's answers for conditions-oracle.mjs: runs the `subscribe_condition` handler of the installed `homeassistant`
(its version is the argument) on each message read from stdin, over the states read there, and prints what the handler
sends back: {"result": bool}, {"error": text}, or {"refused": text} when it won't take the condition.

Touches nothing but a temporary folder; no server runs and nothing is sent anywhere.
"""

import asyncio
import json
import sys
import tempfile
from datetime import datetime
from types import SimpleNamespace
from unittest.mock import patch

from homeassistant import loader
from homeassistant.components.websocket_api import commands
from homeassistant.const import __version__
from homeassistant.core import HomeAssistant
from homeassistant.helpers import condition, template
from homeassistant.util import dt as dt_util


class Connection:
    """What the handler needs of a websocket connection, keeping its last answer."""

    def __init__(self):
        self.subscriptions = {}
        self.answer = {}

    def send_error(self, _id, _code, message, **_kwargs):
        self.answer = {"refused": message}

    def send_event(self, _id, event):
        self.answer = event

    def send_result(self, _id):
        pass


async def answer(hass, message):
    connection = Connection()
    handler = commands.handle_subscribe_condition
    try:
        await handler.__wrapped__(hass, connection, handler._ws_schema({**message, "id": 1}))
    except Exception as err:  # noqa: BLE001  # as ActiveConnection.async_handle: whatever is raised is an error for the page
        return {"refused": str(err)}
    for unsubscribe in connection.subscriptions.values():
        unsubscribe()
    return connection.answer


async def main():
    asked = json.load(sys.stdin)
    with tempfile.TemporaryDirectory() as folder:
        hass = HomeAssistant(folder)
        await hass.config.async_set_time_zone(asked["zone"])
        loader.async_setup(hass)
        template.async_setup(hass)
        await condition.async_setup(hass)
        for entity_id, state in asked["states"].items():
            hass.states.async_set(entity_id, state["state"], state["attributes"])
        now = datetime.fromisoformat(asked["now"])
        with patch.object(dt_util, "utcnow", lambda: now):
            answers = [await answer(hass, message) for message in asked["messages"]]
        await hass.async_stop(force=True)
    json.dump(answers, SimpleNamespace(write=sys.stdout.write))


if sys.argv[1] != __version__:
    sys.exit(f"homeassistant {__version__} is installed there, not {sys.argv[1]}")
asyncio.run(main())
