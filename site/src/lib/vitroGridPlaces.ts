// Where a layout-card grid puts its cards: the engine's GridPlaces.kt, case for case (layout-grid-cases.json has Chromium's
// answers). Lines come from a card's `view_layout`, whose keys layout-card sets one after another; the placement is CSS Grid's
// sparse one, row by row (§8.3, §8.5).

type Obj = Record<string, unknown>;
type Span = { span: number };
/** null is `auto`, a text an area's name. */
type Line = number | Span | string | null;

export interface GridPlace {
  rowStart: Line;
  rowEnd: Line;
  columnStart: Line;
  columnEnd: Line;
  /** Whether the card fills its place across; if not it's as wide as its content. */
  fills: boolean;
}

/** Gecko and Chromium keep a grid's lines within this many of the first and the last (§5.4). */
const MAX_LINE = 10_000;
const clamp = (n: number) => Math.max(-MAX_LINE, Math.min(MAX_LINE, n));

function line(text: string): Line {
  const t = text.trim();
  if (t === "" || t.toLowerCase() === "auto") return null;
  if (/^[+-]?0*[1-9][0-9]*$/.test(t)) return clamp(Number(t));
  const span = /^span\s+0*([1-9][0-9]*)$/i.exec(t);
  return span ? { span: clamp(Number(span[1])) } : t;
}

const area = (l: Line) => (typeof l === "string" ? l : null);

/** The place a card's `view_layout` asks for. */
export function gridPlace(viewLayout: unknown): GridPlace {
  const p: GridPlace = { rowStart: null, rowEnd: null, columnStart: null, columnEnd: null, fills: true };
  if (typeof viewLayout !== "object" || viewLayout === null || Array.isArray(viewLayout)) return p;
  for (const [key, value] of Object.entries(viewLayout as Obj)) {
    const text = value === null || value === undefined ? "" : String(value);
    if (key === "place-self") p.fills = ["", "auto", "normal", "stretch"].includes(text.trim().toLowerCase().split(/\s+/).at(-1) ?? "");
    const parts = text.split("/").map(line);
    // One that's left out is the area of the one it goes with, or auto.
    const at = (i: number, same: Line) => (i < parts.length ? parts[i] : area(same));
    if (key === "grid-area") {
      p.rowStart = parts[0];
      p.columnStart = at(1, parts[0]);
      p.rowEnd = at(2, parts[0]);
      p.columnEnd = at(3, p.columnStart);
    } else if (key === "grid-row") [p.rowStart, p.rowEnd] = [parts[0], at(1, parts[0])];
    else if (key === "grid-column") [p.columnStart, p.columnEnd] = [parts[0], at(1, parts[0])];
    else if (key === "grid-row-start") p.rowStart = parts[0];
    else if (key === "grid-row-end") p.rowEnd = parts[0];
    else if (key === "grid-column-start") p.columnStart = parts[0];
    else if (key === "grid-column-end") p.columnEnd = parts[0];
  }
  return p;
}

/** The first track (null: any) and how many. */
type Extent = [number | null, number];
type Areas = Map<string, [number, number]>;

function extent(start: Line, end: Line, tracks: number, areas: Areas): Extent {
  const span = (l: Line) => (typeof l === "object" && l !== null ? l.span : 1);
  // A name no area has is that of every line past the template.
  const index = (l: Line, side: 0 | 1): number | null =>
    typeof l === "number" ? (l > 0 ? l - 1 : tracks + 1 + l) : typeof l === "string" ? (areas.get(l)?.[side] ?? tracks + 1) : null;
  const last = MAX_LINE - 1;
  const from = index(start, 0);
  const to = index(end, 1);
  if (from === null) return to === null ? [null, span(typeof start === "object" && start !== null ? start : end)] : [Math.min(to, last) - span(start), span(start)];
  const a = Math.min(from, last);
  const b = Math.min(to ?? a + span(end), last);
  if (a === b) return [a === last ? a - 1 : a, 1];
  return [Math.min(a, b), Math.abs(b - a)];
}

