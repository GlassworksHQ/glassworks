---
title: "The 70-pound problem"
date: 2026-12-28
author: "Eduardo"
summary: "How getting Glassworks running on a smart mirror miles away led us to build Gather, an open-source way to work on Home Assistant panels together from a browser."
cover_alt: "Gather’s mint and cyan glass plates above the words Gather, Beta, and Open source, part of Glassworks."
draft: false
---

A couple of weeks ago, someone on Discord offered to help me get Glassworks running on a newer revision of the lululemon Studio Mirror.

There was just one small problem.

They had the mirror. I didn't.

And shipping a 70-pound smart mirror across the country for some weekend tinkering seemed a little excessive.

## Two people, one mirror

We already had [Glassworks](https://www.glassworks.dev) running Home Assistant dashboards on the original Studio Mirror. The newer Mirror 1.1 had a different processor, a different version of Android, a locked bootloader and Secure Boot enabled.

Back to square one.

So we built a little browser tool called [Remote Bench](https://github.com/GlassworksHQ/glassworks/tree/main/tools/remote-bench). The owner connected the mirror to their computer, and we worked through it together, one operation at a time.

We backed up the mirror's storage, verified the backups and figured out how it booted. Eventually, a screenshot came back over USB. There was Glassworks, running on Android 10, on a mirror I'd never touched.

**We'd booted the whole thing in RAM without writing a single byte to the mirror's internal storage.**

If you're curious how we pulled that off, here are the [Mirror 1.1 hardware notes](https://www.glassworks.dev/docs/frames/lululemon-mirror-1.1/notes/hardware).

## The part that didn't scale

That same week, another community member helped get the SONOFF NSPanel Pro 120 running before I even had one on my desk. Meanwhile, Shelly owners were helping track down [differences between Wall Display firmware versions](https://www.glassworks.dev/blog/one-week-of-vitro).

The person who could see the screen was on Discord. My coding agent could read the logs. I was in the middle, copying messages back and forth. We needed a place where all three of us could see the same thing.

And every time someone asked whether Glassworks could support another device, I kept coming back to *“Probably, but I need to get my hands on one.”*

I wanted to change that answer.

## Meet Gather

<video controls playsinline preload="metadata" width="1280" height="720" poster="/blog/gather/gather-intro-poster.webp" aria-label="Gather demo showing a panel owner approving a request to read the model name and the browser filtering sensitive output before sharing it">
  <source src="/blog/gather/gather-intro.mp4" type="video/mp4" />
  <a href="https://www.glassworks.dev/blog/gather/gather-intro.mp4">Watch the Gather demo (MP4)</a>
</video>

[Gather](https://gather.glassworks.dev) is an open-source workspace for working on hardware together from a browser.

You bring the hardware. We send you a link. You don't need a development environment or any experience with a terminal.

**We can work live.** Open a one-time link in Chrome or Edge on your computer and we're in the same room. You can join from your phone too, so you can take a photo of the screen while your computer stays connected to the panel.

In the video, Sam has a wall panel we haven't seen before. We want to know what Android calls it. Sam sees the exact command, why we're asking and what it'll do. It's a read-only check. Sam clicks **Approve**, the browser asks the panel, and the answer shows up right alongside the request.

**Or we can take it one check at a time.** Say you only have ten minutes this weekend. If your panel seems stuck while starting up, we can send you a link to check whether Android finished booting. You run the check locally in your browser whenever you have time. Nothing gets sent back automatically. You choose what to share, and we figure out the next check from there. If that takes a few weeks, that's fine too.

## Your hardware, your decision

Asking someone to plug a device into their computer and let a stranger investigate it is a pretty big ask. Especially when that device is connected to their home.

Joining a live session gets you into the chat. You decide when to connect the panel and whether to approve each operation. An optional AI assistant can suggest a step. Only you can approve it.

Before anything can write to storage, Gather requires a verified backup of the area being changed and asks you to confirm you still have a copy. Your browser filters sensitive details out of device output before sharing it. Screenshots and backups go through unfiltered, so [check what you're sharing](https://www.glassworks.dev/docs/gather) first.

**Gather is in beta.** We've used it to read and verify a 4 MiB bootloader backup on a real Shelly Wall Display XL. So far, we've tested storage writes in simulation only.

## You don't need to know how to code

One of my favorite things about open source is that someone, somewhere, probably owns the exact piece of hardware you're trying to support.

I'd like owning it to be enough to get involved.

If you have a stock Android intercom, a discontinued smart display, a digital family calendar or something particularly weird you'd love to see running Home Assistant, [tell us what you've got](https://github.com/GlassworksHQ/glassworks/issues/2305). The model and a little about what you'd like to do with it are plenty to get started.

If you maintain another open-source hardware project, [I'd love to hear from you too](mailto:hi@glassworks.dev). This has already saved me so much time, and I'd be happy to help you get Gather running for your project. It's [open source](https://github.com/GlassworksHQ/glassworks/tree/main/gather), so feel free to steal it :)

Thank you to everyone who's spent part of the holidays trying Glassworks and telling me how it went. We've got some very fun updates coming your way in the next release.

Glassworks started with one person trying to get Home Assistant running on a wall switch.

I'd quite like to see how far we can take it together.

— Eduardo

[How Gather works](https://www.glassworks.dev/docs/gather) · [Discord](https://discord.gg/hHpf77fBMj)
