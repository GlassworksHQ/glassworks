# Sleep sounds

White, pink and brown noise, rain and waves to fall asleep to, for Glassworks on Android 8 and later, on a panel with a speaker. The panel makes the sound itself, so there's nothing to download and it works without a network.

It's also the reference for a **speaker** shard: [`SleepSoundsShard`](src/main/kotlin/dev/glassworks/shard/sleepsounds/SleepSoundsShard.kt) takes the speaker, goes quiet when voice or a call needs it, and comes back.

## What Home Assistant gets

| Entity | |
|---|---|
| **Sleep sounds** (switch) | Plays and stops, with a fade |
| **Sleep sound** (select) | White noise, pink noise, brown noise, rain or waves |
| **Sleep sound level** (number) | How loud, beside the panel's own volume |
| **Sleep sound time** (number) | Minutes until it fades out over the last one and turns itself off. 0 plays until you stop it |

Home Assistant decides when: a bedtime automation can turn the switch on.
