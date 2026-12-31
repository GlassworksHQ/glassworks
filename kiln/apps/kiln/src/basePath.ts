// Same-origin Kiln beta previews are built with Next.js `basePath: /beta/<pr>`.
// Next.js <Link> and router.push() prepend `basePath` automatically; raw fetches, asset URLs,
// history.replaceState calls, and pathname parsing use these helpers so main and beta behave identically.
const VALID_BETA_BASE = /^\/beta\/[1-9]\d{0,8}$/;
const rawBase = process.env.NEXT_PUBLIC_KILN_BETA_BASE ?? '';

export const BASE_PATH = VALID_BETA_BASE.test(rawBase) ? rawBase : '';
/** This version of Kiln, a time and a short commit, the same for everyone. Unset outside a deploy (web-deploy.yml). */
export const KILN_BUILD = process.env.NEXT_PUBLIC_KILN_BUILD ?? '';
export const IS_BETA_BUILD = Boolean(process.env.NEXT_PUBLIC_KILN_BETA);

export function withBase(path: string, base = BASE_PATH): string {
  if (!base || !path.startsWith('/')) return path;
  if (path === base || path.startsWith(base + '/')) return path;
  return path === '/' ? base : base + path;
}

export function stripBase(pathname: string, base = BASE_PATH): string {
  if (!base) return pathname;
  if (pathname === base) return '/';
  if (pathname.startsWith(base + '/')) return pathname.slice(base.length);
  return pathname;
}

export function frameSegment(pathname: string, base = BASE_PATH): string {
  return stripBase(pathname, base).split('/')[1] ?? '';
}
