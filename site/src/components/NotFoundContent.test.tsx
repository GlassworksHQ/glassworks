// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import SiteNotFound from "../app/(site)/not-found";
import DocsNotFound from "../app/docs/not-found";
import ResearchNotFound from "../app/research/not-found";

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  vi.stubGlobal("IS_REACT_ACT_ENVIRONMENT", true);
  host = document.body.appendChild(document.createElement("div"));
  root = createRoot(host);
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
});

const render = (node: ReactNode) => act(() => root.render(node));

describe("nested 404 pages", () => {
  it.each([
    ["(site)", SiteNotFound],
    ["docs", DocsNotFound],
    ["research", ResearchNotFound],
  ])("%s not-found renders 404 copy without duplicate layout chrome", (_label, Component) => {
    render(<Component />);
    expect(host.querySelectorAll("main")).toHaveLength(0);
    expect(host.querySelectorAll("footer")).toHaveLength(0);
    expect(host.querySelectorAll("nav")).toHaveLength(0);
    expect(host.querySelector("h1")?.textContent).toBe("Page not found");
  });
});
