// How sharing survives a reload of this tab. The key is in sessionStorage only between one page and the next: written
// as the page goes, taken as the next one starts. A duplicated tab copies sessionStorage, and so finds nothing.
const at = 'kiln:gather';

export interface Saved { key: string; frame: string }

export function save(s: Saved) {
  try { sessionStorage.setItem(at, JSON.stringify(s)); } catch { /* storage off: sharing ends with this page */ }
}

export function takeSaved(): Saved | undefined {
  try {
    const raw = sessionStorage.getItem(at);
    if (raw === null) return undefined;
    sessionStorage.removeItem(at);
    const { key, frame } = JSON.parse(raw) as Partial<Saved>;
    return typeof key === 'string' && /^[a-f0-9]{64}$/.test(key) && typeof frame === 'string' ? { key, frame } : undefined;
  } catch { return undefined; }
}
