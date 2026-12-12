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
  expect(support(shelly, "relay").support).toBe("beta");
  expect(support(shelly, "radio").support).toBe("no");
  expect(support(frameById("aqara-s1-plus")!, "radio").support).toBe("stable");
  expect(support(frameById("google-pixel-tablet")!, "radio").support).toBe("no");
});
