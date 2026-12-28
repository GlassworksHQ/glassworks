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
([STARTS], and [STRIKES] after this script's own force-stops). New keys and entities are printed, and are no failure.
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
    "return_to_dashboard_on_idle": False, "camera_sensitivity": 7,
}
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
        entry = self.sh(f"cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER {self.package}").split()
        said = self.sh(f"am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n {entry[-1] if entry else ''}")
        if "Error" in said or "Status: ok" not in said:
            sys.exit(f"the app didn't start: {said.strip()[-300:]}")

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
            if want not in skip and (t == want or want == "Open" and t.startswith("Open ")):
                return want, x, y
    return None


def set_up(emu, engine):
    """Through the setup screens, as someone at the panel would, until the dashboard is there and nothing of setup is."""
    picked, alone = False, 0
    for step in range(40):
        found = emu.texts()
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


def write_settings(emu, values):
    root = ET.fromstring(emu.adb("exec-out", "run-as", emu.package, "cat", "shared_prefs/kiosk.xml", binary=True))
    for name, v in values.items():
        for e in [e for e in root if e.get("name") == name]:
            root.remove(e)
        tag = {bool: "boolean", int: "int", float: "float", str: "string"}[type(v)]
        e = ET.SubElement(root, tag, {"name": name})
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
    emu.sh(f"run-as {emu.package} sh -c 'cat /data/local/tmp/update-check.xml > shared_prefs/kiosk.xml'; rm /data/local/tmp/update-check.xml")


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
                bad += [f"  CHANGED  entity {k}, {w}: {str(x[w])[:90]} -> {str(y[w])[:90]}" for w in x if x[w] != y[w] and not (w == "state" and MOVES.match(k))]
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


def updated(emu, a, home):
    """The whole way: [a].old set up, [a].new over it, one more start."""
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
    asyncio.run(change_settings(api, key))
    if a.shard:
        add_shard(emu, a.shard, a.shard_id)
    emu.stop()
    write_settings(emu, SETTINGS | {"vitro_enabled": a.engine == "vitro"} | ({"screensaver": a.shard_id} if a.shard else {}))
    emu.launch()
    time.sleep(20)
    asyncio.run(turn(api, key))
    emu.stop()
    emu.launch()
    time.sleep(25)
    old = look("1-old")
    bad = crashes(emu, "old")
    emu.adb("logcat", "-c")

    own_stops = int(emu.sh("getprop ro.build.version.sdk")) < ASKS_WHY_SDK
    say("The new version over it")
    emu.install(a.new, "-r")
    time.sleep(6)
    tunnel()
    emu.launch()
    time.sleep(30)
    new = look("2-new")
    bad += compare("After the update", old, new, own_stops)
    emu.stop()
    emu.launch()
    time.sleep(25)
    bad += compare("After one more start", new, look("3-new-started-again"), own_stops)
    if a.shard and a.saver_view:
        say(f"\nThe screensaver, {SETTINGS['screensaver_sec']} s with nobody there")
        end = time.time() + SETTINGS["screensaver_sec"] + 45
        while time.time() < end and not emu.shows(a.saver_view):
            time.sleep(5)
        up = emu.shows(a.saver_view)
        emu.shot("4-screensaver")
        say(f"  {a.saver_view} is {'on the screen' if up else 'not on the screen'}")
        bad += [] if up else [f"  MISSING  {a.saver_view}: the screensaver didn't come up"]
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
def made_up_home():
    """tools/perf's fake Home Assistant, with a login page in front of its sign-in: its port."""
    at = port()
    p = subprocess.Popen([sys.executable, os.path.abspath(__file__), "--serve-home", str(at)], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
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
    fakeha.Handler.do_GET = do_GET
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
        with made_up_home() as home:
            bad = updated(emu, a, home)
    say(f"\n{'NOT the same after the update:' if bad else 'The same after the update.'} ({time.time() - t0:.0f} s, pictures and logs in {a.out})")
    for line in bad:
        say(line)
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
