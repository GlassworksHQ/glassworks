# Remote Bench migration inventory

[Remote Bench](../tools/remote-bench/README.md) remains available. This inventory compares the running Gather implementation with the existing relay, browser, CLI and Kiln support code. A mockup is not counted as support.

| Capability | Gather Live now | Work before parity |
| --- | --- | --- |
| Separate owner and maintainer authority | Creator-scoped frame directory, GitHub App role checks tested with a stub, single-use owner and Kiln invitations, one-hour expiry | Verify production roles and revocation, restricted transport scopes, server-enforced owner and AI audiences |
| Owner consent and progress only | Explicit consent, session stop, demo step, state and percentage, no command scope for progress only | Same-tab Kiln consent recovery, phase and step counts, USB events, allowlisted technical milestones, diagnostics and redacted JSON export |
| Kiln request queue | One pending request, inline reply, decline or cancellation for Gather cards, fixed startup read with explicit Kiln approval | Later and cancel controls for Kiln checks, multiple requests, deadlines, richer step context and grouped approved reads |
| Read-only Kiln adapters | Simulator only, no USB picker | Reuse Kiln’s active ADB shell or explicitly pick a temporary device. Cover ADB, Fastboot, FEL and RockUSB and preserve the allowlist and busy checks on both ends |
| Standalone browser transports | Shared Remote Bench owner client for Web Serial, ADB, Fastboot, FEL and RockUSB. Virtual Fastboot exercised through the bundled UI | Verify each transport with real panels and reboot sequences |
| Connection management | Single controlling tab, inline switch cards, device release, owner-controlled reconnect, separate Kiln and standalone sessions | Verify real disconnects, exact-device reconnect and simultaneous interfaces |
| Timed automatic reads | Optional ten-minute closed probe list, checked by the client and relay | Verify pause and expiry through physical device changes |
| Live terminal and UART | Opt-in redacted WebSocket stream, bounded memory, recent lines, browser export and MCP tail | CLI follow and hardware capture across reboots |
| Files and screenshots | Photo and screenshot previews, stock boot images, temporary R2 transfers, staged files and binary reads. Owner-approved private GitHub boot image releases tested against a stub | Live screenshots, Kiln backup selection, resumable large transfers and real private release verification |
| Backups and device writes | Typed ADB pushes and Fastboot flashes require verified same-connection evidence, owner confirmation and read-back. Simulated tests only | Verify recovery on hardware, interrupted transfer cleanup and stale-operation resolution. Manual shell impact labels are advisory |
| Persistence and interruption | Last 40 room events, canceled pending checks, unknown interrupted reads | Restart-safe proposal ledger, original claimant only for late results, never retry uncertain operations, recovery checks, retained backup policy |
| Engineering automation | Paired MCP connector, shared context, opt-in T3 notifications, diagnostics, terminal tail and file reads | Verify wake-ups in a live idle thread. Add CLI status, wait for transport, proposal progress and terminal follow |
| Remote Kiln recipes | None | Preserve recipe check, verified backup, local patch, full install, undo, optional batched double reads, local output verification, asset staging and cleanup |
| Privacy | Separate text channels, server-filtered team notes, scoped file access and redaction for chat and physical replies. Only a boolean startup result leaves the simulator | Custom redaction terms, credential isolation, terminal and artifact privacy, per-recipient consent and a redacted audit trail |

## Regression gates

- Keep [the original relay tests](../tools/remote-bench/remote-bench.test.mjs), [browser tests](../tools/remote-bench/client.test.mjs) and [Kiln support tests](../kiln/apps/kiln/test/kiln-support.test.tsx) passing. They protect the existing implementation only.
- For each port, reproduce its failure and consent cases against Gather before marking it complete. Start with [room tests](worker/test/room.test.mjs), [Kiln consent tests](../kiln/apps/kiln/test/gather.test.tsx) and the [live simulator test](../kiln/apps/kiln/test/gather-live.test.tsx).
- Keep hardware changes out of this simulator milestone. Support for live hardware needs separate verification on the target frame.
