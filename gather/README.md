# Gather Live

Gather connects a maintainer and a panel owner during a Kiln install. This first implementation runs on one computer with an **Aqara S1 Plus simulator**. The two people can chat, follow progress, request a screen description and review a single read of Android’s startup flag. No AI, GitHub sign-in, real hardware or file transfers are connected.

The [design previews](design/README.md) illustrate the broader proposal in [#2343](https://github.com/GlassworksHQ/glassworks/issues/2343). See the [Remote Bench feature inventory](REMOTE-BENCH.md) before moving any existing workflow.

## Run locally

Use Node 22.15+ and npm. From the repository root, install the workspaces and the isolated Worker tools. No Cloudflare token or account is required.

```sh
npm ci
npm ci --prefix gather/worker
npm run dev --prefix gather/worker
```

In another terminal at the repository root, run Kiln with its existing development support flag.

```sh
NEXT_PUBLIC_KILN_BENCH=1 npm run dev -w @glassworks/kiln-app -- --hostname 127.0.0.1
```

1. Open [Gather](http://127.0.0.1:8792) and choose **New session**. Use **Open owner tab** to play the owner on this computer. Only use fictional messages and test data.
2. Join in the owner tab. Send a message from either tab. Open the Kiln demo from the owner tab.
3. In Kiln, choose **Share and review requests**. The maintainer can now ask about the screen or request the startup check when the simulated shell is idle. Kiln requires a separate click to run it. The result appears as device output in both chat tabs.
4. Choose **Stop sharing** in Kiln. Chat stays connected. Open the new Kiln link and choose **Progress only** to observe the difference. **End session** in either chat ends the room.

Keep the original [Remote Bench](../tools/remote-bench/README.md) on its own ports. The Gather Worker only accepts the configured loopback development origins and requires the local flag passed by its dev script. Never tunnel these servers. The local flag is not authentication. Anyone who can access the development machine can create a room. Keep all links private.

## How this slice works

- The initial POST creates a SQLite-backed Durable Object with a one-hour lifetime. Each participant connects over a hibernatable WebSocket. Live updates, requests, claims, replies and chat use that socket with no polling. There is no D1, R2, TURN or AI service to provision.
- Capability links use URL fragments removed on arrival. A chat tab can resume from session storage. Reconnecting gets the latest 40 events, with no re-execution of operations. A link holder can read its room, so these development links must stay local.
- Kiln connects only after consent. It gets no chat history and never receives a command string to execute. The client uses the simulator’s own shell and a fixed diagnostic checked against the existing Remote Bench policy. The server sends a one-time authorization only after persisting the claim. Dropping the connection invalidates the Kiln link and cancels pending work. A claimed read without a result has an unknown outcome.
- The end action and expiry alarm clear the object’s room state. The included UI has a single conversation between two people. Do not put private data in it. The private-text and AI audiences shown in the mockups need server-side enforcement before the agent connects.

## Test

```sh
npm test --prefix gather/worker
npm run check --prefix gather/worker
npm run typecheck -w @glassworks/kiln-app
npm test -w @glassworks/kiln-app
node tools/remote-bench/build.mjs
node --test tools/remote-bench/*.test.mjs
```

With the Worker running, use the following to exercise the WebSockets, the Kiln React component and the actual simulated panel together. The test uses jsdom and needs no live Next server.

```sh
GATHER_LIVE_TEST=1 npm test -w @glassworks/kiln-app -- test/gather-live.test.tsx
```

The Worker check is a local bundle dry run. No deployment is configured. Before a hosted pilot, implement GitHub App access checks for maintainers, revocable scoped invites, abuse limits, origin checks for the hosted apps, privacy and retention controls, and the production Kiln integration.
