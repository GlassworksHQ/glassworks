import { expect, it } from "vitest";
import { NATIVE_CORE_CARDS, NATIVE_HACS_CARDS, storyFacts, timesText } from "./vitroPage";

it("counts the built-in cards Vitro draws itself, leaving out iframe's island", () => {
  expect(NATIVE_CORE_CARDS).not.toContain("iframe");
  expect(NATIVE_CORE_CARDS).toContain("tile");
  expect(NATIVE_HACS_CARDS).toContain("custom:mushroom-entity-card");
  expect(NATIVE_HACS_CARDS).not.toContain("custom:mushroom-update-card");
});

it("reads the story frame's two engines from its committed Clarity summaries", () => {
  const f = storyFacts();
  // Vitro beats the web engine on every number the story tells, or the story is wrong
  expect(f.vitro.ramMb).toBeLessThan(f.web.ramMb);
  expect(f.vitro.usableMs).toBeLessThan(f.web.usableMs);
  expect(f.vitro.restartMs).toBeLessThan(f.web.restartMs);
  expect(f.vitro.updatesMs).toBeLessThan(f.web.updatesMs);
  expect(f.vitro.scrollFps).toBeGreaterThan(f.web.scrollFps);
  expect(f.web.grade).toMatch(/^[A-E]\+?$/);
  expect(f.vitro.grade).toMatch(/^[A-E]\+?$/);
});

it("words a factor the way the blog does", () => {
  expect(timesText(41876, 2400)).toBe("17×");
  expect(timesText(15519, 2769)).toBe("5.6×");
});
