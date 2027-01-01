// Kiln's illustrated instructions, from design/recovery.json or the frame's USB setup steps.
export type Mm = [number, number];
export interface Rect { kind: string; at: Mm; size: Mm }
/** `[x, y]` on the back, or `[x, y, z]` in a side face the drawing shows (`x = w` or `y = h`), `z` mm down from the back. */
export type Screw = [x: number, y: number, z?: number];
/** A side face the drawing shows: `right` is `x = w`, `bottom` is `y = h`. */
export type Shown = 'right' | 'bottom';

type UartSignal = 'TX' | 'RX' | 'GND';

/** Clear 2D pinout reference card for multi-pin headers where bridging the wrong pins could hit power (+5V). */
export interface BridgeHeader {
  orientation: string;
  resistor?: string;
  rows: readonly (readonly string[])[];
  connect: [[number, number], [number, number]];
  avoid?: readonly string[];
  warning?: string;
}

/** Actions on a case, touchscreen or computer. Cover and plug apply to both exposed boards and rear ports. */
export type GuideStep = 'screws' | 'cover' | 'cord' | 'uart' | 'hold' | 'plug' | 'power'
  | 'corner' | 'menu' | 'pick' | 'trust' | 'allow';

export interface RecoveryData {
  frame: string;
  name: string;
  body: { w: number; h: number; thickness: number; radius?: number };
  cover?: { screws: Screw[]; features: Rect[] };
  /**
   * A stand fixed to a side face by the side screws in that face. It comes off once they're out.
   * `depth`: a bar on that face, mm out from it, if it has one. `tube`: a U of tube from that face (or the
   * bar's ends), `inset` mm in from the corners and `z` mm down from the back, out to `reach` mm from the
   * face, its corners bent to `bend` mm; `closed` adds the tube's top bar along the face, which its screws
   * go through.
   */
  stand?: { edge: Shown; depth?: number; tube?: { reach: number; inset: number; z: number; diameter: number; bend: number; closed?: boolean } };
  board?: (Rect | { kind: 'window'; at: Mm; r: number } | { kind: 'button' | 'pad'; at: Mm })[];
  /** For a bridge, hold the two named pads at `at` and `to` together. The player draws both. */
  button?: { at: Mm; what: string; bridge?: { to: Mm; labels: [string, string]; resistor?: string; header?: BridgeHeader } };
  /** Three board signals in increasing x order, centred at `at` on 2.54 mm pitch. Voltage is the adapter's logic level in volts. */
  uart?: {
    at: Mm;
    pins: [UartSignal, UartSignal, UartSignal];
    /** Adjacent supply pad and nearby unused row, for orientation only. */
    supply?: 'before' | 'after';
    /** Which pad is square on the PCB (Pin 1 orientation landmark). */
    square?: 'supply' | UartSignal;
    adjacent?: { offset: number; label: string };
    label: string;
    voltage: number;
    what: string;
  };
  /** An internal socket sits `inset` mm from an edge. A rear socket is identified by the part it sits in. */
  port?: { edge: 'top' | 'bottom' | 'left' | 'right'; at: number; kind: string; inset?: number }
    | { edge: 'back'; at: 'handle' | 'speaker' | 'pedestal'; kind: 'usb-c' };
  /** Visible labels for steps on the device and in the computer's USB chooser. */
  screen?: { short: string; settings: string; page: string; tap: string; undoSettings: string };
  /** A power socket under the back at `at`, its cord running out toward a side face. The `cord` move plugs it in. */
  cord?: { at: Mm; toward: Shown; kind: string };
  /** A power switch in a side face, `at` mm along it. The `power` move flips it on. */
  power?: { edge: Shown; at: number; kind: string };
  steps: GuideStep[];
  ready?: { seconds: number; says: string };
  labels?: Partial<Record<string, string>>;
}

