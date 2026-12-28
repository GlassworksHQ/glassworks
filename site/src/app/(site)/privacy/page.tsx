import { pageMetadata } from "@/lib/seo";
import Link from "next/link";
import { links } from "@/lib/site";
import s from "./privacy.module.css";

export const metadata = pageMetadata({
  title: "Privacy",
  description:
    "What the Glassworks apps, Kiln and this site do with your data: it stays on your panel and your Home Assistant. No accounts, no analytics.",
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
          Assistant, on your network, and to the systems you choose to connect it to. None of it comes to us: we run no
          servers that collect it, and there&rsquo;s no account with us.
        </p>
        <p className={s.small}>Last updated December 24, 2026.</p>
      </header>

      <section className={s.section}>
        <h2>What this covers</h2>
        <p>
          The Glassworks apps (including <code>dev.glassworks.play</code> on Google Play), Glassworks Kiln at{" "}
          <code>kiln.glassworks.dev</code>, and this site. Glassworks is an open-source project: everything below can be
          checked in <a href={links.s1}>the source</a>.
        </p>
      </section>

      <section className={s.section}>
        <h2>What we don&rsquo;t do</h2>
        <ul className={s.list}>
          <li>
            The apps don&rsquo;t collect personal data or send any to us. The only personal data that reaches services
            we use is what you write in a Kiln report and the request logs our host keeps (both below).
          </li>
          <li>No analytics, advertising, tracking or crash reporting of our own, in the apps or on this site.</li>
          <li>No accounts with us and no cloud service in between you and Home Assistant.</li>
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
        <h2>Kiln and this site</h2>
        <p>
          Kiln installs Glassworks from your browser, over USB. Backups it makes of your device stay on your computer.
          Files it downloads come from their own sources, through Refract (<code>refract.glassworks.dev</code>), which
          passes them on and stores nothing. If you send a report from Kiln, it becomes a public GitHub issue with only the
          fields the form shows you; your address is kept only as a hash, in memory, for an hour, to stop spam.
        </p>
        <p>
          This site and Kiln are hosted on Vercel, whose servers log requests (including IP addresses) for operating
          and securing the service. We don&rsquo;t add analytics or cookies for tracking.
        </p>
      </section>

      <section className={s.section}>
        <h2>Children</h2>
        <p>Glassworks isn&rsquo;t directed at children, and doesn&rsquo;t knowingly collect data from anyone.</p>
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
