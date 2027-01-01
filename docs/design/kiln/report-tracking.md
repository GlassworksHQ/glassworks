# One report: private in Gather, tracked on GitHub

Status: parts 1 to 3 are built, and part 3 is turned off. Part 4 isn't. A report goes to Gather. For a known failure, Gather also opens a short
public issue with fixed facts and a reference, so we can work in public without showing anything private.

**Decided since.** A report, like a live session, stays until nothing happened to it for a month (30 days). Reports without a
specific code, good results and new devices get no issue by themselves. A new device gets none by hand either, because its name is
something somebody typed. An issue is only ever opened for a report whose sender saw what it says. Gather may hold a second key of the reports bot. At
most 10 new issues a day and 3 an hour. The opening starts turned off.

## What changes the first idea

- **An issue only for a specific failure code.** Reports of "the same device, step and code" share one issue. Without a
  code (or with `other`, "Unclassified stop"), that would put unrelated problems in one issue that says nothing. Those
  reports stay in the inbox, and a maintainer can open the issue from there with one press.
- **Versions have known formats, not known lists.** `install-stats.mjs` checks their shape. Kiln's build and a plain
  `1.2.3` firmware can be public. The S1's `eng.<name>.<date>` build can't: it holds a name somebody chose.
- **Kiln promises the opposite today**: "Sharing won't … open a public issue" (`handoff.audience`). Gather therefore opens
  one only for a request that says the person saw the new sentence. A page opened before the change never does.
- **A private report needs a known failure today**, and a note of at most 600 characters. Both have to widen first.

## Where the issue is opened: Gather

In the inbox's own Durable Object (`KilnInbox`). There is exactly one, it stores the reports, it has SQLite, and its alarm
already retries emails the same way.

- "No public issue without a stored report" and "one issue per problem" become one local transaction.
- Kiln's route can't do either. It has no storage, and each instance has its own memory.
- The price: the reports bot's key has to be a Gather secret too. Each token it makes stays limited to this repository and
  to Issues, as in `server.ts`. Once old pages are gone, Kiln's route and its copy of the key go.

## The form

"Report a problem" and "Tell us how it went" open the same form. It sends to Gather from every step. Before sending it
says: *We also open a short public issue on GitHub, without personal details or anything you write.* The preview shows both
parts side by side (one above the other on a phone). The public part comes from the same function Gather uses. Without a
specific code the sentence and the public part aren't there. **Open it on GitHub instead** stays a small link.

## The public issue

A stopped install of a Shelly Wall Display XL. Title: `Shelly Wall Display XL: No answer over USB`. Labels: `bug`,
`area: kiln`, and a new `kiln report`.

```markdown
### What happened
Kiln stopped at the connection step.
First read: No answer over USB (`usbSilent`)

### Facts
Device: Shelly Wall Display XL
Kiln: 202612301942-c52a8e6

### Reports
1 so far, the last on January 1, 2027
Private details: Gather report `K-7F3R9Q`

Opened automatically, with fixed facts only. Glassworks maintainers and coding agents they authorize can open the private
details.
```

Later, with more reports: `4 so far, the last on January 9, 2027` and `Private details: Gather reports K-9TR2MX, K-4HD8WC`.
When the last one is gone: `The private details are gone. They're deleted after a month without activity.`

Lines Kiln doesn't know are left out. Gather takes only ids from the request and writes every word from its own catalog.
It never publishes the note, contact, log lines, raw error, number of tries, computer or a typed device name. An Android
device that isn't in the catalog is "Generic Android, model not in our list".

**How it went, all good:** no issue, whether the device is in our list or not. For a new device an automatic issue could
only say "some Android device works", because its name has to stay private. The inbox marks it **New device** instead. A
maintainer checks the model and presses **Open a public issue**:

```markdown
Title: Tested: Teclast P20HD

Glassworks works on this device, and it isn't in our list yet.

Device: Teclast P20HD
Android: 13
Private details: Gather report `K-2MW6RD`

Opened by a maintainer, who checked the device name.
```

## The reference

A separate short one, not the receipt id. The receipt id isn't a key, but anyone who has it can make Gather email the
owner a new link (`/kiln-reports/link/again`, at most hourly). It is also 32 characters long.

