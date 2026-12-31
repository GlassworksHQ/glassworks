// Where Chromium puts the cards of a layout-card grid: the cases of layout-grid-cases.json (GridPlacesTest, LayoutCardPlacesTest, the site's
// vitroGridPlaces.test.ts and tools/test/test_audit_vitro_dashboard.py), for `view_layout` and the gaps as layout-card 2.4.7
// sets them (src/layouts/grid.ts: `setProperty`, key by key, in the config's order).
//
//   node tools/vitro-parity/grid-oracle.mjs          write the file
//   node tools/vitro-parity/grid-oracle.mjs --check  exit 1 when Chromium says something else
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { launch } from './lib/browser.mjs';

process.chdir(fileURLToPath(new URL('../../engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/', import.meta.url)));

/** Cards by their `view_layout` in a grid of `cols` × `rows` tracks, or with `areas`: which cells each is in. */
const PLACES = [
  { what: 'a column past the template', cols: 3, cards: [{ 'grid-column': 5 }, {}, {}, {}, {}] },
  { what: 'a span wider than the template', cols: 2, cards: [{}, { 'grid-column': 'span 3' }, {}, {}] },
  { what: 'columns by their lines', cols: 3, cards: [{ 'grid-column-start': 2, 'grid-column-end': 4 }, {}, { 'grid-column-start': 3 }, { 'grid-column-end': 3 }, {}] },
  { what: 'an end alone, a span to an end, a start and a span', cols: 4, cards: [{ 'grid-column-end': 4 }, { 'grid-column': 'span 2 / 4' }, { 'grid-column': '2 / span 2' }, { 'grid-column': 'auto / span 2' }] },
  { what: 'an end at the first line reaches before the template', cols: 2, cards: [{}, { 'grid-column-end': 1 }, {}, {}] },
  { what: 'negative lines', cols: 3, cards: [{ 'grid-column': '-3 / -1' }, { 'grid-column': -1 }, { 'grid-column': '1 / -2' }, {}] },
  { what: 'negative lines before the template', cols: 2, cards: [{ 'grid-column': -5 }, {}, {}, { 'grid-column': 1 }] },
  { what: 'zeros before a number', cols: 3, cards: [{ 'grid-column': '+0000000000002' }, { 'grid-column': '-0000000000002' }, { 'grid-column': 'span 0000000000002' }, {}] },
  { what: 'negative rows count the template alone', cols: 2, rows: 2, cards: [{ 'grid-row': '1 / -1' }, { 'grid-row': -1 }, {}, {}, {}] },
  { what: 'lines the wrong way round, and the same line twice', cols: 3, cards: [{ 'grid-column': '3 / 1' }, { 'grid-column': '2 / 2' }, { 'grid-row': '3 / 1' }] },
  { what: 'rows alone come before the others', cols: 2, cards: [{}, { 'grid-row': 1 }, {}, { 'grid-row': 1 }, {}] },
  { what: 'more cards in a row than columns', cols: 2, cards: [{ 'grid-row': 1 }, { 'grid-row': 1 }, { 'grid-row': 1 }, {}, {}] },
  { what: 'a row goes on after its last card', cols: 3, cards: [{ 'grid-row': 2 }, { 'grid-row': '1 / 3' }, { 'grid-row': 1 }, { 'grid-row': 2 }] },
  { what: 'rows of two', cols: 2, cards: [{ 'grid-row': 'span 2' }, {}, {}, { 'grid-row': 'span 2' }, {}, {}] },
  { what: 'rows and columns of two', cols: 3, cards: [{ 'grid-row': 'span 2', 'grid-column': 'span 2' }, {}, {}, { 'grid-column': 'span 2' }, {}] },
  { what: 'a column and a row span', cols: 3, cards: [{ 'grid-column': 2, 'grid-row': 'span 3' }, {}, {}, { 'grid-column': 2 }, {}, { 'grid-column': 1 }] },
  { what: 'columns that go back start a row', cols: 3, cards: [{ 'grid-column': 3 }, { 'grid-column': 2 }, { 'grid-column': 3 }, {}, { 'grid-column': 1 }] },
  { what: 'cards over each other', cols: 2, cards: [{ 'grid-area': '1 / 1' }, { 'grid-row': 1, 'grid-column': 1 }, {}, { 'grid-area': '1 / 1 / 3 / 3' }, {}] },
  { what: 'a later key goes over an earlier one', cols: 3, cards: [{ 'grid-column': '1 / 3', 'grid-column-start': 2 }, { 'grid-column-start': 2, 'grid-column': '1 / 3' }, { 'grid-area': '2 / 2', 'grid-row': 3 }, { 'grid-row': 3, 'grid-area': '2 / 2' }] },
  { what: 'null takes an earlier key back', cols: 3, cards: [{ 'grid-column': '2 / 4', 'grid-column-end': null }, { 'grid-column-start': 2, 'grid-column': null }, {}] },
  { what: 'grid-area by one, two, three and four lines', cols: 3, cards: [{ 'grid-area': 2 }, { 'grid-area': '1 / 2' }, { 'grid-area': '2 / 1 / 4' }, { 'grid-area': '1 / 1 / span 2 / 3' }, { 'grid-area': 'auto / 3' }, { 'grid-area': 'span 2 / span 2' }] },
  { what: 'areas, one of them with its row changed', areas: '"a a b" "c . b"', cols: 3, cards: [{ 'grid-area': 'b' }, { 'grid-area': 'a', 'grid-row': 2 }, {}, { 'grid-area': 'c' }, {}, {}] },
  { what: 'an area that is not there', areas: '"a b"', cols: 2, cards: [{ 'grid-area': 'gone' }, { 'grid-area': 'a' }, {}] },
  { what: 'an area that is not there, in a column that is', areas: '"a b"', cols: 2, cards: [{ 'grid-area': 'gone', 'grid-column': 1 }, {}, {}] },
  { what: 'areas wider than the columns', areas: '"a b c"', cols: 1, cards: [{ 'grid-area': 'c' }, { 'grid-column': -1 }, {}, {}] },
  { what: 'no template at all', cards: [{ 'grid-column': 2 }, {}, { 'grid-column': '1 / -1' }, { 'grid-row': 1 }] },
  { what: 'keys a card has that place nothing', cols: 2, cards: [{ 'column': 2, 'align-self': 'end', 'grid-gap': '4px', 'grid-template-columns': '1fr' }, {}, {}] },
];

