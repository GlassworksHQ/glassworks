"""A real control point against the renderer: async_upnp_client, the library Home Assistant's DLNA integration uses.

ControlPointInteropTest starts the renderer on 127.0.0.1 and runs this with its SSDP port. Loopback only; it touches
nothing else. The renderer's listener in the test plays the part of a player: it reports each state the way an app
would. This script finds the renderer by a unicast M-SEARCH, builds the device from its descriptions in strict mode,
subscribes to its services with its own event server, and then plays, pauses, seeks, sets the volume and mutes the way
Home Assistant's media player does, checking the state that arrives in events. It prints one line per step and exits
non-zero on the first thing that's wrong.

    python control_point.py <ssdp port>
"""

import asyncio
import sys
from datetime import timedelta

from async_upnp_client.aiohttp import AiohttpNotifyServer, AiohttpRequester
from async_upnp_client.client_factory import UpnpFactory
from async_upnp_client.profiles.dlna import DmrDevice, TransportState
from async_upnp_client.search import async_search

DEVICE_TYPE = "urn:schemas-upnp-org:device:MediaRenderer:1"
MEDIA_URL = "http://192.0.2.10/media/song.mp3?id=1&format=mp3"
TITLE = "Rock & Roll <Live>"


def step(text: str) -> None:
    print(text, flush=True)


async def wait_for(predicate, what: str, timeout: float = 5.0) -> None:
    loop = asyncio.get_running_loop()
    end = loop.time() + timeout
    while not predicate():
        if loop.time() > end:
            raise AssertionError(f"timed out waiting for {what}")
        await asyncio.sleep(0.05)


async def main(ssdp_port: int) -> None:
    answers = []

    async def on_answer(headers) -> None:
        answers.append(headers)

    await async_search(
        on_answer, timeout=2, search_target=DEVICE_TYPE, source=("127.0.0.1", 0), target=("127.0.0.1", ssdp_port)
    )
    assert answers, "no answer to M-SEARCH"
    answer = answers[0]
    assert answer["st"] == DEVICE_TYPE, answer
    location = answer["location"]
    step(f"search: {answer['usn']} at {location}")

    requester = AiohttpRequester()
    device = await UpnpFactory(requester, non_strict=False).async_create_device(location)
    assert device.device_type == DEVICE_TYPE, device.device_type
    assert device.name == "Interop renderer", device.name
    step(f"description: {device.name}, services {sorted(s.service_id for s in device.services.values())}")

    server = AiohttpNotifyServer(requester, source=("127.0.0.1", 0))
    await server.async_start_server()
    dmr = DmrDevice(device, server.event_handler)
    events = []
    dmr.on_event = lambda service, variables: events.append((service.service_id, [v.name for v in variables]))
    try:
        await dmr.async_subscribe_services(auto_resubscribe=False)
        assert dmr.is_subscribed
        await dmr.async_update()
        await wait_for(lambda: dmr.transport_state == TransportState.NO_MEDIA_PRESENT, "NO_MEDIA_PRESENT")
        await wait_for(lambda: dmr.volume_level is not None, "the first RenderingControl event")
        step(f"subscribed: state {dmr.transport_state.name}, volume {dmr.volume_level}, events {len(events)}")

        # What Home Assistant's play_media does: metadata, SetAVTransportURI, wait until it can play, Play.
        metadata = await dmr.construct_play_media_metadata(
            MEDIA_URL,
            TITLE,
            override_mime_type="audio/mpeg",
            override_dlna_features="*",
            override_upnp_class="object.item.audioItem.musicTrack",
            meta_data={"artist": "The Example Band", "album": "Songs", "album_art_uri": "http://192.0.2.10/art.jpg"},
        )
        await dmr.async_set_transport_uri(MEDIA_URL, TITLE, metadata)
        await wait_for(lambda: dmr.transport_state == TransportState.STOPPED, "STOPPED after SetAVTransportURI")
        await wait_for(lambda: dmr.media_title == TITLE, "the title in CurrentTrackMetaData")
        assert dmr.current_track_uri == MEDIA_URL, dmr.current_track_uri
        assert dmr.media_artist == "The Example Band", dmr.media_artist
        assert dmr.media_album_name == "Songs", dmr.media_album_name
        assert dmr.media_image_url == "http://192.0.2.10/art.jpg", dmr.media_image_url
        step(f"loaded: {dmr.media_title!r} by {dmr.media_artist}, duration {dmr.media_duration}")

        await dmr.async_wait_for_can_play()
        assert dmr.can_play
        await dmr.async_play()
        await wait_for(lambda: dmr.transport_state == TransportState.PLAYING, "PLAYING")
        await wait_for(lambda: dmr.media_duration == 180, "the 3 minute duration")
        assert dmr.can_pause and dmr.can_stop and dmr.can_seek_rel_time
        step(f"playing: duration {dmr.media_duration} s")

        await dmr.async_seek_rel_time(timedelta(seconds=42))
        await asyncio.sleep(0.3)
        await dmr.async_update()
        assert 42 <= dmr.media_position <= 44, dmr.media_position
        step(f"seeked: position {dmr.media_position} s")

        await dmr.async_set_volume_level(0.3)
        await wait_for(lambda: dmr.volume_level == 0.3, "volume 0.3")
        await dmr.async_mute_volume(True)
        await wait_for(lambda: dmr.is_volume_muted is True, "muted")
        await dmr.async_mute_volume(False)
        await wait_for(lambda: dmr.is_volume_muted is False, "unmuted")
        step(f"volume: {dmr.volume_level}, muted {dmr.is_volume_muted}")

        await dmr.async_pause()
        await wait_for(lambda: dmr.transport_state == TransportState.PAUSED_PLAYBACK, "PAUSED_PLAYBACK")
        await dmr.async_play()
        await wait_for(lambda: dmr.transport_state == TransportState.PLAYING, "PLAYING again")
        await dmr.async_stop()
        await wait_for(lambda: dmr.transport_state == TransportState.STOPPED, "STOPPED")
        step("paused, resumed, stopped")

        info = await dmr.async_get_protocol_info()
        assert "http-get:*:audio/mpeg:*" in info["sink"], info
        assert "http-get:*:video/mp4:*" in info["sink"], info
        step(f"protocol info: {len(info['sink'])} sink types")
        step(f"events: {len(events)}")
    finally:
        await dmr.async_unsubscribe_services()
        await server.async_stop_server()
    step("PASS")


if __name__ == "__main__":
    asyncio.run(main(int(sys.argv[1])))
