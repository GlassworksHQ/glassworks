<p align="center">
  <a href="https://www.glassworks.dev/shards/mcp">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/banner-shard-mcp-on-dark.svg">
      <img alt="MCP Server, a Glassworks shard" src="https://www.glassworks.dev/brand/banner-shard-mcp-on-light.svg" width="640">
    </picture>
  </a>
</p>

<h1 align="center">MCP Server</h1>

<p align="center">
  <b>Local MCP server for scoped panel diagnostics and management</b>
</p>

<p align="center">
  <a href="https://www.glassworks.dev/shards">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-shard-on-dark.svg">
      <img alt="Glassworks Shard" src="https://www.glassworks.dev/brand/badge-shard-on-light.svg" height="30">
    </picture>
  </a>
  <a href="../../LICENSE">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-license-mit-on-dark.svg">
      <img alt="License: MIT" src="https://www.glassworks.dev/brand/badge-license-mit-on-light.svg" height="30">
    </picture>
  </a>
</p>

---

An optional official Glassworks shard that runs a local [Model Context Protocol (MCP)](https://modelcontextprotocol.io/) Streamable HTTP server on the panel (port `8100` by default) for local diagnostics and panel administration.

All authorization, permission scoping, validation, confirmation handling, and redaction stay in Glassworks Core (`/manage/api/*` over loopback with `service: "mcp"`). No Home Assistant add-on, cloud account, or separate server is required.

See [`docs/mcp.md`](../../docs/mcp.md) for enrollment, tool reference, security boundaries, and recovery.

## Changes

- **1.1.1:** Plainer words in the settings. The address follows the panel's network, and **Disconnect all** is there only
  while an app is connected.

## Building and testing

From the repository root (after publishing the shard libraries to Maven local):

```sh
./gradlew publishToMavenLocal
./gradlew -p shards/mcp -Pglassworks.mavenLocal -Pglassworks.shard.key=/tmp/mcp-dev.key assemble testDebugUnitTest checkShard
```
