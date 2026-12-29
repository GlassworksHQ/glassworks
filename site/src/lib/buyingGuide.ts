export type RegionId = "us" | "ca" | "eu" | "uk" | "au" | "other";
export type PlaceId = "inwall" | "surface" | "table";
export type BoxId = "us1" | "us2" | "eu60" | "86" | "intercom" | "unsure";
export type NeutralId = "yes" | "no" | "unsure";
export type JobId =
  | "switch"
  | "dashboard"
  | "big"
  | "compact"
  | "everyday"
  | "calendar"
  | "mirror"
  | "intercom"
  | "tablet"
  | "any";
export type StepId = "region" | "place" | "box" | "neutral" | "job" | "done";

export type GuideAnswers = {
  region?: RegionId;
  place?: PlaceId;
  box?: BoxId;
  neutral?: NeutralId;
  job?: JobId;
};

export type GuideDeviceId =
  | "sonoff-gen2"
  | "shelly-x1i"
  | "sonoff-120"
  | "aqara-s1-wall"
  | "shelly-x2i"
  | "dahua-vth"
  | "shelly-xl"
  | "any-android-tablet"
  | "pixel-tablet"
  | "apolosign-15"
  | "apolosign-large"
  | "lululemon-mirror";

export type MarketEntry = {
  priceKey: string;
  noteKey?: string;
};

export type GuideDevice = {
  id: GuideDeviceId;
  frameId: string;
  usesDeviceModel: boolean;
  /** Preferred DeviceModel aspect ratio inside a square orb lens. */
  modelAspect: number;
  size: number;
  tint: string;
  placements: readonly ("inwall" | "surface" | "table" | "intercom")[];
  jobs: readonly JobId[];
  supports120V: boolean;
  euOnlyModel?: boolean;
  usBoxFamily?: boolean;
  usCaOnly?: boolean;
  usOnly?: boolean;
  neutral: "yes" | "na";
  hasDepthLine: boolean;
  hasRoundBoxExtra?: boolean;
  hasUsCardText?: boolean;
  hasSurfaceCardText?: boolean;
  markets: Partial<Record<RegionId, MarketEntry>>;
};

export type VerdictKind = "ok" | "check" | "warn" | "out";

export type DeviceEvaluation =
  | {
      status: "out";
      reasonKey: string;
      shortWhyKey: string;
    }
  | {
      status: "in";
      verdictKind: Exclude<VerdictKind, "out">;
      labelKey: string;
      clearFit: boolean;
      cardTextKey: string;
      extraTextKey?: string;
      rank: number;
    };

export type PositiveEvaluation = Extract<DeviceEvaluation, { status: "in" }>;

export type IconName =
  | "flag-us"
  | "flag-ca"
  | "flag-eu"
  | "flag-uk"
  | "flag-au"
  | "flag-world"
  | "place-inwall"
  | "place-surface"
  | "place-table"
  | "box-us1"
  | "box-us2"
  | "box-eu60"
  | "box-86"
  | "box-intercom"
  | "box-unsure"
  | "wire-yes"
  | "wire-no"
  | "wire-unsure"
  | "job-switch"
  | "job-dash"
  | "job-big"
  | "job-cal"
  | "job-mirror"
  | "job-intercom";

export type ChoiceOption<T extends string = string> = {
  id: T;
  icon: IconName;
  hasSub: boolean;
};

export type PackedNode = {
  id: GuideDeviceId;
  r: number;
  x: number;
  y: number;
};

export const GUIDE_KEYS = ["region", "place", "box", "neutral", "job"] as const;
export type AnswerKey = (typeof GUIDE_KEYS)[number];

export const SHORT_KEYS: Record<AnswerKey, string> = {
  region: "r",
  place: "p",
  box: "b",
  neutral: "n",
  job: "j",
};

/** Issue #2305: request support for a device not yet supported by Glassworks. */
export const REQUEST_DEVICE_ISSUE_URL = "https://github.com/GlassworksHQ/glassworks/issues/2305";

/**
 * The 12 supported hardware options for the Glassworks panel finder.
 * Every device maps to a real frame folder in `frames/`.
 */
