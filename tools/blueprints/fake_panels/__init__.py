"""Stand-in panels for tools/blueprints/timers-run.sh: they run the "Timers in every room" blueprint in a scratch
Home Assistant and check what each panel would show and ring. Never part of Glassworks, and nothing to install.

The timer lists, their triggers and actions are Home Assistant's own. A stand-in does what TimersPane and
NotificationsPane do with what reaches it: it keeps its badges, list and done screen, and fires the same events.
"""

import asyncio
import json
import traceback
from datetime import timedelta
from pathlib import Path

import probatio
import yaml

from homeassistant.const import EVENT_HOMEASSISTANT_STARTED
from homeassistant.core import SupportsResponse
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers import area_registry as ar, config_validation as cv, device_registry as dr, entity_registry as er, issue_registry as ir

DOMAIN = "fake_panels"
NEW = "1.3.0-beta.2"


class Panel:
    """One panel, as Home Assistant sees it and as the person in front of it does."""

    def __init__(self, hass, key, room, mac_end, version=NEW, sensor=True):
        """Made up: the MAC address starts as a locally administered one."""
        self.hass, self.key, self.room, self.version, self.sensor = hass, key, room, version, sensor
        self.mac = "02:00:00:" + ":".join(mac_end[i : i + 2] for i in (0, 2, 4))
        self.node = f"wall_panel_{mac_end}"
        self.timers = None
        self.device = None
        self.reset()

    def reset(self):
        """A connected panel with nobody near. [dead]: gone, and Home Assistant doesn't know yet. [mute]: it makes no sound
        and Home Assistant can't see why, as with its Timer sound off (that switch is disabled at first)."""
        self.up, self.dead, self.mute, self.chime_from = True, False, False, 0
        self.badges, self.notes, self.done, self.rang, self.calls = {}, {}, {}, [], []

    def on_timer(self, event):
        """What the ESPHome connection would bring."""
        if not self.up or self.dead:
            return
        item = event.item
        if event.event_type == "finished":
            self.done[item.timer_id] = item.name
            self.rang.append((item.name, item.total_duration.total_seconds()))
            self.hass.async_create_background_task(self.chime(item.timer_id), f"{self.key} chimes")

    async def chime(self, timer_id):
        """Three chimes 3 s apart. The panel says which timers it rings for once a chime can be heard."""
        for i in range(3):
            await asyncio.sleep(0.3)
            speaker = self.hass.states.get(self.ids["speaker"])
            if self.done.get(timer_id) in (None, "silenced"):
                return
            if i >= self.chime_from and not self.mute and self.version == NEW and speaker.attributes.get("volume_level", 0) >= 0.1:
                if not speaker.attributes["is_volume_muted"]:
                    self.hass.bus.async_fire("esphome.timer_ringing", {"device_id": self.device, "timer_ids": timer_id})
            await asyncio.sleep(2.7)

    def notify(self, call):
        """NotifyRequest and the notification center, as far as tags go."""
        data = json.loads(call.data["data"])
        tag = data["tag"]
        if call.data["message"] == "clear_notification":
            self.badges.pop(tag, None)
            self.notes.pop(tag, None)
        elif data.get("live_update"):
            assert len(data["actions"]) == 2 and data.get("timeout", 1) <= 86400
            self.badges[tag] = {"title": call.data["title"], "message": call.data["message"], **data}
        else:
            self.badges.pop(tag, None)
            self.notes[tag] = {"title": call.data["title"], "message": call.data["message"], **data}

    async def call(self, action, call):
        """Any of the panel's actions, which answer only while it's connected. Home Assistant waits 30 s for a dead one."""
        if self.dead:
            await asyncio.sleep(30)
            raise HomeAssistantError("Timeout waiting for a response")
        if not self.up:
            raise HomeAssistantError(f"{self.key} is not connected")
        self.calls.append(action)
        await asyncio.sleep(0.02)
        if action == "notify":
            self.notify(call)
        elif action == "dismiss_timer":
            self.done.pop(call.data["timer_id"], None)
        elif action == "silence_timer" and call.data["timer_id"] in self.done:
            self.done[call.data["timer_id"]] = "silenced"

    def tap(self, button):
        """Press a button on the panel's only badge."""
        (badge,) = self.badges.values()
        self.hass.bus.async_fire("esphome.notification_action", {
            "device_id": self.device, "action": badge["actions"][button]["action"], "tag": badge["tag"]})

    def stop(self):
        """Stop on the done screen: everything on it goes, in one event."""
        ids, self.done = ",".join(self.done), {}
        self.hass.bus.async_fire("esphome.timer_dismissed", {"device_id": self.device, "timer_ids": ids})

    def set(self, up=None, someone=None, dnd=None, sound=None, muted=None, volume=0.4, dead=False, mute=False, chime_from=0, sensor="occupancy"):
        """The states Home Assistant holds for it, as its ESPHome integration does (2026.12.4): the Assist entities stay as they
        are while the panel is away, and only the panel's own become unavailable."""
        self.up = self.up if up is None else up
        self.dead, self.mute, self.chime_from = dead, mute, chime_from
        states = self.hass.states
        states.async_set(self.ids["satellite"], "idle")
        states.async_set(self.ids["pipeline"], "preferred")
        states.async_set(self.ids["vad_sensitivity"], "default")
        off = None if self.up else "unavailable"
        dnd = "on" if dnd else "off"
        states.async_set(self.ids["dnd"], off or dnd, {"icon": "mdi:bell-off-outline"})
        if self.key != "hall":  # disabled there, as it is at first
            states.async_set(self.ids["sound"], off or ("off" if sound is False else "on"), {"icon": "mdi:timer-alert-outline"})
        states.async_set(self.ids["speaker"], off or "idle", {} if off else {"is_volume_muted": bool(muted), "volume_level": volume})
        if self.sensor:
            mine = off if self.key != "living" else None
            states.async_set(self.ids["presence"], mine or (someone if isinstance(someone, str) else "on" if someone else "off"),
                             {"device_class": sensor})


