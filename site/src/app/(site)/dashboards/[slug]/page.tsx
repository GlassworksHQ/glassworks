import Image from "next/image";
import Link from "next/link";
import { notFound } from "next/navigation";
import { Suspense } from "react";
import { ListCard, PageHead, Tile, Tiles, manage as m } from "@/components/Manage";
import { CopyPromptButton } from "@/components/Recipes";
import recipe from "@/components/Recipes.module.css";
import { CREDIT, dashboardPrompt, dashboards, skillUrl, themeRepo } from "@/lib/dashboards";
import { pageMetadata } from "@/lib/seo";
import s from "../gallery.module.css";

type Props = Pick<PageProps<"/dashboards/[slug]">, "params">;

export function generateStaticParams() {
  return dashboards.map(({ slug }) => ({ slug }));
}

async function dashboard({ params }: Props) {
  const { slug } = await params;
  return dashboards.find(d => d.slug === slug) ?? notFound();
}

export async function generateMetadata(props: Props) {
  const d = await dashboard(props);
  return pageMetadata({
    title: d.searchTitle,
    description: d.searchDescription,
    path: `/dashboards/${d.slug}`,
  });
}

function Previews({ rooms }: { rooms: boolean }) {
  const picture = (file: string, alt: string, width: number, height: number) => {
    const src = `/dashboards/examples/${rooms ? "rooms" : "lake-house"}/${file}.jpg`;
    return (
      <a href={src} aria-label={`Open full-size preview of ${alt}`}>
        <Image src={src} unoptimized alt={alt} width={width} height={height} />
      </a>
    );
  };
  return (
    <div className={`${m.cols2} ${s.previews}`}>
      {rooms ? ["light", "dark"].map(mode => (
        <figure key={mode}>
          <div className={s.rooms}>
            {picture(`phone-home-${mode}`, `Rooms on a phone in ${mode} mode`, 1080, 2340)}
            <div>
              {picture(`s1-home-${mode}`, `Rooms on a 2:1 panel in ${mode} mode`, 1440, 720)}
              {picture(`xl-home-${mode}`, `Rooms on a 16:10 panel in ${mode} mode`, 1280, 800)}
            </div>
          </div>
          <figcaption>{mode === "light" ? "Light" : "Dark"} · Phone, 2:1 and 16:10</figcaption>
        </figure>
      )) : (
        <>
          <figure>{picture("dusk", "Lake House with all five lights on", 1620, 1080)}<figcaption>Dusk · All lights on</figcaption></figure>
          <figure>{picture("sleep", "Lake House with only the bedroom lit", 1620, 1080)}<figcaption>Bedtime · Bedroom only</figcaption></figure>
        </>
      )}
    </div>
  );
}

// Resolve the slug inside Suspense so unknown URLs get the site's full 404, including its title.
export default function DashboardPage({ params }: Props) {
  return <Suspense fallback={null}><Dashboard params={params} /></Suspense>;
}