export const GUIDE_DEVICES: readonly GuideDevice[] = [
  {
    id: "sonoff-gen2",
    frameId: "sonoff-nspanel-pro-gen2",
    usesDeviceModel: true,
    modelAspect: 1.2,
    size: 4.0,
    tint: "#38bdf8",
    placements: ["inwall"],
    jobs: ["switch", "dashboard", "compact"],
    supports120V: true,
    neutral: "yes",
    hasDepthLine: true,
    markets: {
      uk: { priceKey: "uk137" },
      us: { priceKey: "check" },
    },
  },
  {
    id: "shelly-x1i",
    frameId: "shelly-wall-display-x1i",
    usesDeviceModel: true,
    modelAspect: 1.2,
    size: 4.0,
    tint: "#60a5fa",
    placements: ["inwall"],
    jobs: ["switch", "dashboard", "compact"],
    supports120V: true,
    euOnlyModel: true,
    neutral: "yes",
    hasDepthLine: true,
    markets: {
      eu: { priceKey: "eu192" },
    },
  },
  {
    id: "sonoff-120",
    frameId: "sonoff-nspanel-pro-120",
    usesDeviceModel: true,
    modelAspect: 0.9,
    size: 4.7,
    tint: "#818cf8",
    placements: ["inwall"],
    jobs: ["dashboard", "compact"],
    supports120V: true,
    usBoxFamily: true,
    neutral: "yes",
    hasDepthLine: true,
    markets: {
      us: { priceKey: "check" },
    },
  },
  {
    id: "aqara-s1-wall",
    frameId: "aqara-s1-plus",
    usesDeviceModel: true,
    modelAspect: 1.65,
    size: 6.9,
    tint: "#a78bfa",
    placements: ["inwall"],
    jobs: ["switch", "dashboard", "big"],
    supports120V: false,
    neutral: "yes",
    hasDepthLine: true,
    hasRoundBoxExtra: true,
    markets: {
      uk: { priceKey: "uk470" },
      eu: { priceKey: "check" },
    },
  },
  {
    id: "shelly-x2i",
    frameId: "shelly-wall-display-x2i",
    usesDeviceModel: true,
    modelAspect: 1.65,
    size: 6.95,
    tint: "#38bdf8",
    placements: ["inwall"],
    jobs: ["switch", "dashboard", "big"],
    supports120V: true,
    euOnlyModel: true,
    neutral: "yes",
    hasDepthLine: true,
    markets: {
      eu: { priceKey: "eu227", noteKey: "shellySoldOut" },
    },
  },
  {
    id: "dahua-vth",
    frameId: "dahua-vth5341g",
    usesDeviceModel: true,
    modelAspect: 1.6,
    size: 10.0,
    tint: "#60a5fa",
    placements: ["surface", "intercom"],
    jobs: ["intercom", "dashboard"],
    supports120V: true,
    neutral: "na",
    hasDepthLine: false,
    markets: {
      eu: { priceKey: "check" },
    },
  },
  {
    id: "shelly-xl",
    frameId: "shelly-wall-display-xl",
    usesDeviceModel: true,
    modelAspect: 1.65,
    size: 10.1,
    tint: "#34d399",
    placements: ["inwall"],
    jobs: ["switch", "dashboard", "big"],
    supports120V: true,
    neutral: "yes",
    hasDepthLine: true,
    hasUsCardText: true,
    markets: {
      eu: { priceKey: "eu373" },
      us: { priceKey: "us350" },
    },
  },
  {
    id: "any-android-tablet",
    frameId: "generic-android",
    usesDeviceModel: false,
    modelAspect: 1.4,
    size: 10.5,
    tint: "#34d399",
    placements: ["table", "surface"],
    jobs: ["tablet", "dashboard", "calendar", "any"],
    supports120V: true,
    neutral: "na",
    hasDepthLine: false,
    hasSurfaceCardText: true,
    markets: {},
  },
  {
    id: "pixel-tablet",
    frameId: "google-pixel-tablet",
    usesDeviceModel: true,
    modelAspect: 1.5,
    size: 11.0,
    tint: "#2dd4bf",
    placements: ["table"],
    jobs: ["tablet", "dashboard"],
    supports120V: true,
    neutral: "na",
    hasDepthLine: false,
    markets: {},
  },
  {
    id: "apolosign-15",
    frameId: "apolosign-calendar",
    usesDeviceModel: true,
    modelAspect: 1.65,
    size: 15.6,
    tint: "#38bdf8",
    placements: ["table", "surface"],
    jobs: ["calendar", "dashboard"],
    supports120V: true,
    usOnly: true,
    neutral: "na",
    hasDepthLine: false,
    markets: {
      us: { priceKey: "check" },
    },
  },
  {
    id: "apolosign-large",
    frameId: "apolosign-calendar",
    usesDeviceModel: true,
    modelAspect: 1.65,
    size: 24.0,
    tint: "#a78bfa",
    placements: ["surface"],
    jobs: ["calendar", "dashboard"],
    supports120V: true,
    usOnly: true,
    neutral: "na",
    hasDepthLine: false,
    markets: {
      us: { priceKey: "check" },
    },
  },
  {
    id: "lululemon-mirror",
    frameId: "lululemon-mirror",
    usesDeviceModel: true,
    modelAspect: 0.72,
    size: 28.0,
    tint: "#818cf8",
    placements: ["surface"],
    jobs: ["mirror", "dashboard"],
    supports120V: true,
    usCaOnly: true,
    neutral: "na",
    hasDepthLine: false,
    markets: {
      us: { priceKey: "usedOnly" },
      ca: { priceKey: "usedOnly" },
    },
  },
];

