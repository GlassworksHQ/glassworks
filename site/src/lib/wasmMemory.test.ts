import { readFileSync } from "node:fs";
import { createRequire } from "node:module";
import { Environment, initSync } from "minijinja-js/init";
import { expect, it } from "vitest";
import { TEMPLATE_LIMITS, renderTemplate } from "./vitroTemplate";
import { limitMemory, pagesOf } from "./wasmMemory";

const wasm = new Uint8Array(readFileSync(createRequire(import.meta.url).resolve("minijinja-js/minijinja_js_bg.wasm")));

it("gives a module's memory a maximum that the engine holds it to", () => {
  const limited = limitMemory(wasm, 40);
  expect(WebAssembly.validate(limited)).toBe(true);
  // a small module of the same shape, whose memory can be looked at: one page, exported as "m"
  const small = Uint8Array.from([0, 97, 115, 109, 1, 0, 0, 0, 5, 3, 1, 0, 1, 7, 5, 1, 1, 109, 2, 0]);
  const memory = (bytes: Uint8Array<ArrayBuffer>) => new WebAssembly.Instance(new WebAssembly.Module(bytes)).exports.m as WebAssembly.Memory;
  expect(memory(small).grow(3)).toBe(1);
  expect(() => memory(limitMemory(small, 3)).grow(3)).toThrow(RangeError);
  expect(memory(limitMemory(small, 300)).grow(3)).toBe(1);
  // a maximum of its own stays when it's lower
  expect(() => memory(limitMemory(limitMemory(small, 3), 300)).grow(3)).toThrow(RangeError);
  expect(() => memory(limitMemory(limitMemory(small, 300), 3)).grow(3)).toThrow(RangeError);
  expect(() => limitMemory(small.slice(0, 8), 3)).toThrow("no memory");
});

it("stops a text that keeps doubling, and still fills in a big dashboard", () => {
  // 4 MB here, and the text would only get to 8: the test can't fill a computer, even without the limit
  initSync(limitMemory(wasm, pagesOf(4)));
  const cards = "{% macro tile(e) %}- {type: tile, entity: {{ e }}}\n{% endmacro %}{% for i in range(3000) %}{{ tile('light.cabin_' ~ i) }}{% endfor %}";
  expect(renderTemplate(cards, new Environment())).toMatchObject({ ok: true });
  const doubling = "{% set ns = namespace(s='xxxxxxxx') %}{% for i in range(20) %}{% set ns.s = ns.s ~ ns.s %}{% endfor %}{{ ns.s | length }}";
  expect(renderTemplate(doubling, new Environment())).toEqual({ ok: false, reason: "slow" });
  expect(TEMPLATE_LIMITS.memoryMb).toBeLessThanOrEqual(64);
});
