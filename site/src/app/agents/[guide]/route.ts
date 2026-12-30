import { agentGuide, agentGuides } from "@/lib/agentGuides";

export const generateStaticParams = () => agentGuides.map((g) => ({ guide: `${g.name}.md` }));

/** /agents/panel.md and the others, all made by the build. */
export async function GET(_: Request, { params }: { params: Promise<{ guide: string }> }) {
  const { guide } = await params;
  const known = agentGuides.find((g) => `${g.name}.md` === guide);
  if (!known) return new Response("Not found\n", { status: 404 });
  return new Response(agentGuide(known.name), { headers: { "content-type": "text/markdown; charset=utf-8" } });
}
