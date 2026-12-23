// Social previews use PNG. Keep the smaller WebP originals on the blog.
import { existsSync, readdirSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import sharp from "sharp";

const blog = fileURLToPath(new URL("../blog/", import.meta.url));
for (const post of readdirSync(blog, { withFileTypes: true })) {
  if (!post.isDirectory()) continue;
  const cover = join(blog, post.name, "cover.webp");
  if (!existsSync(cover)) continue;
  await sharp(cover).resize(1200, 630, { fit: "cover" }).png().toFile(join(blog, post.name, "card.png"));
}
