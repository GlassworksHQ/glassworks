"""Why a view opens slowly: the kiosk's own split of each view open, and whether the app was compiled (MIT). Pure
functions, no adb. The split is diagnostics only; the compile state makes a grade provisional when the app measured
wasn't compiled (report.grade_part).

What it reads (docs/perf.md, "Why a view opens slowly"):
- `frame` and `frames` lines (dev.glassworks.clarity.ClarityFrames, the core, every engine): each frame of the app's
  window over 50 ms while a reference view opens, split by Android's FrameMetrics phases, and the window's sums. With
  profile.sh only, the window also has the main thread's time between frames (`main`), which FrameMetrics doesn't see;
  a graded run leaves it out. They carry the view (`view`), not a page's nonce: the core doesn't know the page's.
- `vitro-build` lines (VitroClarity, Vitro only, with the view's nonce): where Vitro's build of the view went.
- `dumpsys package dexopt`: how ART compiled the app. An app left at `verify` or running from its APK
  (`run-from-apk`) runs its Kotlin interpreted or JIT-compiled, and every timing is slower than the app's own.
"""
import re
import statistics

# FrameMetrics' phases, as the kiosk's `frame` lines name them, in the order a frame goes through them.
PHASES = ["unknown_delay", "input_handling", "animation", "layout_measure", "draw", "sync", "command_issue",
          "swap_buffers"]
PHASE_WORDS = {"unknown_delay": "waiting for the main thread", "input_handling": "input", "animation": "animation",
               "layout_measure": "layout and measure", "draw": "draw", "sync": "sync",
               "command_issue": "command issue", "swap_buffers": "swap buffers"}
NATIVE_LINES = ("frame", "frames")
# The most slow frames a view keeps in a run's file (the kiosk logs at most 60 a window).
MAX_FRAMES = 60

# ART's compiler filters that compile the app's code ahead of time. Anything else (verify, quicken, extract,
# run-from-apk, assume-verified) leaves most of it to the interpreter and the JIT.
COMPILED = {"speed-profile", "speed", "everything"}
DEXOPT_RE = re.compile(r"^\s*([\w-]+): \[status=([^\]]*)\] \[reason=([^\]]*)\]")
# Android 8.0 (`Instruction Set: <isa>` + `status: <dump>`) and Android 8.1 (`<isa>: <dump>`), both calling ART's
# OatFileAssistant::GetStatusDump() (android-8.0.0_r51 and android-8.1.0_r81).
DEXOPT8_ISA_RE = re.compile(r"^\s*(arm64|arm|x86_64|x86|mips64|mips|riscv64):\s*(.*)$")
DEXOPT8_INSTR_RE = re.compile(r"^\s*Instruction Set:\s*([\w-]+)\s*$")
DEXOPT8_STATUS_RE = re.compile(r"^\s*status:\s*(.*)$")
DEXOPT8_ENTRY_RE = re.compile(r"[^\s\[\]]+\[status=(kOat\w+),\s*(?:compilation_filter=([^\s,\]]+)|(vdex-only))\]")
OAT8_KNOWN = {"kOatUpToDate", "kOatDexOutOfDate", "kOatBootImageOutOfDate", "kOatRelocationOutOfDate"}
OAT8_USEABLE = {"kOatUpToDate", "kOatRelocationOutOfDate"}
# ProfileInstaller's receiver answers 1 (RESULT_INSTALL_SUCCESS) when it wrote the app's baseline profile.
PROFILE_INSTALLED = 1
# A compile that took longer than this is given up on (perfrun.py compile); the run goes on, provisional.
COMPILE_TIMED_OUT = "timed out"


def _oat8_entry_status(oat_status, cfilter, vdex_only):
    """Effective compile status of one OatFileAssistant::GetStatusDump entry (AOSP android-8.0/8.1).
    Only kOatUpToDate executes compiled native code (OatFileInfo::ReleaseFileForUse reloads kOatRelocationOutOfDate
    non-executable to interpret, and returns null for kOatDexOutOfDate / kOatBootImageOutOfDate / vdex-only)."""
    if vdex_only:
        return "vdex-only"
    if oat_status == "kOatUpToDate":
        return cfilter
    return oat_status


