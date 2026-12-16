import Link from "next/link";
import { JsonLd } from "@/components/JsonLd";
import { KilnGlyph } from "@/components/Glyphs";
import { VitroAudit } from "@/components/VitroAudit";
import { VitroBlindTest } from "@/components/blog/VitroBlindTest";
import { ClarityChart } from "@/components/clarity/ClarityChart";
import { ComparisonFilm } from "@/components/vitro/ComparisonFilm";
import { VitroStory } from "@/components/vitro/VitroStory";
import { CLARITY, clarityFor, rubric, vitroFor } from "@/lib/clarity";
import { frames, installLink, KILN } from "@/lib/frames";
import { getPosts } from "@/lib/docs";
import { links } from "@/lib/site";
import { breadcrumbLd, pageMetadata } from "@/lib/seo";
import { NATIVE_CORE_CARDS, NATIVE_HACS_CARDS, storyFacts, timeText } from "@/lib/vitroPage";
import s from "./vitro.module.css";

export const metadata = pageMetadata({
  title: "Vitro: native Home Assistant dashboards for Android",
  description:
    "Vitro draws supported Home Assistant cards natively on Android tablets and wall panels. Check your dashboard and compare measured load times, scrolling and memory use.",
  path: "/vitro",
});

/** The repo's files the page points at, on GitHub. */
const repoFile = (path: string) => `${links.s1}/blob/main/${path}`;

/** How a HACS card reads in the list: its name without `custom:`, and a note where Vitro draws part of it. */
const HACS_NOTES: Record<string, string> = {
  "custom:clock-weather-card": "still weather icons",
  "custom:bubble-card": "separator and buttons",
  "custom:button-card": "without JS templates",
};

