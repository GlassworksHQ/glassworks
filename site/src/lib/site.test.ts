import { expect, it } from "vitest";
import { frameById } from "./frames";
import { support } from "./paneSupport";
import { panesForDevice } from "./site";

it("adds dedicated panes only for their own device", () => {
  const ids = (device?: string) => panesForDevice(device).map(p => p.id);
  expect(ids()).toContain("assist");
  expect(panesForDevice().every(p => !p.frame)).toBe(true);
  expect(ids("aqara-s1-plus")).toEqual(expect.arrayContaining([...ids(), "wall-base", "time-zone"]));
  expect(ids("aqara-s1-plus")).not.toContain("relay");
  expect(ids("shelly-wall-display-xl")).toContain("relay");
  expect(ids("shelly-wall-display-xl")).not.toContain("wall-base");
  expect(ids("google-pixel-tablet")).toEqual(ids());
});

it("keeps Shelly relay support and respects the Android app’s radio limitation", () => {
  const shelly = frameById("shelly-wall-display-xl")!;
  expect(support(shelly, "relay").support).toBe("stable");
  expect(support(shelly, "radio").support).toBe("no");
  expect(support(frameById("aqara-s1-plus")!, "radio").support).toBe("stable");
  expect(support(frameById("google-pixel-tablet")!, "radio").support).toBe("no");
});

it("compares the dedicated panes of either device without including unrelated hardware", () => {
  const aqara = "aqara-s1-plus";
  const shelly = "shelly-wall-display-xl";
  const pixel = "google-pixel-tablet";
  const ids = (a: string, b: string) => panesForDevice(a, b).map(p => p.id);
  expect(ids(aqara, shelly)).toEqual(expect.arrayContaining(["wall-base", "time-zone", "relay", "assist"]));
  expect(ids(shelly, aqara)).toEqual(ids(aqara, shelly));
  expect(ids(pixel, shelly)).not.toContain("wall-base");
  expect(ids(aqara, pixel)).not.toContain("relay");
});