/** [first row, first column, end row, end column], from the grid's first track. */
export type GridCells = [number, number, number, number];

export interface GridPlaced {
  cells: GridCells[];
  rows: number;
  columns: number;
  /** The columns before the template. */
  columnShift: number;
}

/** Places cards in a grid whose template has `columns` and `rows` tracks and `areas` (rows of names, "." for none). */
export function placeInGrid(areas: string[][] | null, columns: number, rows: number, places: GridPlace[]): GridPlaced {
  const tracks = Math.max(columns, areas?.[0]?.length ?? 0);
  const lines = Math.max(rows, areas?.length ?? 0);
  const areaRows: Areas = new Map();
  const areaColumns: Areas = new Map();
  const widen = (m: Areas, name: string, i: number) => {
    const had = m.get(name);
    m.set(name, had ? [Math.min(had[0], i), Math.max(had[1], i + 1)] : [i, i + 1]);
  };
  areas?.forEach((row, r) => row.forEach((name, c) => {
    if (/^\.+$/.test(name)) return;
    widen(areaRows, name, r);
    widen(areaColumns, name, c);
  }));
  const raw = places.map((p) => ({ row: extent(p.rowStart, p.rowEnd, lines, areaRows), column: extent(p.columnStart, p.columnEnd, tracks, areaColumns) }));
  const rowShift = -Math.min(0, ...raw.map((a) => a.row[0] ?? 0));
  const columnShift = -Math.min(0, ...raw.map((a) => a.column[0] ?? 0));
  const shifted = ([first, n]: Extent, by: number): Extent => [first === null ? null : first + by, n];
  const asked = raw.map((a) => ({ row: shifted(a.row, rowShift), column: shifted(a.column, columnShift) }));
  const cells: (GridCells | undefined)[] = places.map(() => undefined);
  const over = (row: number, rowSpan: number, column: number, columnSpan: number) =>
    cells.find((c) => c && row < c[2] && row + rowSpan > c[0] && column < c[3] && column + columnSpan > c[1]);
  const put = (i: number, row: number, column: number) => {
    const r = Math.min(row, rowShift + MAX_LINE - 2);
    cells[i] = [r, column, r + asked[i].row[1], column + asked[i].column[1]];
  };
  asked.forEach((a, i) => {
    if (a.row[0] !== null && a.column[0] !== null) put(i, a.row[0], a.column[0]);
  });
  // The cards with a row of their own, each after the last one of that row.
  const after = new Map<number, number>();
  asked.forEach((a, i) => {
    if (a.row[0] === null || a.column[0] !== null) return;
    let column = after.get(a.row[0]) ?? 0;
    for (let hit; (hit = over(a.row[0], a.row[1], column, a.column[1])); ) column = hit[3];
    put(i, a.row[0], column);
    after.set(a.row[0], column + a.column[1]);
  });
  const width = Math.max(1, tracks + columnShift, ...cells.map((c) => c?.[3] ?? 0), ...asked.map((a) => (a.column[0] ?? 0) + a.column[1]));
  // The rest, row by row, never back.
  let row = 0;
  let column = 0;
  asked.forEach((a, i) => {
    if (cells[i]) return;
    const [own, wide] = a.column;
    if (own !== null) {
      if (own < column) row++;
      column = own;
      for (let hit; (hit = over(row, a.row[1], column, wide)); ) row = hit[2];
    } else {
      for (;;) {
        if (column + wide > width) {
          row++;
          column = 0;
        }
        const hit = over(row, a.row[1], column, wide);
        if (!hit) break;
        column = hit[3];
      }
    }
    put(i, row, column);
    column += wide;
  });
  const placed = cells as GridCells[];
  return { cells: placed, rows: Math.max(1, lines + rowShift, ...placed.map((c) => c[2])), columns: width, columnShift };
}
