# Replies on a Home Assistant speaker

**Status: built ([#5423](https://github.com/GlassworksHQ/glassworks/issues/5423)).** Any media player in Home Assistant can say
the replies. After a question the panel listens by itself with one kind only, another Glassworks panel, which is
[measured between two emulated panels](../../research/replies-on-a-speaker.md). For any other, the person can choose to
([#5544](https://github.com/GlassworksHQ/glassworks/issues/5544)). The rest is read in Home Assistant
2026.12.4's source. No real speaker has been tried yet, so the timings are starting values.

Ask the panel, hear the answer from the good speaker in the room. A setting on the Assist pane, **Play replies on**: this
panel (default), or one media player from Home Assistant. Only Assist's replies move. Chimes, announcements and timers stay
on the panel.

**The rule everything follows: the panel never opens the microphone for an answer while a speaker may still be talking.**
If the panel doesn't know that the speaker is quiet, it doesn't listen by itself. For a kind of speaker nobody has tested, it
never knows, so there the person decides ([After a question](#after-a-question-the-persons-choice), #5544). Without that choice the
microphone stays closed.

## How

The reply goes through the panel's ESPHome device alone (`HomeAssistantLink.call`), never through its sign-in:
`media_player.play_media` with `entity_id`, `media_content_id` (the reply's URL from `TTS_END`), `media_content_type: music`
and `announce: true`.

The code sits behind the `UrlPlayer` that `AssistPane` gives the controller. Replies have their own call there, `playReply`;
announcements and chimes go to `play`, which is always the panel. A reply ends as `QUIET`, `UNSURE` or `FAILED`
(`ReplyEnd`), and the controller listens for the answer only after `QUIET`. After `UNSURE` it offers **Tap to
answer**. Home Assistant's satellite goes back to idle either way.

Shards use the same link, so Core gives each reader its own (`DeviceHost.homeAssistant`). The panel waits for `TTS_END`
instead of streaming, so long answers start later than on the panel. It downloads the reply too, as it does now: to know its
length, and to speak it itself if it has to.

## Before the call: where does the reply go?

| The player | The reply |
|---|---|
| `unavailable`, or no such entity, or no connection to Home Assistant | The panel speaks |
| It takes no media (no `PLAY_MEDIA` in `supported_features`), or it is this panel | The panel speaks, and the setting says so |
| `playing` or `buffering`, and it can't announce | The panel speaks. The reply would replace the music, and it doesn't come back |
| Anything else, also `off`, `standby` and `unknown` | The speaker |

- **`off` doesn't mean "speak here".** An idle Cast speaker is `off`: Home Assistant says so whenever no app runs on it.
- "Can announce" is the `MEDIA_ANNOUNCE` flag in `supported_features`. In 2026.12.4 Sonos, Music Assistant, ESPHome,
  Squeezebox, Bang & Olufsen, OwnTone and groups set it. Cast, Apple TV and HomePod don't.

When the panel speaks because of this table, the speaker was never asked. So it's a normal reply, follow-up question included.

### Any player plays, only a tested kind opens the microphone

Playing a reply needs nothing from a speaker that we'd have to test first: if it fails, the panel speaks, and after a question the
person taps. Listening by itself does. So one table in the code (`TestedSpeakers`) says which kinds may, and a line is added
only with its numbers in `docs/research/`:

| The kind | What happens |
|---|---|
| Not in the table, which is every kind but one | *Plays*. The speaker gets the reply. After a question: **Tap to answer**, or the wake word. Nothing the player says opens the microphone |
| In the table | *Plays and listens*. The same, and the panel listens by itself once it knows the speaker is quiet |

The kind is the integration the player comes from. **`esphome` is two kinds:** Glassworks panels, and everything else. They share the
integration but not the player. A panel is an `esphome` player whose device's model names our app, as `PanelDevice` sends it. The same
panel's player in Music Assistant has that model too and isn't the player that was tested, so the integration has to match as well.
A group is its own kind, whatever is in it.

An untested kind that says it stopped may say so too early. So its reply counts as one that may still sound: for 60 s, a reply the
panel says itself doesn't open the microphone either ("When the speaker doesn't answer").

How the panel learns the kind: the ESPHome link can ask for an action's response and have Home Assistant render a template
with it (`wants_response`, `response_template`). The action is `recorder.get_statistics` for a statistic that doesn't exist,
which changes nothing. The template (`speakers.jinja`) lists all media players with their name, area, features, their
device's model and IDs, and the players in them. It stops at 250, with ESPHome's first: this panel's own is one of those, and
without it a group with the panel in it would look like any other. If Home Assistant can't answer it, for example without its Recorder, nobody knows
whose player it is, and replies stay on the panel.

## Two different ends

**When the run is over** may be a guess. It only decides when the overlay goes away and the satellite is idle. **Whether the
speaker is quiet** may not be a guess, because it opens the microphone.

### Over

An answer to the action means *accepted*, not *started*. So the clock starts at `playing` if the player shows it after our
call, else at the answer, and starts again if `playing` comes later. Over is the clock's start + the reply's length + 1 s. A
player that still says `playing` moves it, up to 5 s.

If the answer itself came later than the reply is long, the player may have answered after the sound, or it was slow and
only starts now. The panel can't tell, so the clock starts at that answer too, and the overlay stays too long rather than
too short.

### Quiet

The panel calls the speaker quiet only if it saw all of this, in this order:

1. Before the call the state was known, and neither `playing` nor `buffering`.
2. After the call it became `playing`. If the player shows what it plays, that is our reply.
3. It stayed `playing` for the reply's whole length, and at most 2 s longer. Not every player shows what it plays (ESPHome's
   don't in Home Assistant), so this keeps out most of what isn't the reply.
4. Then it stopped, and stayed stopped for 1 s.

**What is left:** on a player that doesn't show what it plays, something else could start after the call, last as long as the
reply, and the reply itself come later. So a kind that doesn't show it gets *Plays and listens* only if its test shows that
it starts promptly.

Anything else is "not known": no `playing`, a stop halfway, music before or after, a lost connection. The answer to the
action never counts. What to expect from each kind once it is tested, as far as the source tells:

| Player | What Home Assistant tells | Listens by itself after a question? |
|---|---|---|
| Cast | An answer once accepted, then `playing` and back | Yes, if nothing was playing |
| Another Glassworks panel | An answer at once, then `playing` and back | Yes, if nothing was playing |
| Other ESPHome speakers | The same, but some say they're done while the buffer still plays | Only if a test shows that 1 s is enough |
| Sonos | An answer when the clip is accepted. The state doesn't change | **No**, until a test shows a usable end |
| Apple TV, HomePod | An answer after the sound (`stream_file`). `playing`: to test | Only if `playing` shows. The answer alone isn't enough |
| Music Assistant | Its server decides both, perhaps an answer after the sound | Only if `playing` shows |
| Any player with music on | `playing` before, during and after | No |

### When the assistant asked something and the panel doesn't listen

The overlay keeps the question on screen for 30 s with **Tap to answer**. A tap goes on with the same conversation and the
same assistant, also when it was the second wake word's; the controller needs a way in for that, as a plain tap starts with
the first assistant. A tap is the person's own choice, so it works while the speaker still talks. The wake word works
too, in the same conversation. On a panel without touch, such as the Mirror, the question says so: **Say the wake word to
answer**. With two wake words it's the one that was used before, as each has its own assistant.

While Home Assistant checks a wake word a second time, the question stays: a word nobody said changes nothing, an accepted one
takes its place, and a tap ends the check. With the microphone muted there is no question, and muting takes a waiting one away.

The setting says it up front: *"When the assistant asks you something, the panel may wait for a tap or the wake word before
it listens."*

## After a question: the person's choice

**Built ([#5544](https://github.com/GlassworksHQ/glassworks/issues/5544)). Tested with stand-ins for a Sonos, a HomePod and Music Assistant, not with real ones.** For a
speaker that isn't in the table, the person picks what happens after a question. It belongs to that speaker: another pick starts with a tap.

| Choice | The reply is over when | Extra wait to start with |
|---|---|---|
| **Tap to answer** (default) | It doesn't matter: the microphone stays closed | |
| **When it's done** | The player showed `playing` for the reply's length and stopped, or it never showed `playing` and answered later than the reply is long | 1 s |
| **After its length** | The length is over, counted from `playing`, or from the answer if there's no `playing`. If the player still says `buffering` and never starts, the question waits for a tap. If it starts, the clock starts with `playing` and waits for it to stop | 2 s, as it also covers the time a speaker takes to start |

- **The length is always known.** The panel measures the sound before it asks the speaker. If it can't, it says the reply itself.
- **A Sonos doesn't get "When it's done".** It answers when it accepts a clip, and its state doesn't change. The list says which players come from Sonos.
- **Music Assistant plays replies without its chime.** By default it plays one of 2.1 s before an announcement (2.11.3), so "after its length" would come too
  early. The panel calls `music_assistant.play_announcement` with `use_pre_announce: false`. In a group of another integration it can't, so there the chime stays.
- **A late answer counts only here.** The four steps for "quiet" stay as they are for tested kinds.
- **One early answer doesn't settle it.** A speaker that answers before the sound is over isn't trusted with a late answer after that. But a HomePod also answers
  early when somebody stops it halfway, so an answer after the sound of a reply of 3 s or more takes that back, from the next reply on.
- **A choice that doesn't fit is refused.** Nothing can be set from Home Assistant before the panel knows what kind of speaker it is and that it can play. If the list then shows a Sonos with
  "When it's done", or another Glassworks panel, the choice goes back to a tap for good. A speaker that can't play at the moment keeps its choice, as some say that only while they
  can't be reached.
- **A choice counts from the next reply on.** After a reply without a known end the microphone normally stays closed for a minute. Somebody who has just picked a choice
  tries it right away, so that minute ends with the pick, but not if the speaker refused the reply or never answered: then it may still start.

**The extra wait is a question that waits for a tap, with a clock.** The run ends as unsure, so a tap and the wake word work from the first moment, and the
panel opens the microphone itself when the time is over. Before that, any of these calls it off, and the question stays for a tap: a mute, a stop, a
timer that rang in the last minute, a lost connection, another speaker, another choice or another wait, and anything but silence on the speaker. Music on it before the
reply means a tap from the start. The microphone also stays closed when Glassworks isn't in front, as nobody would see that it listens. A wake word wins too, also
one that Home Assistant is still checking or has turned down.

**If the wait is too short, the panel hears the reply's end and takes it for the answer.** Home Assistant may act on that before anything can stop it, so the
setting says to start long. What keeps it from going on:

- After three rounds without a tap or the wake word, the next question needs one.
- If the transcript begins with the words the reply ended with, two at least, the next question needs one too, and the page suggests a longer wait. Making it longer ends both. The answer
  itself counts: to "the kitchen or the bedroom light?" somebody may well say "the bedroom light".
- If there was speech the moment the microphone opened as well, the panel stops the run and shows the question again. Home Assistant may have been faster.

**Last reply** on the page says how long the reply was and when the panel listened. It's in memory only, without a word of the reply.

## When the speaker doesn't answer

Home Assistant sends **no** answer when a player raises an error, so silence is the only sign of a failure. But some players
answer only after the sound. A short wait would cut their good replies off.

- **The wait** is the reply's length + 5 s from the call. Once a speaker has answered within 1 s, it is known to answer
  first, and from then on the wait is 8 s. That is stored with the setting and forgotten with it.
- **A stopped reply doesn't count.** A HomePod answers after the sound, but also right when somebody stops it halfway. If that
  made it one that answers first, the panel would talk over every reply longer than 8 s. So an answer in the middle teaches
  nothing, and any answer later than 1 s takes it back, also one that comes after the panel spoke. The 1 s is a guess.
- **`playing` ends the wait,** if the player was quiet before.
- **The overlay shows the reply's text from the start,** so nobody waits for the words.

After the wait with neither, the panel sends `media_stop` and speaks itself. **It never listens after that,** whatever the
assistant asked: the speaker may be late, and start at any moment. The question gets **Tap to answer**. If the speaker does
start late, the answer is heard twice. That's better than not at all.

**The next runs don't listen by themselves either, for 60 s.** It counts after every reply the speaker was asked for that
didn't end in "quiet": no answer, a stop, a lost connection. A late one could otherwise start while the panel listens for the
answer to another question. It ends sooner if a speaker of a tested kind is seen to play and stop. The 60 s is a guess, as nothing
tells when the reply can't come anymore.

| What happens | What the panel does |
|---|---|
| No answer and no `playing` in time | Speaks itself, as above. Doesn't listen |
| Home Assistant says the action failed | The same. A player can fail after it started |
| Another speaker is picked while one talks | The one that talks is stopped, as below, and nothing the new one says counts for it. If the reply was still loading, the panel says it |
| The reply can't be loaded, or takes over 15 s | The speaker isn't asked. The panel plays it from its address |
| "Stop", a tap or a mute | Sends `media_stop`, unless something was playing before the call. The panel doesn't speak or listen. The speaker may finish its sentence (below) |
| The connection drops after the call | Waits for the length, then ends. Doesn't repeat it, doesn't listen |
| Accepted, but the speaker stays silent (the Apple TV integration does that while it is disconnected) | Can't know. The text is on the screen, and nothing listens by itself |

`media_stop` is sent only if nothing was playing before the call, or it would stop somebody's music. It doesn't stop a Sonos
clip: there the sentence plays on. After three failures in a row the panel speaks for itself until the player's state
changes, and the Assist page says why.

## Which players to offer

**All that take media.** The answer to that same question is the list, so every panel can offer speakers by name, also without
a sign-in. They come by name; two that share one also say their area, or their entity ID if that is the same. The panel
asks when somebody taps **Find speakers**, on each new connection while a speaker is picked, and when the picked one is new since
the last list. In Home Assistant there is also a `text` entity for the ID, disabled by default, as with the custom wake word. It
takes any media player.

**The panel itself is left out.** A reply sent there would come back to the panel in the middle of its own run, which holds
the speaker and pauses the music. It isn't offered, and if somebody sets it anyway the setting says so and the panel speaks. A
player is this panel if its device has:

- the panel's MAC address, as in ESPHome;
- or an ID with that MAC, the panel's Sendspin ID or its AirPlay ID in it, as Music Assistant uses them;
- or a player like that among its members (`group_members`, a Home Assistant group's `entity_id`, a universal player's
  `active_child`), at any depth. The picked player's members are followed, so a group that the panel joins later counts from then on.

**Where Home Assistant can't tell, a reply can still come back:** a universal player lists only the child it uses now, and a group
its integration doesn't describe, or whose members it leaves out while it's off, looks like any other speaker. The same goes for
a program that sends to the panel over AirPlay under an ID of its own. The panel's music is silent while the assistant speaks, so
the reply then isn't heard; its text is on the screen, and the microphone stays closed. Pick another speaker there.

## "Allow the device to perform Home Assistant actions"

This option is off for a newly added panel. While it is off, Home Assistant drops the call without an answer, shows a repair
notice and **writes the call with its data to its log**, which would include the reply's address. So the panel never uses a
reply to find out:

- The question for the speakers (above) shows it: harmless, and nothing private in it. An answer means allowed. Until it
  comes, replies stay on the panel.
- No answer in 5 s: they stay there, and the setting says where in Home Assistant to allow it.
- The setting also says what allowing means: it covers every action, not only speakers.

## Privacy

- The reply's address (`/api/tts_proxy/<token>`) needs no login: who has it can hear the reply. Home Assistant forgets it
  about 5 minutes after its last use.
- Our log never has it: `HomeAssistantAction.toString` already leaves values out. Neither does an error we show, as Sonos's
  message repeats the address. `media_content_id` is compared in memory and not kept.
- In Home Assistant it passes through the `call_service` event, and some players show it as `media_content_id`, which the
  history keeps. By then it no longer works, but administrators and automations can see it for those minutes.
- The bigger point is the room: others hear the answer. The setting is per panel, off by default, and names the speaker.
- The panel sends the address and never the text, so the words themselves reach neither events nor history.

## What the tests have to show

This is for listening by itself ([#5544](https://github.com/GlassworksHQ/glassworks/issues/5544)). One kind at a time, with the speakers
the maintainer has: Sonos, Cast, Music Assistant, Apple TV or HomePod, ESPHome. Each kind that passes gets its line in the table, without waiting for the others. A test sentence of 2 s,
8 s and 25 s, ten times each, quiet and with music on. A microphone next to the speaker takes the real start and end of the
sound. Only the test sentences are recorded, with nobody in the room.

| Measure | What it decides |
|---|---|
| From the call to the sound, and to the answer | The two waits (length + 5 s, and 8 s) |
| From the end of the sound to the end of `playing`. Earlier is the dangerous direction | The 1 s before the panel listens. A kind that says "stopped" more than 1 s early gets no automatic listening |
| Which states show with an announcement, also with music on | Whether the four steps for "quiet" ever hold there |
| What `media_stop` does during the reply | What a tap can promise |
| Sonos: anything that marks the clip's end | Whether Sonos can listen by itself. Without it: Tap to answer |

### Another Glassworks panel, in software

Done on 2026-12-30 ([results](../../research/replies-on-a-speaker.md)). This one didn't have to wait for speakers: a
throwaway Home Assistant in a container, with two emulated panels. One asks, the other's media player speaks, over the real
ESPHome integration. The sound is taken from the emulator's audio output, so its real start and end are known without a
microphone. It also covered the panel's own player being refused, a missing permission, and a connection that drops in
between.

**The emulator can't show a real panel's audio delay:** the time its sound hardware adds after the app is done. So the 1 s
before the panel listens stays an assumption for now. A run from one real panel to another in January turns it into a
measured number.

### Other ESPHome speakers

These wait for a real one. Read in ESPHome 2026.12.3, not tried:

- **There is no player to test on a computer.** The `speaker` media player only builds for the ESP32, and ESPHome has no
  sound output for its `host` platform.
- **The newer player says it's done too early.** `speaker_source` leaves *announcing* when its source is idle, and its own
  comment says that the speaker then *"still plays its buffered audio"*. An I2S speaker's buffer is 500 ms by default and
  can be set longer. The older `speaker` player waits until its speaker has stopped.
- Both say *announcing* before there is any sound, while they still load the reply. ESPHome sends that as `playing`.

So a passed test with two panels says nothing about these.

### What a kind needs

*Plays* needs none of this. *Plays and listens* needs all of it, and no kind skips the four steps for "quiet", tested or not.

## Still open

- A follow-up after a tap uses the panel's own microphone in a room where the speaker may still talk. It's the person's
  choice, but the assistant may hear the speaker's last words.
- The extra waits to start with are guesses. The measurements in January on a Sonos, a HomePod and Music Assistant set them.
- The wake word is on again once the run is over, which is a guess. A reply that says the wake word that late could start a
  run, as a TV could.
