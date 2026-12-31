---
topic: panes
evidence: verified
---

# Replies on another Glassworks panel: when does it say it's quiet?

**Status (2026-12-30): working between two emulated panels; not measured on a real one.** One panel's assistant speaks from the
other. In 60 quiet runs the speaking panel never said "finished" more than 0.05 s before the sound ended, and the asking one
never listened sooner than 0.96 s after it. After a reply on any other kind of player it never listened by itself. The emulator can't
show how much delay a real panel's sound hardware adds.

Device: none. Two emulated panels (Android 11, x86_64, Android Emulator 37.3.10) with this branch's generic Android build, and Home
Assistant 2026.12.4 in a throwaway container. Everything on one Linux computer.

## Question

The panel can have the assistant's replies said by a media player of Home Assistant's
([design](../design/voice/replies-on-a-speaker.md), #5423). After a question it wants to listen for the answer, but never while the
speaker may still talk. A kind of speaker may only do that once a test has shown that its "finished" can be trusted. The first
kind is another Glassworks panel. Can it?

## How it was measured

- **A asks, B speaks.** Both panels are connected over the real ESPHome integration, and A may perform actions. `Play replies on` of A is
  B's media player.
- **A small test integration stands in for the assistant.** It takes any half second of sound as speech and answers with a 1 kHz
  tone of 2, 8 or 25 s that starts and ends hard, as a question. After A listens, a tone of 0.5 s ends the conversation.
- **The sound is read from the emulator** (`streamAudio` of its gRPC interface, 5 ms steps). That gives the real start and end of
  the tone without a microphone. Nothing was recorded in a room.
- **The states are Home Assistant's events** (`state_changed`, `call_service`), on the same computer's clock.
- Ten runs for each length, quiet and with music playing on B. The scripts aren't in the repo.

The sound came out 11 ms shorter to 62 ms longer than the tone, so that's about how exact these numbers are.

## Results

### Quiet

60 runs, in two sets of 30. Times in ms, least / middle / most:

| | |
|---|---|
| From the call to `playing` | 139 / 224 / 731 |
| From the call to the sound | 399 / 489 / 1,132 |
| From the end of the sound to B's `idle` | −43 / 984 / 2,412 |
| From the end of the sound to A listening | 963 / 1,758 / 2,787 |

A never made a sound of its own, and sent no `media_stop`.

**A listened by itself after all 20 replies of 2 s and all 20 of 8 s, but only after 4 of the 20 of 25 s.** Those came last in each set.
B's `idle` came later from one run to the next, and once it's more than about 2 s late, A no longer takes it for the end of this reply and
shows **Tap to answer** instead.

**That growing delay is the emulator's.** In the second set, each run also read what Android on B says about its own sound
(`dumpsys media.audio_flinger`, *Threadloop write latency*):

| Run | Android says its sound is late by | B's `idle` after the sound |
|---|---|---|
| 1 | 76 | 44 |
| 10 | 648 | 608 |
| 20 | 1,360 | 1,260 |
| 30 | 2,195 | 2,086 |

The sound wasn't late: it started just as soon after the call in run 30 as in run 1. The emulated sound chip loses count, about 70 ms
a run, and Android's player waits for a sound that has already ended. Over all 30 runs, B's `idle` came 29 to 156 ms before
the end that Android expected. A pause of over 3 s, which puts the output to rest, didn't
reset it. In the first set it went back to zero once, and we don't know why.

**With the delay still small, long replies work too.** Ten replies of 25 s, first thing on freshly started panels:

- **After nine of them A listened by itself**, 991 / 1,265 / 1,521 ms after the sound. B's `idle` came −16 / 259 / 514 ms after
  it, and grew by about 65 ms a run again.
- **The first one doesn't count.** Home Assistant reconnected A during it, because the test's setup had switched on one of A's
  entities 30 s earlier (`RELOAD_AFTER_UPDATE_DELAY` in its `config_entries.py`). A didn't listen, as it should after a lost
  connection. When the next conversation started, B was still speaking, and A stopped it first (`media_stop`).

### With music on B

30 runs. B paused its music, played the reply and went on with the music. A never listened by itself, as it can't tell the reply's end
from the music. The reply's sound started 450 / 586 / 968 ms after the call.

### What else has to hold

| What | What happened |
|---|---|
| A's own player is picked | A speaks. Nothing is called |
| A player Home Assistant doesn't know | The same |
| A may not perform actions | A speaks and listens as usual. After allowing it, the next reply goes to B |
| `media_stop` on B during the reply | B is silent within 0.12 s. A doesn't speak and doesn't listen |
| A's connection drops during the reply | B says it to the end. A doesn't repeat it and doesn't listen. After it is back, replies go to B again |

Each was run twice, with two builds.

### Other kinds of players

Any media player can be picked, so the same two panels ran again with one of each kind that behaves differently. Each reply is a
question of 2 s, and A may open its microphone by itself only after panel B or after its own voice.

| Play replies on | Runs | Who spoke | Did A listen by itself? |
|---|---|---|---|
| Panel B | 3 | B | Yes, 1.10 to 1.22 s after the sound |
| A group with only B in it | 3 | B | No |
| The same group, a reply of 8 s | 1 | B | No |
| A universal player that uses B | 1 | B | No |
| A player that says "ok" and stays silent | 1 | Nobody. The text is on the screen | No |
| A player that answers with an error | 1 | A | No, as the player may still start |
| An entity that doesn't exist, about 17 s after that error | 1 | A | No, still because of the error: that lasts 60 s |
| A group with A in it | 1 | A. Nothing is called | Yes, 0.26 s after its own voice |
| A player that takes no media | 1 | A. Nothing is called | Yes, 0.26 s |
| A player with music on that can't announce | 1 | A. Nothing is called | Yes, 0.39 s |

The group and the universal player pass the reply on to B, whose "finished" is trusted when it is picked itself. Through them it
isn't: that is the rule for every kind without a test, and it held.

**Tap to answer** (the group with B, 3 runs): it stayed on the screen for over 5 s after the sound with the microphone closed. A
listened 0.30 to 0.47 s after the tap was sent.

**Another speaker picked while B talks** (a reply of 8 s, 3 runs): B went silent 0.15 to 0.17 s after the pick. A didn't repeat the reply
and didn't listen, and the new speaker got nothing.

The players are Home Assistant's own group, universal and demo players, and three from the test integration. **No real speaker of
another make was used.** This shows what the panel does with an untested kind, not how a Sonos or a HomePod behaves.

## When the person lets the panel listen by itself (#5544)

**Stand-ins only: no real Sonos, HomePod or Music Assistant took part.** For a kind without a test, the person can pick when the panel listens after a
question ([design](../design/voice/replies-on-a-speaker.md#after-a-question-the-persons-choice)). Three stand-in players pass the reply on to panel B, so the sound
is real, and tell Home Assistant what the real integration would, as read in the source of 2026.12.4:

| Stand-in | Answers the call | Its state |
|---|---|---|
| Sonos | When it has the reply | Doesn't change |
| HomePod | 0.6 s after the reply's length | Doesn't change |
| Music Assistant | The same, and plays its chime first unless told not to | Doesn't change |

Questions of 2 s, and two of 8 s. From the end of the sound to A listening:

| Speaker and choice | Extra wait | Runs | A listened after |
|---|---|---|---|
| Any of the three, tap to answer | | 3 | Never |
| Sonos, when it's done | | 1 | Never: the choice isn't there, and setting it from Home Assistant is refused |
| Sonos, after its length | 2 s | 7 | 1.50 to 1.66 s |
| Sonos, after its length | 0.5 s | 2 | 0.17 and 0.19 s |
| HomePod, when it's done | 1 s | 5 | 0.97 to 1.17 s |
| Music Assistant, when it's done | 1 s | 5 | 1.07 to 1.17 s |
| HomePod, after its length | 2 s | 1 | 4.26 s |
| Music Assistant, after its length | 2 s | 1 | 4.13 s |

- **0.5 s was only just enough here**, with a speaker that starts after about half a second. One that starts later would be heard. That's why it starts at 2 s.
- **"After its length" is slow with a speaker that answers when it is done:** the length then counts from that answer. "When it's done" fits those.
- **Music Assistant was asked for no chime** with every reply.
- **With a wait of 5 s, A stayed closed** after a mute, with the app not in front, after another speaker or "Tap to answer" was picked, and after Home Assistant
  disconnected (1 run each). With nothing in between it listened 4.69 s after the sound. A tap in the wait opened it at once (3 runs).
- **A shorter wait, a longer one or another choice, set during the wait, also kept A closed** (1 run each).
- **A HomePod's reply of 10 s, stopped after about 1 s, didn't make A talk over the next two** of 10 s. After the first of them A waited for a tap, after the second it
  listened by itself again.
- **"When it's done" on a Sonos, and any choice on a TV that can only be turned on, were refused** when set from Home Assistant right after the pick.
- **After three rounds by itself A waited for a tap.** It also did after an answer that began with the reply's last words.

**The first set found two faults, both fixed.** One early answer kept "when it's done" from ever working again for that speaker, which would happen to a HomePod
somebody stops halfway. And a choice did nothing for a minute after an earlier reply, which is when people try it. That set's HomePod and Music Assistant
stand-ins were also wrong: they answered some replies too early. A later set found that a TV that can't play took a choice sent before its state had arrived. The numbers above are from
the last set, after all of that was fixed.

**Not run here:** the wake word in the wait, and stopping a run when A hears the reply's end at once. The emulator's microphone is silent, so only
unit tests cover those two.

## What this decides

- **Another Glassworks panel may play and listen** (`TestedSpeakers`). It never said "finished" more than 43 ms early here, or 74 ms after the
  short tones of 0.5 s. The 1 s before A listens covers that.
- **The four steps for "quiet" hold up.** When "finished" came too late, A waited for a tap. It never opened the microphone too soon.
- `playing` came 165 to 421 ms before the sound, so the state lasts a little longer than the reply. The window of 0.25 s less to 2 s more than
  its length fits.

**What it doesn't show:** a real panel's sound hardware adds a delay after the app is done, and Android may not know all of it. If that is
over 1 s, A would hear the end of the reply. The 1 s stays an assumption until two real panels have been measured.

It says nothing about when other speakers are quiet, ESPHome's others included: those share the integration, not the player. They get the
replies, and after a question the person taps, or picks another way (#5544).

## How to reproduce

On two real panels, in January. It installs a build with #5423 and changes one setting on A; put both back after it.

1. Check the installed version and the radio mode of both panels. Install the build. In Home Assistant, allow A to perform actions (ESPHome, A's
   options), and pick B under **Play replies on** on A's Assist page.
2. Put a microphone next to B, with nobody in the room, and record only the test sentences.
3. Give A an assistant that answers with a question of 2, 8 and 25 s, ten times each. Do it quiet, then with music on B.
4. Take the end of the sound from the recording, and B's `idle` and A's `listening` from Home Assistant's events. To line up the clocks, start
   with a clap on the recording and an event at the same moment, or play a tone whose start is known.
5. B passes if its `idle` is never more than 1 s before the end of the sound. If it is, `TestedSpeakers` goes back to *plays*.

## Open questions

- The real delay, above. The panels with the slowest sound output first.
- When a real Sonos, HomePod and Music Assistant player start and answer. The extra waits to start with, 1 s and 2 s, are guesses until then.
- Replies over a slow or busy Wi-Fi. Here everything ran on one computer.