export default async function VitroPage() {
  const posts = await getPosts();
  const post = posts.find((p) => p.slug === "vitro" && !p.draft);
  const facts = storyFacts();
  const letters = [...rubric.grade.letters.map((l) => l.letter), rubric.grade.fallback.letter];
  const engineRows = frames
    .map((f) => ({ id: f.id, name: f.name, web: clarityFor(f.id), vitro: vitroFor(f) }))
    .filter((r) => r.vitro && (r.web.state === "graded" || r.vitro.state === "graded"));

  // Generic Android's install: Kiln's Android page, as on its frame page
  const generic = frames.find((f) => f.id === "generic-android");
  const androidInstall = generic ? installLink(generic) : undefined;

  const mushroom = NATIVE_HACS_CARDS.filter((t) => t.startsWith("custom:mushroom-"));
  const others = NATIVE_HACS_CARDS.filter((t) => !t.startsWith("custom:mushroom-"));
  const measurements = [
    ["Dashboard ready", timeText(facts.web.usableMs), timeText(facts.vitro.usableMs)],
    ["Live updates", timeText(facts.web.updatesMs), timeText(facts.vitro.updatesMs)],
    ["App restart", timeText(facts.web.restartMs), timeText(facts.vitro.restartMs)],
    ["Idle memory", `${facts.web.ramMb.toLocaleString("en-US")} MB`, `${facts.vitro.ramMb} MB`],
  ];

  return (
    <div className={s.page}>
      <JsonLd nodes={[breadcrumbLd([{ name: "Vitro", path: "/vitro" }])]} />
      <VitroStory facts={facts} />

      <div className={s.compat}>
        <VitroAudit featured />
        <details className={s.coverage}>
          <summary>Explore {NATIVE_CORE_CARDS.length} built-in cards and {NATIVE_HACS_CARDS.length} custom cards</summary>
          <div className={s.lists}>
            <div>
              <h3>Home Assistant</h3>
              <p>Vitro supports sections, masonry, panel and sidebar layouts. Webpage cards still open their pages in a web view.</p>
              <ul className={s.chips}>
                {NATIVE_CORE_CARDS.map((type) => <li key={type}>{type}</li>)}
              </ul>
            </div>
            <div>
              <h3>Community cards</h3>
              <p>Vitro draws {mushroom.length} Mushroom cards and {others.length} other HACS cards. Some features still need a web view.</p>
              <ul className={s.chips}>
                <li>
                  Mushroom <small>every card but update</small>
                </li>
                {others.map((t) => (
                  <li key={t}>
                    {t.replace(/^custom:/, "")}
                    {HACS_NOTES[t] && <small>{HACS_NOTES[t]}</small>}
                  </li>
                ))}
              </ul>
              <p><a href={repoFile(".agents/skills/vitro-native-dashboard/SKILL.md")}>Find native alternatives with the Vitro skill ↗</a></p>
            </div>
          </div>
        </details>
      </div>

      <section id="comparison" className={s.comparison} aria-labelledby="video-heading">
        <div className={s.intro}>
          <h2 id="video-heading">See the difference <br />in motion.</h2>
          <p>Watch the browser and Vitro scroll through 120 cards and four live cameras on the same {facts.frame}, in real time.</p>
        </div>
        <div className={s.experiment}>
          <ComparisonFilm />
          <div className={s.data}>
            <table>
              <caption>{facts.frame}</caption>
              <thead>
                <tr><th scope="col">Measurement</th><th scope="col">Browser</th><th scope="col">Vitro</th></tr>
              </thead>
              <tbody>
                {measurements.map(([metric, before, after]) => (
                  <tr key={metric}><th scope="row">{metric}</th><td>{before}</td><td>{after}</td></tr>
                ))}
              </tbody>
            </table>
            <p>The browser scrolls at about 23 fps but redraws the cards only {facts.web.scrollFps} times a second. Vitro redraws them at {facts.vitro.scrollFps} fps.</p>
            {post && <Link href={post.url}>How we built Vitro →</Link>}
          </div>
        </div>
      </section>

      <section className={s.blind} aria-labelledby="blind-heading">
        <div className={s.intro}>
          <h2 id="blind-heading">Can you spot Vitro?</h2>
          <p>We compare Vitro with Home Assistant across thousands of screenshots. Take the blind test and see which details give it away.</p>
        </div>
        <VitroBlindTest />
      </section>

      {engineRows.length > 0 && (
        <section className={s.grades} aria-labelledby="clarity-heading">
          <div>
            <h2 id="clarity-heading">How does your device compare?</h2>
            <p>
              {facts.web.grade && facts.vitro.grade && <>On the {facts.frame}, the {CLARITY} grade went from {facts.web.grade} to {facts.vitro.grade}. </>}
              Select a device to see the full results for taps, scrolling, cameras and memory.
            </p>
            <div className={s.links}>
              <Link href="/docs/clarity">How {CLARITY} grades work →</Link>
              <Link href="/frames">All devices →</Link>
            </div>
          </div>
          <ClarityChart rows={engineRows} letters={letters} />
        </section>
      )}

      <section id="try" className={s.try} aria-labelledby="try-heading">
        <div>
          <h2 id="try-heading">Try Vitro in Labs.</h2>
          <p>Vitro is experimental and off by default. Your dashboard stays in Home Assistant, so you can switch back to the browser at any time.</p>
          <div className={s.links}>
            {androidInstall && (
              <a href={androidInstall.href} className={s.install}><KilnGlyph /> Install on Android ↗</a>
            )}
            <Link href="/docs/vitro">Setup guide →</Link>
          </div>
        </div>
        <ol>
          <li><h3>Check your cards</h3><p>See which cards run natively in the <a href="#vitro-check">dashboard checker</a>.</p></li>
          <li><h3>Install or update Glassworks</h3><p>Get the <Link href="/frames/generic-android">Android app</Link> or use <a href={KILN}>Kiln</a> for wall panels.</p></li>
          <li><h3>Turn on Vitro renderer</h3><p>Open <b>Settings → Labs</b> on your device or its Manage page. Enable <b>Vitro renderer</b> and tap <b>Restart now</b>.</p></li>
        </ol>
      </section>

      <div className={s.more}>
        <span>Vitro is part of open-source Glassworks.</span>
        <a href={repoFile("engines/engine-vitro/README.md")}>Source code ↗</a>
        <Link href="/docs/engine-contract">Engine API →</Link>
        <a href={`${links.s1}/discussions`}>Share feedback ↗</a>
      </div>
    </div>
  );
}
