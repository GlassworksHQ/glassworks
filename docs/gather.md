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
   computer.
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

- **Everyone** is you, the maintainers and, once you've agreed, Gather AI and any observers.
- **Maintainer only** is private. The AI and observers never see it.
- **Files** go to the maintainers and the AI, not to observers. Location data is removed from photos, and text files are
  checked for addresses, keys and serial numbers. That check isn't perfect, so look before you share.
- Device output is filtered in your browser before it's sent. Backups and screenshots are not filtered.

You can remove the AI or observers at any time. Ending the session deletes the conversation and files for everyone. So
do 24 hours without activity. Anything someone already downloaded stays with them.

## If you're installing with Kiln

A maintainer can follow an install as it happens. In the room, choose **Open Kiln**, then agree to share your progress.
They see which step you're on and whether it's working. They can't control Kiln, and stopping sharing doesn't interrupt
the install.

## If you'd rather not go live

Maintainers can send a **check** instead: a link that reads one specific thing and shows you the result. It runs in your
browser, or you can run the commands yourself. Nothing is sent. You decide what to paste into the issue.

## If you're a maintainer

Sign in with GitHub. You need the maintain or admin role on this repository. You'll see every open session, and can join
any of them.

- For a panel we don't support yet, choose **A new device**.
- Start from a **ready-made step** when you can. They're written for owners, and they're known to work.
- If the panel only appears for a few seconds after it starts, ask the owner to choose **Run when it connects**.
- **Connect AI** adds a coding thread. It can propose steps, never approve them.
- **Add observers** lets others follow along once the owner agrees.
- If the owner loses their browser, **New owner link** gives them a way back in.
- **Save report** writes up every step, its commands and output, and file checksums, ready to finish as a
  [research note](research/README.md). Read it before you publish it.

Do you have a panel you'd like to see supported? [Tell us about it](https://github.com/GlassworksHQ/glassworks/issues/2305).