def _parse_dexopt_8(raw):
    """Parse one OatFileAssistant::GetStatusDump() string (android-8.0.0_r51 / android-8.1.0_r81) -> effective status
    string, or None if unparseable or ambiguous between an oat and an odex entry."""
    s = " ".join(raw.split())
    if s == "invalid[]":
        return "run-from-apk"
    pos, entries = 0, []
    for m in DEXOPT8_ENTRY_RE.finditer(s):
        if s[pos:m.start()].strip():
            return None
        oat_status, cfilter, vdex_only = m.group(1), m.group(2), bool(m.group(3))
        if oat_status not in OAT8_KNOWN:
            return None
        entries.append((oat_status, cfilter, vdex_only))
        pos = m.end()
    if pos == 0 or s[pos:].strip() or len(entries) > 2:
        return None
    if len(entries) == 1:
        return _oat8_entry_status(*entries[0])
    # Two entries: GetStatusDump() always prints oat_ first, odex_ second. Follow OatFileAssistant::GetBestInfo():
    # when dex_parent_writable_ is true, ART picks odex_; when false, it picks oat_ if oat_.IsUseable()
    # (kOatUpToDate or kOatRelocationOutOfDate), else odex_ if kOatUpToDate. Since dumpsys does not record
    # dex_parent_writable_, settle only when both branches agree; otherwise return None (unknown).
    (oat_s, oat_f, oat_v), (odex_s, odex_f, odex_v) = entries
    e_oat = _oat8_entry_status(oat_s, oat_f, oat_v)
    e_odex = _oat8_entry_status(odex_s, odex_f, odex_v)
    if oat_s not in OAT8_USEABLE:
        if odex_s == "kOatUpToDate":
            return e_odex
        return e_odex if e_oat == e_odex else "run-from-apk"
    return e_oat if e_oat == e_odex else None


def parse_dexopt(text, package):
    """`dumpsys package dexopt` -> [{isa, status, reason}] for `package`'s APKs (its `[package]` block), in order, in the
    forms Android 8 to 14 print (`arm: [status=…] [reason=…]` on Android 9–14; Android 8.0/8.1's GetStatusDump form,
    with `reason: None` since Android 8 prints none). [] when the package isn't listed (Android 6 has no such dump);
    None when it is, in a form this doesn't read (Android 7 prints `[compilation_filter=…, status=…]`) or when two
    Android 8 entries leave ART's choice open: then the state is unknown, never guessed."""
    out, inside, depth, listed = [], False, None, False
    cur_isa, in_secondary, sec_indent = None, False, None
    pending_isa, pending_parts, unsettled = None, [], False

    def flush():
        nonlocal pending_isa, pending_parts, unsettled
        if pending_isa is None:
            return
        status = _parse_dexopt_8(" ".join(pending_parts))
        if status is None:
            unsettled = True
        else:
            out.append({"isa": pending_isa, "status": status, "reason": None})
        pending_isa, pending_parts = None, []

    for line in text.splitlines():
        stripped = line.strip()
        indent = len(line) - len(line.lstrip())
        if stripped.startswith("[") and stripped.endswith("]") and " " not in stripped:
            if inside and indent <= depth:
                flush()
                break
            if stripped[1:-1] == package:
                inside, depth, listed = True, indent, True
            continue
        if not inside:
            continue
        if not stripped:
            flush()
            continue
        if in_secondary:
            if indent <= sec_indent:
                in_secondary, sec_indent = False, None
            else:
                continue
        if stripped == "known secondary dex files:":
            flush()
            in_secondary, sec_indent = True, indent
            continue
        if stripped.startswith(("path:", "used by other apps:", "class loader context:", "[location is ")):
            flush()
            continue
        m = DEXOPT_RE.match(line)
        if m:
            flush()
            out.append({"isa": m.group(1), "status": m.group(2), "reason": m.group(3)})
            continue
        m = DEXOPT8_INSTR_RE.match(line)
        if m:
            flush()
            cur_isa = m.group(1)
            continue
        m = DEXOPT8_STATUS_RE.match(line)
        if m and cur_isa:
            flush()
            pending_isa, pending_parts = cur_isa, [m.group(1)]
            continue
        m = DEXOPT8_ISA_RE.match(line)
        if m:
            flush()
            pending_isa, pending_parts = m.group(1), [m.group(2)]
            continue
        if pending_isa is not None:
            pending_parts.append(stripped)
    flush()
    if unsettled:
        return None
    return None if listed and not out else out


