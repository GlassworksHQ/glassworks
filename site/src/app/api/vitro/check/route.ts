import { SITE } from "@/lib/links";
import { CHECK_LIMITS, problem } from "@/lib/vitroCheck";
import { runCheck } from "@/lib/vitroCheckRun";

/*
 * The Vitro check for people and agents without a browser page or a panel (#5460). The dashboard is read, checked and
 * forgotten: nothing here stores it, logs it or puts it in an error. The checker on /vitro never calls this. Its text
 * stays in the browser, as the page says (vitroCheck.test.ts holds it to that).
 */

export const maxDuration = 15;

const GUIDE = `${SITE}/agents/vitro.md`;

const USAGE = `Glassworks: check a Home Assistant dashboard for Vitro

This sends your dashboard to our server. We check it and forget it: it isn't stored or logged. Take out passwords,
tokens and private addresses first. To check it without sending it, use ${SITE}/vitro#vitro-check, which
runs in your browser, or the script in ${GUIDE}

  curl -sS --data-binary @dashboard.yaml ${SITE}/api/vitro/check

Send YAML or JSON, up to ${CHECK_LIMITS.bytes / 1_000_000} MB. The answer is JSON:

  verdict    native, not_native, check_on_panel (Home Assistant makes the cards as it runs)
             or incomplete (parts are in other files, listed in "unchecked")
  cards      how many cards Vitro draws (built_in, hacs), and what it can't (not_native)
  views      each view's mode: native, mixed (some cards need a browser view), frontend (Home Assistant's
             own page draws all of it) or unknown. "islands" lists the cards that need a browser view, and why
             "mode_by_limit" is the mode on your panel: it opens at most 12 browser views in one view,
             6 with 2 GB of memory, 4 below about 1.5 GB. A view that needs more of them ("island_count")
             opens in Home Assistant's own page, though "mode" says mixed
  warnings   small differences to look at on the panel
  vitro      the Glassworks commit these rules are from

A dashboard with lovelace_gen templates has to be exported first: the answer says how.
The rules are the newest ones. If you have a panel, its own API gives the better answer: ${SITE}/agents/panel.md
`;

const headers = { "cache-control": "no-store", "x-content-type-options": "nosniff", "x-robots-tag": "noindex" };

export function GET() {
  return new Response(USAGE, { headers: { "content-type": "text/plain; charset=utf-8", "x-robots-tag": "noindex" } });
}

/** The body as text, or null when it's longer than allowed: counted as it comes in, whatever its headers say. */
async function read(req: Request): Promise<string | null> {
  const parts: Uint8Array[] = [];
  let size = 0;
  if (!req.body) return "";
  const reader = req.body.getReader();
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    size += value.byteLength;
    if (size > CHECK_LIMITS.bytes) {
      await reader.cancel();
      return null;
    }
    parts.push(value);
  }
  return new TextDecoder().decode(Buffer.concat(parts));
}

const VITRO = {
  commit: process.env.SITE_COMMIT || null,
  rules: `${SITE}/vitro-compat.json`,
  note: `These are Vitro's newest rules. A panel's own report is for the version it runs: ${SITE}/agents/panel.md`,
};

export async function POST(req: Request) {
  let answer: { status: number; body: string };
  try {
    const text = await read(req);
    if (text === null) {
      const { status, body } = problem(413, "too_large", `Send at most ${CHECK_LIMITS.bytes / 1_000_000} MB.`);
      answer = { status, body: JSON.stringify(body) };
    } else answer = await runCheck(text);
  } catch {
    const { status, body } = problem(400, "unreadable", "The request's body couldn't be read.");
    answer = { status, body: JSON.stringify(body) };
  }
  const body = answer.status === 200 ? { ...(JSON.parse(answer.body) as object), vitro: VITRO } : (JSON.parse(answer.body) as object);
  return Response.json(body, { status: answer.status, headers: { ...headers, ...(answer.status === 503 ? { "retry-after": "3" } : {}) } });
}
