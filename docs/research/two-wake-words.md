---
topic: panes
evidence: read
---

# Two wake words: what does Home Assistant do with them, and what will the second cost?

**Status (2026-12-30): built, not measured on a panel.** Home Assistant's side is checked by running its own code. The
cost isn't known yet, so the slow panels listen for one word until the steps below are run on them (#5422).

Device: none yet. Tools: Python 3, Home Assistant core 2026.10.4, 2026.12.4 and the 2027.1 dev branch at `768cb30bc6`,
aioesphomeapi 46.6.0, 46.30.0 and 46.35.1 (the versions those three ask for).

## Question

A panel can listen for two words, each with its own assistant. Home Assistant has a second wake word and a second
assistant select for ESPHome satellites. How does it know which word belongs to which select, and when does it lose
track? And can the slowest panels afford a second model?

## What Home Assistant does

Read in `components/esphome/select.py`, `assist_satellite.py` and `entry_data.py` of the three versions, and run with
`tools/voice/ha_two_wake_words.py`, which takes those functions out of the source unchanged:

```
$ tools/voice/ha_two_wake_words.py <core checkout>/homeassistant/components    # 2026.12.4; dev gives the same
ok   one id, selects: ['Okay Nabu', 'Okay Nabu']
ok   one id, assistant: 1
ok   twice, read 1, selects: ['no_wake_word', 'Okay Nabu']
ok   twice, read 2, selects: ['no_wake_word', 'Okay Nabu']
ok   twice, read 3, selects: ['no_wake_word', 'Okay Nabu']
ok   twice, assistant: 2
ok   then select 1 picked, sent: ['okay_nabu', 'hey_jarvis']
ok   then select 1 cleared, sent: ['okay_nabu']
ok   then select 2 cleared, sent: []
ok   same word in both, sent: ['okay_nabu', 'okay_nabu']
ok   same word in both, assistant: 1
ok   no phrase, assistant: 1
ok   second phrase, assistant: 2
ok   check wanted, id twice: True
ok   check wanted, with a word it can't check: False
```

2026.10.4 gives the same, without the last two lines: it has no wake word check.

- **Both selects are always there.** They don't look at `max_active_wake_words`, except for 0. On a panel that listens for
  one, a pick in the second goes back to *No wake word* when Home Assistant reads the panel's answer.
- **It sends a list of ids, not which select each is from**, in the order they were picked. The panel puts a word it already
  has back in its place (`placeWakeWords`).
- **It picks the assistant by the phrase** in each request: the first select that shows it, else the first assistant. So a
  follow-up question has to name the word again, or the first assistant gets the answer. ESPHome's `voice_assistant.cpp`
  repeats it too.
- **Its first select takes over the panel's word when exactly one is active, its second never does.** So a second word
  picked on the panel would get the first assistant. That's why it is picked in Home Assistant only.
- **With only the second select set, one id would move the word to the first select** at the next connect, and with it to the
  first assistant. The panel lists the id twice then (`VoiceEngine.activeIds`). Nothing trips over it: the selects above
  stay, aioesphomeapi passes the list on as it is, `assist_satellite/set_wake_words` checks the ids it is sent and not the
  panel's, and Home Assistant sends a repeat itself for the same word in both selects. The voice setup dialog in the
  frontend reads the first entry.
- **The wake word check needs every active word to be one it can check.** One custom word turns it off for the other too.

## The slow panels

| Panel | Chip | Words |
|---|---|---|
| SONOFF NSPanel Pro 120, NSPanel Pro (Gen 2), Dahua VTH5341G-W, Shelly Wall Display X1i and X2i | Rockchip PX30 or RK3326, 4× Cortex-A35, 408 MHz to 1.512 GHz | 1 until measured |
| Aqara S1 Plus | Allwinner A133, 4× Cortex-A53, 32-bit | 1 until measured |
| Every other one | | 2 |

It is one line per frame, `Frame.maxWakeWords`. The two models share one feature front end,
so the second should cost less than the first. That is expected, not measured.

