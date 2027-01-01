# Clarity performance grades

Spec sheets don't tell you whether a wall panel will actually feel responsive on a real Home Assistant dashboard. **Clarity** is our open performance benchmark that tests panels running Home Assistant's real frontend and boils the results down to a single honest letter grade from **A+** to **E**.

## What each grade means

Each letter answers one practical question: **how busy a Home Assistant dashboard can this device run while everyday interactions still feel smooth?**

| Grade | What it means |
|---|---|
| **A+** | Handles heavy dashboards with smooth camera playback. Live updates, dialog animations and scrolling must meet the 60 fps frame pacing target. Scrolling only counts on touchscreens. |
| **A** | Great wall panel even for large, dense dashboards |
| **B** | Great wall panel for typical dashboards with a live camera stream |
| **C** | Great wall panel for typical dashboards without a live camera |
| **D** | Best suited for light, focused dashboards |
| **E** | Struggles to feel responsive even on light dashboards |

Because a live WebRTC camera feed is the heaviest load most dashboards carry—and plenty of wall panels don't show cameras—Clarity grades typical dashboards both without a camera (**C**) and with a live 720p camera (**B**). Separate from dashboard load, a cold restart to the reference dashboard that takes 5 seconds or more also caps the grade at **C**, even if the panel passes the heavy dashboard tests.

The [SONOFF NSPanel Pro 120](../frames/sonoff-nspanel-pro-120/clarity/vitro/report.md) earned **C on Vitro**. A typical dashboard of controls and sensor readings scrolled at 57 fps. With one live camera, the panel showed 94% of the frames on 1.3.0-beta.2, just below the 95% needed for B. The browser has no grade: [both attempts stopped after one of the three rounds](perf.md).

## What Clarity measures

Instead of synthetic browser benchmarks, Clarity loads a pinned version of the real Home Assistant frontend on standardized **light**, **typical**, and **heavy** reference dashboards served from a local test server. Every device receives the same cards, live entity updates, and camera stream over a wired USB connection or quiet local network—note that wireless ADB or LAN camera streaming over a noisy Wi-Fi link can still affect measurements and mark a result **provisional**.

On small screens, Clarity groups the nine changing sensor readings on one card so they fit alongside the controls. Compare timings only when both reports list the same first-screen layout.

The test cameras are ordinary one-way cameras, the kind you only watch: no doorbell and nobody to talk to. Since January 2027 each one also belongs to a device in the test home, with a maker and a model, as most real cameras do in Home Assistant. Before that they had no device. Vitro needs to know a camera's device before it may smooth its video with a short delay, which it never does for a doorbell. That makes the test cameras a favorable case: a camera Vitro can't be sure about keeps the normal timing, so your own may not get the smoother video. Vitro's camera results from before and after that change aren't directly comparable, and a result from the new test home says “test home 2”. Nothing else in the test home changed: the streams, cards and dashboards are the same.

On each dashboard, Clarity tests the interactions you notice every day on a wall panel:

- **Tapping controls** while live state updates are arriving
- **Scrolling and flinging** through cards
- **Live update latency** — how fast a state change reaches the screen
- **Opening views** — how quickly a view draws and becomes responsive
- **More-info dialogs** — opening lights, thermostats, and sensor history graphs
- **Live camera streams** — how quickly the first frame appears and how smoothly video plays

Some devices, like the lululemon Mirror, have no touchscreen, so nobody can scroll them. Clarity doesn't grade those devices on scrolling. It skips the swipes and grades every other task as usual, and the report says "Scrolling: not applicable, this frame has no touch." A missing scroll result doesn't make their grade provisional, though anything else that's missing still does whenever it could change the letter.

Some panels run short of memory on the bigger dashboards, and Android closes the browser page to free some. When that happens mid-test, Clarity counts that dashboard as failed for that run and carries on with the rest, so a panel that can't hold a dashboard isn't graded as if it could. The device card says which dashboard was lost, in how many runs, and why. This isn't a missing measurement, so it never makes the grade provisional.

Clarity grades the app the way your updates leave it. An update compiles the app ahead of time, so before it measures anything Clarity compiles it the same way. A test install skips that step, and an app that runs uncompiled is slower than the one on your panel. If the app still isn't compiled when it's measured, the grade is marked **provisional**.

All thresholds come from published web and mobile UX standards (Core Web Vitals, RAIL, and Android vitals) rather than numbers tuned to any particular piece of hardware.

## Reading a device's Clarity card

Every supported device page on [glassworks.dev/frames](https://www.glassworks.dev/frames) shows the device's Clarity grade computed directly from its published measurements, along with:

- **What holds it back:** A plain-English line naming the exact task that kept the device from earning the next letter up.
- **Per-page breakdown:** How the panel performed on light, typical (with and without a camera), and heavy dashboards.
- **Memory and headroom:** Idle CPU, app memory usage, and the RAM impact of optional panes like Assist voice or Sendspin music, so you know how much headroom you have left.
- **Provisional or pending labels:** If a missing measurement could change the letter, or the test ran over a noisy link, Clarity marks the grade **provisional** and explains why. When something wasn't measured but couldn't change the letter either way, the grade stays final and the card still says what's missing and why it doesn't matter, for example when a large dashboard already falls short of an A on another task. Devices that haven't been benchmarked yet show **Measurements pending**.

## Run Clarity yourself

Clarity is completely open—anyone can run it on their own hardware or inspect how every metric is scored. For the full benchmark specification, scoring rubric, and `tools/perf/run.sh` instructions, see the [Clarity benchmark spec](perf.md).
