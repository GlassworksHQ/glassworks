import { describe, expect, it } from "vitest";
import { textFor } from "@/i18n/text";
import { frames } from "./frames";
import {
  BOXES,
  GUIDE_DEVICES,
  NEUTRALS,
  PLACES,
  REGIONS,
  REQUEST_DEVICE_ISSUE_URL,
  deviceModelKey,
  evaluateAll,
  evaluateDevice,
  getJobOptions,
  hasShownPrice,
  marketInfo,
  neutralHintKind,
  nextStep,
  packCircles,
  parseGuideHash,
  resolveDone,
  serializeGuideHash,
  usesUsVariant,
  type BoxId,
  type GuideAnswers,
  type GuideDeviceId,
  type NeutralId,
  type PlaceId,
  type RegionId,
} from "./buyingGuide";

const t = textFor("en");

const SUPPORTED_IDS = new Set<GuideDeviceId>([
  "sonoff-gen2",
  "shelly-x1i",
  "sonoff-120",
  "aqara-s1-wall",
  "shelly-x2i",
  "dahua-vth",
  "shelly-xl",
  "any-android-tablet",
  "pixel-tablet",
  "apolosign-15",
  "apolosign-large",
  "lululemon-mirror",
]);

/** Banned copy and jargon across all finder steps, cards, details, and catalog text. */
const BANNED_VISIBLE: [RegExp, string][] = [
  [/—/, "em dash"],
  [/\bbubbles?\b/i, "bubble/bubbles"],
  [/\bfloating\b/i, "floating"],
  [/\btap\b/i, "tap"],
  [/\bdimmed\b/i, "dimmed"],
  [/\bdropped out\b/i, "dropped out"],
  [/\barrow keys\b/i, "arrow keys"],
  [/\bshortlist\b/i, "shortlist"],
  [/\bchecked\b/i, "checked"],
  [/\bverified\b/i, "verified"],
  [/\bconfirmed\b/i, "confirmed"],
  [/\bunconfirmed\b/i, "unconfirmed"],
  [/\bdocumented\b/i, "documented"],
  [/\btested\b/i, "tested"],
  [/\bmaker store\b/i, "maker store"],
  [/\bdrawing shows\b/i, "drawing shows"],
  [/\bin our data\b/i, "in our data"],
  [/\bleads\b/i, "leads"],
  [/\boptions to verify\b/i, "options to verify"],
  [/\bsurface-mount option\b/i, "surface-mount option"],
  [/\brecessed\b/i, "recessed"],
  [/\bzero wall work\b/i, "zero wall work"],
  [/\binstalls cleanly\b/i, "installs cleanly"],
  [/\blegacy\b/i, "legacy"],
  [/\broot\b/i, "root"],
  [/\bGeneric Android\b/i, "Generic Android in body text"],
  [/\bEU DoC\b/i, "EU DoC"],
  [/\bFCC claim\b/i, "FCC claim"],
  [/\bSKU\b/, "SKU"],
  [/\bKB gives\b/i, "KB gives"],
  [/\bSamsung\b/i, "Samsung brand"],
  [/\bGalaxy\b/i, "Galaxy brand"],
  [/\bLenovo\b/i, "Lenovo brand"],
  [/\bXiaomi\b/i, "Xiaomi brand"],
  [/\bApple\b/i, "Apple brand"],
  [/\bKindle\b/i, "Kindle brand"],
  [/\bFire HD\b/i, "Fire HD brand"],
];

/** Hardware not supported by Glassworks: allowed only in the bottom "What about..." fold-out. */
const UNSUPPORTED_IN_FINDER: [RegExp, string][] = [
  [/\biPad\b/i, "iPad in finder/cards"],
  [/\bMeta Portal\b/i, "Meta Portal in finder/cards"],
  [/\bEcho Show\b/i, "Echo Show in finder/cards"],
  [/\bNest Hub\b/i, "Nest Hub in finder/cards"],
];

