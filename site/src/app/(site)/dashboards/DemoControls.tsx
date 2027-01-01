import { useEffect, useRef } from "react";
import { useT } from "@/i18n/client";
import { display, setBrightness, toggle, update, type Control, type Example, type States } from "./sampleHome";
import { SymbolIcon, Target, type Act } from "./DemoPicture";
import s from "./Demo.module.css";

type Panel = { states: States; change: (next: States) => void };
const tracks = ["Low Water", "Pine Trees", "Night Ferry"];

function Player({ id, states, change }: Panel & { id: string }) {
  const { state, attributes } = states[id];
  const title = String(attributes.media_title);
  function skip(delta: number) {
    const track = (tracks.indexOf(title) + delta + tracks.length) % tracks.length;
    change(update(states, id, "playing", { media_title: tracks[track], media_position: 0 }));
  }
  return (
    <div className={s.keys}>
      <button type="button" aria-label="Previous track" onClick={() => skip(-1)}>Ⅰ◀</button>
      <button type="button" aria-label={state === "playing" ? "Pause music" : "Play music"}
        onClick={() => change(toggle(states, id))}>{state === "playing" ? "Ⅱ" : "▶"}</button>
      <button type="button" aria-label="Next track" onClick={() => skip(1)}>▶Ⅰ</button>
    </div>
  );
}

function Trend() {
  return (
    <svg className={s.trend} viewBox="0 0 300 44" preserveAspectRatio="none" aria-hidden="true">
      <path d="M0 20Q12 17 18 22T36 26 52 16 70 10 89 8 102 5 121 7 140 5 167 12 188 21 210 28 226 32 246 26 270 21 300 15"
        fill="none" stroke="currentColor" strokeWidth="3" />
    </svg>
  );
}

export function TileControls({ tiles, states, change }: Panel & { tiles: Control[] }) {
  return (
    <div className={s.tiles}>
      {tiles.map(({ entity: id, name }) => {
        const domain = id.split(".")[0];
        const current = states[id];
        const attrs = current.attributes;
        const heat = domain === "climate";
        const temp = Number(attrs.temperature);
        const media = domain === "media_player";
        const cover = domain === "cover";
        const step = (by: number) => change(update(states, id, current.state, {
          temperature: Math.min(Number(attrs.max_temp), Math.max(Number(attrs.min_temp), temp + by * Number(attrs.target_temp_step))),
        }));
        return (
          <div className={s.tile} key={id}>
            <div className={s.reading}>
              <SymbolIcon name={heat ? "heat" : media ? "music" : cover ? "blind" : "power"} />
              <div>
                <strong>{name ?? String(attrs.friendly_name)}</strong>
                <small>{heat ? `Heat · ${attrs.current_temperature} °C` : media && current.state === "playing" ? String(attrs.media_title) : display(current)}</small>
              </div>
            </div>
            {heat ? (
              <div className={s.keys}>
                <button type="button" aria-label="Cooler" onClick={() => step(-1)}>−</button>
                <span>{temp.toFixed(1)} °C</span>
                <button type="button" aria-label="Warmer" onClick={() => step(1)}>+</button>
              </div>
            ) : media ? <Player id={id} states={states} change={change} /> : cover ? (
              <div className={s.keys}>
                <button type="button" aria-label="Open blinds" disabled={current.state === "open"} onClick={() => change(toggle(states, id))}>↑</button>
                <button type="button" aria-label="Close blinds" disabled={current.state === "closed"} onClick={() => change(toggle(states, id))}>↓</button>
              </div>
            ) : domain === "fan" ? (
              <button type="button" aria-pressed={current.state === "on"} onClick={() => change(toggle(states, id))}>{display(current)}</button>
            ) : <Trend />}
          </div>
        );
      })}
    </div>
  );
}

