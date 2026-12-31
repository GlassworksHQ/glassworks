"use client";

import { useEffect, useRef, useState, useSyncExternalStore } from "react";
import { useT } from "@/i18n/client";
import { DemoDetails, LakeControls, TileControls } from "./DemoControls";
import { DemoPicture, SymbolIcon, type Act } from "./DemoPicture";
import { sceneStates, setBrightness, toggle, type Example, type States } from "./sampleHome";
import s from "./Demo.module.css";

const reduceMotion = "(prefers-reduced-motion: reduce)";
function watchMotion(change: () => void) {
  const media = window.matchMedia(reduceMotion);
  media.addEventListener("change", change);
  return () => media.removeEventListener("change", change);
}

function preset(example: Example, index: number) {
  const scene = example.scenes[index];
  return { index, states: sceneStates(example.states, scene), view: scene.view, dark: scene.dark };
}

export function DashboardDemo({ example }: { example: Example }) {
  const t = useT();
  const { slug, scenes, views, lake } = example;
  const root = `/dashboards/examples/${slug}`;
  const [home, setHome] = useState(() => preset(example, 0));
  const { states, index, view, dark } = home;
  const [playing, setPlaying] = useState(false);
  const [device, setDevice] = useState<"phone" | "tablet">("phone");
  const [details, setDetails] = useState<string | null>(null);
  const reduced = useSyncExternalStore(watchMotion, () => window.matchMedia(reduceMotion).matches, () => true);
  const [animate, setAnimate] = useState<boolean>();
  const motion = animate ?? !reduced;
  const touch = useRef<{ x: number; y: number } | null>(null);

  useEffect(() => {
    if (!playing) return;
    const id = window.setTimeout(() => setHome(preset(example, (index + 1) % scenes.length)), 4500);
    return () => window.clearTimeout(id);
  }, [playing, index, example, scenes.length]);

  function select(i: number) {
    setPlaying(false);
    setHome(preset(example, (i + scenes.length) % scenes.length));
  }
  function change(next: States) {
    setPlaying(false);
    setHome({ ...home, states: next });
  }

  const act: Act = (entity, action) => {
    setPlaying(false);
    if (action.action === "navigate" && action.navigation_path && views[action.navigation_path]) {
      setHome({ ...home, view: action.navigation_path });
    } else if (action.action === "more-info") {
      setDetails(entity);
    } else if (action.action === "toggle") {
      change(toggle(states, entity));
    } else if (action.perform_action === "light.turn_on") {
      const id = action.target!.entity_id;
      const before = states[id].state === "on" ? Math.round(Number(states[id].attributes.brightness) / 2.55) : 0;
      change(setBrightness(states, id, before + action.data!.brightness_step_pct!));
    } else if (action.perform_action === "input_select.select_option") {
      // The fictional home pairs each mood with sample states. The downloaded dropdown doesn't set real lights.
      const mood = scenes.findIndex(scene => scene.id === action.data?.option?.toLowerCase());
      if (mood !== -1) select(mood);
    }
  };

  function screen(kind: "phone" | "tablet") {
    const layout = views[view][kind];
    const phone = kind === "phone";
    return (
      <div className={s[kind]} data-selected={kind === device} role="group" aria-label={t(`gallery.demo.${kind}`)}>
        <div className={s.surface} data-example={slug} data-dark={dark} lang="en">
          <DemoPicture {...{ root, layout, states, dark, phone, motion, act }} />
          {layout.tiles.length > 0 && <TileControls tiles={layout.tiles} states={states} change={change} />}
          {lake && <LakeControls {...{ lake, phone, states, change, act }} />}
        </div>
      </div>
    );
  }

  const label = (i: number) => t(`gallery.demo.scene.${scenes[i].id}`);
  function button(name: string, onClick: () => void, pressed?: boolean) {
    const text = t(`gallery.demo.${name}`);
    return (
      <button type="button" aria-pressed={pressed} aria-label={text} title={text} onClick={onClick}>
        <SymbolIcon name={name} /><span>{text}</span>
      </button>
    );
  }
  return (
    <div className={s.demo}>
      <div className={s.options}>
        <div className={s.buttons} role="group" aria-label={t("gallery.demo.scenes")}
          onKeyDown={e => {
            if (e.key !== "ArrowLeft" && e.key !== "ArrowRight") return;
            e.preventDefault();
            const next = (index + (e.key === "ArrowLeft" ? -1 : 1) + scenes.length) % scenes.length;
            select(next);
            e.currentTarget.querySelectorAll("button")[next]?.focus();
          }}>
          {scenes.map((scene, i) =>
            <button key={scene.id} type="button" aria-pressed={i === index} onClick={() => select(i)}>{label(i)}</button>
          )}
        </div>
        <div className={s.actions}>
          {button(playing ? "pause" : "play", () => setPlaying(!playing))}
          {button("reset", () => select(index))}
          {button("dark", () => {
            setPlaying(false);
            setHome({ ...home, dark: !dark });
          }, dark)}
          {slug !== "rooms" && button("motion", () => setAnimate(!motion), motion)}
        </div>
        <div className={s.switcher}>
          {button("phone", () => setDevice("phone"), device === "phone")}
          {button("tablet", () => setDevice("tablet"), device === "tablet")}
        </div>
      </div>
      <p className={s.hint}>{t(`gallery.demo.hint.${slug}`)}</p>
      <div className={s.screens}
        onTouchStart={e => {
          const finger = e.touches[0];
          touch.current = e.touches.length === 1 ? { x: finger.clientX, y: finger.clientY } : null;
        }}
        onTouchCancel={() => { touch.current = null; }}
        onTouchEnd={e => {
          if (!touch.current) return;
          const dx = e.changedTouches[0].clientX - touch.current.x;
          const dy = e.changedTouches[0].clientY - touch.current.y;
          touch.current = null;
          if (Math.abs(dx) > 55 && Math.abs(dx) > Math.abs(dy) * 2) select(index + (dx < 0 ? 1 : -1));
        }}>
        {screen("phone")}
        {screen("tablet")}
      </div>
      <div className={s.captures}>
        <span aria-live={playing ? "off" : "polite"}>{t("gallery.demo.captures", { scene: label(index) })}</span>
        {(["phone", "tablet"] as const).map(kind => (
          <a key={kind} href={`${root}/demo/${scenes[index].id}-${kind}.jpg`}>{t(`gallery.demo.${kind}`)} ↗</a>
        ))}
      </div>
      {details && <DemoDetails id={details} states={states} change={change} close={() => setDetails(null)} />}
    </div>
  );
}