/** Terms allowed in Details only, never on cards or steps. */
const DETAILS_ONLY: [RegExp, string][] = [
  [/\bARM\b/i, "ARM outside Details"],
  [/\bx86\b/i, "x86 outside Details"],
  [/\b64-bit\b/i, "64-bit outside Details"],
  [/\b32-bit\b/i, "32-bit outside Details"],
  [/\bMP-K03D\b/, "model code MP-K03D on card"],
  [/\bSAWD-/, "model code SAWD- on card"],
  [/\bNSPanel86/, "model code NSPanel86 on card"],
  [/\bNSPanel120/, "model code NSPanel120 on card"],
  [/\bDHI-VTH/, "model code DHI-VTH on card"],
  [/\bFA1569T\b/, "model code FA1569T on card"],
  [/\bFA2169T\b/, "model code FA2169T on card"],
];

function assertCleanCopy(text: string, label: string, { allowDetails = false, allowOtherDevices = false } = {}) {
  for (const [rx, desc] of BANNED_VISIBLE) {
    expect(text, `${label}: banned text (${desc})`).not.toMatch(rx);
  }
  if (!allowOtherDevices) {
    for (const [rx, desc] of UNSUPPORTED_IN_FINDER) {
      expect(text, `${label}: unsupported hardware (${desc})`).not.toMatch(rx);
    }
  }
  if (!allowDetails) {
    for (const [rx, desc] of DETAILS_ONLY) {
      expect(text, `${label}: details-only text (${desc})`).not.toMatch(rx);
    }
  }
}

function visibleCardText(ans: GuideAnswers): string {
  const done = resolveDone(ans);
  const parts: string[] = [t(`guide.done.${done.headingKey}.title`), t(`guide.done.${done.headingKey}.intro`)];
  for (const { dev, ev } of done.cards) {
    parts.push(t(`guide.device.${dev.id}.name`));
    parts.push(t(`guide.device.${dev.id}.size`));
    parts.push(t(`guide.verdict.${ev.labelKey}`));
    parts.push(t(`guide.device.${dev.id}.${ev.cardTextKey}`));
    if (ev.extraTextKey) parts.push(t(`guide.device.${dev.id}.${ev.extraTextKey}`));
    const m = marketInfo(dev, ans.region);
    parts.push(t(`guide.price.${m.priceKey}`));
    if (m.noteKey) parts.push(t(`guide.stock.${m.noteKey}`));
    if (
      ans.place === "inwall" &&
      !done.isInwallFallback &&
      dev.hasDepthLine &&
      !(dev.id === "shelly-xl" && (ans.region === "us" || ans.region === "ca"))
    ) {
      parts.push(t(`guide.device.${dev.id}.depthLine`));
    }
  }
  return parts.join("\n");
}