def compile_state(dexopt, primary_abi, before=None, clarity_compiled=False, **compile_run):
    """device.json's `compile`: how ART had compiled the app when it was measured (`dexopt`, the dexopt lines), as it
    was found (`before`, [] when Android didn't say), whether Clarity compiled it in between (`clarity_compiled`, with
    what the compile said in `compile_run`: the ProfileInstaller result, the compile's answer, the compiled code's size),
    the APK's primary ABI, and `compiled`: true, false, or None when Android didn't say in a form Clarity reads (Android 6
    has no such dump; it compiles an app in full when it installs). `warning` says what is wrong in a sentence, for
    stderr, the report and the grade's provisional reason; `notes` what to read the state with."""
    state = {"dexopt": dexopt or [], "before": (before if clarity_compiled else dexopt) or [],
             "clarity_compiled": clarity_compiled, **compile_run,
             "primary_cpu_abi": None if primary_abi in (None, "", "null") else primary_abi,
             "compiled": None, "warning": None}
    notes = []
    result = compile_run.get("profile_installer_result")
    if clarity_compiled and compile_run.get("profile_by") != "profman" and result != PROFILE_INSTALLED:
        # Without the baseline profile, speed-profile compiles only what the app's own runs have profiled.
        notes.append(f"ProfileInstaller answered {result} (not {PROFILE_INSTALLED}): the baseline profile may not "
                     "have been written, so speed-profile may have compiled little of the app")
    if notes:
        state["notes"] = notes
    if dexopt is None:
        state["warning"] = ("Android listed the app's dexopt state in a form Clarity doesn't read (Android 7?): "
                            "its compile state is unknown")
        return state
    if not dexopt:
        return state
    bad = [d for d in dexopt if d["status"] not in COMPILED or d.get("reason") == "run-from-apk"]
    timed_out = clarity_compiled and compile_run.get("compile_said") == COMPILE_TIMED_OUT
    state["compiled"] = not bad and not timed_out
    if bad or timed_out:
        d = (bad or dexopt)[0]
        how = (f"Clarity's compile didn't take ({compile_run.get('compile_said') or 'no answer'})" if clarity_compiled
               else "run without --no-compile, and Clarity compiles it first as an update does (ProfileInstaller's "
                    "profile, then cmd package compile -m speed-profile -f)")
        why = f", reason {d['reason']}" if d.get("reason") else ""
        state["warning"] = (f"the app wasn't compiled when measured ({d['isa']}: status {d['status']}{why}): "
                            f"ART ran its code interpreted or JIT-compiled, so every timing is slower "
                            f"than the app's own. {how[0].upper()}{how[1:]}")
    return state


def compile_line(comp):
    """report.md's one line on the compile state graded, or None for a run from before it was recorded."""
    if not comp:
        return None
    d = (comp.get("dexopt") or [None])[0]
    if d is None:
        return "Compile state: Android didn't say (no dexopt state Clarity reads; Android 6 compiles an app in full when it installs)."
    odex = f", compiled code {comp['odex_bytes'] / 1e6:.1f} MB" if comp.get("odex_bytes") else ""
    parts = [p for p in (d.get("reason"), d["isa"], comp.get("primary_cpu_abi")) if p]
    state = f"{d['status']} ({', '.join(parts)}{odex})"
    notes = "".join(f" Note: {n}." for n in comp.get("notes") or [])
    if comp.get("clarity_compiled"):
        b = (comp.get("before") or [None])[0]
        was = (f", from {b['status']} ({b['reason']})" if b.get("reason") else f", from {b['status']}") if b else ""
        # The update's own way is ProfileInstaller's broadcast: profman as root is that done surely (perfrun.profman_profile).
        by = (", its baseline profile written by profman as root, as an update's broadcast should leave it"
              if comp.get("profile_by") == "profman" else "")
        return f"Graded compiled: {state}. Clarity compiled the app before the runs, as an update does{was}{by}.{notes}"
    return f"Graded as installed (--no-compile): {state}.{notes}"


