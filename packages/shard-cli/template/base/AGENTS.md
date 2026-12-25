# @@NAME@@, a Glassworks shard

Read `.claude/skills/glassworks-shard/SKILL.md` before you change the code. It has the rules a panel enforces, the whole SDK, and how to see what you made.

- Code: `src/main/kotlin`. Words: `src/main/shard/words/<lang>.json`, English first. Files read at run time: `src/main/shard/assets`.
- See it: `./gradlew shardStudio`, then `http://127.0.0.1:4747/screen.png` is the panel's screen and `/state` what Home Assistant sees.
- Before you say it's done: `./gradlew testDebugUnitTest checkShard`.
- Never commit a signing key, a token or an address from someone's home.