describe("buying guide catalog integrity", () => {
  it("lists 12 supported screens, each backed by a real frame in frames/", () => {
    const frameIds = new Set(frames.map((f) => f.id));
    expect(GUIDE_DEVICES).toHaveLength(12);
    expect(t("guide.count.start")).toBe("Twelve screens. Let's find yours.");
    for (const dev of GUIDE_DEVICES) {
      expect(SUPPORTED_IDS.has(dev.id), dev.id).toBe(true);
      expect(frameIds.has(dev.frameId), `${dev.id} -> ${dev.frameId}`).toBe(true);
    }
  });

  it("keeps all copy free of banned words and unsupported recommendations", () => {
    // Steps and shared UI
    assertCleanCopy(t("guide.seo.title"), "seo title");
    assertCleanCopy(t("guide.seo.description"), "seo description");
    assertCleanCopy(t("guide.count.start"), "count start");
    for (const r of REGIONS) {
      assertCleanCopy(`${t(`guide.region.${r.id}.label`)} ${t(`guide.region.${r.id}.sub`)}`, `region ${r.id}`);
    }
    for (const p of PLACES) {
      assertCleanCopy(`${t(`guide.place.${p.id}.label`)} ${t(`guide.place.${p.id}.sub`)}`, `place ${p.id}`);
    }
    for (const b of BOXES) {
      assertCleanCopy(`${t(`guide.box.${b.id}.label`)} ${t(`guide.box.${b.id}.sub`)}`, `box ${b.id}`);
    }
    for (const n of NEUTRALS) {
      assertCleanCopy(t(`guide.neutral.${n.id}.label`), `neutral ${n.id}`);
    }
    for (const hint of ["white", "blue", "plain"] as const) {
      assertCleanCopy(t(`guide.neutral.hint.${hint}`), `neutral hint ${hint}`);
    }
    for (const dev of GUIDE_DEVICES) {
      const detailsText = [
        t(`guide.device.${dev.id}.name`),
        t(`guide.device.${dev.id}.models`),
        t(`guide.device.${dev.id}.box`),
        t(`guide.device.${dev.id}.depth`),
        t(`guide.device.${dev.id}.power`),
        t(`guide.device.${dev.id}.relays`),
        t(`guide.device.${dev.id}.note`),
      ].join("\n");
      assertCleanCopy(detailsText, `details ${dev.id}`, { allowDetails: true });
    }

    // Bottom "What about..." fold-out mentions unsupported devices accurately and links to #2305
    const otherText = [
      t("guide.other.summary"),
      t("guide.other.portal.name"),
      t("guide.other.portal.body"),
      t("guide.other.echo.name"),
      t("guide.other.echo.body"),
      t("guide.other.nest.name"),
      t("guide.other.nest.body"),
      t("guide.other.ipad.name"),
      t("guide.other.ipad.body"),
      t("guide.other.ask"),
      t("guide.other.tellUs"),
    ].join("\n");
    assertCleanCopy(otherText, "other devices fold-out", { allowOtherDevices: true });
    expect(otherText).toContain("Meta Portal");
    expect(otherText).toContain("Echo Show");
    expect(otherText).toContain("Nest Hub");
    expect(otherText).toContain("iPad");
    expect(REQUEST_DEVICE_ISSUE_URL).toBe("https://github.com/GlassworksHQ/glassworks/issues/2305");
  });

  it("shows regional neutral-wire color only where it applies", () => {
    expect(t(`guide.neutral.hint.${neutralHintKind("us")}`)).toContain("white wire");
    expect(t(`guide.neutral.hint.${neutralHintKind("ca")}`)).toContain("white wire");
    expect(t(`guide.neutral.hint.${neutralHintKind("eu")}`)).toContain("blue wire");
    expect(t(`guide.neutral.hint.${neutralHintKind("uk")}`)).toContain("blue wire");
    expect(t(`guide.neutral.hint.${neutralHintKind("other")}`)).not.toMatch(/white wire|blue wire/i);
    expect(t(`guide.neutral.hint.${neutralHintKind("au")}`)).not.toMatch(/white wire|blue wire/i);
  });
});

describe("exhaustive path walk (every region × placement × box × neutral × job)", () => {
  it("reaches a clean, supported result on every single path with zero banned text", () => {
    const regions: RegionId[] = ["us", "ca", "eu", "uk", "au", "other"];
    const places: PlaceId[] = ["inwall", "surface", "table"];
    const boxes: BoxId[] = ["us1", "us2", "eu60", "86", "intercom", "unsure"];
    const neutrals: NeutralId[] = ["yes", "no"];

    const baseStates: GuideAnswers[] = [];
    for (const region of regions) {
      for (const place of places) {
        if (place === "inwall") {
          if (region === "au") {
            baseStates.push({ region, place });
          } else {
            for (const box of boxes) {
              if (box === "intercom") {
                baseStates.push({ region, place, box });
              } else {
                for (const neutral of neutrals) {
                  baseStates.push({ region, place, box, neutral });
                }
              }
            }
          }
        } else {
          baseStates.push({ region, place });
        }
      }
    }

    let terminalCount = 0;
    for (const base of baseStates) {
      const step = nextStep(base);
      const terminals: GuideAnswers[] = [];
      if (step === "done") {
        terminals.push(base);
      } else {
        expect(step).toBe("job");
        const opts = getJobOptions(base, evaluateAll(base).active);
        expect(opts.length, JSON.stringify(base)).toBeGreaterThanOrEqual(2);
        for (const opt of opts) {
          terminals.push({ ...base, job: opt.id });
        }
      }

      for (const ans of terminals) {
        expect(nextStep(ans), JSON.stringify(ans)).toBe("done");
        const done = resolveDone(ans);
        expect(done.cards.length, JSON.stringify(ans)).toBeGreaterThanOrEqual(1);
        for (const { dev } of done.cards) {
          expect(SUPPORTED_IDS.has(dev.id), `${JSON.stringify(ans)} -> ${dev.id}`).toBe(true);
        }
        assertCleanCopy(visibleCardText(ans), JSON.stringify(ans));

        // Safety checks
        if (ans.region === "us" || ans.region === "ca") {
          expect(done.cards.some((c) => c.dev.id === "aqara-s1-wall")).toBe(false);
        }
        if (ans.region === "au" && ans.place === "inwall") {
          expect(done.cards.map((c) => c.dev.id)).toEqual(["any-android-tablet"]);
        }
        if (ans.place === "inwall" && ans.neutral === "no" && ans.box !== "intercom") {
          expect(done.cards.map((c) => c.dev.id)).toEqual(["any-android-tablet"]);
        }
        if (ans.place === "table" && ans.job !== "calendar") {
          expect(done.cards[0]?.dev.id, JSON.stringify(ans)).toBe("any-android-tablet");
          expect(done.cards.some((c) => c.dev.id === "pixel-tablet"), JSON.stringify(ans)).toBe(true);
        }
        if (ans.place === "surface" && ans.job !== "intercom" && ans.job !== "mirror") {
          expect(done.cards.some((c) => c.dev.id === "any-android-tablet"), JSON.stringify(ans)).toBe(true);
        }
        if (ans.region !== "us" && ans.region !== "ca") {
          expect(done.cards.some((c) => c.dev.id === "lululemon-mirror"), JSON.stringify(ans)).toBe(false);
        }
        terminalCount++;
      }
    }

    expect(terminalCount).toBeGreaterThanOrEqual(80);
  });
});

