# Working on a panel together with Gather

[Gather](https://gather.glassworks.dev) puts you, the Glassworks maintainers and an AI assistant in one room to get a
panel working. You chat, share photos and logs, and fix things over USB, all from a browser. It's how we support new
devices with people who have one on their desk. Gather is in beta.

> [!IMPORTANT]
> Nothing touches your panel until you approve it. Joining a room is only a chat.

## If you own the panel

**You need** desktop Chrome or Edge, the panel's own power supply, and a USB cable that carries data. You don't need an
account or anything installed. On Windows, some panels need a driver first. Gather tells you when that's the case.

1. Open the link a maintainer sent you, and pick a name if you like. The link works once. After that your browser
   remembers your seat, so you can close the tab and come back.
2. Say hello. Select **Add your phone** to chat and send photos from it while the panel stays connected to your
   computer. Messages can use Markdown, such as `**bold**`, lists and code blocks, and each code block has a **Copy**
   button.
3. When you're asked, choose **Enable device controls** and connect the panel.
4. For each step, read what it does and the exact commands, then approve or decline. If something looks wrong, decline
   and say why. That's always fine.

### What each label means

| Label | What it means |
| --- | --- |
| **Read only** | It can only look. Nothing on the panel changes. |
| **Changes device state** | It may restart the panel, start something from memory, or run commands whose effects we can't promise in advance. |
| **Writes storage** | It changes what's saved on the panel. Gather allows it only after a verified backup of the same area, and you confirm you still have that backup on your computer. |

**Keep the backups you're asked to save.** The copies in the room are deleted with it. Yours are the way back.

### Who sees what

- **Everyone** includes you, maintainers, coding agents they authorize under their own accounts and, once you've agreed,
  a guest AI and any observers.
- **Private** is a switch in the message box. While it's on, the box is amber, and what you send reaches only you and the
  maintainers. No AI or coding agent can read it, and neither can observers. It's off again each time you open the session.
- **Files** go to the maintainer team and any approved guest AI. Observers cannot download them. Location data is removed from photos, and text files are
  checked for addresses, keys and serial numbers. That check isn't perfect, so look before you share.
- Device output is filtered in your browser before it's sent. Backups and screenshots are not filtered.

You can remove a guest AI or observers at any time. A maintainer's own coding agent has a square robot picture, an
**Agent** badge and a name like “robin's agent”, so you can always tell it from the person. It can propose a step and
the owner decides whether it runs.
Ending the session deletes the conversation and files for everyone. So
does a month without activity. Links nobody used yet, a guest AI and observers already end after a quiet week. Anything someone already downloaded stays with them.

## If you're installing with Kiln

Use **Report a problem** on any step, or **Tell us how it goes** after an install. Both open the same form. Say what
happened, and select **Preview** to see the whole report first. If an install just stopped, Kiln adds what it knows
about that. You can copy the report or send it privately to maintainers and their authorized coding agents without a live
session. Each report has a reference such as `K-7F3R9Q`. You can mention it anywhere: it opens nothing. You can leave an email
address, or a GitHub or Discord name. They can see what you leave. With an email address, Gather emails you
our reply. Keep the field blank to check for replies from your receipt.
You can decline a follow-up, check a saved copy locally, or review the precise file requested. A file never goes with the
first report. The receipt link works in the same browser and site data must be kept. The report is deleted after a month
(30 days) without activity. Opening your receipt, answering us or a message from us starts the month again. Us reading it doesn't.
Reports you sent before this change keep the end they were promised. A boot image is deleted 24 hours after you
send it. Use **Delete report** to remove the report and everything in it earlier. Emails we already sent stay in your mailbox,
and for up to 30 days at our email service.

If you leave an email address, we send a short confirmation when your report arrives. It has the device's name and the
reference, and nothing you wrote. When too many went out that day, we skip it, and your receipt doesn't mention one.
We also email you when we reply or ask something, at most five times until you answer one by email. A message you've already seen in
Kiln isn't emailed, and messages close together share one email, which has the newest. The email has our reply or question in it, and nothing else from your report. Anyone who can read that mailbox can read it,
and our email service keeps sent emails for up to 30 days. Its button works for up to a week, as often as you need, and opens the reply on any device.
On another device it shows only the reply, the panel model and where the install stopped. Your note, contact, log lines and files show in the browser you sent the report
from. If the button no longer works, the report may be gone too. If it isn't, the page may be able to email you a new one, at most one an hour. You can also just
reply to the email, from the address that received it, if the email says so. Your answer goes into the report, without
attachments and up to 1,200 characters. Gather tries to take out the email you answer, your signature, serial numbers, network
names and other private details, but it can miss some. Our email service keeps your whole email, with its attachments, for up to
30 days, also if you delete the report. The email only says so if the domain of your address has a
DMARC record, because without one nobody can confirm that an answer is from you. An answer is also dropped, without an email about it,
if your email provider doesn't sign it for your domain (DKIM), for example where a domain relies on SPF alone. So check that it's on
your receipt. A report takes at most 20 answers by email. **Stop these emails** at the bottom ends them, and so does **Stop emails** on the receipt.

**Review log excerpt** shows up to 12 filtered technical log lines on this computer. Nothing from the
log is selected by default. Remove anything personal, then check **Include these lines with this private
report** if you want to send the remaining lines. Removing another line clears that choice. The excerpt
stays out of GitHub's form, the clipboard summary and installation counts.

When public issues are on, the preview shows two parts: what only we see, and what everyone can see. For a known failure we
also open a short issue on GitHub, or add to the count of the one for the same problem. It has the device's name from our list, where Kiln
stopped, Kiln's version and the report's reference. It never has your words, your contact, log lines or a device name you typed. For
anything else, a maintainer may open one that says exactly what the preview showed. Your receipt links it. It stays when your
report is gone, and we take the reference out of its text, also if somebody edited or closed it. Comments and GitHub's own history of
edits keep it, and so does an issue that GitHub doesn't let us change. It opens nothing.

**Post it publicly on GitHub instead** opens GitHub's own form with your report filled in, without your contact or the log
excerpt. Nothing is posted until you submit it there. It needs a GitHub account.

**Share anonymous install and Undo stats, including errors** is on by default and separate from support. Uncheck it on the device
picker, Android landing page or installer to opt out in this browser. **What’s shared?** shows examples. Each
submission includes the model and, when recognized, the firmware or OS build (or Android major version for
Generic Android). Failures and abandoned runs (closing the tab, leaving the flow or canceling a picker) include
a step, a short reason and the last milestone. If there is an error, Kiln also shares its message, related errors
and USB details after removing known serials, addresses, network and user names, passwords and tokens. Undo counts
separately. It includes the step, backup source, reset choice, whether removal was skipped and what Kiln
could verify. Kiln reports whether it restored the radio, skipped the step or couldn’t confirm the result. Kiln does not send the backup, its name, date or digest.
Each install result can also say which try it was (1st, 2nd, 3rd to 5th, later),
the version of Kiln and the computer's system in one word, and where in the connect part it stopped. Successes include
a time range. APK download clicks include the build line and ABI. Gather counts these details by week and keeps four calendar
weeks. By day it counts only the model and the result, for 28 days. See the [privacy policy](https://www.glassworks.dev/privacy#kiln-stats) and
[how results are counted](../gather/README.md#shared-installs).

If you're testing an unmerged change, use the beta link the maintainer sent. Check the PR and commit shown
at the top. **Record test** keeps an optional local timeline of steps and verification milestones.
Choose **Stop and review** and save the report before closing or reloading. Send it back only after reviewing it.
Keep the exact beta link and your backup files for recovery.

A maintainer can follow an install as it happens. In the room, choose **Open Kiln**, then agree to share your progress.
They see which step you're on and whether it's working. They can't control Kiln, and stopping sharing doesn't interrupt
the install.

## If you'd rather not go live

Open [Check a new device](https://gather.glassworks.dev/check) or follow a Gather script link from a maintainer.
You don't need a room, an account or a scheduled call. Answer what you know about the model and ports. Choose the
device to check USB, or skip that step. If Android debugging is already on, you can review the commands and opt in
to extra details like the screen resolution. Use a cable known to carry data. Choose only the entry that appears when you connect
the screen. If the screen doesn't appear or you're unsure, cancel the picker. You can still report what you saw,
whether the screen charged, and whether the cable has carried data before. An empty list alone can't establish
that the port is power-only.

Some scripts offer other connections or a separate **restart**. Skip anything you can't use. Never interrupt a
working appliance. Only approve a restart if you know how to get back to normal operation. You’ll need to select
the same device again after it restarts. Stop if the mode is different from what you expected.

On the Connect step, **Read Android details** is optional. Expand **What will Gather read?** to see
the exact commands first. If you skip that option, the USB check reads only the USB IDs and looks for
a debugging interface. The extended check can summarize Android’s boot and build settings, device
owner, apps, sensors and partition names. A device owner doesn’t prove the screen is locked to one app.

Use **Leave out** to remove individual answers and **What gets copied** to see or edit the final text.
**Save Markdown** keeps the text you reviewed. **Save evidence JSON** keeps the same selected
observations for the [local runner](../gather/README.md#local-bring-up-runner) or maintainer workspace.
Editing the text disables the JSON button so your edits can't be undone by accident. **Use this check
in the CLI** saves only the script, without answers. No results leave your computer automatically.

A stock-copy check can compare two existing files locally. The result says whether they match. The
files, names and hashes stay on this computer. A match alone cannot establish that you have a complete
backup or a tested recovery method.

## If you're a maintainer

Choose **Customize** on a frame to start from a bring-up pass. Adjust the steps, copy the link for the
owner, or use **Copy CLI plan** to inspect the same steps in your checkout. Paste reviewed Markdown or
evidence JSON with **Add a report**. Reports and one-off edits stay in this tab.

For ongoing work with your own coding agent, ask it to start `gather_access` with action `authorize`.
Sign in to Gather, compare the code and select **Authorize as maintainer**. This gives that local Gather
installation your workspace permissions across threads. Access stays until you revoke it in **Agent access** or
sign out. It also ends after six months without use, or 400 days after you signed in.
Use **Connect AI** instead to invite a guest to one room.

For an initial check, ask your coding agent to “make a Gather day 0 script for the LinknLink iSG Display and ask
about its USB port and Zigbee hardware.” [The Gather MCP tool](../gather/README.md#scripts-without-a-room) returns
a link you can send. Use a room when you need to work together live.

In the frame workspace, **Customize** builds a one-off check in this tab. Choose **See it as the owner**
to preview it. **Add a report** accepts the Markdown an owner sends back. The three layers show what
the owner or frame tells us, whether USB was observed and what Android reported. Pasted reports
are unverified and stay in the current tab. Save a separate copy before reloading.

Sign in with GitHub. You need the maintain or admin role on this repository. You'll see every open session, and can join
any of them.

- For a panel we don't support yet, choose **A new device**.
- If a session was opened under the wrong frame or none, choose **Move** in the list or next to its name.
- Start from a **ready-made step** when you can. They're written for owners, and they're known to work.
- If the panel only appears for a few seconds after it starts, ask the owner to choose **Run when it connects**.
- **Connect AI** adds a coding thread. It can propose steps, never approve them.
- **Add observers** lets others follow along once the owner agrees.
- If the owner loses their browser, **New owner link** gives them a way back in.
- **Save report** writes up every step, its commands and output, and file checksums, ready to finish as a
  [research note](research/README.md). Read it before you publish it.

Do you have a panel you'd like to see supported? [Tell us about it](https://github.com/GlassworksHQ/glassworks/issues/2305).
