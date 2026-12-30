// The worker behind fillTemplate: loads MiniJinja from this site and fills in one dashboard.
import { Environment, initSync } from "minijinja-js/init";
import { TEMPLATE_LIMITS, renderTemplate } from "./vitroTemplate";
import { limitMemory, pagesOf } from "./wasmMemory";

const scope = self as unknown as { onmessage: ((e: MessageEvent<string>) => void) | null; postMessage: (data: unknown) => void };

async function load() {
  const file = await fetch(new URL("minijinja-js/minijinja_js_bg.wasm", import.meta.url));
  if (!file.ok) throw new Error(`HTTP ${file.status}`);
  initSync(limitMemory(new Uint8Array(await file.arrayBuffer()), pagesOf(TEMPLATE_LIMITS.memoryMb)));
}

load().then(
  () => {
    scope.onmessage = ({ data }) => { scope.postMessage(renderTemplate(data, new Environment())); };
    scope.postMessage("ready");
  },
  () => { scope.postMessage({ ok: false, reason: "unavailable" }); },
);
