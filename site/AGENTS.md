<!-- BEGIN:nextjs-agent-rules -->

## This is NOT the Next.js you know

This version has breaking changes — APIs, conventions, and file structure may all differ from your training data. Read the relevant guide in `node_modules/next/dist/docs/` (resolved from this file's directory; in monorepos the `next` package may not be visible from the repo root) before writing any code. Heed deprecation notices.

This block is written and re-added by `next dev` — verify at `node_modules/next/dist/server/lib/generate-agent-files.js`. Removing it from a diff only re-creates the uncommitted change; committing it with your work keeps the tree clean.

<!-- END:nextjs-agent-rules -->

# Agent guide: glassworks.dev (`site/`)

- **Brand URLs are permanent:** add files under `public/brand/`; never rename or delete URLs READMEs link to, and never hand-edit generated SVGs (`npm run brand -w site`).
- **No hand-copied data:** source frames, panes, Clarity grades, releases, blueprints, docs, and API docs from the repo/GitHub/Maven/npm.
- **Ops & UI:** don't deploy manually or change Vercel settings (`vercel.json`, `web-deploy.yml`). Use plain CSS + tokens (`globals.css`) and `Manage.tsx` components; new web-only layouts need maintainer mockup approval first.
- **Blog posts (`blog/<YYYY-MM-DD>-<slug>/index.md`):** use `draft: true` until ready; state only facts true on the post date and keep unreleased facts in `[brackets]`.