export const REGIONS: readonly (ChoiceOption<RegionId> & { usualBox: BoxId })[] = [
  { id: "us", usualBox: "us1", icon: "flag-us", hasSub: true },
  { id: "ca", usualBox: "us1", icon: "flag-ca", hasSub: true },
  { id: "eu", usualBox: "eu60", icon: "flag-eu", hasSub: true },
  { id: "uk", usualBox: "86", icon: "flag-uk", hasSub: true },
  { id: "au", usualBox: "unsure", icon: "flag-au", hasSub: true },
  { id: "other", usualBox: "unsure", icon: "flag-world", hasSub: true },
];

export const PLACES: readonly ChoiceOption<PlaceId>[] = [
  { id: "inwall", icon: "place-inwall", hasSub: true },
  { id: "surface", icon: "place-surface", hasSub: true },
  { id: "table", icon: "place-table", hasSub: true },
];

export const BOXES: readonly ChoiceOption<BoxId>[] = [
  { id: "us1", icon: "box-us1", hasSub: true },
  { id: "us2", icon: "box-us2", hasSub: true },
  { id: "eu60", icon: "box-eu60", hasSub: true },
  { id: "86", icon: "box-86", hasSub: true },
  { id: "intercom", icon: "box-intercom", hasSub: true },
  { id: "unsure", icon: "box-unsure", hasSub: true },
];

export const NEUTRALS: readonly ChoiceOption<NeutralId>[] = [
  { id: "yes", icon: "wire-yes", hasSub: false },
  { id: "no", icon: "wire-no", hasSub: false },
  { id: "unsure", icon: "wire-unsure", hasSub: false },
];

const REGION_IDS = new Set<string>(REGIONS.map((r) => r.id));
const PLACE_IDS = new Set<string>(PLACES.map((p) => p.id));
const BOX_IDS = new Set<string>(BOXES.map((b) => b.id));
const NEUTRAL_IDS = new Set<string>(NEUTRALS.map((n) => n.id));
const JOB_IDS = new Set<string>([
  "switch",
  "dashboard",
  "big",
  "compact",
  "everyday",
  "calendar",
  "mirror",
  "intercom",
  "tablet",
  "any",
]);

const NON_PRICE_KEYS = new Set(["check", "anyRange", "usedOnly"]);

export function marketInfo(dev: GuideDevice, region?: RegionId): MarketEntry {
  if (dev.id === "any-android-tablet") {
    return { priceKey: "anyRange" };
  }
  if (region) {
    const entry = dev.markets[region];
    if (entry) return entry;
  }
  if (dev.id === "lululemon-mirror") {
    return { priceKey: "usedOnly" };
  }
  return { priceKey: "check" };
}

/** True when a US/EU-split device (Shelly XL) should use its US variant for these answers. */
export function usesUsVariant(dev: GuideDevice, ans: GuideAnswers): boolean {
  if (!dev.hasUsCardText) return false;
  if (ans.region === "us" || ans.region === "ca") return true;
  if (ans.region === "other" && (ans.box === "us1" || ans.box === "us2")) return true;
  return false;
}

/** Model-number variant key for a device under these answers, independent of regional pricing. */
export function deviceModelKey(dev: GuideDevice, ans: GuideAnswers): "us" | "eu" | undefined {
  if (!dev.hasUsCardText) return undefined;
  if (usesUsVariant(dev, ans)) return "us";
  if (ans.region === "eu") return "eu";
  return undefined;
}

/** True when a market entry shows a concrete price rather than a placeholder. */
export function isConcretePrice(priceKey: string): boolean {
  return !NON_PRICE_KEYS.has(priceKey);
}