def attach_native(pl, entry, late=False):
    """A `frame` or `frames` line into a view's record (refstart's tiers, profile.sh's view): entry["frame_split"]
    holds the slow frames (`slow`, at most MAX_FRAMES) and the window's sums (`window`). `late`: it came after the next
    view had opened (a window that ran on past the view's usable), and says so (`late: true`)."""
    fs = entry.setdefault("frame_split", {"slow": []})
    if late:
        fs["late"] = True
    rec = {k: v for k, v in pl.items() if k not in ("t", "view")}
    if pl.get("t") == "frame":
        if len(fs["slow"]) < MAX_FRAMES:
            fs["slow"].append(rec)
        else:
            fs["dropped"] = fs.get("dropped", 0) + 1
    else:
        fs["window"] = rec


def _median(xs):
    xs = [x for x in xs if x is not None]
    return round(statistics.median(xs), 1) if xs else None


def view_split(entries):
    """One view's records across runs -> the medians report.md shows: the open window's length, each FrameMetrics
    phase's sum, Vitro's build split and, only where a run had it (profile.sh's), the main thread's time between frames.
    None when no run has any of it (an app before it, or Android before 8)."""
    wins = [(e.get("frame_split") or {}).get("window") for e in entries]
    wins = [w for w in wins if w]
    builds = [e.get("vitro_build") for e in entries if e.get("vitro_build")]
    if not wins and not builds:
        return None
    out = {"runs": len(wins)}
    if wins:
        out["window_ms"] = _median([w.get("ms") for w in wins])
        out["frames"] = _median([w.get("frames") for w in wins])
        out["slow_frames"] = _median([w.get("slow") for w in wins])
        out["phases_ms"] = {p: _median([(w.get("sum") or {}).get(p) for w in wins]) for p in PHASES}
        mains = [w["main"] for w in wins if w.get("main")]
        if mains:
            out["between_frames_ms"] = _median([m.get("between_ms") for m in mains])
            out["longest_between_ms"] = _median([m.get("longest_between_ms") for m in mains])
        late = sum(1 for e in entries if (e.get("frame_split") or {}).get("late"))
        if late:
            out["late_runs"] = late
    if builds:
        out["vitro"] = {k: _median([b.get(k) for b in builds]) for k in ("first_pass_ms", "chunks", "chunk_make_ms",
                                                                          "chunk_place_ms")}
        for k in ("measure", "layout"):
            out["vitro"][k + "_ms"] = _median([(b.get(k) or {}).get("ms") for b in builds])
            out["vitro"][k + "_passes"] = _median([(b.get(k) or {}).get("passes") for b in builds])
        types = {t for b in builds for t in (b.get("cards") or {})}
        cards = {t: _median([((b.get("cards") or {}).get(t) or {}).get("ms") for b in builds]) for t in types}
        out["vitro"]["cards_ms"] = dict(sorted(cards.items(), key=lambda kv: -(kv[1] or 0)))
    return out


def graphics(dump):
    """SurfaceFlinger's renderer and advertised EGL capabilities. No extension list means unknown."""
    result = {}
    renderer = re.search(r"(?m)^\s*GLES:\s*[^,\n]+,\s*([\w .()+/-]{1,96}),", dump)
    if renderer:
        result["gpu"] = renderer[1].strip()
    extensions = set(re.findall(r"\bEGL_[A-Z0-9]+_[a-z]\w*\b", dump))
    if extensions:
        result["buffer_age"] = "EGL_EXT_buffer_age" in extensions
        result["swap_damage"] = bool(extensions & {"EGL_KHR_swap_buffers_with_damage", "EGL_EXT_swap_buffers_with_damage"})
    return result


