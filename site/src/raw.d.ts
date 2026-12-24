// A file as text through the bundler (Vite and Vitest), for tests that check what a source file says.
declare module "*?raw" {
  const text: string;
  export default text;
}
