#!/usr/bin/env python3
"""Does a panel come out of an update as it went in? Installs an older Glassworks on an emulator, sets it up against a
made-up Home Assistant, installs a newer one over it, and compares what's stored, what Home Assistant sees and the screen.

    python3 tools/release/update_check.py --old 1.2.0-debug.apk --new main-debug.apk --engine vitro --out build/update-check \\
        [--shard photos-1.1.0.gwp --shard-id photos] [--fresh]

What it touches: the emulator in ANDROID_SERIAL and nothing else. It stops on anything whose serial or properties aren't
an emulator's, and when the app is on it already (--wipe removes it). Everything it sets is made up, the ESPHome key
included, which is made for the run and never printed.

It needs: debug builds of both versions for the emulator's ABI, signed with one debug key and with a rising versionCode
(docs/releasing.md, "Check an update"); Python 3.11 with aioesphomeapi (libs/esphome-api/test-requirements.txt); adb.

--fresh does the other half: an installed app that was never set up, updated, and then a fresh install of --new.
Exits 1 when something stored went missing or changed, an entity changed, or the app crashed. Only starts are left out
([STARTS], and [STRIKES] after this script's own force-stops). New keys and entities are printed, and are no failure;
so is an option added to a select that kept all its others and the chosen one.
"""
import argparse
import asyncio
import base64
import contextlib
import json
import os
import re
import socket
import subprocess
import sys
import tempfile
import threading
import time
import xml.etree.ElementTree as ET

HERE = os.path.dirname(os.path.abspath(__file__))
PERF = os.path.join(HERE, "..", "perf")
MAIN = "dev.glassworks.MainActivity"
DASHBOARD = "/clarity-ref/light"

# What the app has no entity for, or restarts for: written to the stopped app's own file, in the types it keeps them in.
SETTINGS = {
    "zoom": 1.25, "hide_header": False, "hide_sidebar": False, "screen_mode": "always", "idle_off_sec": 0,
    "screensaver_sec": 60, "min_brightness": 0.02, "max_brightness": 0.8, "auto_brightness": False,
    "manual_brightness": 0.35, "overlay_theme": "dusk", "presence_range_m": 1.5, "secure_hosts": "panel.example",
    "wake_threshold": 0.62, "mic_gain": 1.7, "update_channel": "beta", "time_zone_kept": "Europe/Lisbon",
    "return_to_dashboard_on_idle": False, "camera_sensitivity": 7, "wake_word": "hey_mycroft",
}
# The same for what came with 1.3.0-beta.1 (an old version with a timer sound to switch): sounds by address, and what's chosen
# on Vitro's energy cards (EnergyChoices), which has a file of its own.
SINCE_BETA_1 = {"wake_sound_url": "http://127.0.0.1:8189/local/wake.mp3", "timer_sound_url": "http://127.0.0.1:8189/local/timer.mp3"}
HOME = "http://127.0.0.1:8189"
ENERGY = {f"{HOME}/shape": '"pie"', f"{HOME}/combine/energy_check": "true", f"{HOME}/hidden-pie": '["sensor.check_energy"]'}
# The panel's copy of the web UI's storage (HaPageStorage). Vitro reads it, the To-do panel's list among it. With the web engine
# Home Assistant's own page writes it.
PAGE = {"origin": HOME, "items": {"selectedTodoEntity": '"todo.check"'}}


def page_storage(since_beta_1):
    """As that version writes it: with the times of the changes since 1.3.0-beta.1."""
    more = {"times": {"selectedTodoEntity": 1766000000000}, "reported": False} if since_beta_1 else {}
    return {"copy": json.dumps(PAGE | more, separators=(",", ":"))}


# Entities that aren't settings, or that take the app somewhere else (an update, a restart, another dashboard).
NOT_SETTINGS = ("restart", "reboot", "update", "reset", "sign", "setup", "install", "screen", "debug", "vitro", "reload", "open",
                "pair", "forget", "api", "zoom", "mode", "engine", "dashboard")
