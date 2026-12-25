"""Home Assistant's side of EspHomeHaStatesTest: aioesphomeapi, the version Home Assistant pins, does what HA's ESPHome
integration does with a device that follows states (manager.py: async_on_state_subscription, async_on_state_request and
async_on_service_call): it answers each subscription and each one-time request with the entity's value, leaving out an
attribute the entity doesn't have, and answers an action. Prints RESULT {json} with what the device asked for.
Usage: esphome_ha_states.py <port>. Touches nothing but the test server."""
import asyncio
import json
import sys

from aioesphomeapi import APIClient

STATES = {("media_player.kitchen", None): "playing", ("media_player.kitchen", "media_title"): "A song"}


async def main(port: int) -> None:
    cli = APIClient("127.0.0.1", port, None, client_info="Home Assistant test")
    await cli.connect(login=True)
    seen = {"subscribed": [], "requested": []}
    called: asyncio.Queue = asyncio.Queue()

    def answer(kind, entity_id, attribute):
        attribute = attribute or None
        seen[kind].append([entity_id, attribute])
        value = STATES.get((entity_id, attribute))
        if value is not None:
            cli.send_home_assistant_state(entity_id, attribute, value)

    cli.subscribe_home_assistant_states_and_services(
        on_state=lambda s: None,
        on_service_call=called.put_nowait,
        on_state_sub=lambda e, a: answer("subscribed", e, a),
        on_state_request=lambda e, a: answer("requested", e, a),
    )
    call = await asyncio.wait_for(called.get(), 20)
    cli.send_homeassistant_action_response(call.call_id, True, "", b"")
    await asyncio.sleep(0.5)
    await cli.disconnect()
    print("RESULT " + json.dumps({**seen, "service": call.service, "is_event": call.is_event, "data": dict(call.data)}), flush=True)


asyncio.run(main(int(sys.argv[1])))