/** True when at least one visible result card displays a real price. */
export function hasShownPrice(cards: readonly ResolvedCard[], region?: RegionId): boolean {
  return cards.some(({ dev }) => isConcretePrice(marketInfo(dev, region).priceKey));
}

export function neutralHintKind(region?: RegionId): "white" | "blue" | "plain" {
  if (region === "us" || region === "ca") return "white";
  if (region === "eu" || region === "uk") return "blue";
  return "plain";
}

export function buildPositiveVerdict(dev: GuideDevice, ans: GuideAnswers): PositiveEvaluation {
  const r = ans.region;
  const p = ans.place;
  const b = ans.box;

  if (dev.id === "any-android-tablet") {
    return {
      status: "in",
      verdictKind: "ok",
      labelKey: "works",
      clearFit: true,
      cardTextKey: p === "surface" ? "surface" : "card",
      rank: 5,
    };
  }

  if (p === "inwall") {
    if (dev.id === "aqara-s1-wall") {
      if (b === "86") {
        return {
          status: "in",
          verdictKind: "ok",
          labelKey: "madeForBox",
          clearFit: true,
          cardTextKey: "card",
          rank: 10,
        };
      }
      if (b === "eu60") {
        return {
          status: "in",
          verdictKind: "warn",
          labelKey: "mightFitBox",
          clearFit: false,
          cardTextKey: "card",
          extraTextKey: "roundExtra",
          rank: 35,
        };
      }
      return {
        status: "in",
        verdictKind: "check",
        labelKey: "askShop",
        clearFit: false,
        cardTextKey: "card",
        rank: 25,
      };
    }

    if (dev.id === "shelly-xl") {
      if (r === "eu" && b === "eu60") {
        return {
          status: "in",
          verdictKind: "ok",
          labelKey: "madeForBox",
          clearFit: true,
          cardTextKey: "card",
          rank: 10,
        };
      }
      if (usesUsVariant(dev, ans)) {
        return {
          status: "in",
          verdictKind: "warn",
          labelKey: "askShop",
          clearFit: false,
          cardTextKey: "usCard",
          rank: 30,
        };
      }
      return {
        status: "in",
        verdictKind: "check",
        labelKey: b === "86" ? "mightFitBox" : "askShop",
        clearFit: false,
        cardTextKey: "card",
        rank: b === "86" ? 40 : 22,
      };
    }

    if (dev.id === "shelly-x1i" || dev.id === "shelly-x2i") {
      const clear = b === "eu60";
      const small = dev.id === "shelly-x1i";
      return {
        status: "in",
        verdictKind: clear ? "ok" : "check",
        labelKey: clear ? "madeForBox" : b === "86" ? "mightFitBox" : "askShop",
        clearFit: clear,
        cardTextKey: "card",
        rank: (small ? 14 : 22) + (b === "86" ? 16 : 0),
      };
    }

    if (dev.id === "sonoff-gen2") {
      const clear = b === "86" || b === "eu60";
      return {
        status: "in",
        verdictKind: clear ? "ok" : "check",
        labelKey: clear ? "madeForBox" : "askShop",
        clearFit: clear,
        cardTextKey: "card",
        rank: 20,
      };
    }

    if (dev.id === "sonoff-120") {
      return {
        status: "in",
        verdictKind: "check",
        labelKey: b === "us1" || b === "us2" ? "mightFitBox" : "askShop",
        clearFit: false,
        cardTextKey: "card",
        rank: 18,
      };
    }

    if (dev.id === "dahua-vth") {
      return {
        status: "in",
        verdictKind: "ok",
        labelKey: "works",
        clearFit: true,
        cardTextKey: "card",
        rank: 15,
      };
    }
  }

  // Table and wall surface ranks: Any Android tablet (5) stays first, Pixel Tablet (10) comes right after it.
  const rank =
    dev.id === "pixel-tablet"
      ? 10
      : dev.id === "apolosign-15"
        ? 14
        : dev.id === "apolosign-large"
          ? 16
          : dev.id === "lululemon-mirror"
            ? 20
            : 22;

  return {
    status: "in",
    verdictKind: "ok",
    labelKey: "works",
    clearFit: true,
    cardTextKey: "card",
    rank,
  };
}

