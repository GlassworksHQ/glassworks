# Publishing a shard

The marketplace is a list of community shards on [glassworks.dev/shards](https://www.glassworks.dev/shards). Each has a link that owners paste into their panel's Manage page, under Shards. Google Play builds only run the built-in shards. To install a community shard, use a GitHub or Kiln build with a package loader that reads the package's format and SDK `apiVersion` (early preview builds that only read package format 1 need an app update first).

Your shard stays yours: its code and its releases are in your own GitHub repository, signed with your key. The list says where it is and what's in it.

> **Being listed isn't an endorsement.** A program checks every version before it's listed. It [finds mistakes, not malice](checks.md). Nobody at Glassworks reviews a shard's code, and the site says so beside each one.

## Publish the first version

1. **Fill in `src/main/shard/listing.json`:** a sentence or two for owners, a category, the license and your repository.
2. **Put your signing key in the repository's `release` environment** as the secret `SHARD_SIGNING_KEY`: Settings, Environments, New environment, and allow only `v*` tags. It's the text of `~/.gradle/glassworks/shard-signing.key`. Keep your own backup: without the key you can't update your shard.
3. **Push a tag** such as `v1.0.0`. The workflow that came with your project builds, checks and signs the shard, and attaches it to a GitHub release.
4. **Submit it:** `npx @glassworks/shard submit`. It downloads your release, writes the entry and opens a pull request here. Add `--dry-run` to see the entry first.

The categories are `screensaver`, `doorbell`, `notifications`, `audio`, `camera`, `controls`, `information` and `other`.

## Publish an update

Raise `version`, push the tag, and run `submit` again. When the pull request is merged, `https://www.glassworks.dev/shards/<id>.gwp` leads to the new version. Panels that installed from that link see it the next time someone opens Manage, and take it only if your key signed it.

## What a submission has to pass

- **The entry matches the package.** The name, version, publisher, key and what it uses are read from the package itself. If the two differ, the package is right and the entry is refused.
- **[The checks](checks.md)** find no errors.
- **The package is a release in your repository,** as `<id>-<version>.gwp`, with the SHA-256 and size the entry says. Its tag has only letters, digits, dots, underscores and hyphens, like `v1.0.0`.
- **An update has a higher version, the same key and the same repository.** If you move the repository, say so in the pull request, and a maintainer will check with you. A lost key means a new shard with a new `id`.
- **The name isn't taken.** No other shard on the list has it, only Glassworks' own shards carry its name, and it doesn't mix alphabets whose letters look alike.
- **It has a license,** and its source is public.

A maintainer then reads the entry, not the code, and merges it.

Every Monday the whole list is checked again, so we notice a dead link or a file that changed. A maintainer takes a shard with either off the list until it's fixed.

**Don't replace a release's file; publish a new version.** Panels download straight from your release. They check who signed it, not the entry's SHA-256, so until Monday nobody would notice that the file isn't the one we checked. GitHub's [immutable releases](https://docs.github.com/en/code-security/concepts/supply-chain-security/immutable-releases) setting makes sure a release's files can't change.

## Taking a shard off the list

Ask for yours to go with a pull request that deletes its file. We take a shard down when it does something its listing doesn't say, breaks panels, or breaks the law. Panels that have it keep it: we can't remove a shard from someone's wall, and only its owner can.

To report one, open an issue. If it's about security, use [the private way](../../SECURITY.md) instead.

## The list, for programs

`https://www.glassworks.dev/shards/index.json` has every entry, official and community, in the format of [`shards/catalog.json`](../../shards/catalog.json).