async function Dashboard(props: Props) {
  const d = await dashboard(props);
  const rooms = d.slug === "rooms";
  const source = `${themeRepo}/examples/${d.slug}`;
  const file = `/dashboards/examples/${d.slug}/dashboard.yaml`;
  const prompt = dashboardPrompt(d);
  return (
    <>
      <PageHead crumbs={<Link href="/dashboards">Dashboard gallery</Link>} title={d.title} lede={d.description}>
        <a className={m.btn} href="#use">Use this dashboard</a>
      </PageHead>
      <Previews rooms={rooms} />
      <p className={s.note}>
        Vitro on an Android emulator with sample data · {rooms ? "1080 × 2340, 1440 × 720 and 1280 × 800" : "1620 × 1080"}.
        {" "}Select a picture for the full size.
      </p>
      <Tiles cols={3} className={m.trio}>
        <Tile label="Screen" value={d.screen} sub={rooms ? "One, two or three columns, depending on available space." : "Fixed landscape layout. It won’t fit a phone."} />
        <Tile
          label="Home Assistant"
          value={d.cards}
          sub={rooms ? "Sections use view_columns to choose the layout. No HACS cards needed." : (
            <>
              Install <a href="https://github.com/custom-cards/button-card">button-card</a>,{" "}
              <a href="https://github.com/kalkih/mini-graph-card">mini-graph-card</a>,{" "}
              <a href="https://github.com/kalkih/mini-media-player">mini-media-player</a> and{" "}
              <a href="https://github.com/thomasloven/lovelace-layout-card">layout-card</a>.
              We don’t know the oldest Home Assistant version that supports Lake House.
            </>
          )}
        />
        <Tile label="Theme and helpers" value={rooms ? "Glassworks Uplight and Rooms canvas" : "Lake House and a mood dropdown"} sub={rooms ? "Lamp artwork, Time & Date and five template sensors." : "House artwork, Time & Date and two text template sensors."} />
      </Tiles>
      <ListCard id="use" className={s.setup} title="Adapt it with AI" aside={<CopyPromptButton prompt={prompt} />}>
        <div className={s.body}>
          <p>
            Paste the prompt into Claude, ChatGPT or another assistant you use. If it’s connected to Home Assistant,
            it can look up your devices. Otherwise, it’ll ask about your rooms and entities.
          </p>
          <p>
            An assistant that can run commands also gets our <a href={skillUrl}>dashboard skill</a>, with tools to
            read your entities and check the finished YAML{rooms && ", and a preview where taps don’t reach your home"}.
          </p>
          <p className={s.privacy}>This page only copies text. You choose what to share with your assistant.</p>
          <details>
            <summary>View prompt</summary>
            <pre className={recipe.pre}><code>{prompt}</code></pre>
          </details>
          <div className={s.files}>
            <a className={m.btn} href={file} download={`${d.slug}.yaml`}>Download YAML</a>
            <a href={source}>Source and files ↗</a>
          </div>
          <details>
            <summary>Do it by hand</summary>
            <ol className={s.body}>
              <li>
                {rooms && <>Install <a href={`${themeRepo}#install`}>Glassworks Uplight</a> and select it in your profile. </>}
                Copy the <a href={`${source}/www/${d.artwork}`}>artwork folder</a> to <code>www/{d.artwork}</code> beside <code>configuration.yaml</code>.
                Restart Home Assistant if you just created <code>www</code>.
              </li>
              <li>
                Put <a href={`${source.replace("/tree/", "/blob/")}/${d.theme}`}>{d.theme}</a> in your <code>themes</code> folder.
                If <code>configuration.yaml</code> doesn’t have <code>themes: !include_dir_merge_named themes</code> under <code>frontend:</code>,
                add it and restart Home Assistant once. Otherwise, run <strong>Reload themes</strong>.
                Enable <strong>Time</strong> in the Time &amp; Date integration.
              </li>
              <li>
                {rooms ? (
                  <>Add the <a href={`${source}#helpers`}>weather and brightness templates</a>. Replace <code>weather.home</code> and the four lights there too.
                    Use short light names for the room labels.</>
                ) : (
                  <>Create <code>sensor.date_line</code> and <code>sensor.house_line</code> for short messages.
                    Give <code>input_select.mood</code> the options Dusk, Dinner, Film and Sleep.
                    The buttons change only the dropdown. Add an automation if you want them to switch lights.</>
                )}
              </li>
              <li>
                Replace the example entity IDs throughout the downloaded YAML, including conditions and action targets.
                In <strong>Settings → Dashboards</strong>, add a new dashboard from scratch.
                Open it, choose <strong>Edit dashboard → ⋮ → Raw configuration editor</strong>, paste the YAML and save.
              </li>
            </ol>
            <p>
              {rooms
                ? "No speaker, thermostat, fan or blinds? Delete the corresponding tile in every layout where it appears. You can also drop the power tile in the two wider layouts."
                : "You can remove the date and house labels, or the conditional elements for smoke and the blind. Keep the window images and their tap targets paired."}
            </p>
          </details>
        </div>
      </ListCard>
      <ListCard id="checks" title="What’s been tested">
        <div className={s.body}>
          <p>
            The <Link prefetch={false} href="/vitro#vitro-check">Vitro checker</Link> expects {rooms ? "all five views" : "the scene and all four custom card types"} to
            render natively without a browser fallback. {rooms && "The creator also compared each view with Home Assistant in a browser. "}
            The pictures show Vitro on an Android emulator. Check your edited YAML before trying it on a panel.
          </p>
          <p><strong>Physical panels</strong> · No hardware results reported.</p>
          <p>To undo, remove only the new dashboard in Settings. Keep any themes, files or helpers used elsewhere.</p>
          <p>Dashboard and artwork by {CREDIT} · <a href="/dashboards/LICENSE.txt">MIT license</a>.</p>
        </div>
      </ListCard>
    </>
  );
}
