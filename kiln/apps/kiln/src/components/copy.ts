/**
 * Copies [value]. The Clipboard API needs a secure context, which the panel's own page (plain HTTP on the
 * LAN) isn't, so it falls back to copying a hidden selection there.
 */
export async function copy(value: string, container: HTMLElement = document.body): Promise<boolean> {
  try {
    if (navigator.clipboard) { await navigator.clipboard.writeText(value); return true; }
  } catch { /* refused: try the selection */ }
  const t = document.createElement('textarea');
  t.value = value;
  t.setAttribute('readonly', '');
  t.style.position = 'fixed';
  t.style.opacity = '0';
  container.appendChild(t);
  t.select();
  try { return document.execCommand('copy'); } catch { return false; } finally { t.remove(); }
}