export function LakeControls({ lake, phone, states, change, act }: Panel & { lake: NonNullable<Example["lake"]>; phone: boolean; act: Act }) {
  const { rooms, readings, moods, player, door, warmth } = lake;
  const music = states[player.entity];
  return (
    <>
      {phone && (
        <>
          <div className={s.roomKeys}>
            {rooms.map(room => (
              <Target key={room.entity} layer={{ ...room, title: room.name }} states={states} act={act}>
                <SymbolIcon name={room.icon!} />{room.name}
              </Target>
            ))}
          </div>
          <div className={s.temperatures}>
            {readings.map(({ entity, name }) => <div key={entity}>{name}<br />{display(states[entity])}</div>)}
          </div>
        </>
      )}
      <div className={s.console}>
        <div className={s.warmth}>
          <small>{warmth.name}</small>
          {display(states[warmth.entity])}
          <Trend />
        </div>
        <div className={s.moods}>
          {moods.map(({ entity, name, icon, tap_action }) => (
            <button key={name} type="button" aria-pressed={states[entity].state === name} onClick={() => act(entity, tap_action!)}>
              <SymbolIcon name={icon!} />{name}
            </button>
          ))}
        </div>
        <div className={s.den}>
          <div>
            <div><strong>{String(music.attributes.friendly_name)}</strong><small>{String(music.attributes.media_title)}</small></div>
            <Player id={player.entity} states={states} change={change} />
          </div>
          <button type="button" onClick={() => act(door.entity, door.tap_action!)}>
            <SymbolIcon name={states[door.entity].state === "locked" ? "lock" : "unlocked"} /> {door.name}
            <small>{display(states[door.entity])}</small>
          </button>
        </div>
      </div>
    </>
  );
}

export function DemoDetails({ id, states, change, close }: Panel & { id: string; close: () => void }) {
  const ref = useRef<HTMLDialogElement>(null);
  const t = useT();
  const entity = states[id];
  const light = id.startsWith("light.");
  useEffect(() => {
    const dialog = ref.current!;
    dialog.showModal();
    return () => dialog.close();
  }, []);
  // The name and state above are the sample home's, in English like its dashboard; what a press does is in the page's language.
  const verbs: Record<string, string> = {
    cleaning: "dock", docked: "clean", playing: "pauseMusic", paused: "playMusic",
    locked: "unlock", unlocked: "lock", heat: "turnOff", on: "turnOff", off: "turnOn",
    open: "closeBlind", closed: "openBlind",
  };
  const brightness = entity.state === "on" ? Math.round(Number(entity.attributes.brightness ?? 255) / 2.55) : 0;
  const verb = id === "binary_sensor.patio_door" ? (entity.state === "on" ? "closeDoor" : "openDoor")
    : id.startsWith("vacuum.") && entity.state === "paused" ? "clean" : verbs[entity.state];
  return (
    <dialog ref={ref} aria-labelledby="device-name" className={s.details} onCancel={close}
      onClick={event => { if (event.target === event.currentTarget) close(); }}>
      <div>
        <div className={s.options}>
          <strong id="device-name" lang="en">{String(entity.attributes.friendly_name)} · {display(entity)}</strong>
          <button type="button" onClick={close} aria-label={t("gallery.demo.close")}>✕</button>
        </div>
        {light && <label>{t("gallery.demo.brightness", { percent: brightness })}
          <input type="range" min="0" max="100" value={brightness} onChange={e => change(setBrightness(states, id, Number(e.target.value)))} />
        </label>}
        {id === "sensor.price" && <p>{states["sensor.price_range"].state} öre</p>}
        {id === "sensor.outdoor_temperature" && (
          <p>{[states["sensor.weather_summary"], states["sensor.weather_range"], states["sensor.sky_short"]]
            .filter(Boolean).map(sensor => sensor.state).join(" · ")}</p>
        )}
        {verb && <button type="button" onClick={() => { change(toggle(states, id)); close(); }}>{t(`gallery.demo.do.${verb}`)}</button>}
        <small>{t("gallery.demo.local")}</small>
      </div>
    </dialog>
  );
}