def attach_wait(line, entry):
    """Keep only cumulative numeric samples, including the last one before a timeout."""
    waits = line.get("waits")
    if not (isinstance(waits, list) and len(waits) == 5 and all(type(n) is int and n >= 0 for n in waits)):
        return
    fields = ("elapsed_ms", "max_wait_ms", "best_streak_ms", "last_probe_ms", "last_draw_ms", "sample_ms", "open", "live")
    sample = {k: line[k] for k in fields if type(line.get(k)) in (int, float) and 0 <= line[k] < 1e9}
    if all(k in sample for k in fields[:3]):
        sample.update({k: line[k] for k in ("buffer_age", "swap_damage") if isinstance(line.get(k), bool)})
        series = entry.setdefault("vitro_waits", [])
        series.append(dict(sample, waits=waits))
        del series[:-64]  # Five minutes at five-second intervals plus the final sample.


def wait_details(raw_refs):
    runs = []
    for r in raw_refs:
        entries = {"restart": r, "warmup": r.get("warmup") or {}, **(r.get("tiers") or {}), **(r.get("fallback") or {})}
        views = {k: e["vitro_waits"] for k, e in entries.items() if e and e.get("vitro_waits")}
        if views:
            late = [k for k in views if entries[k].get("timed_out_after") == "usable"]
            runs.append({"run": r["run"], "views": views, "timed_out": late})
    return runs


def wait_markdown(rep):
    runs = rep["detail"].get("vitro_waits")
    if not runs:
        return []
    samples = ((k in r["timed_out"], r["run"], k, v[-1]) for r in runs for k, v in r["views"].items())
    late, run, tier, s = max(samples, key=lambda x: (x[0], x[3]["elapsed_ms"]))
    g = {**rep["frame"]["device"].get("graphics", {}), **s}
    flags = {True: "yes", False: "no", None: "unknown"}
    return [f"Vitro run {run}, {tier}{' (timed out)' if late else ''} at {s['elapsed_ms']} ms. "
            f"Longest wait {s['max_wait_ms']} ms, longest good streak {s['best_streak_ms']} ms, "
            f"wait counts (≤8/16/50/100/>100 ms) {'/'.join(map(str, s['waits']))}, "
            f"last draw {_ms(s.get('last_draw_ms'))}, last probe {_ms(s.get('last_probe_ms'))}, "
            f"live/open streams {s.get('live', '?')}/{s.get('open', '?')} at {_ms(s.get('sample_ms'))}. "
            f"GPU {g.get('gpu', 'unknown')}, buffer age {flags[g.get('buffer_age')]}, "
            f"swap with damage {flags[g.get('swap_damage')]}.", ""]


def open_split(raw_refs):
    """report.json's `detail.open_split`: view_split for each view the graded runs opened (refstart-*.json)."""
    views = {}
    for r in raw_refs:
        for tier, e in (r.get("tiers") or {}).items():
            views.setdefault(tier, []).append(e)
    out = {t: s for t, s in ((t, view_split(es)) for t, es in views.items()) if s}
    return out or None


def _ms(v):
    return "n/a" if v is None else f"{v:.0f} ms"


def phases_words(phases, top=4):
    """The biggest phases, in words: "layout and measure 410 ms, draw 220 ms, …"."""
    ranked = sorted(((p, v) for p, v in (phases or {}).items() if v), key=lambda kv: -kv[1])[:top]
    return ", ".join(f"{PHASE_WORDS.get(p, p)} {_ms(v)}" for p, v in ranked) or "no frame over its budget"