# Rewritten by every start of the app: no setting of anyone's.
STARTS = re.compile(r"^(kiosk\|vitro_starts?|glassworks_shard_sentinel\|start\..*)$")
# Starts with shards that ended early: 0 or 1 of them, and the second in a row turns the shards off (ShardSentinel). This
# script force-stops the app within a minute of a start. Before Android 11 the app can't ask why it ended, so it counts that
# as a failed start. Only then, and only between those two values, is it the script's doing (own_stops in [compare]).
STRIKES = "glassworks_shard_sentinel|strikes"
ASKS_WHY_SDK = 30
# Values that move by themselves, by entity.
MOVES = re.compile(r"^(app_(memory|uptime|version|update)|update_status|memory_|storage_|cpu_|wifi_|sendspin_status|temperature|uptime)")
SECRET = re.compile(r"key|token|signin|sign_in|identity|psk|records|password|pin|mac|hardware_id")


def say(*a):
    print(*a, flush=True)


def port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def visible(view_class, dump):
    """Whether Android's dump of an activity's views has one of [view_class] that is VISIBLE (`Name{id V.E...`)."""
    return any(re.search(re.escape(view_class) + r"\{\w+ V", line) for line in dump.splitlines())


class Emulator:
    def __init__(self, package, out):
        self.serial, self.package, self.out = os.environ.get("ANDROID_SERIAL", ""), package, out
        if not self.serial.startswith("emulator-") or self.sh("getprop ro.kernel.qemu").strip() != "1" and self.sh("getprop ro.boot.qemu").strip() != "1":
            sys.exit(f"ANDROID_SERIAL is {self.serial or 'not set'}: this only runs on an emulator, never on a panel")

    def adb(self, *a, timeout=90, binary=False):
        p = subprocess.run([os.environ.get("ADB", "adb"), "-s", self.serial, *a], capture_output=True, timeout=timeout)
        return p.stdout if binary else (p.stdout + p.stderr).decode("utf-8", "replace").replace("\r", "")

    def sh(self, cmd, **k):
        return self.adb("shell", cmd, **k)

    def install(self, apk, *flags):
        said = self.adb("install", *flags, apk, timeout=300)
        if "Success" not in said:
            sys.exit(f"{os.path.basename(apk)} didn't install: {said.strip()[-300:]}")

    def launch(self):
        """As someone taps its icon: Android picks the entry (a wall panel's and Pocket's are two)."""
        found = self.sh(f"cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER {self.package}")
        entry = found.split()
        said = self.sh(f"am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n {entry[-1] if entry else ''}")
        if "Error" in said or "Status: ok" not in said:
            with open(os.path.join(self.out, "didnt-start.log"), "w", encoding="utf-8") as f:
                f.write(f"{found}\n{said}\n{self.adb('logcat', '-d', timeout=120)}")
            self.shot("didnt-start")
            sys.exit(f"the app didn't start: its entry is {found.split()}, Android said {said.strip()[:600]} (more in didnt-start.log)")

    def stop(self):
        self.sh(f"am force-stop {self.package}")

    def shot(self, name):
        with open(os.path.join(self.out, f"{name}.png"), "wb") as f:
            f.write(self.adb("exec-out", "screencap", "-p", binary=True))

    def texts(self):
        """[(text, x, y)] on the screen."""
        self.sh("uiautomator dump /sdcard/update-check.xml")
        xml = self.adb("exec-out", "cat", "/sdcard/update-check.xml", binary=True).decode("utf-8", "replace")
        out = []
        for node in re.findall(r"<node [^>]*>", xml):
            box = re.search(r'bounds="\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]"', node)
            for t in re.findall(r'(?:text|content-desc)="([^"]*)"', node):
                if t and box:
                    x0, y0, x1, y1 = map(int, box.groups())
                    out.append((t, (x0 + x1) // 2, (y0 + y1) // 2))
        return out

    def shows(self, view_class):
        """Whether a view of [view_class] (a part of its name) is on the app's screen and visible. By the package: opened from
        its icon, the activity goes by the launcher entry's name."""
        return visible(view_class, self.sh(f"dumpsys activity {self.package}"))


# The buttons of the setup screens; the first one found is tapped. Before #4484 the setup had its list of steps on the left.
OLD_SETUP = ("Sign in on this panel instead", "Sign in on this panel", "Continue", "Not now", "Skip for now", "Skip", "Got it", "Next", "Done")
ENGINES = {"vitro": "Faster", "web": "Familiar"}
# The login page lies under the welcome, so its button comes last.
SETUP = ("Get started", "Sign in on this panel instead", *ENGINES.values(), "Open", "Continue", "Do this later", "Not now", "Go on without it",
         "Restart now", "Log in")


# They start as that button does: a row that makes the app Android's home, and what the "Add it in Home Assistant" step says.
NOT_OPEN = ("Open by itself", "Open Home Assistant on your phone")


def next_tap(found, engine, picked):
    """What to tap on a screen that shows [found] ([Emulator.texts]): (its words, x, y), or None. [picked]: the engine's
    question is answered, and its answer stays on the screen."""
    names = {t for t, _, _ in found}
    if {"Panes", "Dashboard"} <= names:                    # the older setup's own list: its buttons are right of it
        left = max(x for t, x, _ in found if t == "Dashboard")
        return next(((w, x, y) for w in OLD_SETUP for t, x, y in reversed(found) if t == w and x > left + 100), None)
    skip = set(ENGINES.values()) - (set() if picked else {ENGINES[engine]})
    for want in SETUP:
        for t, x, y in found:
            # "Open" has the dashboard's name after it.
            if want not in skip and (t == want or want == "Open" and t.startswith("Open ") and not t.startswith(NOT_OPEN)):
                return want, x, y
    return None


def set_up(emu, engine):
    """Through the setup screens, as someone at the panel would, until the dashboard is there and nothing of setup is."""
    picked, alone, last, same = False, 0, None, 0
    for step in range(40):
        found = emu.texts()
        last, same = found, same + 1 if found == last else 0
        if same == 12:  # over a minute on one screen: nothing more will come
            break
        tap = next_tap(found, engine, picked)
        if tap:
            want, x, y = tap
            say(f"  setup: {want}")
            emu.sh(f"input tap {x} {y}")
            picked, alone = picked or want == ENGINES[engine], 0
        elif any("Living room" in t for t, _, _ in found):
            # The dashboard also shows for a moment between two screens of setup.
            alone += 1
            if alone == 3:
                return
        else:
            alone = 0
        time.sleep(6)
    emu.shot("setup-stuck")
    say("  on the screen: " + " | ".join(dict.fromkeys(t for t, _, _ in found))[:600])
    sys.exit("setup didn't get to the dashboard: see setup-stuck.png")


# ---- the panel as Home Assistant sees it

async def connected(where, key):
    from aioesphomeapi import APIClient
    err = None
    for _ in range(20):
        api = APIClient("127.0.0.1", where, None, noise_psk=key)
        try:
            await api.connect(login=False)
            return api
        except Exception as e:  # noqa: BLE001  the app is starting, or refuses: the last reason is what counts
            err = e
            await asyncio.sleep(2)
    sys.exit(f"no connection to the panel's ESPHome API: {type(err).__name__} {err}")


async def states(api):
    entities, _ = await api.list_entities_services()
    got = {}
    api.subscribe_states(lambda s: got.__setitem__(s.key, s))
    await asyncio.sleep(3)
    return entities, got


async def change_settings(where, key):
    """Every switch the other way, every number and choice to another one. Some make the app start over: then on from there."""
    done = set()
    for _ in range(8):
        api = await connected(where, key)
        entities, now = await states(api)
        left = [e for e in entities if e.object_id not in done and e.key in now and not any(x in e.object_id for x in NOT_SETTINGS)
                and type(e).__name__ in ("SwitchInfo", "NumberInfo", "SelectInfo")]
        if not left:
            break
        for e in left:
            was, kind = now[e.key].state, type(e).__name__
            try:
                if kind == "SwitchInfo":
                    to = not was
                    api.switch_command(e.key, to)
                elif kind == "NumberInfo":
                    to = e.min_value + e.step * round((e.max_value - e.min_value) * .4 / e.step)
                    api.number_command(e.key, to)
                else:
                    to = next((o for o in reversed(e.options) if o != was), was)
                    api.select_command(e.key, to)
            except Exception:  # noqa: BLE001  the app went: the rest on the next connection
                break
            done.add(e.object_id)
            say(f"  {e.object_id}: {was} -> {to}")
            await asyncio.sleep(.6)
        await asyncio.sleep(12)
        with contextlib.suppress(Exception):
            await api.disconnect()
    say(f"  {len(done)} settings changed through their entities")
    return done


async def turn(where, key):
    api = await connected(where, key)
    entities, _ = await states(api)
    for e in entities:
        if e.object_id == "screen_rotation":
            api.select_command(e.key, "Portrait")
    await asyncio.sleep(2)
    await api.disconnect()


async def seen(where, key):
    api = await connected(where, key)
    info = (await api.device_info()).to_dict()
    entities, now = await states(api)
    out = {"device": {k: info.get(k) for k in ("name", "friendly_name", "mac_address", "model", "manufacturer")}, "entities": {}}
    for e in entities:
        s = now.get(e.key)
        state = {k: v for k, v in s.to_dict().items() if k not in ("key", "device_id") and not isinstance(v, (bytes, memoryview))} if s else None
        d = e.to_dict()
        out["entities"][e.object_id] = {"key": e.key, "type": type(e).__name__, "name": e.name, "options": d.get("options"),
                                        "off by default": d.get("disabled_by_default"), "state": state}
    await api.disconnect()
    return out


# ---- what the app stores

def stored(emu):
    """{"file|key": (type, value)} of every preferences file."""
    out = {}
    for f in emu.sh(f"run-as {emu.package} ls shared_prefs").split():
        if not f.endswith(".xml"):
            continue
        with contextlib.suppress(ET.ParseError):
            for e in ET.fromstring(emu.adb("exec-out", "run-as", emu.package, "cat", f"shared_prefs/{f}", binary=True)):
                value = e.get("value") if e.get("value") is not None else e.text if e.tag == "string" else sorted(x.text or "" for x in e)
                out[f"{f[:-4]}|{e.get('name')}"] = (e.tag, value)
    if not out:
        sys.exit("the app's settings can't be read: is it a debug build?")
    return out


def write_settings(emu, values, name="kiosk"):
    """Into the stopped app's preferences file [name], which is made if the app has none yet."""
    has = f"{name}.xml" in emu.sh(f"run-as {emu.package} ls shared_prefs").split()
    root = ET.fromstring(emu.adb("exec-out", "run-as", emu.package, "cat", f"shared_prefs/{name}.xml", binary=True)) if has else ET.Element("map")
    for key, v in values.items():
        for e in [e for e in root if e.get("name") == key]:
            root.remove(e)
        tag = {bool: "boolean", int: "int", float: "float", str: "string"}[type(v)]
        e = ET.SubElement(root, tag, {"name": key})
        if tag == "string":
            e.text = v
        else:
            e.set("value", str(v).lower())
    with tempfile.NamedTemporaryFile("wb", suffix=".xml", delete=False) as f:
        f.write(ET.tostring(root, encoding="utf-8", xml_declaration=True))
    try:
        emu.adb("push", f.name, "/data/local/tmp/update-check.xml")
    finally:
        os.unlink(f.name)
    emu.sh(f"run-as {emu.package} sh -c 'cat /data/local/tmp/update-check.xml > shared_prefs/{name}.xml'; rm /data/local/tmp/update-check.xml")


def warm_files(emu):
    """How many files Vitro's warm start has: the new version opens the dashboard from what the old one left there."""
    return len(emu.sh(f"run-as {emu.package} find cache/vitro-warm -type f 2>/dev/null").split())


def add_shard(emu, gwp, shard):
    """The debug build's own way in (core/src/debug, ShardDebugReceiver)."""
    name = os.path.basename(gwp)
    emu.adb("push", gwp, f"/data/local/tmp/{name}")
    emu.sh(f"run-as {emu.package} sh -c 'mkdir -p files/shard-drop && cp /data/local/tmp/{name} files/shard-drop/'")
    send = f"am broadcast -n {emu.package}/dev.glassworks.shards.ShardDebugReceiver -a dev.glassworks.debug.SHARD"
    for args in (f"--es op install --es file {name}", f"--es op enable --es id {shard}"):
        said = re.search(r'data="([^"]*)"', emu.sh(f"{send} {args}"))
        say(f"  shard: {said.group(1) if said else 'no answer'}")


# ---- the comparison

def added_options(x, y):
    """The options select [y] has beside all of [x]'s, which is no loss: none when one of them is gone, or another is
    chosen now."""
    p, q = x["options"] or [], y["options"] or []
    return [o for o in q if o not in p] if p and set(p) <= set(q) and x["state"] == y["state"] else []


def compare(what, a, b, own_stops=False):
    """Prints how [b] (stored, seen) differs from [a]; returns what counts against the update. [own_stops]: this script
    force-stopped the app before one of them, on an Android where the app can't tell that from a crash ([STRIKES])."""
    bad = []
    hide = lambda k, v: "(not shown)" if SECRET.search(k.split("|")[-1]) else str(v)[:90]  # noqa: E731
    say(f"\n{what}")
    (sa, ea), (sb, eb) = a, b

    def same(k):
        ours = own_stops and k == STRIKES and k in sa and k in sb and {sa[k], sb[k]} <= {("int", "0"), ("int", "1")}
        return sa.get(k) == sb.get(k) or ours or bool(STARTS.match(k))
    for k in sorted(set(sa) | set(sb)):
        if same(k):
            continue
        if k not in sa:
            say(f"  new      {k} = {hide(k, sb[k][1])}")
            continue
        bad.append(f"  {'GONE' if k not in sb else 'CHANGED'}  {k}: {hide(k, sa[k])} -> {hide(k, sb[k]) if k in sb else ''}")
    if ea and eb:
        for k, v in ea["device"].items():
            if v != eb["device"][k]:
                bad.append(f"  CHANGED  device {k}" + ("" if "mac" in k else f": {v} -> {eb['device'][k]}"))
        for k in sorted(set(ea["entities"]) | set(eb["entities"])):
            x, y = ea["entities"].get(k), eb["entities"].get(k)
            if x is None:
                say(f"  new      entity {k}{'' if y['off by default'] else ', ON by default'}")
            elif y is None:
                bad.append(f"  GONE     entity {k}")
            else:
                def only(p, q):
                    """What of [p] isn't in [q], for two states: the rest of a long one would hide it."""
                    return {f: v for f, v in p.items() if v != q.get(f)} if isinstance(p, dict) and isinstance(q, dict) else p
                more = added_options(x, y)
                if more:
                    say(f"  new      option {', '.join(map(str, more))} of entity {k}")
                bad += [f"  CHANGED  entity {k}, {w}: {str(only(x[w], y[w]))[:300]} -> {str(only(y[w], x[w]))[:300]}" for w in x if x[w] != y[w] and not (w == "state" and MOVES.match(k)) and not (w == "options" and more)]
    kept = len([k for k in sa if k in sb and same(k)])
    say(f"  kept     {kept} of {len(sa)} stored values" + (f", {len(ea['entities'])} entities before, {len(eb['entities'])} after" if ea and eb else ""))
    for line in bad:
        say(line)
    return bad


def crashes(emu, name):
    log = emu.adb("logcat", "-d", timeout=120)
    with open(os.path.join(emu.out, f"{name}.log"), "w", encoding="utf-8") as f:
        f.write(log)
    n = len(re.findall(rf"FATAL EXCEPTION[^\n]*\n[^\n]*Process: {re.escape(emu.package)}", log))
    return [f"  CRASHED  {n} time(s) in {name}: see {name}.log"] if n else []


def seeded(engine, since_beta_1):
    """The "file|key" of everything written into the old version beside its entities."""
    files = {"kiosk": SETTINGS | (SINCE_BETA_1 if since_beta_1 else {}), "vitro_energy": ENERGY if since_beta_1 else {},
             "ha_page_storage": page_storage(since_beta_1) if engine == "vitro" else {}}
    return [f"{f}|{k}" for f, values in files.items() for k in values]


def from_storage(drawn, asked, must):
    """What the new version showed while Home Assistant held the dashboard back: [drawn], the dashboard. [asked]: the home's
    notes ([held]). [must]: the old version's stored dashboard is of the new one's kind."""
    if "held" not in asked or "given" in asked:
        return [f"  UNKNOWN  what the stored dashboard looks like: Home Assistant's answer wasn't held ({asked})"]
    say(f"  before Home Assistant gave the dashboard: {'drawn from what the old version stored' if drawn else 'nothing drawn'}")
    return [] if drawn or not must else ["  MISSING  the dashboard the old version stored: not drawn before Home Assistant's answer"]


def screensaver(emu, view):
    """Waits for the shard's screensaver and pictures it: what counts against the update when [view] never comes up."""
    say(f"\nThe screensaver, {SETTINGS['screensaver_sec']} s with nobody there")
    end = time.time() + SETTINGS["screensaver_sec"] + 45
    while time.time() < end and not emu.shows(view):
        time.sleep(5)
    up = emu.shows(view)
    time.sleep(5)  # A view counts as visible from the moment it's added, before it has drawn anything.
    emu.shot("4-screensaver")
    say(f"  {view} is {'on the screen' if up else 'not on the screen'}")
    return [] if up else [f"  MISSING  {view}: the screensaver didn't come up"]


def updated(emu, a, home, hold):
    """The whole way: [a].old set up, [a].new over it, one more start. [hold]: see [made_up_home]."""
    api, key = port(), base64.b64encode(os.urandom(32)).decode()

    def tunnel():
        emu.adb("reverse", "tcp:8189", f"tcp:{home}")
        emu.adb("forward", f"tcp:{api}", "tcp:6053")

    def look(name):
        got = (stored(emu), asyncio.run(seen(api, key)))
        emu.shot(name)
        return got
    say(f"The old version, with {a.engine}")
    tunnel()
    emu.install(a.old, "-g")
    emu.adb("logcat", "-c")
    emu.sh(f"am start -W -n {emu.package}/{MAIN} --es url http://127.0.0.1:8189{DASHBOARD} --es api_key {key} --ez api_encryption true")
    time.sleep(10)
    set_up(emu, a.engine)
    since_beta_1 = "timer_sound" in asyncio.run(change_settings(api, key))
    if a.shard:
        add_shard(emu, a.shard, a.shard_id)
    emu.stop()
    write_settings(emu, SETTINGS | {"vitro_enabled": a.engine == "vitro"} | ({"screensaver": a.shard_id} if a.shard else {}) | (SINCE_BETA_1 if since_beta_1 else {}))
    if since_beta_1:
        write_settings(emu, ENERGY, "vitro_energy")
    if a.engine == "vitro":
        write_settings(emu, page_storage(since_beta_1), "ha_page_storage")
    emu.launch()
    time.sleep(20)
    asyncio.run(turn(api, key))
    emu.stop()
    emu.launch()
    time.sleep(25)
    old = look("1-old")
    left = [k for k in seeded(a.engine, since_beta_1) if k not in old[0]]
    if left:
        sys.exit(f"the old version didn't keep what was set for it, so the update can't be checked for it: {', '.join(left)}")
    warm = warm_files(emu)
    say(f"  {len(old[0])} stored values, {warm} files for a warm start")
    if a.engine == "vitro" and not warm:
        sys.exit("the old version kept nothing for a warm start, so the update can't be checked for it")
    bad = crashes(emu, "old")
    emu.adb("logcat", "-c")

    own_stops = int(emu.sh("getprop ro.build.version.sdk")) < ASKS_WHY_SDK
    say("The new version over it")
    if a.engine == "vitro":
        open(hold, "w").close()  # before the install: the app starts by itself after it
    emu.install(a.new, "-r")
    time.sleep(6)
    tunnel()
    emu.launch()
    time.sleep(20)
    if a.engine == "vitro":
        drawn = any("Living room" in t for t, _, _ in emu.texts())
        emu.shot("2-from-storage")
        asked = []
        with contextlib.suppress(FileNotFoundError), open(f"{hold}.log", encoding="utf-8") as f:
            asked = f.read().split()
        os.unlink(hold)
        bad += from_storage(drawn, asked, since_beta_1)
    time.sleep(15)
    new = look("2-new")
    bad += compare("After the update", old, new, own_stops)
    emu.stop()
    emu.launch()
    time.sleep(25)
    bad += compare("After one more start", new, look("3-new-started-again"), own_stops)
    if a.shard and a.saver_view:
        bad += screensaver(emu, a.saver_view)
    return bad + crashes(emu, "new")


def fresh(emu, a):
    """Installed and opened once, never set up, then updated; and [a].new on its own. Which screen each comes to is printed."""
    def screen(name):
        time.sleep(20)
        emu.shot(name)
        at = re.search(r"ResumedActivity[:=] ?ActivityRecord\{\S+ \S+ (\S+)", emu.sh("dumpsys activity activities"))
        say(f"  {name}: {at.group(1) if at else 'no screen'}")
    say("Installed, opened once, never set up")
    emu.install(a.old)
    emu.launch()
    screen("1-old")
    emu.stop()
    before = stored(emu)
    emu.adb("logcat", "-c")
    emu.install(a.new, "-r")
    emu.launch()
    screen("2-new")
    emu.stop()
    bad = compare("After the update", (before, None), (stored(emu), None))
    emu.adb("uninstall", emu.package)
    say("\nA fresh install of the new version")
    emu.install(a.new)
    emu.launch()
    screen("3-fresh")
    return bad + crashes(emu, "new")


@contextlib.contextmanager
def made_up_home(hold):
    """tools/perf's fake Home Assistant, with a login page in front of its sign-in: its port. It gives no dashboard while the
    file [hold] exists ([held])."""
    at = port()
    p = subprocess.Popen([sys.executable, os.path.abspath(__file__), "--serve-home", str(at)], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                         env=os.environ | {"UPDATE_CHECK_HOLD": hold})
    try:
        for _ in range(120):
            with contextlib.suppress(OSError), socket.create_connection(("127.0.0.1", at), 1):
                break
            if p.poll() is not None:
                sys.exit("the made-up Home Assistant didn't start: run python3 tools/perf/hafrontend.py once to see why")
            time.sleep(1)
        yield at
    finally:
        p.terminate()


def signed_in(answer):
    """The made-up home's sign-in [answer] with a token as Home Assistant's, which names the sign-in ("iss"): Vitro keeps what
    a warm start needs only under that name."""
    iss = base64.urlsafe_b64encode(b'{"iss":"update-check"}').rstrip(b"=")
    return answer.replace(b'"clarity-access"', b'"e30.' + iss + b'.c2lnbmF0dXJl"')


def held(answer, flag, wait=time.sleep):
    """A made-up home's [answer] that comes only once the file [flag] is gone, without keeping its other answers waiting.
    [flag] + ".log" gets a line when one is held and when it's given."""
    def note(what):
        with open(f"{flag}.log", "a", encoding="utf-8") as f:
            f.write(what + "\n")

    def later(c, m):
        while os.path.exists(flag):
            wait(.2)
        answer(c, m)
        note("given")

    def handler(c, m):
        if not os.path.exists(flag):
            return answer(c, m)
        note("held")
        threading.Thread(target=later, args=(c, m), daemon=True).start()
    return handler


def serve_home(at):
    sys.path.insert(0, PERF)
    sys.argv = ["fakeha.py", "--port", str(at), "--no-harness"]
    import fakeha
    get = fakeha.Handler.do_GET

    def do_GET(self):
        if self.path.startswith("/auth/authorize") and "go=1" not in self.path:
            page = ('<meta name=viewport content="width=device-width"><body style="font:20px sans-serif;padding:40px">'
                    f'<h2>Made-up login</h2><a style="font-size:28px" href="{self.path}&go=1">Log in</a>').encode()
            self.send_response(200)
            self.send_header("Content-Type", "text/html")
            self.send_header("Content-Length", str(len(page)))
            self.end_headers()
            self.wfile.write(page)
            return None
        return get(self)
    send = fakeha.Handler.send_bytes

    def send_bytes(self, status, body, *more, **named):
        return send(self, status, signed_in(body) if self.path.startswith("/auth/token") else body, *more, **named)
    fakeha.Handler.do_GET = do_GET
    fakeha.Handler.send_bytes = send_bytes
    if os.environ.get("UPDATE_CHECK_HOLD"):
        fakeha.HANDLERS["lovelace/config"] = held(fakeha.HANDLERS["lovelace/config"], os.environ["UPDATE_CHECK_HOLD"])
    fakeha.main()


def main():
    if sys.argv[1:2] == ["--serve-home"]:
        return serve_home(sys.argv[2])
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--old", required=True, help="the installed version's debug APK")
    ap.add_argument("--new", required=True, help="the version that goes over it")
    ap.add_argument("--engine", choices=("vitro", "web"), default="vitro")
    ap.add_argument("--fresh", action="store_true", help="never set up instead, and a fresh install of --new")
    ap.add_argument("--shard", help="a released shard's .gwp to install before the update; its screensaver is picked")
    ap.add_argument("--shard-id", default="photos")
    ap.add_argument("--saver-view", default=".photos.PhotoView", help="the view its screensaver draws; empty: don't wait for it")
    ap.add_argument("--package", default="dev.glassworks.generic_android")
    ap.add_argument("--out", default=os.path.join("build", "update-check"))
    ap.add_argument("--wipe", action="store_true", help="remove the app from the emulator first")
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    emu = Emulator(a.package, a.out)
    if f"package:{a.package}\n" in emu.sh("pm list packages"):
        if not a.wipe:
            sys.exit(f"{a.package} is on the emulator already: --wipe removes it, with its settings")
        emu.adb("uninstall", a.package)
    t0 = time.time()
    if a.fresh:
        bad = fresh(emu, a)
    else:
        with tempfile.TemporaryDirectory() as d, made_up_home(os.path.join(d, "hold")) as home:
            bad = updated(emu, a, home, os.path.join(d, "hold"))
    say(f"\n{'NOT the same after the update:' if bad else 'The same after the update.'} ({time.time() - t0:.0f} s, pictures and logs in {a.out})")
    for line in bad:
        say(line)
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