export function evaluateDevice(dev: GuideDevice, ans: GuideAnswers): DeviceEvaluation {
  const r = ans.region;
  const p = ans.place;
  const b = ans.box;
  const n = ans.neutral;
  const j = ans.job;

  // Step 1: Region
  if (r) {
    if ((r === "us" || r === "ca") && !dev.supports120V) {
      return { status: "out", reasonKey: "needs230v", shortWhyKey: "aqara230v" };
    }
    if ((r === "us" || r === "ca") && dev.euOnlyModel) {
      return { status: "out", reasonKey: "notSoldHere", shortWhyKey: "shellyEuBoxes" };
    }
    if ((r === "eu" || r === "uk" || r === "au") && dev.usBoxFamily) {
      return { status: "out", reasonKey: "tallUsBox", shortWhyKey: "sonoff120Us" };
    }
    if (r === "au" && (dev.placements.includes("inwall") || (p === "inwall" && dev.id === "dahua-vth"))) {
      return { status: "out", reasonKey: "notSoldInwallHere", shortWhyKey: "auNone" };
    }
    if (dev.usOnly && r !== "us") {
      return { status: "out", reasonKey: "notSoldHere", shortWhyKey: "apolosignUs" };
    }
    if (dev.usCaOnly && r !== "us" && r !== "ca") {
      return { status: "out", reasonKey: "notSoldHere", shortWhyKey: "mirrorUsCa" };
    }
  }

  // Step 2: Placement
  if (p) {
    if (p === "inwall") {
      const canInwall = dev.placements.includes("inwall") || dev.placements.includes("intercom");
      if (!canInwall) {
        return { status: "out", reasonKey: "notSwitchBox", shortWhyKey: "notInSwitchBox" };
      }
    } else if (p === "surface") {
      if (!dev.placements.includes("surface")) {
        if (dev.id === "pixel-tablet") {
          return { status: "out", reasonKey: "pixelDockOnly", shortWhyKey: "switchBoxOnly" };
        }
        return { status: "out", reasonKey: "switchBoxNotSurface", shortWhyKey: "switchBoxOnly" };
      }
    } else if (p === "table") {
      if (!dev.placements.includes("table")) {
        if (dev.id === "apolosign-large") {
          return { status: "out", reasonKey: "wallNoStand", shortWhyKey: "wallNeedsBracket" };
        }
        if (dev.id === "lululemon-mirror") {
          return { status: "out", reasonKey: "mirrorWallOnly", shortWhyKey: "wallNeedsBracket" };
        }
        return { status: "out", reasonKey: "wallNotTable", shortWhyKey: "wallNeedsBracket" };
      }
    }
  }

  // Step 3: Wall box
  if (p === "inwall" && b) {
    if (b === "intercom") {
      if (!dev.placements.includes("intercom")) {
        return { status: "out", reasonKey: "needsSwitchWiring", shortWhyKey: "needsMainsPower" };
      }
    } else {
      if (dev.id === "dahua-vth") {
        return { status: "out", reasonKey: "intercomNotSwitch", shortWhyKey: "dahuaIntercom" };
      }
      if (b === "us1" || b === "us2") {
        if (dev.id === "sonoff-gen2") {
          return { status: "out", reasonKey: "euUkNotUs", shortWhyKey: "sonoffGen2EuUk" };
        }
        if (dev.id === "shelly-x1i" || dev.id === "shelly-x2i" || (dev.id === "shelly-xl" && !usesUsVariant(dev, ans))) {
          return { status: "out", reasonKey: "euNotUs", shortWhyKey: "shellyRoundBoxes" };
        }
        if (dev.id === "aqara-s1-wall") {
          return { status: "out", reasonKey: "aqara86And230", shortWhyKey: "aqara86And230" };
        }
      }
      if (b === "eu60") {
        if (dev.id === "sonoff-120" || (dev.id === "shelly-xl" && (r === "us" || r === "ca"))) {
          return { status: "out", reasonKey: "usNotRound", shortWhyKey: "usNoRound" };
        }
      }
      if (b === "86") {
        if (dev.id === "sonoff-120") {
          return { status: "out", reasonKey: "tallNotSquare", shortWhyKey: "sonoff120Tall" };
        }
      }
    }
  }

  // Step 4: Neutral wire
  if (p === "inwall" && n === "no") {
    if (dev.neutral === "yes") {
      return { status: "out", reasonKey: "needsNeutral", shortWhyKey: "inwallNeedsNeutral" };
    }
  }

  // Step 5: Job
  if (j && j !== "any") {
    if (p === "inwall") {
      if (j === "switch" && !dev.jobs.includes("switch")) {
        return { status: "out", reasonKey: "cannotSwitchLight", shortWhyKey: "sonoff120NoRelay" };
      }
      if (j === "big" && !dev.jobs.includes("big")) {
        return { status: "out", reasonKey: "tooSmall", shortWhyKey: "smallForBigRoom" };
      }
      if (j === "compact" && !dev.jobs.includes("compact")) {
        return { status: "out", reasonKey: "biggerThanSwitch", shortWhyKey: "widerThanSwitch" };
      }
    } else if (p === "surface") {
      if (j === "everyday" && dev.id !== "any-android-tablet") {
        if (dev.id === "lululemon-mirror") {
          return { status: "out", reasonKey: "mirrorNotTablet", shortWhyKey: "onlyTabletEveryday" };
        }
        if (dev.id === "dahua-vth") {
          return { status: "out", reasonKey: "intercomNotTablet", shortWhyKey: "onlyTabletEveryday" };
        }
        return { status: "out", reasonKey: "calNotTablet", shortWhyKey: "onlyTabletEveryday" };
      }
      if (j === "intercom" && dev.id !== "dahua-vth") {
        return { status: "out", reasonKey: "notDoorIntercom", shortWhyKey: "onlyDahuaIntercom" };
      }
      if (j === "mirror" && dev.id !== "lululemon-mirror") {
        return { status: "out", reasonKey: "notMirror", shortWhyKey: "onlyMirror" };
      }
      if (j === "calendar" && !dev.jobs.includes("calendar")) {
        if (dev.id === "lululemon-mirror") {
          return { status: "out", reasonKey: "mirrorNotCalendar", shortWhyKey: "mirrorNotCalendar" };
        }
        return { status: "out", reasonKey: "intercomNotCalendar", shortWhyKey: "dahuaDoorIntercom" };
      }
    } else if (p === "table") {
      if (j === "calendar" && dev.id !== "apolosign-15") {
        return { status: "out", reasonKey: "smallerThanKitchenCal", shortWhyKey: "onlyApolosign15" };
      }
      if (j === "tablet" && !dev.jobs.includes("tablet")) {
        return { status: "out", reasonKey: "largeCalNoBattery", shortWhyKey: "apolosignPluggedCal" };
      }
    }
  }

  return buildPositiveVerdict(dev, ans);
}