- `K-` and six characters without vowels or lookalikes, from a hash of the report's secret key. Kiln can then show the real
  reference in the preview. If it is taken, Gather refuses it and Kiln makes a new key.
- It opens nothing. Only the signed-in inbox and `gather_inbox` (`read` with `reference`) look it up.
- Afterward Gather keeps only the reference, issue number and end date, until the issue closes. The answer is then "gone
  since January 8", not "unknown".

## One issue per problem

The key is device, check, step and code. Storing the report, adding it to the key's row and marking that row as due happen
without an `await` in between, so two reports at once can't both open an issue. Only the alarm talks to GitHub.

- **Count:** the alarm writes the body again from its own rows, at most once an hour per issue. Editing a body notifies
  nobody, and there are no comments. If a person edited the body, Gather leaves it alone from then on, except for the reference of
  a report that is deleted: that one becomes "deleted", also after the issue was closed.
- **Lost answer:** GitHub may have opened the issue although we never heard. Before trying again, the alarm lists the bot's
  issues since the first attempt, on every page, and looks for a reference that was in the text it sent.
- **Closed as completed:** a report from a Kiln built after that opens a new issue that links the old one. One from an older
  Kiln only counts in the inbox, and stays with the old issue.
- **Closed as not planned or duplicate:** no new issue. The inbox says so.

## When something is down

| What | Then |
| --- | --- |
| GitHub or the bot fails | The report is stored first. The alarm retries after 1, 5 and 30 minutes, then every 6 hours while the report lives. The receipt says "as soon as GitHub answers", the inbox "Issue not opened yet", with **Try again**. |
| Gather fails | Nothing is public. The person keeps the form, **Copy report** and the GitHub link. |
| The report is deleted or expires before the issue opens | No issue. |
| It is deleted or expires afterward | The issue stays and says the details are gone. |
| The issue is closed as completed | The inbox marks live reports **Fixed, not told yet**. A maintainer or their agent answers. Nothing goes out by itself. |

## Spam

Nobody can put words in an issue, and repeats only raise a count. What's left is sending many different valid codes:

- Gather takes 5 reports a minute per address (today's `REPORT_LIMIT`) and holds 1,024 in all.
- At most 10 new issues a day and 3 an hour, for everyone together. The rest wait in the inbox. They open later or by hand.
- Gather refuses a step that can't have that code, and betas and demos never open issues.
- One setting turns the opening off. Reports still arrive.

Kiln's limit of 3 an hour per address lives in the memory of one instance and doesn't move with us. A limit per address and
day would mean storing a hash of addresses. I'd start without it.

## The work

About 55 files in four parts. Each can go live alone, in this order:

1. **Gather takes every report** (about 10 files): results without a failure, longer notes, references, `gather_inbox` by
   reference.
2. **Kiln's one form** (about 30 files, 9 of them catalogs, 8 tests): replaces both public dialogs and the private one.
3. **The public issue** (about 12 files): the shared text, the alarm's sender, the preview, receipt and inbox, the privacy
   page. Starts turned off.
4. **Cleanup** (about 5 files): Kiln's `/api/report`, its tests and its key.

## Open risks

- **The bot's key in a second place.** Use a second key of the same app, so either can be revoked alone.
- **A public issue and a public comment can be put together.** Someone who writes "that's mine" links themselves. We never
  answer about a reference on GitHub, only in Gather.
- **A full inbox.** Every report lands there now and stays for a month. The limit is 4,096, which keeps the same room for each
  day as 1,024 had with a week. The inbox says so from three quarters on.
- **Too many kinds of issue.** There are 57 codes for 12 installers. Codes that are mostly the person's own setup
  (canceled picker, USB held by another program) should stay in the inbox.
- **Counts can be pushed up** by anyone with patience. They are a hint, not a measure.
- **The privacy page and the texts in all nine languages** have to go live with part 3, not after it.

## To decide

1. Does a report without a specific code stay in the inbox until a maintainer opens the issue? (I'd say yes.)
2. Is there no automatic issue for good results, new devices included? (Yes.)
3. May Gather hold a key of the reports bot? (Yes, otherwise points 4 and 7 of the idea can't be kept.)
4. Are 10 new issues a day right?
