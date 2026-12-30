import { existsSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";
import { agentGuide, agentGuides, TOOLS, VITRO_RULES } from "./agentGuides";
import { GET } from "../app/agents/[guide]/route";
import { SOURCES } from "./docs/sources";

const repo = join(__dirname, "../../..");
const RAW = "https://raw.githubusercontent.com/GlassworksHQ/glassworks/main/";

describe("the guides for AI agents", () => {
  it.each(agentGuides)("$name.md works for someone who has only its address", ({ name, url }) => {
    const text = agentGuide(name);
    expect(url).toBe(`/agents/${name}.md`);
    expect(text).toMatch(/^# /);
    expect(text).not.toContain("skills add");
    expect(text).not.toMatch(/(^|[\s`])(\.\/|\.\.\/)?\.agents\/skills\/\S+ (enroll|info|audit)/m);
    // the site's own pages and the files on GitHub it sends them to are there
    const pages = new Set([...SOURCES.map((s) => s.url), ...agentGuides.map((g) => g.url)]);
    for (const [, page] of text.matchAll(/https:\/\/www\.glassworks\.dev(\/(?:docs|agents)\/[\w./-]*[\w])/g)) expect(pages.has(page), page).toBe(true);
    for (const [, file] of text.matchAll(/https:\/\/raw\.githubusercontent\.com\/GlassworksHQ\/glassworks\/main\/([\w./-]*\w)/g)) expect(existsSync(join(repo, file)), file).toBe(true);
  });

  it("answers as Markdown, and with 404 for another name", async () => {
    const get = (guide: string) => GET(new Request("https://www.glassworks.dev/"), { params: Promise.resolve({ guide }) });
    const panel = await get("panel.md");
    expect(panel.headers.get("content-type")).toBe("text/markdown; charset=utf-8");
    expect(await panel.text()).toBe(agentGuide("panel"));
    expect((await get("panel")).status).toBe(404);
  });

  it("vitro.md says where the dashboard goes before the command that sends it", () => {
    const text = agentGuide("vitro");
    const said = text.indexOf("This sends the dashboard to Glassworks' server");
    expect(said).toBeGreaterThan(0);
    expect(said).toBeLessThan(text.indexOf("https://www.glassworks.dev/api/vitro/check"));
  });

  it("vitro.md downloads every script it runs, and the rules they read", () => {
    const text = agentGuide("vitro");
    expect(text).toContain(`do curl -fsSO "${RAW}$f"`);
    const list = text.match(/for f in \\\n([\s\S]+?)\ndo curl/)![1].split(/[\s\\]+/).filter(Boolean);
    for (const file of list) expect(existsSync(join(repo, file)), file).toBe(true);
    const names = list.map((f) => f.split("/").pop());
    const run = [...text.matchAll(new RegExp(`${TOOLS}/(\\w+\\.py)`, "g"))].map((m) => m[1]);
    expect(new Set(run)).toEqual(new Set(["audit_vitro_dashboard.py", "ha_snapshot.py", "panel_manage.py", "vitro_sim.py"]));
    for (const script of run) expect(names).toContain(script);
    expect(names).toContain("private_file.py"); // the others import it
    // the rules files panel_manage.py takes from the panel's own version are the ones to download
    const python = readFileSync(join(repo, ".agents/skills/vitro-native-dashboard/scripts/panel_manage.py"), "utf8");
    for (const file of VITRO_RULES) expect(python).toContain(`"${file}"`);
  });
});