export function evaluateAll(ans: GuideAnswers) {
  const results = new Map<GuideDeviceId, DeviceEvaluation>();
  for (const d of GUIDE_DEVICES) results.set(d.id, evaluateDevice(d, ans));
  const active = GUIDE_DEVICES.filter((d) => results.get(d.id)?.status === "in");
  const gone = GUIDE_DEVICES.filter((d) => results.get(d.id)?.status === "out");
  return { results, active, gone };
}

export function getJobOptions(ans: GuideAnswers, active: readonly GuideDevice[]): ChoiceOption<JobId>[] {
  if (ans.place === "inwall") {
    const hasSwitch = active.some((d) => d.jobs.includes("switch"));
    const hasNoRelay = active.some((d) => !d.jobs.includes("switch"));
    const hasBig = active.some((d) => d.jobs.includes("big"));
    const hasCompact = active.some((d) => d.jobs.includes("compact"));
    if (hasSwitch && hasNoRelay) {
      return [
        { id: "switch", icon: "job-switch", hasSub: true },
        { id: "dashboard", icon: "job-dash", hasSub: true },
      ];
    }
    if (hasBig && hasCompact) {
      return [
        { id: "big", icon: "job-big", hasSub: true },
        { id: "compact", icon: "job-switch", hasSub: true },
        { id: "any", icon: "job-dash", hasSub: false },
      ];
    }
    return [];
  }

  if (ans.place === "surface") {
    const hasCal = active.some((d) => d.id === "apolosign-15" || d.id === "apolosign-large");
    const hasMirror = active.some((d) => d.id === "lululemon-mirror");
    const hasIntercom = active.some((d) => d.id === "dahua-vth");
    if ((hasCal || hasMirror) && hasIntercom) {
      const opts: ChoiceOption<JobId>[] = [{ id: "everyday", icon: "job-dash", hasSub: true }];
      if (hasCal) opts.push({ id: "calendar", icon: "job-cal", hasSub: true });
      if (hasMirror) opts.push({ id: "mirror", icon: "job-mirror", hasSub: true });
      opts.push({ id: "intercom", icon: "job-intercom", hasSub: true });
      opts.push({ id: "any", icon: "job-dash", hasSub: false });
      return opts;
    }
    return [];
  }

  if (ans.place === "table") {
    const hasCal = active.some((d) => d.id === "apolosign-15");
    const hasTab = active.some((d) => d.id === "any-android-tablet");
    if (hasCal && hasTab) {
      return [
        { id: "tablet", icon: "job-dash", hasSub: true },
        { id: "calendar", icon: "job-cal", hasSub: true },
        { id: "any", icon: "job-big", hasSub: false },
      ];
    }
  }

  return [];
}

