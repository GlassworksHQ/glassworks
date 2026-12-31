import type { InPlaceStore } from '../src/device/inPlace';

/** The restore point made last in this browser, whatever is in it: for looking at what an install kept. */
export async function latestRestore(store: InPlaceStore) {
  const [key] = await store.restores();
  const files = key && await store.getRestore(key.serial, key.digest);
  return files && { ...key, files };
}