async def async_setup(hass, config):
    """Make the entry, then run once Home Assistant has started."""
    panels = [
        Panel(hass, "kitchen", "Kitchen", "a1b2c1"),
        Panel(hass, "living", "Living room", "a1b2c2"),
        Panel(hass, "bedroom", "Kid's room", "a1b2c3"),
        Panel(hass, "hall", "Hall", "a1b2c4", sensor=False),
        Panel(hass, "old", "Office", "a1b2c5", version="1.3.0-beta.1"),
    ]
    hass.data[DOMAIN] = {p.key: p for p in panels}
    hass.async_create_task(hass.config_entries.flow.async_init(DOMAIN, context={"source": "import"}, data={}))

    async def started(_event):
        lines, code = [], 0
        try:
            await Scenes(hass, hass.data[DOMAIN], lines).run(config[DOMAIN]["part"])
        except Exception:  # noqa: BLE001
            code = 1
            lines.append("FAILED " + traceback.format_exc())
        await hass.async_add_executor_job(Path(hass.config.path("result.txt")).write_text, "\n".join(lines) + "\n")
        hass.async_create_task(hass.async_stop(code))

    hass.bus.async_listen_once(EVENT_HOMEASSISTANT_STARTED, started)
    return True


async def async_setup_entry(hass, entry):
    """Devices, entities with ids that say nothing about the panel (renamed), and the actions."""
    devices, entities, areas = dr.async_get(hass), er.async_get(hass), ar.async_get(hass)
    for p in hass.data[DOMAIN].values():
        device = devices.async_get_or_create(
            config_entry_id=entry.entry_id, connections={(dr.CONNECTION_NETWORK_MAC, p.mac)}, name="Wall Panel",
            sw_version=f"2026.10.2 (Glassworks {p.version})")
        devices.async_update_device(device.id, area_id=areas.async_get_or_create(p.room).id, name_by_user=f"My {p.key}")
        p.device = device.id

        def add(domain, what, on_panel=True, p=p):
            # The kitchen's switches keep their ids; the others were renamed and are known by their icon.
            name = {"dnd": "do_not_disturb", "sound": "timer_sound"}.get(what, what) if p.key == "kitchen" else f"thing_{what[::-1]}"
            e = entities.async_get_or_create(
                domain, DOMAIN, f"{p.mac}-{what}", suggested_object_id=f"{p.key}_{name}", config_entry=entry,
                device_id=p.device if on_panel else None)
            if not on_panel:
                entities.async_update_entity(e.entity_id, area_id=areas.async_get_or_create(p.room).id)
            return e.entity_id

        p.ids = {"satellite": add("assist_satellite", "satellite"), "pipeline": add("select", "pipeline"),
                 "vad_sensitivity": add("select", "vad_sensitivity"), "dnd": add("switch", "dnd"),
                 "sound": add("switch", "sound"), "speaker": add("media_player", "speaker")}
        if p.sensor:
            # The living room's sensor is another device's, in the same area.
            p.ids["presence"] = add("binary_sensor", "presence", on_panel=p.key != "living")
        for action in ("notify", "dismiss_timer", "silence_timer"):
            if action == "notify" or p.version == NEW:
                async def handle(call, p=p, action=action):
                    await p.call(action, call)
                # The arguments as ESPHome's integration takes them: all required, all text.
                args = ("message", "title", "data") if action == "notify" else ("timer_id",)
                hass.services.async_register(
                    "esphome", f"{p.node}_{action}", handle, probatio.Schema({probatio.Required(a): cv.string for a in args}),
                    supports_response=SupportsResponse.NONE)
    await hass.config_entries.async_forward_entry_setups(entry, ["timer_list"])
    return True


