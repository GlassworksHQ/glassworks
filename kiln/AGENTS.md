# Agent guide: Kiln (`kiln/`)

- **CLI is the reference:** `frames/aqara-s1-plus/tools/install/fel-install.sh` and `install.sh` define S1 install behavior; fix Kiln when they diverge or update both together.
- **Byte-identical boot patch:** keep `packages/bootpatch/src/wasm/` on magiskboot's exact compression crates (`zlib-rs` level 9, `lzma-rust2` ARM Thumb BCJ). Never swap in `CompressionStream`, pako, or liblzma; update `patch-boot-magisk.sh` and `S1_WEB_GOLDEN` goldens together.
- **Safety:** never bypass backup-before-write or read-back verification. Do not widen the Mirror stock-restore pre-write exception (`packages/kiln-core/src/restore.ts`) or drop any pre-write check.
- **Browser backups (`BackupStore`):** never rename the IndexedDB database, overwrite an existing backup id (use atomic `add()`; an in-place restore point is never replaced either, another one goes beside it, and no date ever chooses between them), or skip per-file size/SHA-256 checks on read-back; Undo defaults to the newest intact, restorable unpatched backup.
- **Design spec:** [`../docs/design/kiln/frames-as-data.md`](../docs/design/kiln/frames-as-data.md).
