import { it } from 'vitest';

// Vitest inverts the result of it.fails. Only the exact known failure should pass.
export function known(name: string, signature: RegExp, reproduce: () => Promise<unknown>) {
  it.fails(name, async () => {
    try { await reproduce(); }
    catch (e) {
      if (e instanceof Error && signature.test(e.message)) throw e;
      console.warn('Unexpected failure in', name, e);
    }
  });
}