describe("key regional and hardware regressions", () => {
  it("UK 86 mm box: Aqara S1 Plus and SONOFF Gen 2 are made for the box, Shellys may fit", () => {
    const ans: GuideAnswers = { region: "uk", place: "inwall", box: "86", neutral: "yes", job: "any" };
    const done = resolveDone(ans);
    expect(done.cards.map((c) => c.dev.id)).toEqual([
      "aqara-s1-wall",
      "sonoff-gen2",
      "shelly-x1i",
      "shelly-x2i",
      "shelly-xl",
    ]);
    const [c0, c1, c2] = done.cards;
    if (!c0 || !c1 || !c2) throw new Error("expected 5 UK 86 cards");
    expect(t(`guide.verdict.${c0.ev.labelKey}`)).toBe("Made for your box");
    expect(t(`guide.verdict.${c1.ev.labelKey}`)).toBe("Made for your box");
    expect(t(`guide.verdict.${c2.ev.labelKey}`)).toBe("Might fit your box");
    expect(t("guide.device.aqara-s1-wall.depthLine")).toBe("Goes 30 mm into the wall, plus room for the wires.");
    expect(t("guide.device.sonoff-gen2.depthLine")).toBe("Goes 25.5 mm into the wall, plus room for the wires.");
  });

  it("EU round box: Show me everything lists all 5 matching panels, with Aqara S1 Plus last", () => {
    const ans: GuideAnswers = { region: "eu", place: "inwall", box: "eu60", neutral: "yes", job: "any" };
    const done = resolveDone(ans);
    expect(done.cards.map((c) => c.dev.id)).toEqual([
      "shelly-xl",
      "shelly-x1i",
      "sonoff-gen2",
      "shelly-x2i",
      "aqara-s1-wall",
    ]);
    const first = done.cards[0];
    const last = done.cards[4];
    if (!first || !last) throw new Error("expected 5 EU round cards");
    expect(t(`guide.verdict.${first.ev.labelKey}`)).toBe("Made for your box");
    expect(t(`guide.verdict.${last.ev.labelKey}`)).toBe("Might fit your box");
    expect(last.ev.extraTextKey).toBe("roundExtra");
    expect(t("guide.device.shelly-x2i.card")).toContain("free to the right");
  });

  it("US and Canada on the wall start with An everyday dashboard, and one wall result uses singular title", () => {
    const usSurface: GuideAnswers = { region: "us", place: "surface" };
    expect(nextStep(usSurface)).toBe("job");
    const opts = getJobOptions(usSurface, evaluateAll(usSurface).active);
    expect(opts.map((o) => o.id)).toEqual(["everyday", "calendar", "mirror", "intercom", "any"]);
    expect(t("guide.job.everyday.label")).toBe("An everyday dashboard");
    expect(t("guide.job.everyday.sub")).toBe("Any tablet, 8 to 11 inches");
    expect(t("guide.job.chip.everyday")).toBe("Everyday dashboard");

    const caSurface: GuideAnswers = { region: "ca", place: "surface" };
    expect(getJobOptions(caSurface, evaluateAll(caSurface).active).map((o) => o.id)).toEqual([
      "everyday",
      "mirror",
      "intercom",
      "any",
    ]);

    const everydayDone = resolveDone({ region: "us", place: "surface", job: "everyday" });
    expect(everydayDone.cards.map((c) => c.dev.id)).toEqual(["any-android-tablet"]);
    expect(everydayDone.headingKey).toBe("surfaceOne");
    expect(t(`guide.done.${everydayDone.headingKey}.title`)).toBe("This one hangs on your wall");

    const mirrorDone = resolveDone({ region: "us", place: "surface", job: "mirror" });
    expect(mirrorDone.cards.map((c) => c.dev.id)).toEqual(["lululemon-mirror"]);
    expect(mirrorDone.headingKey).toBe("surfaceOne");
    expect(t("guide.device.lululemon-mirror.note")).toContain("The later Mirror 1.1 has its own installer, in beta.");

    const allDone = resolveDone({ region: "us", place: "surface", job: "any" });
    expect(allDone.headingKey).toBe("surface");
    expect(t(`guide.done.${allDone.headingKey}.title`)).toBe("These hang on your wall");

    const caMirror = resolveDone({ region: "ca", place: "surface", job: "mirror" });
    expect(caMirror.cards.map((c) => c.dev.id)).toEqual(["lululemon-mirror"]);

    const mirror = GUIDE_DEVICES.find((d) => d.id === "lululemon-mirror");
    if (!mirror) throw new Error("missing lululemon-mirror");
    const ukMirrorEval = evaluateDevice(mirror, { region: "uk", place: "surface" });
    expect(ukMirrorEval.status).toBe("out");
  });

  it("keeps card text, model number, and regional price aligned for every US/EU-split device across all regions × boxes", () => {
    const splitDevices = GUIDE_DEVICES.filter((d) => d.hasUsCardText);
    expect(splitDevices.length).toBeGreaterThanOrEqual(1);

    const regions: RegionId[] = ["us", "ca", "eu", "uk", "au", "other"];
    const boxes: BoxId[] = ["us1", "us2", "eu60", "86", "intercom", "unsure"];

    for (const dev of splitDevices) {
      for (const region of regions) {
        for (const box of boxes) {
          const ans: GuideAnswers = { region, place: "inwall", box, neutral: "yes" };
          const ev = evaluateDevice(dev, ans);
          if (ev.status !== "in") continue;

          const modelKey = deviceModelKey(dev, ans);
          const modelText = modelKey ? t(`guide.device.${dev.id}.models.${modelKey}`) : t(`guide.device.${dev.id}.models`);
          const cardText = t(`guide.device.${dev.id}.${ev.cardTextKey}`);
          const priceKey = marketInfo(dev, region).priceKey;

          if (ev.cardTextKey === "usCard") {
            expect(usesUsVariant(dev, ans), `${dev.id} ${region}/${box}`).toBe(true);
            expect(modelKey, `${dev.id} ${region}/${box} must use US model key`).toBe("us");
            expect(modelText, `${dev.id} ${region}/${box} model text`).toContain("US");
            expect(modelText, `${dev.id} ${region}/${box} must not show EU model`).not.toContain("EU2");
            expect(cardText, `${dev.id} ${region}/${box} card text`).toContain("US");
            expect(priceKey, `${dev.id} ${region}/${box} price`).toBe(region === "us" ? "us350" : "check");
          } else {
            expect(usesUsVariant(dev, ans), `${dev.id} ${region}/${box}`).toBe(false);
            expect(modelKey, `${dev.id} ${region}/${box} must not use US model key`).not.toBe("us");
            expect(modelText, `${dev.id} ${region}/${box} model text`).toContain("SAWD-3A1XE10EU2");
            expect(priceKey, `${dev.id} ${region}/${box} price`).toBe(region === "eu" ? "eu373" : "check");
          }
        }
      }
    }

    // Explicitly verify Canada + US box and Other + US box resolve to US model with Check the price
    const xl = splitDevices[0];
    if (!xl) throw new Error("missing split device");
    for (const ans of [
      { region: "ca", place: "inwall", box: "us1", neutral: "yes", job: "switch" } as const,
      { region: "other", place: "inwall", box: "us1", neutral: "yes", job: "switch" } as const,
      { region: "other", place: "inwall", box: "us2", neutral: "yes", job: "switch" } as const,
    ]) {
      const ev = evaluateDevice(xl, ans);
      expect(ev.status, JSON.stringify(ans)).toBe("in");
      if (ev.status === "in") expect(ev.cardTextKey, JSON.stringify(ans)).toBe("usCard");
      expect(deviceModelKey(xl, ans), JSON.stringify(ans)).toBe("us");
      expect(marketInfo(xl, ans.region).priceKey, JSON.stringify(ans)).toBe("check");
    }
  });

  it("Table route puts Any Android tablet first (Our pick) with Amazon Fire line, followed by Pixel Tablet", () => {
    const usTablet = resolveDone({ region: "us", place: "table", job: "tablet" });
    expect(usTablet.cards.map((c) => c.dev.id)).toEqual(["any-android-tablet", "pixel-tablet"]);
    expect(t("guide.device.any-android-tablet.card")).toContain("Amazon Fire tablets count too.");
    expect(t("guide.device.pixel-tablet.card")).toBe(
      "An 11-inch tablet that charges on its own speaker dock. Home Assistant can tell when it's docked.",
    );

    const ukTable = resolveDone({ region: "uk", place: "table" });
    expect(ukTable.cards.map((c) => c.dev.id)).toEqual(["any-android-tablet", "pixel-tablet"]);
  });

  it("detects whether visible cards show a real price or only placeholders", () => {
    const uk86 = resolveDone({ region: "uk", place: "inwall", box: "86", neutral: "yes", job: "any" });
    expect(hasShownPrice(uk86.cards, "uk")).toBe(true);

    const euRound = resolveDone({ region: "eu", place: "inwall", box: "eu60", neutral: "yes", job: "any" });
    expect(hasShownPrice(euRound.cards, "eu")).toBe(true);

    const usTable = resolveDone({ region: "us", place: "table", job: "tablet" });
    expect(hasShownPrice(usTable.cards, "us")).toBe(false);

    const usSurface = resolveDone({ region: "us", place: "surface", job: "any" });
    expect(hasShownPrice(usSurface.cards, "us")).toBe(false);

    const usMirror = resolveDone({ region: "us", place: "surface", job: "mirror" });
    expect(hasShownPrice(usMirror.cards, "us")).toBe(false);

    const otherInwall = resolveDone({ region: "other", place: "inwall", box: "unsure", neutral: "yes", job: "any" });
    expect(hasShownPrice(otherInwall.cards, "other")).toBe(false);
  });

  it("round-trips answers through URL hashes cleanly", () => {
    const ans: GuideAnswers = { region: "uk", place: "inwall", box: "86", neutral: "yes", job: "big" };
    expect(parseGuideHash(serializeGuideHash(ans))).toEqual(ans);
    expect(parseGuideHash("#r=bogus&p=table")).toEqual({ place: "table" });
    expect(serializeGuideHash({})).toBe("");
  });

  it("packs all 12 bubbles without overlap at desktop, medium and phone widths", () => {
    const sizes: [string, number, number][] = [
      ["desktop 1440", 620, 470],
      ["medium 1024", 490, 360],
      ["medium 900", 420, 360],
      ["phone 390", 350, 220],
    ];
    for (const [label, w, h] of sizes) {
      const packed = [...packCircles(GUIDE_DEVICES, w, h).values()];
      expect(packed).toHaveLength(GUIDE_DEVICES.length);
      for (let i = 0; i < packed.length; i++) {
        const a = packed[i];
        if (!a) continue;
        expect(a.x - a.r, `${label} ${a.id} left`).toBeGreaterThanOrEqual(-1);
        expect(a.x + a.r, `${label} ${a.id} right`).toBeLessThanOrEqual(w + 1);
        expect(a.y - a.r, `${label} ${a.id} top`).toBeGreaterThanOrEqual(-1);
        expect(a.y + a.r, `${label} ${a.id} bottom`).toBeLessThanOrEqual(h + 1);
        for (let j = i + 1; j < packed.length; j++) {
          const b = packed[j];
          if (!b) continue;
          const dist = Math.hypot(b.x - a.x, b.y - a.y);
          expect(dist, `${label}: ${a.id}<->${b.id}`).toBeGreaterThanOrEqual(a.r + b.r - 1.5);
        }
      }
    }
  });
});
