import { pageMetadata } from "@/lib/seo";
import Link from "next/link";
import { links } from "@/lib/site";
import s from "./privacy.module.css";

export const metadata = pageMetadata({
  title: "Privacy",
  description:
    "What stays on your Glassworks panel, how Kiln shares install and Undo statistics with Gather, how to opt out and what happens when you ask for help.",
  path: "/privacy",
});

const ISSUES = "https://github.com/GlassworksHQ/glassworks/issues";

export default function PrivacyPage() {
  return (
    <article className={`wrap ${s.page}`}>
      <header className={s.head}>
        <span className="label">Policy</span>
        <h1 className={s.h1}>Privacy</h1>
        <p className={s.lede}>
          Glassworks turns a tablet or panel into a Home Assistant panel. What it sees and hears goes to your own Home
          Assistant, on your network, and to the systems you choose to connect it to. We don&rsquo;t receive that data.
          Our browser installer, Kiln, shares <a href="#kiln-stats">install and Undo statistics</a> by default.
          You can turn sharing off before installing.
        </p>
        <p className={s.small}>Last updated January 1, 2027.</p>
      </header>

      <section className={s.section}>
        <h2>What this covers</h2>
        <p>
          This policy covers the Glassworks apps (including <code>dev.glassworks.play</code> on Google Play),
          Kiln at <code>kiln.glassworks.dev</code>, support through <code>gather.glassworks.dev</code> and this site.
          You can check how these features work in <a href={links.s1}>the source code</a>.
        </p>
      </section>

      <section className={s.section}>
        <h2>What we don&rsquo;t do</h2>
        <ul className={s.list}>
          <li>The panel apps don&rsquo;t send us usage analytics, personal data or crash reports.</li>
          <li>You don&rsquo;t need an account with us. No Glassworks cloud service sits between your panel and Home Assistant.</li>
          <li>We don&rsquo;t track you across sites, devices or installations.</li>
          <li>We don&rsquo;t sell personal data or share it for advertising.</li>
        </ul>
      </section>

      <section className={s.section}>
        <h2>What stays on your panel</h2>
        <p>
          The app keeps its settings on the device: your Home Assistant address, the sign-in Home Assistant gives the
          panel, and choices like the screen and the features you turn on. Uninstalling the app, or clearing its storage in
          Android&rsquo;s settings, removes them. To cut the panel off from Home Assistant at once, remove its sign-in from the
          panel user&rsquo;s profile in Home Assistant (<b>Security</b>, <b>Refresh tokens</b>).
        </p>
      </section>

      <section className={s.section}>
        <h2>What goes to your Home Assistant</h2>
        <p>
          The panel joins your Home Assistant as an ESPHome device on your local network. Only the features you turn on
          send anything: to Home Assistant, and to the services you set up in it or point the panel at.
        </p>
        <ul className={s.list}>
          <li>
            <b>Voice.</b> The wake word is detected on the panel. Nothing leaves the panel until it hears it; then your
            command streams to your Home Assistant&rsquo;s Assist, which sends it on to the speech and conversation services its pipeline uses, local or cloud.
          </li>
          <li>
            <b>Camera.</b> Presence is worked out on the panel; Home Assistant gets present or not. Snapshots, and the
            optional video stream, go to Home Assistant or the system you point at it.
          </li>
          <li>
            <b>Bluetooth proxy.</b> Nearby Bluetooth devices&rsquo; broadcasts go to Home Assistant, as an ESPHome proxy
            sends them. Android asks for location permission for Bluetooth scanning; the app never reads your location.
          </li>
          <li>
            <b>Optional outputs.</b> Music Assistant, AirPlay, Matter and a camera stream are off until you turn them
            on, and then talk only to the systems on your network that use them.
          </li>
          <li>
            <b>Sensors and status.</b> Light level, the screen, versions and health show as the device&rsquo;s entities.
          </li>
        </ul>
      </section>

      <section className={s.section}>
        <h2>What the apps download</h2>
        <p>
          A few requests go to the internet. Only one can carry something from your Home Assistant: the lyrics lookup below,
          which is off until you turn it on. Like any request, they show the server your IP address.
        </p>
        <ul className={s.list}>
          <li>
            <b>GitHub</b>, to check for updates (the Google Play app checks there whether Play has a newer version; Play
            installs it), and to download wake word models (from ESPHome&rsquo;s own repository) and blueprints you choose to add.
          </li>
          <li>
            <b>glassworks.dev</b> (<code>www.glassworks.dev/shards/index.json</code> and official shard card artwork), in
            non-Play builds only, when checking for updates or opening Shards—so newly published official shards appear
            without waiting for an app update. The panel sends no Home Assistant data or device identifier, and falls back
            to the bundled catalog offline. If a Home Assistant administrator adds a custom HTTPS shard catalog on Manage,
            the panel also fetches that host&rsquo;s index on the same terms.
          </li>
          <li>
            <b>Mozilla&rsquo;s GeckoView</b>, the browser engine that shows your dashboard, may contact Mozilla&rsquo;s
            services for security updates the way Firefox does.
          </li>
          <li>
            <b>LRCLIB</b> (<code>lrclib.net</code>), only if you turn on lyrics in the optional Now Playing shard. It gets
            the title, artist, album and length of each song the panel shows, to find its lyrics.
          </li>
          <li>
            <b>Google Play</b> installs and updates the Play app, under Google&rsquo;s own privacy policy.
          </li>
        </ul>
      </section>

      <section className={s.section}>
        <h2>Kiln downloads and backups</h2>
        <p>
          Kiln installs Glassworks from your browser over USB. Backups stay on your computer unless you choose to share a file.
          Files it downloads come from their own sources, through Refract (<code>refract.glassworks.dev</code>), which
          passes them on and stores nothing.
        </p>
      </section>

      <section id="kiln-stats" className={s.section}>
        <h2>Install and Undo statistics</h2>
        <p>
          Sharing is <b>on by default</b> at <a href="https://kiln.glassworks.dev">kiln.glassworks.dev</a>.
          Uncheck <b>Share anonymous install and Undo stats, including errors</b> on the device picker or installer to opt out.
          You can still install and get help. Kiln remembers your choice in this browser. Clearing Kiln site data
          resets it to the default.
        </p>
        <p>
          To help maintainers spot installation problems, Kiln sends Gather at most one outcome per eligible install
          attempt, plus an anonymous count when you click an APK download button. Each install submission includes the device
          model and, when recognized, a firmware version, OS build or Generic Android major version. Kiln may read a
          version over an existing connection. Only recognized builds count as versions.
        </p>
        <p>
          Each install result can also include the version of Kiln you&rsquo;re using, which is the same for everyone
          using Kiln at that moment, and your computer&rsquo;s system as one word: Windows, macOS, Linux, ChromeOS,
          Android or other. We don&rsquo;t send your browser&rsquo;s name or version.
        </p>
        <p>
          To tell one install that stopped five times from five installs that stopped once, the open Kiln page counts
          your tries and sends only a range: 1st, 2nd, 3rd to 5th, or later. Kiln doesn&rsquo;t save this number. It
          starts again when an install finishes or you reload the page. We save no ID or address with a result, so we
          can&rsquo;t tell whether two results came from the same person.
        </p>
        <ul className={s.list}>
          <li>On a successful install, Kiln includes an elapsed time range.</li>
          <li>
            We count Undo separately. Kiln shares the step, whether it wrote to the device, your reset choice,
            whether it skipped removal and what it could verify. It reports whether it restored the radio,
            skipped that step or couldn&rsquo;t confirm the result. It can say whether a backup
            came from this browser or a file. It does not send the backup, its name, date or digest.
          </li>
          <li>
            When a step stops, Kiln includes the step, a short reason and the last confirmed milestone. If there is
            an error, Kiln also sends up to 600 characters of its message, related errors and USB details such as
            the vendor and product codes. Kiln removes known serial numbers, addresses, network and user names,
            passwords and tokens before sending.
          </li>
          <li>
            When an install or Undo is abandoned (closing the tab, leaving the flow or canceling a device picker),
            Kiln includes the step, a fixed abandon reason and the last confirmed milestone.
          </li>
          <li>
            When you click an APK download button, Kiln includes the build line (Android 8+ or 6–7), CPU ABI
            (64-bit or 32-bit) and, for Generic Android, the Android major version when known.
          </li>
        </ul>
        <p>
          Kiln sends no logs, files, account, report links or
          exact times. The request sends no cookies or referring page. Like any network request, it exposes your IP
          address to the host. Gather groups matching results and error messages by week, separate from support.
          It receives these details together, but counts the panel&rsquo;s firmware, your computer&rsquo;s system and the
          version of Kiln separately. It shows computer systems only for models with at least five started installs.
          When a model has only one result in a week, someone with access to the counts could still see which of them
          belong together.
        </p>
        <p>
          Gather also counts results by UTC day, with only the device model and whether the install finished, stopped or
          was abandoned, or someone clicked an APK download button. When a model has only one result in a week, this shows
          its day.
        </p>
        <p>
          Gather keeps the current UTC calendar week and the previous three, and the daily counts for 28 days. Opting out stops future submissions.
          We can&rsquo;t identify or remove an individual contribution from a count.
        </p>
      </section>

      <section className={s.section}>
        <h2>Getting help</h2>
        <p>
          Sharing statistics never opens a support request. You decide separately whether to share a report or join a room.
          Gather maintainers and coding agents they authorize can review private support material. Private messages in a
          room are only for you and the maintainers. No AI or coding agent can read them.
        </p>
        <ul className={s.list}>
          <li>
            <b>Private checks.</b> Sessionless Gather checks run locally. You review the results and decide what to send.
          </li>
          <li>
            <b>Private Kiln reports.</b> Gather receives the details you preview, including any note or contact you add.
            You can also choose to include up to 12 recent technical log lines. This is off by default. Kiln filters
            likely private details locally. Review the excerpt and remove anything personal before including it.
            A report can come from any step in Kiln and can include what Kiln read of your device, such as its model and
            Android version, and your browser&rsquo;s name and version. You see all of it first.
            No file goes with the initial report. You can decline a follow-up or separately approve a check result,
            checksum or original boot image. Kiln stores access to your receipt in this browser, for
            up to seven months after you last opened it. It forgets a report that is gone when you open that report, or
            when you open the list after the date it shows there. On a shared computer, use <b>Forget on this computer</b>
            on the receipt or the list. To limit spam, Gather counts how many reports one sender has in a day, with a
            scrambled form of the IP address and its network that can&rsquo;t be traced back once that UTC day is over. Delete the report
            from the receipt, or it&rsquo;s deleted after a month (30 days) without activity. Opening your receipt,
            answering us or a message from us starts the month again. Maintainers and their agents reading it
            doesn&rsquo;t. Your receipt shows the date. If Gather can&rsquo;t confirm the month when you send it, it&rsquo;s
            one day. Reports sent before this change keep the end they were promised, two weeks at most. Replies go with it. A boot image is deleted 24 hours after you send it. Incomplete uploads
            expire after 30 minutes without progress.
          </li>
          <li id="report-emails">
            <b>Emails about your report.</b> Optional. If you leave an email address with a private Kiln report, Gather emails you
            once when the report arrives, with the device&rsquo;s name and the report&rsquo;s reference and nothing you wrote, and
            when we reply or ask something, at most five times until you answer one by email. A message you&rsquo;ve already seen in
            Kiln isn&rsquo;t emailed, and messages close together share one email. Maintainers and coding agents they authorize can see the address. Anyone who can read the
            mailbox can read what we wrote, and your phone may show its first words in a notification. Nothing else from your
            report is in the email. Its button works for up to a week, on any device. It also shows the panel model, where
            the install stopped and what we asked, but never your note, contact, log lines, answers or files. We don&rsquo;t track whether you open or click it.
            We delete the address with the report. Resend sends these emails for us and keeps each one, with your address, for up
            to 30 days. A fingerprint of it, from which it can&rsquo;t be read, stays with the
            record of each email until the report is deleted and that day is over. You can stop the emails from the receipt or from any
            email. If you ask us never to email you again, we keep such a fingerprint for a year.
          </li>
          <li>
            <b>Answering those emails.</b> If an email says you can reply to it, your answer goes into your report. Maintainers
            and coding agents they authorize can read it, and it&rsquo;s deleted with the report. We keep up to
            1,200 characters of it and no attachments. We try to cut the email you answer, your signature and private
            details, but we can miss some, so leave out what we shouldn&rsquo;t see. If you write between our lines, a few
            of them stay with your answer. Resend
            receives these emails for us and keeps each one whole, with its attachments and your address, for up to 30 days,
            also if you delete the report.
          </li>
          <li>
            <b>Live Gather rooms.</b> A room stores messages, files and results you share. Check the audience before
            sending. Ending the room or leaving it idle for a month (30 days) deletes its history and files. Links
            nobody used yet, a guest AI and observers lose access after a week without activity. Deleting a report
            or room can&rsquo;t recall copies someone already downloaded.
          </li>
          <li>
            <b>Public GitHub issues.</b> If the preview of a report has a part that everyone can see, we open a short public
            issue with exactly that, or count your report in the one for the same problem. It has the device&rsquo;s name from our
            list, where Kiln stopped, Kiln&rsquo;s version and the report&rsquo;s reference, and nothing you wrote or typed. Only
            maintainers and coding agents they authorize can open the report behind a reference. The issue stays when the report is
            deleted, and we take the reference out of its text. GitHub&rsquo;s own history of edits and any comments can still
            show it, but it opens nothing then. If GitHub doesn&rsquo;t let us change the issue, the reference stays in its text.
            Kiln can also open GitHub&rsquo;s own form with your report filled in, without your contact. What you submit there is
            public. A Kiln page that was opened before this change can still send its
            public form through Kiln. To limit spam, that service holds a hash of your IP address in memory for up to an hour.
          </li>
        </ul>
      </section>

      <section className={s.section}>
        <h2>Checking a dashboard for Vitro</h2>
        <p>
          The <Link href="/vitro#vitro-check">checker on this site</Link> runs in your browser, and your dashboard stays
          there. We also have an online check for scripts and AI agents, at <code>/api/vitro/check</code>. A dashboard
          sent there goes to our server. We check it in memory and don&rsquo;t store or log it.
        </p>
      </section>

      <section className={s.section}>
        <h2>Hosting</h2>
        <p>
          Vercel hosts this site and Kiln. Cloudflare hosts Gather. Resend sends and receives Gather&rsquo;s emails and keeps
          each email, with what we or you wrote in it, and its address for up to 30 days in the United States. If an address turns mail away or reports it as
          spam, Resend keeps it on a block list. These providers handle network requests,
          including IP addresses, and may log them to operate and secure their services. We don&rsquo;t use tracking cookies.
        </p>
      </section>

      <section className={s.section}>
        <h2>Children</h2>
        <p>Glassworks isn&rsquo;t directed at children. We don&rsquo;t knowingly collect personal information from children.</p>
      </section>

      <section className={s.section}>
        <h2>Changes and contact</h2>
        <p>
          When this policy changes, this page changes, and its history is public in{" "}
          <a href={links.s1}>the repository</a>. Questions: email{" "}
          <a href={links.contact}>hi@glassworks.dev</a> or <a href={ISSUES}>open an issue</a>. See also{" "}
          <Link href="/trademarks">Trademarks</Link>.
        </p>
      </section>
    </article>
  );
}
