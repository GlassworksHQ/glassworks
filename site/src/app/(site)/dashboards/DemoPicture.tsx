import Image from "next/image";
import { Fragment, useRef, type CSSProperties, type ReactNode } from "react";
import { display, matches, type Action, type Layer, type Layout, type States } from "./sampleHome";
import s from "./Demo.module.css";

export type Act = (id: string, action: Action) => void;
type PictureProps = {
  root: string;
  layout: Layout;
  states: States;
  dark: boolean;
  phone: boolean;
  motion: boolean;
  act: Act;
};

export function SymbolIcon({ name }: { name: string }) {
  const paths: Record<string, string> = {
    "mdi:arrow-left": "M20 12H4m7-7-7 7 7 7",
    "mdi:chevron-right": "M9 5l7 7-7 7",
    play: "M6 3v18l14-9Z",
    pause: "M8 4v16m8-16v16",
    reset: "M3 4v6h6m-6 0a9 9 0 1 1 1 7",
    dark: "M21 14a9 9 0 0 1-11-11 9 9 0 1 0 11 11Z",
    motion: "M3 7h10M2 12h7m-4 5h8m2-10 5 5-5 5",
    phone: "M7 2h10q1 0 1 1v18q0 1-1 1H7q-1 0-1-1V3q0-1 1-1ZM11 19h2",
    tablet: "M3 5h18q1 0 1 1v12q0 1-1 1H3q-1 0-1-1V6q0-1 1-1ZM19 11v2",
    "mdi:lightbulb-outline": "M9 18h6m-5 3h4M9 15c0-3-3-3-3-7A6 6 0 0 1 18 8c0 4-3 4-3 7Z",
    "mdi:lightbulb-on-outline": "M9 18h6m-5 3h4M9 15c0-2-2-3-2-6a5 5 0 1 1 10 0c0 3-2 4-2 6ZM2 9h2m16 0h2M4 3l1 1m14 0 1-1M3 15l2-1m14 0 2 1",
    "mdi:weather-sunset": "M2 16h20M6 20h12M6 15a6 6 0 0 1 12 0M12 2v3M3 6l2 2m16-2-2 2",
    "mdi:silverware-fork-knife": "M4 2v6q0 3 3 3t3-3V2M7 2v20m12 0V2q-5 3-5 11h5",
    "mdi:movie-open": "M3 10h18v11H3ZM3 10 2 5l18-4 1 4ZM7 4l3 4m3-5 3 4",
    "mdi:weather-night": "M20 16A9 9 0 0 1 8 4a9 9 0 1 0 12 12ZM17 2v6m-3-3h6",
    "mdi:fireplace": "M2 4h20M3 20h18M5 5v14M19 5v14M12 18c-5-2-1-6 0-9 2 2 6 7 0 9Z",
    "mdi:pot-steam-outline": "M5 11h14v9H5ZM3 11h18M10 7h4M8 3l1 1m6-1-1 1",
    "mdi:sofa-outline": "M5 12V6q0-2 2-2h10q2 0 2 2v6M7 13v-1a2.5 2.5 0 0 0-5 0v6h20v-6a2.5 2.5 0 0 0-5 0v1ZM5 18v2m14-2v2",
    "mdi:piano": "M3 4h18v16H3ZM8 4v16m8-16v16M7 4v9h2V4M15 4v9h2V4",
    "mdi:bed-king-outline": "M2 20v-7h20v7M4 13V6h16v7M12 6v7M2 17h20",
    "mdi:desk": "M2 6h20M4 7v13M20 7v13M14 7v7h6",
    heat: "M12 22C0 20 6 9 9 7l1 5c4-3 4-7 3-10 10 9 10 18-1 20Z",
    music: "M9 17V6l11-3v12M9 9l11-3M9 17a3 3 0 1 0-6 0 3 3 0 1 0 6 0Zm11-2a3 3 0 1 0-6 0 3 3 0 1 0 6 0Z",
    blind: "M4 3h16v18H4ZM5 7h14M5 11h14M5 15h14",
    lock: "M5 10h14v11H5ZM8 10V7a4 4 0 1 1 8 0v3m-4 5v2",
    unlocked: "M5 10h14v11H5ZM16 10V7a4 4 0 1 0-8 0m4 8v2",
    power: "M13 2 4 14h7l-1 8 10-13h-8Z",
  };
  return <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.9" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d={paths[name]} /></svg>;
}