def split_markdown(split):
    """report.md's lines for `detail.open_split` (not graded)."""
    if not split:
        return []
    out = ["", "## Detail: where each view's open went (not graded)", "",
           "From the kiosk's own frames while each view opened, until its main thread was free (median of runs). "
           "With the web engine, Home Assistant's own work runs in GeckoView's content process and isn't in it. The main "
           "thread's work between frames, which Android's frame metrics don't see, is profile.sh's: a graded run doesn't "
           "record it.", "",
           "| Page | Window | Frames (over 50 ms) | Where the frames' time went | Vitro build |",
           "|---|---|---|---|---|"]
    for t, s in split.items():
        v = s.get("vitro")
        build = (f"first pass {_ms(v['first_pass_ms'])}, {v['chunks'] or 0:.0f} chunks: make {_ms(v['chunk_make_ms'])}, "
                 f"place {_ms(v['chunk_place_ms'])}; measure {_ms(v['measure_ms'])}, layout {_ms(v['layout_ms'])}; "
                 + ", ".join(f"{k} {_ms(ms)}" for k, ms in list(v["cards_ms"].items())[:3])) if v else ""
        window = (_ms(s.get("window_ms")) + (f" ({s['late_runs']} late)" if s.get("late_runs") else "")
                  if "window_ms" in s else "")
        frames = f"{s['frames']:.0f} ({s['slow_frames']:.0f})" if s.get("frames") is not None else ""
        out.append(f"| {t} | {window} | {frames} | {phases_words(s.get('phases_ms')) if 'window_ms' in s else ''} "
                   f"| {build} |")
    return out


# ---- simpleperf (profile.sh --simpleperf)

SP_ROW_RE = re.compile(r"^\s*([\d.]+)%\s+(\d+)\s+(.+?)\s*$")


def parse_simpleperf(text, top=30):
    """`simpleperf report --sort tid,symbol,dso` -> [{pct, tid, symbol, dso}], its first `top` rows. The shared
    object is the row's last word (a path); the symbol is what comes between (a C++ one has spaces)."""
    rows = []
    for line in text.splitlines():
        m = SP_ROW_RE.match(line)
        if not m:
            continue
        rest = m.group(3).rsplit(None, 1)
        sym, dso = (rest[0], rest[1]) if len(rest) == 2 else (rest[0], "")
        rows.append({"pct": float(m.group(1)), "tid": int(m.group(2)), "symbol": sym.strip(), "dso": dso})
        if len(rows) >= top:
            break
    return rows


def threads(text):
    """`for t in /proc/<pid>/task/*; do echo <tid> <comm>; done` -> {tid: comm}."""
    out = {}
    for line in text.splitlines():
        parts = line.strip().split(None, 1)
        if len(parts) == 2 and parts[0].isdigit():
            out[int(parts[0])] = parts[1].strip()
    return out


# ---- profile.sh's table

