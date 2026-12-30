# Replies on a Home Assistant speaker

**Status: design, not built ([#5423](https://github.com/GlassworksHQ/glassworks/issues/5423)).** Read in Home Assistant
2026.12.4's source. Nothing has been tried on a speaker yet, so every timing below is a starting value.

Ask the panel, hear the answer from the good speaker in the room. A setting on the Assist pane, **Play replies on**: this
panel (default), or one media player from Home Assistant. Only Assist's replies move. Chimes, announcements and timers stay
on the panel.

**The rule everything follows: the panel never opens the microphone for an answer while a speaker may still be talking.**
If the panel doesn't know that the speaker is quiet, it doesn't listen by itself.

## How

The reply goes through the panel's ESPHome device alone (`HomeAssistantLink.call`), never through its sign-in:
`media_player.play_media` with `entity_id`, `media_content_id` (the reply's URL from `TTS_END`), `media_content_type: music`
and `announce: true`.

The code sits behind the `UrlPlayer` that `AssistPane` gives the controller. Its `onDone(true)` means *finished, and it is
quiet*; the controller listens for the answer only then. `onDone(false)` ends the run without listening, as it does today
for a playback that failed. Home Assistant's satellite goes back to idle either way.

`HomeAssistantLink` has one listener today (`HaMediaPlayers`, for shards), so Core first needs to share it between two. The
panel waits for `TTS_END` instead of streaming, so long answers start later than on the panel. It downloads the reply too,
as it does now: to know its length, and to speak it itself if it has to.

## Before the call: where does the reply go?

| The player | The reply |
|---|---|
| `unavailable`, or no such entity, or no connection to Home Assistant | The panel speaks |
| `playing` or `buffering`, and it can't announce | The panel speaks. The reply would replace the music, and it doesn't come back |
| Anything else, also `off`, `standby` and `unknown` | The speaker |

- **`off` doesn't mean "speak here".** An idle Cast speaker is `off`: Home Assistant says so whenever no app runs on it.
- "Can announce" is the `MEDIA_ANNOUNCE` flag in `supported_features`. In 2026.12.4 Sonos, Music Assistant, ESPHome,
  Squeezebox, Bang & Olufsen, OwnTone and groups set it. Cast, Apple TV and HomePod don't.

When the panel speaks because of this table, the speaker was never asked. So it's a normal reply, follow-up question included.

### Only speakers we have tested

A kind of speaker nobody has tested yet gets no replies: the panel speaks. The kind is the integration the player comes from
(`sonos`, `cast`, `esphome`). One table in the code says what each may do, one line per kind, and a line is added only with
its numbers in `docs/research/`:

| In the table | What happens |
|---|---|
| Not there, or the panel can't tell the kind | The panel speaks. A normal reply, follow-up question included |
| *Plays* | The speaker gets the reply. After a question: **Tap to answer** |
| *Plays and listens* | The same, and the panel listens by itself once it knows the speaker is quiet |

A group is its own kind (`group`), whatever is in it. **`esphome` is two kinds:** Glassworks panels, and everything else.
They share the integration but not the player, and only the panels can be tested without a real speaker (below). A panel is
an `esphome` device whose model names our app, as `PanelDevice` sends it.

While the table is empty, the setting isn't shown: it would do nothing. So 1.3.0 has this feature only if at least one kind
is tested before it. Another Glassworks panel is the first candidate.

Manage offers only players of a kind in the table. For a typed ID that isn't, the setting says: *"We haven't tested this
kind of speaker yet, so replies stay on this panel."*

How the panel learns the kind (read in 2026.12.4, not tried):

- Where Vitro is signed in: `config/entity_registry/list_for_display` gives it with each entity (`pl`), also to users who
  aren't administrators.
- For a typed ID: the ESPHome link can ask for an action's response and have Home Assistant render a template with it
  (`wants_response`, `response_template`). `recorder.get_statistics` for a statistic that doesn't exist changes nothing,
  and the template returns `config_entry_attr(config_entry_id('<entity>'), 'domain')`. Our link needs both fields first.
  The ID goes in only if it is a valid entity ID, as it becomes part of a template.
- Players set up in YAML have no config entry, and an unknown entity has none either. Then the kind is unknown, and the
  panel speaks.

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
3. It stayed `playing` for the reply's whole length.
4. Then it stopped, and stayed stopped for 1 s.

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
too, as always.

The setting says it up front: *"When the assistant asks you something, the panel may wait for a tap before it listens. Not
every speaker says when it's done."*

## When the speaker doesn't answer

Home Assistant sends **no** answer when a player raises an error, so silence is the only sign of a failure. But some players
answer only after the sound. A short wait would cut their good replies off.

- **The wait** is the reply's length + 5 s from the call. Once a speaker has answered sooner than its reply was long, it is
  known to answer first, and from then on the wait is 8 s. That is stored with the setting and forgotten with it.
- **`playing` ends the wait,** if the player was quiet before.
- **The overlay shows the reply's text from the start,** so nobody waits for the words.

After the wait with neither, the panel sends `media_stop` and speaks itself. **It never listens after that,** whatever the
assistant asked: the speaker may be late, and start at any moment. The question gets **Tap to answer**. If the speaker does
start late, the answer is heard twice. That's better than not at all.

| What happens | What the panel does |
|---|---|
| No answer and no `playing` in time | Speaks itself, as above. Doesn't listen |
| Home Assistant says the action failed | The same. A player can fail after it started |
| "Stop", a tap or a mute | Sends `media_stop`. Nobody speaks, nobody listens |
| The connection drops after the call | Waits for the length, then ends. Doesn't repeat it, doesn't listen |
| Accepted, but the speaker stays silent (the Apple TV integration does that while it is disconnected) | Can't know. The text is on the screen |

`media_stop` is sent only if nothing was playing before the call, or it would stop somebody's music. It doesn't stop a Sonos
clip: there the sentence plays on. After three failures in a row the panel speaks for itself until the player's state
changes, and the Assist page says why.

## Which players to offer

- **Where Vitro is signed in,** the panel already has Home Assistant's states. Manage lists the players by name. The sign-in
  is only used for the list.
- **Everywhere else** it's a text field for the entity ID on Manage.
- **In Home Assistant** a `text` entity, disabled by default, as with the custom wake word.

**The panel's own player is left out.** A reply sent there would come back to the panel in the middle of its own run, which
holds the speaker and pauses the music. The panel can be a player in Home Assistant several times: its ESPHome media player,
its Music Assistant player, and AirPlay. The list leaves out:

- every player on the panel's own device in Home Assistant, by the device ID the entity registry gives with each entity;
- the Music Assistant player with this panel's Sendspin ID;
- groups with one of them in `group_members` or `entity_id`.

A typed ID, or a group that changes later, can't be checked that way. So there is a second guard: if one of the panel's own
players is told to play between the call and the end of the run, that was us. The panel refuses it, speaks the reply itself,
puts the setting back to **This panel**, and says why: *"That speaker is this panel."* An address with the reply's token
is certain. Without one (Music Assistant and AirPlay send sound, not an address), a start within the wait counts.

## "Allow the device to perform Home Assistant actions"

This option is off for a newly added panel. While it is off, Home Assistant drops the call without an answer, shows a repair
notice and **writes the call with its data to its log**, which would include the reply's address. So the panel never uses a
reply to find out:

- Picking a speaker, and each new connection after that, sends `homeassistant.update_entity` for that player: harmless, and
  nothing private in it. An answer means allowed. Until it comes, replies stay on the panel.
- No answer in 5 s: they stay there, and the setting says *"Home Assistant doesn't let this panel play on other
  speakers yet. Open Settings → Devices & services → ESPHome, choose this panel's options, and allow it to perform
  Home Assistant actions."*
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

One kind at a time, in January or sooner, with the speakers the maintainer has: Sonos, Cast, Music Assistant, Apple TV or
HomePod, ESPHome. Each kind that passes gets its line in the table, without waiting for the others. A test sentence of 2 s,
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

This one doesn't have to wait for speakers: a throwaway Home Assistant in a container, with two emulated panels. One asks,
the other's media player speaks, over the real ESPHome integration. The sound is taken from the emulator's audio output, so
its real start and end are known without a microphone. Same sentences, same table, and the numbers go to `docs/research/`.
It also has to show the panel's own player being refused, a missing permission, and a connection that drops in between.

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

*Plays* needs the first, third and fourth rows. *Plays and listens* also needs the second. No kind skips the four steps for
"quiet", tested or not.

## Still open

- A follow-up after a tap uses the panel's own microphone in a room where the speaker may still talk. It's the person's
  choice, but the assistant may hear the speaker's last words.
- The wake word is on again once the run is over, which is a guess. A reply that says the wake word that late could start a
  run, as a TV could.
