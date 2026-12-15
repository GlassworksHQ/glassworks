# Remote Bench migration inventory

[Remote Bench](../tools/remote-bench/README.md) remains available. This inventory compares the running Gather implementation with the existing relay, browser, CLI and Kiln support code. A mockup is not counted as support.

| Capability | Gather Live now | Work before parity |
| --- | --- | --- |
| Separate owner and maintainer authority | Creator-scoped frame directory, GitHub App role checks tested with a stub, single-use owner and Kiln invitations, one-hour expiry | Verify production roles and revocation, restricted transport scopes, server-enforced owner and AI audiences |
| Owner consent and progress only | Explicit consent, session stop, demo step, state and percentage, no command scope for progress only | Same-tab Kiln consent recovery, phase and step counts, USB events, allowlisted technical milestones, diagnostics and redacted JSON export |
| Kiln request queue | One pending request, inline reply, decline or cancellation for Gather cards, fixed startup read with explicit Kiln approval | Later and cancel controls for Kiln checks, multiple requests, deadlines, richer step context and grouped approved reads |
| Read-only Kiln adapters | Simulator only, no USB picker | Reuse Kiln’s active ADB shell or explicitly pick a temporary device. Cover ADB, Fastboot, FEL and RockUSB and preserve the allowlist and busy checks on both ends |
| Standalone browser transports | Independent read-only checks using RockUSB or ADB, tested with simulated data | WebSerial pacing, echo and prompt handling, interrupt and capture, ADB shell and file sync, Fastboot variables and RAM staging, FEL and RockUSB probes, reads and resets |
| Connection management | Separate chat and Kiln lifetimes, chat reconnect, no replay after disconnect | Per-transport permission and presence, stale tab detection, explicit release, exact-device reconnect, multiple simultaneous interfaces, guided transport changes |
| Timed automatic reads | Disabled | Owner-granted ten-minute window for the closed probe set only, immediate pause, stop on expiry or reconnect, no escalation to manual commands |
| Live terminal and UART | None | Owner opt-in, 115200 UART, bounded recent buffer, line redaction before upload, partial-line handling, capture through reboot, export and CLI follow, independent stop |
| Files and screenshots | Selected photos and screenshots with preview, stock boot images, SHA-256 checks, temporary R2 storage, download and removal, separate archive approval | Live screenshot capture, ADB pulls, Kiln backup selection, transfer progress, resumable large files, verified archive export |
| Backups and device writes | Disabled | Verified same-tab original read evidence at proposal and claim, matching target, size and digest, independent backup, explicit confirmation, read-back, failed-batch cleanup and stale-operation resolution |
| Persistence and interruption | Last 40 room events, canceled pending checks, unknown interrupted reads | Restart-safe proposal ledger, original claimant only for late results, never retry uncertain operations, recovery checks, retained backup policy |
| Engineering automation | Paired MCP connector, shared context, chat, file reads and owner-reviewed requests | Idle-thread wake-up, CLI status, wait for transport, propose, progress, timeout and terminal APIs. Keep local privileged control off the public relay |
| Remote Kiln recipes | None | Preserve recipe check, verified backup, local patch, full install, undo, optional batched double reads, local output verification, asset staging and cleanup |
| Privacy | Separate text channels, server-filtered team notes, scoped file access and redaction for chat and physical replies. Only a boolean startup result leaves the simulator | Custom redaction terms, credential isolation, terminal and artifact privacy, per-recipient consent and a redacted audit trail |

## Regression gates

- Keep [the original relay tests](../tools/remote-bench/remote-bench.test.mjs), [browser tests](../tools/remote-bench/client.test.mjs) and [Kiln support tests](../kiln/apps/kiln/test/kiln-support.test.tsx) passing. They protect the existing implementation only.
- For each port, reproduce its failure and consent cases against Gather before marking it complete. Start with [room tests](worker/test/room.test.mjs), [Kiln consent tests](../kiln/apps/kiln/test/gather.test.tsx) and the [live simulator test](../kiln/apps/kiln/test/gather-live.test.tsx).
- Keep hardware changes out of this simulator milestone. Support for live hardware needs separate verification on the target frame.