### The limit

What we know is one word on the S1 Plus ([microwakeword.md](microwakeword.md)): `voice-mic` 3.7% of a core and the main
process 6.5 to 8.1%, at 1.512 GHz. **"Main process under 10% of a core" doesn't carry over to an A35:**

- A share of a core depends on the clock. The PX30 idles at 408 MHz, where the same work reads 3.7 times higher than at
  1.512 GHz: the S1's 3.7% would read 14%.
- An A35 also needs more cycles for the same work than an A53. How many more is untested. One word may already be close to
  10%, and the rest of the process has nothing to do with wake words.

So the limit is on the `voice-mic` thread, converted to the full clock: `share × average clock ÷ 1512 MHz`. Proposed, for
the A35 and the A53 alike:

| | Limit | Why |
|---|---|---|
| What the second word adds to `voice-mic` | 2% of a core at 1.512 GHz (30 million cycles a second) | It is a feature somebody picks, not a new baseline |
| `voice-mic` with two words | 8% at 1.512 GHz (120 million cycles a second) | 24 ms of every 80 ms frame if the clock stays at 408 MHz, so it still keeps up |
| What the second word adds to the app's PSS | 4 MB | The S1 Plus is short of memory, not only of CPU |
| `Wake word inference slow` in the log | None after the first minute | A frame that takes over 60 ms is close to losing sound |

If a panel misses one, it stays at one word.

### How to measure

Not run yet. NSPanel Pro 120 first, then the S1 Plus. It installs a test build and changes two selects; nothing else is
written. Check the installed version and the radio mode first, and put both back at the end.

1. Build the frame's app with `maxWakeWords = 2` in its frame class (`NsPanelFrame.kt`, `AqaraS1Plus.kt`), and install it as an
   update (the S1 Plus needs a release-signed `test-build/<name>`). `P` is its package: `dev.glassworks.nspanel_pro_120`, or
   `sh.edm.s1kiosk` on the S1 Plus. Show a light dashboard with no camera, unmuted, in a quiet room, the screen kept on, for the whole test.
2. In Home Assistant, set **Wake word** to Okay Nabu and **Wake word 2** to No wake word. Wait 5 minutes.
3. Take three windows. The clock's own counters before and after each window give its average, which one reading doesn't:
   ```
   F=/sys/devices/system/cpu/cpu0/cpufreq/stats/time_in_state    # kHz and 10 ms units, per clock
   adb shell cat $F; tools/perf/threadcpu.py --package $P --seconds 60; adb shell cat $F
   adb shell dumpsys meminfo $P | grep -E 'TOTAL|Native Heap'
   adb logcat -d -s Glassworks.Voice | grep -c 'inference slow'
   ```
   Average clock: the sum of clock × added time, divided by the added time. If the shell may not read that file, sample
   `scaling_cur_freq` once a second instead, and say so.
4. Set **Wake word 2** to Hey Jarvis, wait for **Voice status** to read `Ready` and another 5 minutes, and repeat step 3.
5. Set it back to No wake word and repeat step 3. The first and last set should agree. If they differ by more than the second
   word adds, the result is noise: run it again.
6. Repeat 2 to 5 with the screen off, where the clock is lowest.
7. Say each word 10 times with two active (`tools/voice/tts-trial.sh`), to see that neither is heard less than alone.
8. Install the version that was there, set the selects and the radio mode back, and write the numbers here. If they're within
   the limit, delete the frame's `maxWakeWords` line. A result for the NSPanel Pro 120 also stands for the other PX30 and
   RK3326 panels, except for memory on the Shelly X1i, which has 1 GB.

## Open questions

- All of the cost above.
- What an openWakeWord model costs as the second word. It has features of its own, and one took 37% of a core on the S1
  Plus. The six slow panels take one word, so this is about tablets.
- Generic Android builds on other PX30 devices get two words: nothing tells them apart from a faster tablet yet.