export function nextStep(ans: GuideAnswers): StepId {
  if (!ans.region) return "region";
  if (!ans.place) return "place";
  const { active } = evaluateAll(ans);
  if (active.length === 0) return "done";

  if (ans.place === "inwall") {
    if (!ans.box) return "box";
    const afterBox = evaluateAll(ans).active;
    if (afterBox.length === 0) return "done";
    const needsNeutralCheck = afterBox.some((d) => d.neutral === "yes");
    if (needsNeutralCheck && !ans.neutral) return "neutral";
    const afterNeutral = evaluateAll(ans).active;
    if (afterNeutral.length <= 1) return "done";
    const jobOpts = getJobOptions(ans, afterNeutral);
    if (jobOpts.length >= 2 && !ans.job) return "job";
    return "done";
  }

  if (active.length <= 1) return "done";
  const jobOpts = getJobOptions(ans, active);
  if (jobOpts.length >= 2 && !ans.job) return "job";
  return "done";
}

export type ResolvedCard = { dev: GuideDevice; ev: PositiveEvaluation };

export function getTabletFallback(region?: RegionId): ResolvedCard[] {
  const tab = GUIDE_DEVICES.find((d) => d.id === "any-android-tablet");
  if (!tab) throw new Error("buyingGuide: missing any-android-tablet");
  return [{ dev: tab, ev: buildPositiveVerdict(tab, { region, place: "table" }) }];
}

export type DoneSummary = {
  isInwallFallback: boolean;
  headingKey:
    | "inwallOne"
    | "inwallMany"
    | "inwallUnsure"
    | "intercom"
    | "surfaceOne"
    | "surface"
    | "table"
    | "noNeutral"
    | "auInwall"
    | "noneFit";
  cards: ResolvedCard[];
};

export function resolveDone(ans: GuideAnswers): DoneSummary {
  const { results, active } = evaluateAll(ans);
  const isInwallFallback = active.length === 0 && ans.place === "inwall";

  if (isInwallFallback) {
    const headingKey = ans.neutral === "no" ? "noNeutral" : ans.region === "au" ? "auInwall" : "noneFit";
    return { isInwallFallback: true, headingKey, cards: getTabletFallback(ans.region) };
  }

  const cards: ResolvedCard[] = active
    .map((dev) => ({ dev, ev: results.get(dev.id) as PositiveEvaluation }))
    .sort((a, b) => a.ev.rank - b.ev.rank);

  if (ans.place === "inwall") {
    if (ans.box === "intercom") return { isInwallFallback: false, headingKey: "intercom", cards };
    if (ans.box === "unsure") return { isInwallFallback: false, headingKey: "inwallUnsure", cards };
    return { isInwallFallback: false, headingKey: cards.length === 1 ? "inwallOne" : "inwallMany", cards };
  }
  if (ans.place === "surface") {
    return { isInwallFallback: false, headingKey: cards.length === 1 ? "surfaceOne" : "surface", cards };
  }
  return { isInwallFallback: false, headingKey: "table", cards };
}