/** Boxes `[width, height]` in `width` px, each at its own size where nothing stretches it, with layout-card's margin. */
const BOXES = [
  { what: 'gaps of their own', width: 330, layout: { 'grid-template-columns': '100px 200px', 'grid-column-gap': '30px', 'grid-row-gap': '10px' }, cards: [[{}, 60, 40], [{}, 60, 20], [{}, 60, 30]] },
  { what: 'grid-gap over a gap before it', width: 330, layout: { 'grid-template-columns': '100px 200px', 'grid-column-gap': '30px', 'grid-gap': '6px 12px' }, cards: [[{}, 60, 40], [{}, 60, 20], [{}, 60, 30]] },
  { what: 'a gap over grid-gap before it, and the ones no script reads', width: 330, layout: { 'gap': '50px', 'grid-template-columns': '100px 200px', 'grid-gap': '6px', 'grid-row-gap': '20px', 'column-gap': '40px', 'row-gap': '44px', 'width': '10px', 'min-height': '900px' }, cards: [[{}, 60, 40], [{}, 60, 20], [{}, 60, 30]] },
  { what: 'gaps between spans', width: 400, layout: { 'grid-template-columns': '1fr 1fr 1fr', 'grid-column-gap': '20px', 'grid-row-gap': '5px' }, cards: [[{ 'grid-column': 'span 2' }, 60, 40], [{ 'grid-row': 'span 2' }, 60, 90], [{}, 60, 20], [{}, 60, 20]] },
  { what: 'place-self in one word', width: 300, layout: { 'grid-template-columns': '100px 200px' }, cards: [[{}, 50, 90], [{ 'place-self': 'center' }, 60, 21], [{}, 50, 70], [{ 'place-self': 'end' }, 60, 20], [{}, 50, 60], [{ 'place-self': 'start' }, 60, 20]] },
  { what: 'place-self in two', width: 300, layout: { 'grid-template-columns': '100px 200px' }, cards: [[{}, 50, 90], [{ 'place-self': 'center stretch' }, 60, 20], [{}, 50, 70], [{ 'place-self': 'stretch center' }, 60, 20], [{}, 50, 60], [{ 'place-self': 'flex-end start' }, 60, 20], [{}, 50, 60], [{ 'place-self': 'auto' }, 60, 20]] },
  { what: 'place-self of a card wider than its place, and one over two rows', width: 300, layout: { 'grid-template-columns': '100px 200px', 'grid-gap': '10px' }, cards: [[{ 'place-self': 'center' }, 140, 30], [{}, 50, 40], [{}, 50, 40], [{ 'grid-row': '1 / 3', 'grid-column': 2, 'place-self': 'end center' }, 60, 20]] },
  { what: 'columns past the template are as wide as their cards', width: 500, layout: { 'grid-template-columns': '100px 1fr' }, cards: [[{ 'grid-column': 4 }, 70, 30], [{}, 50, 40], [{}, 50, 40], [{ 'grid-column': 'span 4' }, 50, 10]] },
  { what: 'cards over each other in one place', width: 300, layout: { 'grid-template-columns': '100px 200px' }, cards: [[{ 'grid-area': '1 / 1 / 2 / 3' }, 50, 90], [{ 'grid-area': '1 / 2', 'place-self': 'end' }, 60, 20], [{}, 40, 30]] },
  { what: 'fixed rows', width: 300, layout: { 'grid-template-columns': '100px 200px', 'grid-template-rows': '50px auto', 'grid-row-gap': '4px' }, cards: [[{ 'grid-row': '1 / 3' }, 50, 90], [{ 'grid-row': 2, 'grid-column': 2 }, 60, 20], [{ 'place-self': 'center end' }, 40, 30], [{ 'grid-row': 4 }, 40, 30]] },
];

