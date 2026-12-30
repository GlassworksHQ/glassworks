import fs from "node:fs";
import path from "node:path";
import { links } from "./links";
import { REPO } from "./docs/sources";

/*
 * Guides for AI agents, as plain Markdown at a fixed address (#5456). An agent has only that address, not this
 * repo, so each guide has to work by itself. The repo's skill files are the source: their front matter goes, and
 * paths into the repo become addresses. The build fails when one is left over.
 *
 * Panels link to /agents/panel.md in their own answers, so these addresses can't change.
 */
const RAW = `https://raw.githubusercontent.com/${new URL(links.s1).pathname.slice(1)}/main`;

const VITRO = ".agents/skills/vitro-native-dashboard";
const COMPAT = "engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat";
/** Where the Vitro guide keeps its scripts, and the rules files the auditor reads from beside itself. */
export const TOOLS = "/tmp/glassworks-vitro";
export const VITRO_RULES = [`${COMPAT}/native-options.json`, `${COMPAT}/ha-reads.json`, "site/public/vitro-compat.json"];

const read = (file: string) => fs.readFileSync(path.join(/* turbopackIgnore: true */ REPO, file), "utf8").replace(/\r\n/g, "\n");

function replace(text: string, from: string | RegExp, to: string): string {
  const out = text.replaceAll(typeof from === "string" ? from : new RegExp(from, "g"), () => to);
  if (out === text) throw new Error(`src/lib/agentGuides.ts: the guide no longer has ${from}`);
  return out;
}

function vitro(text: string): string {
  const scripts = fs.readdirSync(path.join(/* turbopackIgnore: true */ REPO, VITRO, "scripts")).filter((f) => f.endsWith(".py")).sort();
  const files = [...scripts.map((f) => `${VITRO}/scripts/${f}`), ...VITRO_RULES];
  const tools = `## Get the tools

The steps below use a few Python scripts. Download them into a temporary folder. You can [read them first](${links.s1}/tree/main/${VITRO}/scripts). They need Python 3.10 or newer, and PyYAML for a dashboard in YAML (\`python3 -m pip install pyyaml\`).

\`\`\`sh
(mkdir -m 700 ${TOOLS} && cd ${TOOLS} && for f in \\
${files.map((f) => `  ${f}`).join(" \\\n")}
do curl -fsSO "${RAW}/$f" || echo "Couldn't get $f"; done)
\`\`\`

If the folder is already there from an earlier time, delete it first to get the newest version. The \`.json\` files are Vitro's rules, which the auditor reads. None of the scripts needs \`adb\`, the Android SDK or an emulator:

`;
  let out = replace(text, /## Bundled Zero-ADB Tools \(`scripts\/`\)\n\n.+\n\n/, tools);
  out = replace(out, "- `scripts/", "- `");
  out = replace(out, `python3 ${VITRO}/scripts/`, `python3 ${TOOLS}/`);
  return replace(out, "](./references/", `](${RAW}/${VITRO}/references/`).replaceAll("](references/", `](${RAW}/${VITRO}/references/`);
}

const GUIDES = [
  {
    name: "panel",
    file: ".agents/skills/glassworks-panel/SKILL.md",
    title: "Look after a panel",
    about: "Start here if you have a panel's address. Ask its owner for access, then read health and logs, change settings, install updates, restart and take a screenshot, all with curl.",
  },
  {
    name: "vitro",
    file: `${VITRO}/SKILL.md`,
    title: "Check or rewrite a dashboard for Vitro",
    about: "Find the cards Vitro, the native renderer, can't draw, and rebuild the dashboard so it can.",
    edit: vitro,
  },
  {
    name: "shard",
    file: "skills/glassworks-shard/SKILL.md",
    title: "Build a shard",
    about: "Create, preview, test and publish an add-on for the panel.",
    edit: (text: string) => replace(text, "](references/sdk.md)", "](https://www.glassworks.dev/docs/shards/sdk)"),
  },
] as { name: string; file: string; title: string; about: string; edit?: (text: string) => string }[];

export const agentGuides = GUIDES.map(({ name, title, about }) => ({ name, title, about, url: `/agents/${name}.md` }));

/** The guide's Markdown, as served. */
export function agentGuide(name: string): string {
  const guide = GUIDES.find((g) => g.name === name);
  if (!guide) throw new Error(`no agent guide called ${name}`);
  const body = read(guide.file).replace(/^---\n[\s\S]*?\n---\n+/, "");
  const text = guide.edit ? guide.edit(body) : body;
  const left = text.match(/\]\((?!https:\/\/|#)[^)]*\)|(?:python3|cd) \.?agents\/\S*|`scripts\/|this skill/);
  if (left) throw new Error(`${guide.file}: "${left[0]}" means nothing to someone who has only ${name}.md`);
  return text;
}