export function parseGuideHash(hash: string): GuideAnswers {
  const out: GuideAnswers = {};
  const raw = hash.replace(/^#/, "");
  if (!raw) return out;
  const params = new URLSearchParams(raw);
  const r = params.get(SHORT_KEYS.region);
  if (r && REGION_IDS.has(r)) out.region = r as RegionId;
  const p = params.get(SHORT_KEYS.place);
  if (p && PLACE_IDS.has(p)) out.place = p as PlaceId;
  const b = params.get(SHORT_KEYS.box);
  if (b && BOX_IDS.has(b)) out.box = b as BoxId;
  const n = params.get(SHORT_KEYS.neutral);
  if (n && NEUTRAL_IDS.has(n)) out.neutral = n as NeutralId;
  const j = params.get(SHORT_KEYS.job);
  if (j && JOB_IDS.has(j)) out.job = j as JobId;
  return out;
}

export function serializeGuideHash(ans: GuideAnswers): string {
  const params = new URLSearchParams();
  for (const k of GUIDE_KEYS) {
    const v = ans[k];
    if (v) params.set(SHORT_KEYS[k], v);
  }
  const str = params.toString();
  return str ? `#${str}` : "";
}

/** Overlap-free circle packing keyed strictly on actual cloud width and height. */
export function packCircles(items: readonly GuideDevice[], width: number, height: number): Map<GuideDeviceId, PackedNode> {
  const n = items.length;
  const out = new Map<GuideDeviceId, PackedNode>();
  if (!n || width <= 0 || height <= 0) return out;

  const weights = items.map((d) => Math.pow(Math.max(3.8, Math.min(28, d.size)), 0.32));
  const area = width * height;
  const fillRatio = n <= 2 ? 0.34 : n <= 4 ? 0.42 : n <= 7 ? 0.43 : 0.44;
  const sumW2 = weights.reduce((acc, w) => acc + w * w, 0);
  const k = Math.sqrt((area * fillRatio) / (Math.PI * sumW2));

  const shortSide = Math.min(width, height);
  const pad = Math.max(5, Math.min(10, Math.round(shortSide * 0.025)));
  const maxR = Math.min(n <= 3 ? 72 : 56, shortSide * 0.4);
  const minR = Math.max(17, Math.min(29, shortSide * 0.09));

  const nodes: PackedNode[] = items
    .map((d, idx) => ({
      id: d.id,
      r: Math.max(minR, Math.min(maxR, (weights[idx] ?? 1) * k)),
      x: 0,
      y: 0,
    }))
    .sort((a, b) => b.r - a.r);

  const cx = width / 2;
  const cy = height / 2;
  const golden = 2.39996323;
  const aspect = Math.max(0.75, Math.min(1.65, width / Math.max(1, height)));

  const first = nodes[0];
  const second = nodes[1];
  if (n === 1 && first) {
    first.x = cx;
    first.y = cy;
  } else if (n === 2 && first && second) {
    const gap = first.r + second.r + pad * 2;
    const dx = Math.min(gap / 2, width * 0.28);
    first.x = cx - dx;
    first.y = cy;
    second.x = cx + dx;
    second.y = cy;
  } else {
    nodes.forEach((nd, i) => {
      const dist = i === 0 ? 0 : Math.sqrt(i) * (nd.r * 1.18);
      const ang = i * golden + 0.4;
      nd.x = cx + Math.cos(ang) * dist * Math.sqrt(aspect);
      nd.y = cy + (Math.sin(ang) * dist) / Math.sqrt(aspect);
    });
  }

  const relax = (iters: number, pullStrength: number) => {
    for (let iter = 0; iter < iters; iter++) {
      for (let i = 0; i < n; i++) {
        const a = nodes[i];
        if (!a) continue;
        for (let j = i + 1; j < n; j++) {
          const b = nodes[j];
          if (!b) continue;
          let dx = b.x - a.x;
          let dy = b.y - a.y;
          let dist = Math.hypot(dx, dy);
          const minDist = a.r + b.r + pad;
          if (dist < minDist) {
            if (dist < 0.01) {
              dx = 1;
              dy = 0;
              dist = 1;
            }
            const push = (minDist - dist) * 0.54;
            const ux = dx / dist;
            const uy = dy / dist;
            a.x -= ux * push;
            a.y -= uy * push;
            b.x += ux * push;
            b.y += uy * push;
          }
        }
      }
      const pull = iter < iters * 0.6 ? pullStrength : pullStrength * 0.4;
      for (const nd of nodes) {
        nd.x += (cx - nd.x) * pull;
        nd.y += (cy - nd.y) * pull * aspect;
        const m = nd.r + 3;
        nd.x = Math.max(m, Math.min(width - m, nd.x));
        nd.y = Math.max(m, Math.min(height - m, nd.y));
      }
    }
  };

  const worstOverlap = () => {
    let worst = 0;
    for (let i = 0; i < n; i++) {
      const a = nodes[i];
      if (!a) continue;
      for (let j = i + 1; j < n; j++) {
        const b = nodes[j];
        if (!b) continue;
        const d = Math.hypot(b.x - a.x, b.y - a.y);
        worst = Math.max(worst, a.r + b.r + 2 - d);
      }
    }
    return worst;
  };

  relax(90, 0.05);
  for (let pass = 0; pass < 10 && worstOverlap() > 0.5; pass++) {
    for (const nd of nodes) nd.r = Math.max(14, nd.r * 0.88);
    relax(60, 0.03);
  }

  for (const nd of nodes) out.set(nd.id, nd);
  return out;
}
