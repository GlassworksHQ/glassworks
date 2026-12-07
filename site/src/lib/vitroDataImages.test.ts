import { describe, expect, it } from "vitest";
import manifest from "../../public/vitro-compat.json";
import { dataImageProblem, decodeBase64, percentDecode } from "./vitroDataImages";

// The engine's DataImagesTest, case for case where the shared cases (native-options-cases.json) don't reach: the
// size cap, and the words for each kind of SVG the engine's renderer doesn't draw.
const spec = (manifest.nativeOptions.defs.imageUrl as unknown as { dataImage: Record<string, unknown> }).dataImage;
const problem = (uri: string) => dataImageProblem(uri, spec);
const svg = (body: string, root = "xmlns='http://www.w3.org/2000/svg' viewBox='0 0 10 10'") =>
  "data:image/svg+xml," + `<svg ${root}>${body}</svg>`.replace(/</g, "%3C").replace(/>/g, "%3E").replace(/#/g, "%23");
const initials = (text = "SL", background = "%23a7d8f6") =>
  "data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 50 50' width='50' height='50' " +
  `style='background-color:${background}'%3E%3Cg%3E%3Ctext font-family='roboto' x='50%25' y='50%25' ` +
  `text-anchor='middle' stroke='%23212121' font-size='1.3em' dy='.3em'%3E${text}%3C/text%3E%3C/g%3E%3C/svg%3E`;

describe("data: images, as the Vitro engine checks them (#1603)", () => {
  it("draws HA's generated initials", () => {
    expect(problem(initials())).toBeNull();
    expect(problem(initials("S", ""))).toBeNull();
    expect(problem(initials("%26amp%3B", "rgb(3%2C%20169%2C%20244)"))).toBeNull();
  });

  it("caps a data: image's size where the engine does", () => {
    const head = "data:image/png;base64,";
    const max = spec.maxChars as number;
    expect(max).toBe(2 * 1024 * 1024);
    expect(problem(head + "A".repeat(Math.floor((max - head.length) / 4) * 4))).toBeNull();
    expect(problem(head + "A".repeat(Math.floor((max - head.length) / 4) * 4 + 4))).toBe("too large");
  });

  it("names the first thing the engine doesn't draw, in the engine's words", () => {
    const cases: [string, string | null][] = [
      ["<circle cx='5' cy='5' r='4' fill='red'/>", null],
      ["<filter id='b'/>", "SVG element `filter`"],
      ["<text font-family='roboto'>a<tspan>b</tspan></text>", "SVG element inside text or a shape: `tspan`"],
      ["<rect width='1' height='1' fill='url(#g)'/>", "SVG value of `fill`"],
      ["<rect width='1' height='1' style='width:2px'/>", "SVG style property `width`"],
      ["<text x='1' y='1'>a</text>", "SVG text without a font-family"],
      ["<text font-family='roboto'>&nbsp;</text>", "malformed SVG"],
      ["<rect width='1' width='2'/>", "malformed SVG"],
      ["<!-- a comment -->", "malformed SVG"],
      ["<secret-thing-that-is-much-too-long-to-name/>", "an SVG element"],
      ["<g stroke='black' stroke-dasharray='2 2'><text font-family='roboto' y='5'>HI</text></g>", "SVG text with a dashed stroke"],
      ["<g stroke-dasharray='2 2'><g stroke-dasharray='none'><text font-family='roboto' y='5'>H</text></g></g>", null],
    ];
    for (const [body, expected] of cases) expect(problem(svg(body)), body).toBe(expected);
    expect(problem(svg("", "viewBox='0 0 1 1'"))).toBe("SVG attribute missing: `xmlns`");
    expect(problem(svg("", "xmlns='http://www.w3.org/2000/svg' viewBox='0 0 50 50' width='0' height='50'"))).toBe("SVG value of `width`");
    expect(problem(svg("", "xmlns='http://www.w3.org/2000/svg' viewBox='0 0 50 50' width='50' height='0.0px'"))).toBe("SVG value of `height`");
    expect(problem(svg("", "xmlns='http://www.w3.org/2000/svg' viewBox='0 0 50 50' width='0.5' height='10'"))).toBeNull();
    expect(problem(svg("<circle cx='5' cy='5' r='4'/>") + "#view")).toBeNull();
    expect(problem("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg'%3E%3Ccircle r='4' fill='#f00'/%3E%3C/svg%3E")).toBe("malformed SVG");
    expect(problem("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/20\n00/svg'/%3E")).toBeNull();
    expect(problem("data:image/svg+xml,%3Csvg\nxmlns='http://www.w3.org/2000/svg'/%3E")).toBe("malformed SVG");
    expect(problem("data:image/png;base64,iVBORw0KG")).toBe("base64 that doesn't decode");
    expect(problem("data:image/png,%89PNG")).toBe("not base64");
    expect(problem("data:image/bmp;base64,Qk0=")).toBe("not an image Vitro draws");
  });

  it("reads base64 and percent-encoding as the browser does", () => {
    expect([...decodeBase64("aGk=")!]).toEqual([104, 105]);
    expect([...decodeBase64("aGk")!]).toEqual([104, 105]);
    expect(decodeBase64("aGkxa")).toBeNull();
    expect(decodeBase64("aG=k")).toBeNull();
    expect(percentDecode("a+b%2Bc")).toBe("a+b+c");
    expect(percentDecode("%+1%zz")).toBe("%+1%zz");
  });
});