class Scenes:
    """What happens in the home, and what each panel must do about it."""

    def __init__(self, hass, panels, lines):
        """The panels by name."""
        self.hass, self.panels, self.lines = hass, panels, lines
        self.k, self.l, self.b, self.h, self.o = panels.values()
        self.runs = []
        hass.bus.async_listen("automation_triggered", lambda e: self.runs.append(e.data["entity_id"]))

    async def automations(self, *names, actions=None, language="en"):
        """(Re)load the automations made from the blueprint; none stops every run."""
        ps = list(self.panels.values())
        made = [{"id": n, "alias": n, "use_blueprint": {"path": "GlassworksHQ/timers-in-every-room.yaml", "input": {
            "panels": [p.device for p in ps],
            # In another order than the panels.
            "notify_actions": actions or [f"esphome.{p.node}_notify" for p in reversed(ps)],
            "language": language, "presence": [p.ids["presence"] for p in ps if p.sensor]}}} for n in names]
        path = Path(self.hass.config.path("automations.yaml"))
        await self.hass.async_add_executor_job(path.write_text, yaml.safe_dump(made, allow_unicode=True))
        await self.hass.services.async_call("automation", "reload", blocking=True)

    async def scene(self, name, *names, actions=None, language="en", **states):
        """Start clean: fresh runs, no timers, and each panel as [states] says."""
        self.lines.append(f"-- {name}")
        await self.automations()
        for p in self.panels.values():
            for t in p.timers.timers:
                await p.timers.async_remove_timer(t.timer_id)
            p.reset()
            p.set(**states.get(p.key, {}))
        await self.automations(*(names or ("timers",)), actions=actions, language=language)
        await self.settle(0.3)  # the look it takes at the lists when it's new
        self.runs.clear()

    async def start(self, p, name="Pasta", seconds=600):
        """A timer on [p]'s list."""
        t = await p.timers.async_create_timer(name=name, duration=timedelta(seconds=seconds))
        await self.settle()
        return t

    async def settle(self, seconds=0.8):
        """Let the runs do their part."""
        await asyncio.sleep(seconds)

    def eq(self, what, got, want):
        """One check, one line. The others go on after one that fails."""
        self.lines.append(f"ok {what}" if got == want else f"FAILED {what}: expected {want!r}, got {got!r}")

    def titles(self):
        """The badges, panel by panel."""
        return {p.key: [b["title"] for b in p.badges.values()] for p in self.panels.values() if p.badges}

    def ringing(self):
        """The panels whose done screen is up, with what's on it."""
        return {p.key: sorted(str(v) for v in p.done.values()) for p in self.panels.values() if p.done}

    async def run(self, part):
        """One of the parts, which don't depend on each other: each runs in a Home Assistant of its own."""
        await getattr(self, part)(self.k, self.l, self.b, self.h, self.o, {"someone": True}, ["Pasta\u00a0· Kitchen"])
        if part != "wrong":
            self.eq("nothing under Repairs", self.repairs(), [])
        self.lines.append("SOME FAILED" if any(line.startswith("FAILED") for line in self.lines) else "ALL DONE")

    def repairs(self):
        """What Home Assistant says about the automations under Settings → Repairs."""
        return [i.issue_id for (domain, _), i in ir.async_get(self.hass).issues.items() if domain == "automation"]

    async def running(self, k, l, b, h, o, here, pasta):
        """While it runs, and who rings at the end."""
        await self.scene("start, add time, pause, cancel")
        t = await self.start(k)
        everywhere = {p: ["Pasta\u00a0· Kitchen"] for p in ("living", "bedroom", "hall")}
        self.eq("a badge on every other panel, none on its own or on an old one", self.titles(), everywhere)
        badge = next(iter(l.badges.values()))
        self.eq("it counts down", (badge["chronometer"], 597 < badge["when"] <= 600), (True, True))
        self.eq("it goes by itself when nobody refreshes it", badge["timeout"], 150)
        self.eq("its buttons", [a["title"] for a in badge["actions"]], ["+5 min", "Cancel"])
        l.tap(0)
        h.tap(0)
        await self.settle()
        # Home Assistant counts from the whole seconds left.
        self.eq("5 minutes from two panels at once are 10", 1190 < k.timers.timers[0].total_duration.total_seconds() <= 1200, True)
        self.eq("and every badge says so", {p.key: next(iter(p.badges.values()))["when"] > 1180 for p in (l, b, h)}, dict.fromkeys(everywhere, True))
        await k.timers.async_pause_timer(t)
        await self.settle()
        badge = next(iter(l.badges.values()))
        self.eq("paused", (badge["title"], badge["message"], badge["critical_text"][:4], "chronometer" in badge),
                ("Paused · Pasta", "Kitchen", "19:5", False))
        self.eq("a paused one goes by itself too", badge.get("timeout"), 150)
        await k.timers.async_unpause_timer(t)
        await self.settle()
        badge = next(iter(l.badges.values()))
        self.eq("resumed", (badge["title"], badge["message"], "chronometer" in badge), ("Pasta\u00a0· Kitchen", "", True))
        l.tap(1)
        await self.settle()
        self.eq("cancelled from the living room", (self.titles(), k.timers.timers[0].status), ({}, "cancelled"))
        self.eq("nothing rang", self.ringing(), {})

        await self.scene("finish with people in two rooms, the origin's room empty", living=here, old=here)
        t = await self.start(k)
        await k.timers.async_finish_timer(t)
        await self.settle()
        self.eq("rings where someone is, silenced where it started", self.ringing(), {"kitchen": ["silenced"], "living": pasta, "old": pasta})
        self.eq("with its length", l.rang, [("Pasta\u00a0· Kitchen", 600.0)])
        self.eq("the badges are gone", self.titles(), {})
        l.stop()
        await self.settle()
        self.eq("stopped in the living room: gone wherever it can be", self.ringing(), {"old": pasta})
        self.eq("the other lists are as they were", [len(p.timers.timers) for p in (l, o, b, h)], [0, 0, 0, 0])
        self.eq("two runs, started and finished, and none for the copies", len(self.runs), 2)

        await self.scene("someone at the origin and elsewhere", kitchen=here, living=here)
        t = await self.start(k)
        await k.timers.async_finish_timer(t)
        await self.settle()
        self.eq("both ring", self.ringing(), {"kitchen": ["Pasta"], "living": pasta})
        k.stop()
        await self.settle()
        self.eq("stopped at the origin: gone everywhere", self.ringing(), {})

        await self.scene("nobody anywhere")
        await k.timers.async_finish_timer(await self.start(k))
        await self.settle()
        self.eq("the origin rings", (self.ringing(), k.calls), ({"kitchen": ["Pasta"]}, []))
        await self.settle(6)
        self.eq("and nobody else, also later", self.ringing(), {"kitchen": ["Pasta"]})

        await self.scene("an origin whose sensor is gone or missing", kitchen={"someone": "unavailable"}, living=here)
        await k.timers.async_finish_timer(await self.start(k))
        await h.timers.async_finish_timer(await self.start(h, "Eggs"))
        await self.settle()
        self.eq("is never silenced", self.ringing(), {"kitchen": ["Pasta"], "hall": ["Eggs"], "living": ["Eggs\u00a0· Hall", *pasta]})
        l.stop()
        await self.settle()
        self.eq("one Stop ends both timers it showed", self.ringing(), {})

    async def away(self, k, l, b, h, o, here, pasta):
        """Panels that are away or quiet."""
        await self.scene("the origin is away at the end", living=here)
        t = await self.start(k)
        k.set(up=False)
        await k.timers.async_finish_timer(t)
        await self.settle()
        self.eq("rings where someone is", self.ringing(), {"living": pasta})
        await self.scene("the origin is away and nobody is home", bedroom={"dnd": True})
        t = await self.start(k)
        k.set(up=False)
        await k.timers.async_finish_timer(t)
        await self.settle()
        self.eq("rings on every panel in reach but the quiet one", self.ringing(), {"living": pasta, "hall": pasta, "old": pasta})
        await self.scene("only a quiet panel is in reach", bedroom={"dnd": True}, living={"up": False}, hall={"up": False}, old={"up": False})
        t = await self.start(k)
        k.set(up=False)
        await k.timers.async_finish_timer(t)
        await self.settle()
        self.eq("it rings there", self.ringing(), {"bedroom": pasta})

        for what, state in (("do not disturb", {"dnd": True}), ("timer sound off", {"sound": False}), ("muted", {"muted": True})):
            await self.scene(f"someone only at a quiet panel: {what}", bedroom=here | state)
            await k.timers.async_finish_timer(await self.start(k))
            await self.settle()
            note = next(iter(b.notes.values()))
            self.eq("a silent note there, and the origin rings", (self.ringing(), note["title"], note["message"], note["sound"]),
                    ({"kitchen": ["Pasta"]}, pasta[0], "Timer done", "none"))
            k.stop()
            await self.settle()
            self.eq("the note goes with it", (self.ringing(), b.notes), ({}, {}))

    async def loud(self, k, l, b, h, o, here, pasta):
        """A timer never ends without a sound: who can't be heard doesn't count."""
        await self.scene("someone at a panel that makes no sound, for a reason nobody can see", living=here | {"mute": True})
        await k.timers.async_finish_timer(await self.start(k))
        await self.settle(2)
        self.eq("the empty origin goes on ringing", self.ringing(), {"kitchen": ["Pasta"], "living": pasta})

        await self.scene("someone at a panel whose first chime is cut", living=here | {"chime_from": 1})
        await k.timers.async_finish_timer(await self.start(k))
        await self.settle(2)
        self.eq("the empty origin goes on ringing", self.ringing()["kitchen"], ["Pasta"])
        await self.settle(2)
        self.eq("until the other one is heard", self.ringing(), {"kitchen": ["silenced"], "living": pasta})

        await self.scene("a motion sensor sees nobody at the origin", kitchen={"sensor": "motion"}, living=here | {"sensor": "motion"})
        await k.timers.async_finish_timer(await self.start(k))
        await self.settle(2)
        self.eq("it adds a room and silences none", self.ringing(), {"kitchen": ["Pasta"], "living": pasta})

    async def silent(self, k, l, b, h, o, here, pasta):
        """An origin nobody can hear."""
        for what, state in (("muted", {"muted": True}), ("volume 0", {"volume": 0}), ("volume 1 %", {"volume": 0.01}), ("no sound, and nobody can see why", {"mute": True})):
            await self.scene(f"nobody home, the origin {what}", kitchen=state, bedroom={"dnd": True})
            await k.timers.async_finish_timer(await self.start(k))
            await self.settle(6)
            self.eq("the others step in, but the quiet one", self.ringing(), {"kitchen": ["silenced"], "living": pasta, "hall": pasta, "old": pasta})
            h.stop()
            await self.settle()
            self.eq("stopped everywhere", self.ringing(), {"old": pasta})

    async def dead(self, k, l, b, h, o, here, pasta):
        """Panels that are gone before Home Assistant knows."""
        await self.scene("the only panel with someone is dead, the origin away", living=here | {"dead": True}, bedroom={"dnd": True})
        t = await self.start(k)
        k.set(up=False)
        await k.timers.async_finish_timer(t)
        await self.settle(6)
        self.eq("everyone in reach rings", self.ringing(), {"hall": pasta, "old": pasta})

        await self.scene("a dead origin and nobody home", kitchen={"dead": True})
        await k.timers.async_finish_timer(await self.start(k))
        await self.settle(6)
        self.eq("everyone in reach rings", self.ringing(), {"living": pasta, "bedroom": pasta, "hall": pasta, "old": pasta})

        await self.scene("only a panel on Do not disturb can be heard", bedroom={"dnd": True}, kitchen={"mute": True},
                         living={"mute": True}, hall={"mute": True}, old={"up": False})
        await k.timers.async_finish_timer(await self.start(k))
        await self.settle(11)
        self.eq("it rings there in the end", self.ringing().get("bedroom"), pasta)

        await self.scene("a dead panel among those that ring", kitchen=here, living=here | {"dead": True}, bedroom=here)
        t = await self.start(k)
        self.eq("it holds up no badge", self.titles(), {"bedroom": pasta, "hall": pasta})
        await k.timers.async_finish_timer(t)
        await self.settle()
        k.stop()
        await self.settle(1.5)
        self.eq("nor the end on the others", (self.ringing(), self.titles()), ({}, {}))

    async def wrong(self, k, l, b, h, o, here, pasta):
        """Notify actions typed wrong."""
        notes = []
        self.hass.services.async_register("persistent_notification", "create", lambda c: notes.append(c.data["message"]))
        entries = [f"{l.node}_notify", f"esphome.typo_{b.mac.replace(':', '')[-6:]}_notify", "esphome.kitchen", f"esphome.{k.node}_notify",
                   f"esphome.{h.node}_notify", f"esphome.{o.node}_notify"]
        await self.scene("an entry without esphome., one that names no panel, and one with a typo", actions=entries, language="de", bedroom=here)
        t = await self.start(k)
        self.eq("one message", len(notes), 1)
        self.eq("it names the panel and the entries, in the panels' language",
                [w in notes[0] for w in ("My living", entries[0], entries[2], "Aktion", "Kitchen")] if notes else None, [True] * 4 + [False])
        self.eq("the others work", self.titles(), {"hall": ["Pasta\u00a0· Kitchen"]})
        await k.timers.async_finish_timer(t)
        await self.settle()
        self.eq("it rings where someone is, and the badge goes", (self.ringing(), self.titles()), ({"kitchen": ["silenced"], "bedroom": pasta}, {}))
        b.stop()
        await self.settle()
        self.eq("stopped everywhere", self.ringing(), {})
        self.eq("Repairs names the one with the typo", ["typo" in i for i in self.repairs()], [True])

    async def odd(self, k, l, b, h, o, here, pasta):
        """What goes wrong, and what people do."""
        await self.scene("a panel that stops answering as it rings", living=here)
        t = await self.start(k)
        l.call = _no_answer
        l.mute = True
        await k.timers.async_finish_timer(t)
        await self.settle()
        del l.call
        self.eq("the origin keeps ringing", self.ringing(), {"kitchen": ["Pasta"], "living": pasta})

        await self.scene("a name with a dot, one without a name, and two at once", living=here, kitchen=here)
        a, c = await self.start(k, "Rice · brown"), await self.start(k, None, 300)
        self.eq("two badges", sorted(self.titles()["living"]), ["Rice · brown\u00a0· Kitchen", "Timer\u00a0· Kitchen"])
        await k.timers.async_finish_timer(a)
        await self.settle()
        self.eq("one ends, the other stays", (self.ringing()["living"], self.titles()["living"]), (["Rice · brown\u00a0· Kitchen"], ["Timer\u00a0· Kitchen"]))
        l.stop()
        await self.settle()
        self.eq("only that one is stopped", (self.ringing(), k.timers._get_timer(c).status), ({}, "active"))

        await self.scene("two automations by mistake", "one", "two", living=here)
        t = await self.start(k)
        l.tap(0)
        await self.settle()
        self.eq("5 minutes stay 5", 890 < k.timers.timers[0].total_duration.total_seconds() <= 900, True)
        await k.timers.async_finish_timer(t)
        await self.settle()
        self.eq("one ring", (len(l.rang), self.ringing()), (1, {"kitchen": ["silenced"], "living": pasta}))
        l.stop()
        await self.settle()
        self.eq("stopped everywhere", self.ringing(), {})

        await self.scene("a missing notify action", actions=[f"esphome.{p.node}_notify" for p in (l, k, b, o)])
        notes = []
        self.hass.services.async_register("persistent_notification", "create", lambda c: notes.append(c.data["message"]))
        await self.start(k)
        self.eq("Home Assistant says which panel", (len(notes), "can’t show on: My hall." in notes[0]), (1, True))
        self.eq("the others work", sorted(self.titles()), ["bedroom", "living"])

    async def edited(self, k, l, b, h, o, here, pasta):
        """Editing the automation stops its runs, and with them what keeps the badges up to date."""
        await self.scene("edited with one timer running and one paused", living=here)
        t = await self.start(k)
        await l.timers.async_pause_timer(await self.start(l, "1.50"))
        await self.settle()
        for p in (k, l, b, h):
            p.badges.clear()
        self.runs.clear()
        await self.automations("timers", language="de")
        await self.settle()
        both = ["Pasta\u00a0· Kitchen", "Pausiert · 1.50"]
        self.eq("every panel has them back", {p: sorted(v) for p, v in self.titles().items()},
                {"kitchen": both[1:], "living": both[:1], "bedroom": both, "hall": both})
        self.eq("one run looks, and each timer has one", len(self.runs), 3)
        l.tap(0)
        await self.settle()
        self.eq("their buttons work", k.timers.timers[0].total_duration.total_seconds() > 890, True)
        await asyncio.sleep(10)
        for p in (k, l, b, h):
            p.badges.clear()
        self.runs.clear()
        await self.automations("timers", language="de")
        await self.settle()
        self.eq("a reload that changes nothing here starts nothing", (self.runs, self.titles()), ([], {}))
        await asyncio.sleep(51)
        self.eq("they are kept up to date every minute", {p: len(v) for p, v in self.titles().items()},
                {"kitchen": 1, "living": 1, "bedroom": 2, "hall": 2})
        await k.timers.async_finish_timer(t)
        await self.settle()
        self.eq("and it rings where someone is", self.ringing(), {"kitchen": ["silenced"], "living": pasta})

        await self.scene("two automations, both edited", "one", "two")
        await self.start(k)
        self.runs.clear()
        await self.automations("one", "two", language="de")
        await self.settle()
        self.eq("each brings back its own", sorted(self.runs), ["automation.one"] * 2 + ["automation.two"] * 2)

    async def edited_late(self, k, l, b, h, o, here, pasta):
        """The automation is edited as a timer rings."""
        await self.scene("edited while it rings where nobody can hear it", kitchen={"mute": True}, bedroom={"dnd": True})
        await k.timers.async_finish_timer(await self.start(k))
        await self.settle(1)
        self.eq("only there so far", self.ringing(), {"kitchen": ["Pasta"]})
        await self.automations("timers", language="de")
        await self.settle(6)
        self.eq("the search goes on: the others step in", self.ringing(), {"kitchen": ["silenced"], "living": pasta, "hall": pasta, "old": pasta})
        h.stop()
        await self.settle()
        self.eq("stopped everywhere", self.ringing(), {"old": pasta})

        await self.scene("edited while the only panel with someone makes no sound", living=here | {"mute": True}, bedroom={"dnd": True})
        t = await self.start(k)
        k.set(up=False)
        await k.timers.async_finish_timer(t)
        await self.settle(1)
        self.eq("only there so far", self.ringing(), {"living": pasta})
        await self.automations("timers", language="de")
        await self.settle(6)
        self.eq("the others step in", self.ringing(), {"living": pasta, "hall": pasta, "old": pasta})
        self.eq("and it isn't there twice", len(l.rang), 1)
        h.stop()
        await self.settle()
        self.eq("one Stop ends the one from before too", self.ringing(), {"old": pasta})
        self.eq("and every list is as it was", [len(p.timers.timers) for p in (l, h, o, b)], [0, 0, 0, 0])

        await self.scene("done during the reload itself, the origin muted", kitchen={"muted": True}, bedroom={"dnd": True})
        t = await self.start(k)
        await self.automations()
        await k.timers.async_finish_timer(t)
        await self.automations("timers")
        await self.settle(6)
        self.eq("the others step in", self.ringing(), {"kitchen": ["silenced"], "living": pasta, "hall": pasta, "old": pasta})

        await self.scene("edited long after it was done", living=here)
        await k.timers.async_finish_timer(await self.start(k))
        await self.settle()
        l.stop()
        await self.settle(21)
        await self.automations("timers", language="de")
        await self.settle()
        self.eq("stays quiet", (self.ringing(), len(l.rang)), ({}, 1))

        await self.scene("edited just after Stop", living=here)
        await k.timers.async_finish_timer(await self.start(k))
        await self.settle(1)
        self.eq("it rings", self.ringing(), {"kitchen": ["silenced"], "living": pasta})
        l.stop()
        await self.settle()
        self.eq("stopped everywhere", self.ringing(), {})
        await self.automations("timers", language="de")
        await self.settle(6)
        self.eq("it doesn't ring again", (self.ringing(), [len(p.rang) for p in (k, l, h, b)]), ({}, [1, 1, 0, 0]))

        await self.scene("another language while a timer without a name rings", living=here | {"mute": True}, bedroom={"dnd": True})
        t = await self.start(k, name=None)
        k.set(up=False)
        await k.timers.async_finish_timer(t)
        await self.settle(1)
        self.eq("only there so far", self.ringing(), {"living": ["Timer\u00a0· Kitchen"]})
        await self.automations("timers", language="es")
        await self.settle(6)
        self.eq("the others step in", sorted(self.ringing()), ["hall", "living", "old"])
        self.eq("and it isn't there twice", len(l.rang), 1)

        await self.scene("edited as two timers of the same length ring", living=here | {"mute": True}, bedroom={"dnd": True})
        one, two = await self.start(k), await self.start(k, name="Rice")
        k.set(up=False)
        await k.timers.async_finish_timer(one)
        await self.settle(1)
        await self.automations()
        await k.timers.async_finish_timer(two)
        await self.automations("timers")
        await self.settle(1)
        self.eq("the second one rings too", sorted(self.ringing()["living"]), ["Pasta\u00a0· Kitchen", "Rice\u00a0· Kitchen"])

    async def minute(self, k, l, b, h, o, here, pasta):
        """The one that needs a real minute."""
        await self.scene("a panel away at the start, and a minute of ringing", living=here, hall={"up": False})
        t = await self.start(k)
        self.eq("no badge while it's away", "hall" in self.titles(), False)
        h.set(up=True)
        l.badges.clear()  # and one that restarted
        e = await self.start(b, "Eggs", 5)
        await asyncio.sleep(5)
        self.eq("a timer that runs out by itself rings", l.done.popitem()[1], "Eggs\u00a0· Kid's room")
        await asyncio.sleep(56)
        self.eq("both have it within the minute", (self.titles()["hall"], self.titles()["living"]), (pasta, pasta))
        self.eq("without another line in the logbook", len(self.runs), 3)
        await asyncio.sleep(7)
        self.eq("nobody stopped it: the lists are cleared and nothing rang again", (len(l.timers.timers), len(l.rang), e in b.done), (0, 1, True))


async def _no_answer(*_):
    raise HomeAssistantError("Timeout waiting for a response")
