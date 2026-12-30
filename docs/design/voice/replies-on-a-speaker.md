# Replies on a Home Assistant speaker

**Status: design, not built ([#5423](https://github.com/GlassworksHQ/glassworks/issues/5423)).** Read in Home Assistant
2026.12.4's source. Nothing has been tried on a speaker yet.

Ask the panel, hear the answer from the good speaker in the room. A setting on the Assist pane, **Play replies on**: this
panel (default), or one media player from Home Assistant. Only Assist's replies move. Chimes, announcements and timers stay
on the panel.

## How

The panel asks through its ESPHome device alone (`HomeAssistantLink.call`), never through its sign-in:

`media_player.play_media` with `entity_id`, `media_content_id` (the reply's URL from `TTS_END`), `media_content_type: music`
and `announce: true`, so a player that can lowers its music and brings it back.

The code sits behind the `UrlPlayer` that `AssistPane` gives the controller, so runs, follow-ups and the satellite's state
don't change. It follows the player's state while a reply can come. `HomeAssistantLink` has one listener today
(`HaMediaPlayers`, for shards), so Core first needs to share it between two. The panel waits for `TTS_END` instead of
streaming, so long answers start later than on the panel. Replies are MP3 (what our media player asks for), which Sonos's
clips take.

## When is the reply over?

No single signal works for every player, so the panel uses its own clock and lets the player correct it:

| Player | What Home Assistant tells us |
|---|---|
| Sonos | The action answers when the clip is accepted. The state doesn't change |
| Music Assistant | The action goes to its server. Whether it answers before or after the sound: to test |
| Apple TV, HomePod | The action answers after the sound (`stream_file`) for most files |
| ESPHome, Cast and most others | The action answers at once. The state goes to `playing` and back |

1. **How long it is.** The panel downloads the reply too, as it does now, and measures it. That is also the copy it needs to
   speak itself.
2. **When it started:** the state becomes `playing` after our call, or the action succeeds, whichever is first.
3. **Over** is start + length + 0.7 s. A player seen `playing` that stops later moves it later, up to 5 s. One that stops
   early ends it only after the full length: some report a pause while they load.
4. If the action took at least the reply's length to answer, the answer itself is the end.

Then the panel sends `VoiceAssistantAnnounceFinished`, and listens again if the assistant asked something. Too late costs a
short wait. Too early means that the panel hears the speaker and answers it, so every doubt goes to later.

## Every failure ends with the panel speaking

| What happens | What the panel does |
|---|---|
| The player is `off`, `unavailable`, `unknown` or not there, or Home Assistant is gone | Speaks itself, without asking the player |
| The action fails | Speaks itself |
| No answer and no `playing` within 4 s | Sends `media_stop`, then speaks itself. Home Assistant sends **no** answer when a player raises an error, so silence has to count as a failure |
| "Stop", a tap or a mute | Sends `media_stop`. Nobody speaks |
| The connection drops after the start | Waits for the length, then ends. Doesn't repeat it |

Two cases stay open. A player may start after the 4 s, and then the answer is heard twice: better than not at all. And a
player may accept the reply and stay silent, as the Apple TV integration does while it is disconnected. The panel can't
hear that. The voice overlay shows the reply's text for the whole time, so it can still be read. `media_stop` doesn't stop a Sonos clip: there, a
tap ends the run on the panel and the sentence plays on.

After three failures in a row the panel speaks for itself until the player's state changes, and the Assist page says why.

## "Allow the device to perform Home Assistant actions"

This option is off for a newly added panel. While it is off, Home Assistant drops the call without an answer, shows a repair
notice and **writes the call with its data to its log**, which would include the reply's address. So the panel never uses a
reply to find out:

- Picking a speaker, and each new connection after that, sends `homeassistant.update_entity` for that player: harmless, and
  nothing private in it. An answer means allowed.
- No answer in 5 s: replies stay on the panel, and the setting says *"Home Assistant doesn't let this panel play on other
  speakers yet. Open Settings → Devices & services → ESPHome, choose this panel's options, and allow it to perform
  Home Assistant actions."*
- The setting also says what allowing means: it covers every action, not only speakers.

## Privacy

- The reply's address (`/api/tts_proxy/<token>`) needs no login: who has it can hear the reply. Home Assistant forgets it
  about 5 minutes after its last use.
- Our log never has it: `HomeAssistantAction.toString` already leaves values out. Neither does an error we show, as Sonos's
  message repeats the address.
- In Home Assistant it passes through the `call_service` event, and some players show it as `media_content_id`, which the
  history keeps. By then it no longer works, but administrators and automations can see it for those minutes.
- The bigger point is the room: others hear the answer. The setting is per panel, off by default, and names the speaker.
- The panel sends the address and never the text, so the words themselves reach neither events nor history.

## Decide before building

1. **Which players to offer.** ESPHome can't list Home Assistant's entities. Proposal: a text field for the entity id on
   Manage and a disabled-by-default `text` entity, as with the custom wake word.
2. **What to test, in January:** Sonos, Music Assistant, Cast, HomePod and an ESPHome speaker. For each: the delay until the
   sound, when the action answers, what the state does, and what `media_stop` does.
