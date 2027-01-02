import { describe, expect, it, vi } from "vitest";
import { docsTracks } from "./nav";

vi.mock("./index", () => ({
  getDocs: async () => [
    { section: "user", url: "/docs/getting-started", title: "Getting started" },
    { section: "user", url: "/docs/frames/fixture-frame", frame: "fixture-frame", title: "Frame overview" },
    { section: "user", url: "/docs/frames/fixture-frame/setup", frame: "fixture-frame", title: "Install the frame", label: "Setup" },
    { section: "notes", url: "/docs/notes", title: "How we got here" },
    { section: "notes", url: "/docs/frames/fixture-frame/notes/display", frame: "fixture-frame", title: "Display notes" },
    { section: "notes", url: "/docs/frames/tested-tablet/notes/bench", frame: "tested-tablet", title: "Bench notes" },
    { section: "developers", url: "/docs/principles", title: "Principles" },
    { section: "developers", url: "/docs/shards", title: "Writing a shard", label: "Writing a shard" },
    { section: "developers", url: "/docs/shards/sdk", title: "Shard SDK reference", label: "Shard SDK reference" },
    { section: "developers", url: "/docs/shards/guestwifi", title: "Guest Wi-Fi" },
    { section: "developers", url: "/docs/libraries/site-ref", title: "Site reference", file: "site-ref" },
    { section: "developers", url: "/docs/libraries/external-ref", title: "External reference", file: "external-ref" },
    { section: "developers", url: "/docs/libraries/pending", title: "Pending library", file: "pending" },
  ],
}));

vi.mock("../frames", () => {
  const frames = [
    { id: "fixture-frame", name: "Fixture Frame", kind: "full", status: "beta" },
    { id: "other-frame", name: "Other Frame", kind: "device", status: "planned" },
    { id: "tested-tablet", name: "Tested Tablet", kind: "tested", status: "stable" },
  ];
  return { frames, listedFrames: frames.filter((f) => f.kind !== "tested") };
});

vi.mock("../apiDocs", () => ({
  apiReferenceOf: (file: string) => ({
    reference: file === "site-ref"
      ? { kind: "site", href: "/docs/api/site-ref", version: "1.2.3", coordinate: "dev.glassworks:site-ref:1.2.3" }
      : file === "external-ref"
        ? { kind: "elsewhere", host: "javadoc.io", href: "https://javadoc.io/doc/example/external-ref" }
        : { kind: "unreleased" },
  }),
}));

describe("documentation tracks", () => {
  it("keeps setup in the User Guide and counts only devices with notes in Research", async () => {
    const tracks = await docsTracks();
    expect(tracks.map(({ id }) => id)).toEqual(["user", "developers", "notes"]);
    const userItems = tracks[0].groups.flatMap(({ items }) => items);
    expect(userItems.find(({ href }) => href === "/docs/frames/fixture-frame")).toEqual({
      label: "Fixture Frame",
      href: "/docs/frames/fixture-frame",
      aside: undefined,
      children: [{ label: "Setup", href: "/docs/frames/fixture-frame/setup" }],
    });
    expect(userItems.find(({ href }) => href === "/docs/frames/other-frame")).toMatchObject({ aside: "Planned" });
    expect(userItems.find(({ href }) => href === "/docs/frames/tested-tablet")).toBeUndefined();
    expect(userItems.filter(({ href }) => href === "/docs/getting-started")).toHaveLength(1);
    const research = tracks[2].groups;
    expect(research.find(({ label }) => label === "By device")?.items).toEqual([
      { label: "Fixture Frame", href: "/docs/frames/fixture-frame/research", also: "/docs/frames/fixture-frame/notes/", aside: "1" },
      { label: "Tested Tablet", href: "/docs/frames/tested-tablet/research", also: "/docs/frames/tested-tablet/notes/", aside: "1" },
    ]);
    expect(research.flatMap(({ items }) => items).find(({ href }) => href === "/research")?.aside).toBe("2");
  });

  it("lists the API links after their library and omits an unreleased API", async () => {
    const developers = (await docsTracks()).find(({ id }) => id === "developers")!;
    const libraries = developers.groups.flatMap(({ items }) => items).find(({ href }) => href === "/docs/libraries");
    expect(libraries?.aside).toBe("3");
    expect(libraries?.children).toEqual([
      { label: "Site reference", href: "/docs/libraries/site-ref" },
      { label: "API", href: "/docs/api/site-ref", aside: "1.2.3", deep: true, plain: true },
      { label: "External reference", href: "/docs/libraries/external-ref" },
      { label: "API", href: "https://javadoc.io/doc/example/external-ref", aside: "javadoc.io", deep: true, plain: true },
      { label: "Pending library", href: "/docs/libraries/pending" },
    ]);
    const shardSdk = developers.groups.find(({ label }) => label === "Shard SDK");
    expect(shardSdk?.items).toEqual([
      { label: "Writing a shard", href: "/docs/shards" },
      { label: "Shard SDK reference", href: "/docs/shards/sdk" },
      { label: "Guest Wi-Fi", href: "/docs/shards/guestwifi", aside: "Example" },
    ]);
  });
});
