import { notFound } from "next/navigation";
import { OTHER_LANGS } from "./langs";

/**
 * A /[lang] route's params, or the 404 page when the address doesn't start with one of the site's languages: any
 * unknown address of the site (/no-such-page) reaches that route. For the pages: a 404 from the layout has no title.
 */
export async function langParams<P extends { lang: string }>(params: Promise<P>): Promise<P> {
  const found = await params;
  if (!OTHER_LANGS.includes(found.lang)) notFound();
  return found;
}
