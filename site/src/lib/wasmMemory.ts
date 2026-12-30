/** A page of WebAssembly memory is 64 KB. */
export const pagesOf = (mb: number) => mb * 16;

/**
 * The module with a maximum for its own memory, or the one it has if that's lower. Without one, a program can take up to 4 GB before anything stops it. With
 * one, the browser refuses to go past it, whatever the module does. Throws when there's no memory of its own to limit.
 */
export function limitMemory(wasm: Uint8Array, pages: number): Uint8Array<ArrayBuffer> {
  // numbers are LEB128: seven bits a byte, the lowest first
  const read = (at: number): [value: number, next: number] => {
    let value = 0;
    for (let shift = 0; ; shift += 7) {
      const byte = wasm[at++];
      value |= (byte & 127) << shift;
      if (byte < 128) return [value, at];
      if (shift > 28 || at >= wasm.length) throw new Error("not a WebAssembly module");
    }
  };
  const write = (value: number): number[] => (value < 128 ? [value] : [(value & 127) | 128, ...write(value >>> 7)]);
  // after the magic number and the version: sections, each with an id and its size
  for (let at = 8; at < wasm.length;) {
    const [size, body] = read(at + 1);
    if (wasm[at] === 5) {
      // the memory section: how many (one), whether there's a maximum, and the pages it starts with
      const [count, flags] = [wasm[body], wasm[body + 1]];
      if (count !== 1 || flags > 1) break;
      const [initial, next] = read(body + 2);
      const limited = [1, 1, ...write(initial), ...write(flags ? Math.min(pages, read(next)[0]) : pages)];
      const section = [5, ...write(limited.length), ...limited];
      const out = new Uint8Array(at + section.length + wasm.length - (body + size));
      out.set(wasm.subarray(0, at));
      out.set(section, at);
      out.set(wasm.subarray(body + size), at + section.length);
      return out;
    }
    at = body + size;
  }
  throw new Error("no memory to limit");
}
