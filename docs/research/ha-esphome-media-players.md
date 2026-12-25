---
topic: panes
evidence: read
---

# Media players over ESPHome: can a panel follow and control any of Home Assistant's?

**Status (2026-12-24): read from Home Assistant's source, and the messages verified against the real aioesphomeapi client
(`EspHomeHaStatesTest`). Not yet run against a full Home Assistant.** Yes: ESPHome's state import and action messages are
enough for the Now Playing shard, with no sign-in and nothing installed. Home Assistant before 2026.12 never says that an
attribute went away, so the panel has to ask.

Device: none (desk research and tests on the JVM). Tools: Home Assistant core 2026.10.0, 2026.11.0, 2026.12.0 and `dev`
sources, aioesphomeapi 46.25.0.

## Question

The Now Playing shard shows what any chosen `media_player` plays and controls it. The
[principles](../principles.md) rule out the obvious way: nothing but the dashboard may control Home Assistant with the
panel's sign-in, and nothing may watch entities with it in place of ESPHome. Can ESPHome's own API do both?

## How we got here

ESPHome devices have two features `esphome-api` didn't: `homeassistant` sensors, which import an entity's state, and
`homeassistant.action`. Both looked like they were made for single values, and a track is a dozen attributes that change
together. Three things could sink it: whether attributes are sent at all, whether the panel can tell that one is *gone*, and
whether a position is exact enough for lyrics.

The alternatives were worse. A template sensor per panel means setup in Home Assistant, which the principles rule out. The
panel's own player events (`PanelEventKind.NOW_PLAYING`) cover only music the panel plays itself, and not the speaker
across the room.

## What we tried

1. **Following attributes** (2026-12-24, read). `homeassistant/components/esphome/manager.py`,
   `async_on_state_subscription`: Home Assistant tracks each entity and attribute the device names, and sends its value at
   once and on every change, as `str(value)`. No option guards it. A device can name more at any time, but there's no message
   to stop, so `ApiServer` drops what the device no longer follows.

2. **An attribute that goes away** (2026-12-24, read). A media player leaves an attribute out when it has no value, as radio
   after a song has no artist. In 2026.10.0 and 2026.11.0, `_send_home_assistant_state` returns when the attribute isn't
   there, so the device keeps the old one. 2026.12.0 sends `"None"`.
   ```
   $ grep -c '"None"' manager.py     # 2026.10.0, 2026.11.0, 2026.12.0
   0
   0
   3
   ```
   All three answer a one-time request (`once` in message 39, `async_on_state_request`) through the same function, so an
   attribute the entity lacks gets no answer. That silence is the way out. The panel asks for every attribute with the state
   last. The answers arrive in order on one connection, so once the state's is there, an attribute without an answer is gone.

3. **Actions** (2026-12-24, read). `async_on_service_call` runs a `HomeassistantActionRequest` without `is_event` only when
   "Allow the device to perform Home Assistant actions" is on. Otherwise it raises a repair issue and logs an error, **and
   sends nothing back**, also to a call with a `call_id`. With the option on, a `call_id` gets a
   `HomeassistantActionResponse` (130) after the action ends, in all three releases. So no answer in 8 s is how a panel knows
   to explain the option.

4. **The real client** (2026-12-24, verified). `EspHomeHaStatesTest` runs aioesphomeapi 46.25.0 against `ApiServer`: it
   takes the subscriptions and one-time requests, its values come back in order without the attribute the entity lacks, and
   an action gets its answer.

5. **Where the song is** (2026-12-24, tested with made-up clocks). `media_position` was true at
   `media_position_updated_at`, on Home Assistant's clock. A panel whose clock is 90 s off would show lyrics 90 s off. A time
   that was just reported can't be old, so the smallest age seen on live updates is how far the clocks are apart
   (`ClockSkew`). A song found in the middle, before any live update, has to trust the clocks.

## Result

| Need | Over ESPHome | How |
|---|---|---|
| Follow any player | Yes | One subscription per attribute, eleven and the state |
| Know that an attribute is gone | Yes | `"None"` from 2026.12; before that, ask for all with the state last |
| Play, pause, skip, seek | Yes, once the owner allows actions | `callHomeAssistant`; silence means it isn't allowed |
| Artwork | The address only | `entity_picture_local`, or `entity_picture`; Core fetches it from the panel's own Home Assistant |
| Lyrics | No | Media players have no such attribute |

## How to reproduce

Off-device, and it writes nothing outside the build folder:

```sh
python3 -m venv /tmp/esphome-venv && /tmp/esphome-venv/bin/pip install aioesphomeapi==46.25.0
ESPHOME_PYTHON=/tmp/esphome-venv/bin/python ./gradlew :esphome-api:test --tests '*HaStates*' --rerun
./gradlew :glassworks-core:testDebugUnitTest --tests '*HaMediaPlayersTest'
```

## Open questions

- Run it on a real panel with a full Home Assistant: a track change on a few integrations (Music Assistant, Cast, Sonos),
  and how far lyrics are from the sound.
- Some integrations report a position only every few seconds, or late by a fixed amount. The skew estimate can't tell a
  constant delay from a clock that's off.
