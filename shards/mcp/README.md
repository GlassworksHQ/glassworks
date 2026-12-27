# MCP Server shard

An optional official Glassworks shard that runs a local [Model Context Protocol (MCP)](https://modelcontextprotocol.io/) Streamable HTTP server on the panel (port `8100` by default) for local diagnostics and panel administration.

All authorization, permission scoping, validation, confirmation handling, and redaction stay in Glassworks Core (`/manage/api/*` over loopback with `service: "mcp"`). No Home Assistant add-on, cloud account, or separate server is required.

See [`docs/mcp.md`](../../docs/mcp.md) for enrollment, tool reference, security boundaries, and recovery.

## Building and testing

From the repository root (after publishing the shard libraries to Maven local):

```sh
./gradlew publishToMavenLocal
./gradlew -p shards/mcp -Pglassworks.mavenLocal -Pglassworks.shard.key=/tmp/mcp-dev.key assemble testDebugUnitTest checkShard
```