def table(prof, device=None, width=110):
    """profile.sh's one screen: the open's times, the compile state, the frame split, Vitro's build split, and
    simpleperf's top symbols per thread. `prof` is profile.json."""
    dev = device or {}
    app = dev.get("app") or {}
    lines = [f"Clarity profile: {prof.get('view')} on {prof.get('engine')}"
             + (f" ({dev.get('model')}, Android {dev.get('android')}, app {app.get('version_name')})" if dev else "")]
    comp = dev.get("compile") or {}
    if comp.get("dexopt"):
        d = comp["dexopt"][0]
        b = (comp.get("before") or [None])[0]
        head = f"{d['status']} ({d['reason']})" if d.get("reason") else d["status"]
        was = (f"; Clarity compiled it, from {b['status']} ({b['reason']})" if b.get("reason")
               else f"; Clarity compiled it, from {b['status']}") if comp.get("clarity_compiled") and b else (
            "; as installed" if not comp.get("clarity_compiled") else "")
        lines.append(f"Compiled: {head}, {d['isa']}, {comp.get('primary_cpu_abi') or 'n/a'}"
                     + was
                     + (f"; compiled code {comp['odex_bytes'] / 1e6:.1f} MB" if comp.get("odex_bytes") else "")
                     + ("" if comp.get("compiled") else "  << NOT COMPILED: timings are slower than the app's own"))
        lines += [f"  note: {n}" for n in comp.get("notes") or []]
    elif dev:
        lines.append("Compiled: Android didn't say (no dexopt state Clarity reads)")
    page = prof.get("page") or {}
    u = page.get("usable") or {}
    nav = page.get("nav_ms")
    if nav is not None and u:
        drawn = u.get("rendered_tick_ms")
        free = u.get("interactive_ms")
        lines.append(f"Open: drawn {_ms(drawn - nav if drawn is not None else None)}, usable "
                     f"{_ms(free - nav if free is not None else None)}, blocking {_ms(u.get('blocking_ms'))} "
                     f"({u.get('long_frames') if u.get('long_frames') is not None else 'n/a'} long frames)")
    elif prof.get("error"):
        lines.append(f"Open: {prof['error']}")
    fs = prof.get("frame_split") or {}
    w = fs.get("window")
    if w:
        m = w.get("main")
        lines += ["", f"Open window {_ms(w.get('ms'))} ({w.get('ended')}): {w.get('frames')} frames, "
                      f"{w.get('slow')} over 50 ms" + (f", {w['dropped']} dropped from Android's reports" if w.get("dropped") else "")
                      + (" (it came after the next view opened)" if fs.get("late") else ""),
                  (f"  main thread between frames {_ms(m.get('between_ms'))} (longest {_ms(m.get('longest_between_ms'))}, "
                   f"{m.get('long_between', 0)} over 50 ms); in frames {_ms(m.get('in_frames_ms'))}") if m else
                  "  main thread between frames: not recorded (an app from before profile.sh asked for it)",
                  "  frames: " + ", ".join(f"{PHASE_WORDS[p]} {_ms((w.get('sum') or {}).get(p))}" for p in PHASES[:4]) + ",",
                  "          " + ", ".join(f"{PHASE_WORDS[p]} {_ms((w.get('sum') or {}).get(p))}" for p in PHASES[4:])]
    else:
        lines += ["", "Open window: no frame split (an app before it, Android before 8, or Clarity's hold not on)"]
    slow = fs.get("slow") or []
    if slow:
        heads = ["total"] + PHASES
        short = {"unknown_delay": "delay", "input_handling": "input", "animation": "anim", "layout_measure": "layout",
                 "draw": "draw", "sync": "sync", "command_issue": "cmd", "swap_buffers": "swap", "total": "total"}
        t0 = (w or {}).get("from_ms") or slow[0].get("at_ms") or 0
        lines.append("  slow frames (ms):  " + "at".rjust(7) + "".join(short[h].rjust(8) for h in heads))
        for f in slow[:12]:
            lines.append("                     " + f"+{(f.get('at_ms') or 0) - t0:.0f}".rjust(7)
                         + "".join(f"{f.get(h) or 0:8.1f}" for h in heads))
        if len(slow) > 12:
            lines.append(f"                     … {len(slow) - 12} more in profile.json")
    v = prof.get("vitro_build")
    if v:
        cards = sorted((v.get("cards") or {}).items(), key=lambda kv: -(kv[1].get("ms") or 0))
        lines += ["", f"Vitro build: first pass {_ms(v.get('first_pass_ms'))}, {v.get('chunks')} chunks: make "
                      f"{_ms(v.get('chunk_make_ms'))}, place {_ms(v.get('chunk_place_ms'))}; measure "
                      f"{(v.get('measure') or {}).get('passes')} passes {_ms((v.get('measure') or {}).get('ms'))}, layout "
                      f"{(v.get('layout') or {}).get('passes')} passes {_ms((v.get('layout') or {}).get('ms'))}"
                      + ("" if v.get("build_done", True) else " (still building)"),
                  "  by card: " + ", ".join(f"{k} {_ms(c.get('ms'))} ({c.get('n')})" for k, c in cards[:8])]
    for name, rows in (prof.get("simpleperf") or {}).items():
        if not isinstance(rows, list):
            continue
        lines += ["", f"simpleperf, {name}:"]
        for r in rows[:5]:
            lines.append(f"  {r['pct']:5.1f}%  {r['symbol'][:width - 40]}  {r['dso'].rsplit('/', 1)[-1]}")
    for k in ("simpleperf_error", "trace_error"):
        if prof.get(k):
            lines.append(f"{k.split('_')[0]}: {prof[k]}")
    if prof.get("trace"):
        lines.append(f"Perfetto trace: {prof['trace']} (open it at ui.perfetto.dev)")
    return "\n".join(lines)