const browser = await launch();
const page = await browser.newPage({ viewport: { width: 1200, height: 900 } });
await page.goto('about:blank');
const [places, boxes] = await page.evaluate(({ places, boxes }) => {
  document.body.style.margin = '0';
  const read = (k) => k.startsWith('grid') || k === 'place-items' || k === 'place-content';
  const grid = (style, layout, cards, card) => {
    const root = document.createElement('div');
    root.style.cssText = style;
    for (const [k, v] of Object.entries(layout)) if (read(k)) root.style.setProperty(k, v);
    for (const c of cards) {
      const el = card(c);
      for (const [k, v] of Object.entries(Array.isArray(c) ? c[0] : c)) if (k.startsWith('grid') || k === 'place-self') el.style.setProperty(k, v);
      root.append(el);
    }
    document.body.append(root);
    const at = root.getBoundingClientRect();
    const out = [...root.children].map((el) => el.getBoundingClientRect()).map((r) => [r.left - at.left, r.top - at.top, r.width, r.height]);
    const size = [at.width, at.height];
    root.remove();
    return [out, size];
  };
  return [
    places.map(({ cols, rows, areas, cards }) => {
      const tracks = { ...(cols ? { 'grid-template-columns': `repeat(${cols}, 10px)` } : {}), ...(rows ? { 'grid-template-rows': `repeat(${rows}, 10px)` } : {}), ...(areas ? { 'grid-template-areas': areas } : {}) };
      const [out, size] = grid('display:inline-grid;grid-auto-columns:10px;grid-auto-rows:10px', tracks, cards, () => document.createElement('div'));
      return { cells: out.map(([x, y, w, h]) => [y / 10, x / 10, (y + h) / 10, (x + w) / 10]), size: [size[1] / 10, size[0] / 10] };
    }),
    boxes.map(({ width, layout, cards }) => {
      const [out, size] = grid(`display:grid;justify-content:stretch;width:${width}px`, layout, cards, ([, w, h]) => {
        const el = document.createElement('div');
        el.style.margin = '4px 4px 8px';
        const content = document.createElement('div');
        content.style.width = `${w}px`;
        content.style.height = `${h}px`;
        el.append(content);
        return el;
      });
      return { boxes: out.map((r) => r.map((n) => Math.round(n * 1000) / 1000)), height: Math.round(size[1] * 1000) / 1000 };
    }),
  ];
}, { places: PLACES, boxes: BOXES });
await browser.close();

const line = (o) => '    ' + JSON.stringify(o);
const text = `{
  "about": "Where Chromium puts the cards of a layout-card grid, written by tools/vitro-parity/grid-oracle.mjs. places: cards by their view_layout in a grid of cols, rows and areas; cells are [first row, first column, end row, end column] from the grid's first track, implicit ones before the template included, and size is its rows and columns. boxes: cards [view_layout, content width, content height] with a margin of 4px 4px 8px; each box is [left, top, width, height] in CSS px without its margin.",
  "places": [
${PLACES.map((c, i) => line({ ...c, ...places[i] })).join(',\n')}
  ],
  "boxes": [
${BOXES.map((c, i) => line({ ...c, ...boxes[i] })).join(',\n')}
  ]
}
`;
if (process.argv.includes('--check')) {
  if (readFileSync('layout-grid-cases.json', 'utf8') !== text) { console.error('layout-grid-cases.json differs from what Chromium does now: run it without --check'); process.exit(1); }
} else writeFileSync('layout-grid-cases.json', text);
