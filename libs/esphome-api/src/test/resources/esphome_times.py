"""Home Assistant's side of EspHomeTimesTest: aioesphomeapi, the version Home Assistant pins, over plaintext.

1. Reads the device info and the entities, and waits for the first state of each.
2. Sets the time and the datetime twice (the second time to midnight and to 1970) as HA's time.py and
   datetime.py do, and waits for each state to come back.
3. Prints RESULT {json}.

Usage: esphome_times.py <port>. Touches nothing but the test server."""
import asyncio
import json
import sys

from aioesphomeapi import APIClient


async def main(port: int) -> None:
    cli = APIClient("127.0.0.1", port, None, client_info="Home Assistant test")
    await cli.connect(login=True)
    info = await cli.device_info()
    entities, _ = await cli.list_entities_services()
    key = {e.object_id: e.key for e in entities}
    states: asyncio.Queue = asyncio.Queue()
    cli.subscribe_states(states.put_nowait)

    async def next_state(object_id: str):
        while True:
            state = await asyncio.wait_for(states.get(), 10)
            if state.key == key[object_id]:
                return state

    missing = [(await next_state("wake_up")).missing_state]
    missing.append((await next_state("next_backup")).missing_state)
    times, moments = [], []
    for hour, minute, second in ((23, 59, 58), (0, 0, 0)):
        cli.time_command(key["wake_up"], hour, minute, second)
        s = await next_state("wake_up")
        times.append("missing" if s.missing_state else f"{s.hour:02}:{s.minute:02}:{s.second:02}")
    for at in (4102444800, 0):
        cli.datetime_command(key["next_backup"], at)
        s = await next_state("next_backup")
        moments.append("missing" if s.missing_state else s.epoch_seconds)
    await cli.disconnect()
    print("RESULT " + json.dumps({
        "project": f"{info.project_name} {info.project_version}",
        "entities": sorted(f"{type(e).__name__}:{e.object_id}:{int(e.entity_category)}" for e in entities),
        "missing": missing,
        "times": times,
        "moments": moments,
    }), flush=True)


asyncio.run(main(int(sys.argv[1])))
