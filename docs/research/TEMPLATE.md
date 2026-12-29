---
topic: boot
evidence: verified
---

# <Topic>: <one-line question this note answers>

**Status (YYYY-MM-DD): working | partly working | dead end | untested.** One or two sentences: what
works now and what doesn't.

Device: <public model and board revision>, OS build or firmware <version>. Tools: <names and versions>.
Starting state: <owner’s working screen, access and recovery constraints>.

## Question

What we wanted to know or make work, and why it matters for the project.

## How we got here

Walk through the investigation and thought process:
- What constraints made the problem hard or looked like a dead end at first.
- Which hypotheses or approaches we considered, and how we decided to test or rule them out.
- The key insight(s) or chain of reasoning that led to the solution (or why we stopped).

## What we tried

Start with `node gather/cli.mjs research first.json next.json --out draft.md` (or pass a local bench
`session.json`) when you have reviewed [Gather evidence](../../gather/README.md#local-bring-up-runner). Verify the origin of each result.
Record the script or frame title and revision, selected transport, observed mode, redacted result and
confidence for each attempt, including failures, skipped checks and interrupted transfers.

1. **<attempt>** (YYYY-MM-DD, verified | read | untested)
   ```
   $ exact command
   output, redacted
   ```
   What it showed, and what it rules out.

## Result

The answer, in a sentence or a table. Put each claim next to its evidence: a command above, or a
source file and line, or a binary and offset.

## How to reproduce

The steps from a known state, with the scripts in `tools/` they use. Say what each step touches:
RAM only, read-only, or writes storage. Say how to undo it.

## Recovery and handback

Record stock copy coverage, independent comparison, read-back and actual startup separately.
Describe the final screen, normal controls, temporary apps removed, settings and radio mode restored,
and what the owner confirmed. Mark missing checks untested. Never include a private receipt link.

## Open questions

What is still unknown, and what the next test would be.

<!--
Before committing:
- No serials, MACs, EUI64s, keys, PAN IDs, tokens or Wi-Fi details. Redact them in logs.
- No vendor binaries or firmware, only names, versions, offsets and what you read there.
- Front matter: topic is one of hardware, boot, access, install, android, display, radio, panes,
  perf, method. evidence is the strongest level the note's answer reaches: verified (ran it),
  read (from source or a binary) or untested. The site groups and labels notes by them
  (site/src/lib/docs/notes.ts) and takes the date from the Status line.
- Where it goes: frame-specific notes go in frames/<id>/research/, general ones in docs/research/.
- Add this note to the table in docs/research/README.md, and a frame's note to frames/<id>/README.md.
-->
