// Fills in a dashboard written for lovelace_gen (https://github.com/thomasloven/hass-lovelace_gen), as Home Assistant
// does before it reads the YAML: plain Jinja with its default whitespace, plus the filter `fromjson`. MiniJinja does the
// work (WebAssembly, no eval), in a worker that is stopped when it takes too long: people paste other people's files.
import type { Environment } from "minijinja-js";

export const TEMPLATE_LIMITS = {
  /** time to fill it in, once the worker is ready */
  ms: 5000,
  /** time to load the worker and the WebAssembly file */
  loadMs: 30_000,
  /** MiniJinja's own measure of work: 3,000 cards from a macro take less than a tenth of it */
  fuel: 5_000_000,
  /** the worker's WebAssembly memory: 20,000 cards fit in 4 MB. The fuel doesn't limit it, 40 steps can double a text 40 times */
  memoryMb: 64,
  /** of the filled-in text, looked at before it's read as YAML */
  chars: 2_000_000,
};

export type Filled =
  | { ok: true; text: string; /** names and files the text doesn't have */ missing: string[] }
  | { ok: false; reason: "error"; line?: number; detail: string; missing: string[] }
  | { ok: false; reason: "slow" | "unavailable" };

/** Names Jinja has by itself: MiniJinja lists them among those a template doesn't set. */
const BUILT_IN = new Set(["range", "dict", "namespace", "cycler", "joiner", "lipsum", "loop", "caller", "varargs", "kwargs", "self", "true", "false", "none", "True", "False", "None"]);

export function renderTemplate(source: string, env: Environment): Filled {
  const text = source.replace(/^\uFEFF/, "").replace(/\r\n?/g, "\n");
  const missing = new Set<string>();
  const done = () => [...missing].sort();
  env.pycompat = true;
  env.fuel = TEMPLATE_LIMITS.fuel;
  env.addFilter("fromjson", (value: string) => {
    if (value.length > TEMPLATE_LIMITS.chars) throw new Error("too long");
    return JSON.parse(value);
  });
  // a file it includes or imports isn't in the pasted text: empty, and named
  env.setLoader((name) => {
    missing.add(name);
    return "";
  });
  try {
    for (const name of env.undeclaredVariablesInStr(text, true)) {
      const root = name.split(".")[0];
      // `_global` comes from configuration.yaml: which of its values the dashboard needs is worth saying
      if (!BUILT_IN.has(root)) missing.add(root === "_global" ? name.split(".").slice(0, 2).join(".") : root);
    }
    const filled = env.renderNamedStr("dashboard", text, { _global: {} });
    return filled.length > TEMPLATE_LIMITS.chars ? { ok: false, reason: "slow" } : { ok: true, text: filled, missing: done() };
  } catch (e) {
    const { name, kind, detail, line } = e as { name?: string; kind?: string; detail?: string; line?: number };
    // anything else is the engine itself giving up, such as on memory
    if (name !== "TemplateError" || kind === "OutOfFuel") return { ok: false, reason: "slow" };
    return { ok: false, reason: "error", line, detail: detail ?? (kind ?? "").replace(/(?<=[a-z])(?=[A-Z])/g, " ").toLowerCase(), missing: done() };
  }
}