const unit = (size: string | number | undefined) => size ? `calc(${parseFloat(String(size))} * var(--u))` : undefined;

export function Target({ layer, style, act, states, children }: {
  layer: Pick<Layer, "title" | "entity" | "tap_action" | "hold_action">;
  style?: CSSProperties; act: Act; states: States; children: ReactNode;
}) {
  const down = useRef(0);
  const { tap_action: tap, hold_action: hold, entity = "" } = layer;
  const title = layer.title ?? String(states[entity]?.attributes.friendly_name ?? entity);
  const state = states[entity]?.state;
  return (
    <button
      className={style && s.layer} type="button" style={style} title={title} aria-label={title}
      aria-pressed={tap?.action === "toggle" ? state === "on" || state === "closed" : undefined}
      aria-haspopup={tap?.action === "more-info" ? "dialog" : undefined}
      data-heating={state === "heat" || undefined}
      onPointerDown={event => { down.current = event.timeStamp; }}
      onContextMenu={event => {
        if (hold?.action !== "more-info") return;
        event.preventDefault();
        down.current = -1;
        act(entity, hold);
      }}
      onClick={event => {
        if (!tap || (event.detail > 0 && down.current === -1)) return;
        const held = event.shiftKey || (event.detail > 0 && down.current > 0 && event.timeStamp - down.current > 480);
        act(entity, held && hold?.action === "more-info" ? hold : tap);
      }}
    >{children}</button>
  );
}

const stillImages: Record<string, string> = {
  "/local/dollhouse/fan.webp": "/local/dollhouse/fan-still.webp",
  "/local/dollhouse/cleaning.webp": "/local/dollhouse/cleaning-still.webp",
  "/local/lakehouse/smoke-sunset.webp": "/local/lakehouse/smoke-sunset-still.webp",
  "/local/lakehouse/smoke.webp": "/local/lakehouse/smoke.png",
};

function stillImage(src: string) {
  if (src.startsWith("/local/loft/") && /-(vacuum-trail|fan-blades)-/.test(src)) {
    return src.replace(/\.webp$/, "-still.webp");
  }
  return stillImages[src] ?? src;
}

/** The actual positions, action targets, conditions and illustrations in the downloadable picture-elements card. */
export function DemoPicture({ root, layout, states, dark, phone, motion, act }: PictureProps) {
  const file = (src: string) => root + src.replace(/^\/local\//, "/www/");
  function draw(layers: Layer[]): ReactNode {
    return layers.map((layer, i) => {
      if (layer.type === "conditional") {
        return matches(layer.conditions!, states, phone) ? <Fragment key={i}>{draw(layer.elements!)}</Fragment> : null;
      }
      const entity = states[layer.entity ?? ""];
      const pos = layer.style;
      const style: CSSProperties = {
        left: pos.left, top: pos.top, width: pos.width,
        transform: String(pos.transform ?? "translate(-50%, -50%)"),
        fontSize: unit(pos["font-size"] ?? pos["--mdc-icon-size"]),
        fontWeight: pos["font-weight"], color: pos.color as string,
        textShadow: pos["text-shadow"] as string, opacity: pos.opacity,
      };
      let body: ReactNode;
      if (layer.type === "image") {
        const src = layer.state_image?.[entity?.state] ?? (dark ? layer.dark_mode_image : undefined) ?? layer.image!;
        const image = motion ? src : stillImage(src);
        style.aspectRatio = layer.aspect_ratio?.replace(":", " / ");
        if (!/\/(?:none|clear)\.png$/.test(image)) style.backgroundImage = `url("${file(image)}")`;
      } else if (layer.type === "state-label") {
        style.padding = unit(8);
        body = (layer.prefix ?? "") + (layer.attribute ? entity.attributes[layer.attribute] : display(entity)) + (layer.suffix ?? "");
      } else {
        body = <SymbolIcon name={layer.icon!} />;
      }
      if (!layer.tap_action || layer.tap_action.action === "none") {
        return <span key={i} className={s.layer} style={style}>{body}</span>;
      }
      return <Target key={i} layer={layer} style={style} act={act} states={states}>{body}</Target>;
    });
  }
  return (
    <div className={s.picture}>
      <Image unoptimized loading="eager" src={file(layout.image)} width={layout.width} height={layout.height} alt="" draggable={false} />
      {draw(layout.elements)}
    </div>
  );
}
