# K5 MCP: client, server, trust, OAuth, elicitation

Status: **module done, not wired**. `:mcp` connects to MCP servers, offers their tools as `cox.protocol.Tool`s, and
serves cox's own tools over stdio. No session uses it yet, and no command runs it: see
[Left for session wiring](#left-for-session-wiring).
Issues: #8 (the MCP server), #54 (elicitation), #63 (MCP Apps, option (a)), #98 (tool serving tests).

## What the archive had

`cox-mcp` at `b3b9f7a7`: 3,113 lines of Rust over `rmcp` 3.2 (client, server, auth, stdio, child process and
Streamable HTTP client), with 45 tests (`tests/client.rs` 14, `tests/server.rs` 1, unit tests in `src/` 30).

| Part | Archive file | Lands in |
|---|---|---|
| Client: handshake, paginated `tools/list`, `tools/call`, tools named `mcp__<server>__<tool>`, annotations to risk | `client.rs` | `McpClient.kt`, `McpTool.kt`, `ClientHandler.kt` |
| `connect_all`: every configured server, fail open with a notice per server | `client.rs` | `Connect.kt` |
| Streamable HTTP with a bearer, 401 to login, silent refresh | `client.rs`, `auth.rs` | `StreamableHttp.kt`, `HttpConnect.kt`, `OAuth.kt`, `OAuthMetadata.kt` |
| Credentials in the keyring, `doctor`'s status line | `auth.rs` | `OAuthStore.kt`, `Keyring.kt` |
| The loopback redirect listener and the browser opener | `auth.rs` | `Redirect.kt`, `nativeMain/LoopbackRedirects.kt`, `Opener.kt`, `nativeMain/BrowserOpener.kt` |
| Discovery: cox config, `.mcp.json`, `~/.claude.json` (user and project scope), plugins, `${VAR}` expansion | `discovery.rs` | `Discovery.kt` |
| Tool trust: contract hash, quarantine of new and changed tools | `trust.rs` | `Trust.kt` |
| Elicitation: form schema to questions, answer parsing, review, URL mode with consent | `elicit.rs` | `ElicitSchema.kt`, `ElicitText.kt`, `ElicitParse.kt`, `ElicitDates.kt`, `ElicitRun.kt`, `UrlPrompt.kt`, `Punycode.kt` |
| Server: cox's tools over stdio, every call through the permission gate | `server.rs` | `ToolServer.kt`, `nativeMain/NativePlatform.kt` |

`McpServerConfig` moved to `:protocol` (as in the archive's `cox-protocol`), so `:config` and `:mcp` share it.

## Decisions

### The JSON-RPC layer is written here

MCP over stdio is one JSON object per line, and the client needs a dozen messages: `initialize`, the `initialized`
notification, `tools/list`, `tools/call`, `ping`, `elicitation/create` and `notifications/cancelled`. `Rpc.kt`,
`Peer.kt` and `Transport.kt` do that in under 400 lines. The alternatives were checked on 2026-12-04:

- **The official Kotlin SDK** (`io.modelcontextprotocol:kotlin-sdk` 0.16.0 on Maven Central) has every target cox
  builds, but brings Ktor client 3.5.2 pieces (cox's HTTP is Ktor 3.6.0 through `pyrlyn-kit:http-ktor`) and
  `kotlin-logging`, and its HTTP transport calls Ktor directly. OAuth, the 401 path and every HTTP test would then
  need a second seam beside `:provider`'s `HttpTransport`, and the SDK has no OAuth client of its own.
- **rtok's MCP code** ([plan.md](../plan.md), "shares rtok-kotlin's MCP code where it fits") is part of the rtok
  application, not a library, and serves only; it has no client, no HTTP transport and no elicitation.

A peer numbers its requests from 0, matches answers by id, answers each incoming request in its own coroutine, and
sends `notifications/cancelled` when a waiting request is cancelled. A line that is not a JSON object is skipped, so a
server that logs to stdout does not end the session.

### One HTTP stack

Streamable HTTP and every OAuth request go through `:provider`'s `HttpTransport` (`KitTransport` on native targets),
and SSE answers through `:provider`'s `sseFrames()`. Tests script the whole HTTP world with an in-memory
`HttpTransport`, so nothing touches the network.

### Processes from the kit

A stdio server is a long-lived child with piped stdin, stdout and stderr: `pyrlyn.kit:process`'s `spawnPipes`
(`ChildLauncher`). `:sandbox`'s `CommandRunner` runs a command to completion on a PTY, which an MCP server is not.
The child gets exactly the environment the caller passes (`childEnv`: the `CHILD_ENV_ALLOWLIST` part of cox's
environment plus the server's `env`), and its stderr is drained and dropped. The browser opener runs through the
kit's `runBounded` with the URL as one argument and no shell.

### Everything the machine has comes in as a value

`McpPlatform` carries the launcher, the HTTP transport, the redirect listener, cox's environment, the client's
`Implementation` and the clock; `Auth` carries the credential store, the login prompt, the asker and the opener.
`nativePlatform()` builds the real ones. Tests inject in-memory ones, so no test reads the real environment, the
real keychain, `~/.claude` or `~/.cox`.

### Credentials through an injected keyring

`Secrets` hands out one `CredentialStore` per server. `KeyringSecrets` keeps the archive's layout (entry
`mcp/<server>`, the credentials as JSON) over a `Keyring` interface the caller supplies; `MemorySecrets` serves the
tests and a host with no keychain. A store that cannot be read falls back to memory for the session, as in the
archive.

### Elicitation pauses the call's deadline

`Asking` counts the questions on screen. A call waits under `within()`: its timeout only runs while no question is
open and starts again when the last one is answered. Cancelling the call aborts its open questions. The client
declares `{"elicitation":{"form":{"schemaValidation":true},"url":{}}}` only when there is an asker; without one it
declares nothing and declines every request.

### MCP Apps, option (a)

The client never declares `extensions`, never reads a `ui://` resource, and treats a tool with `_meta.ui` as the same
tool without it: the model gets the text and `structuredContent`, nothing else (#63).

## Differences from the archive

| Area | Archive | cox | Why |
|---|---|---|---|
| JSON-RPC and transports | `rmcp` | written here | See [The JSON-RPC layer is written here](#the-json-rpc-layer-is-written-here) |
| URL normalization for URL elicitation | `url` crate, full UTS 46 | own parser: lower case, IDNA labels to punycode, default port dropped, non-ASCII and ``"<>`{}`` percent-encoded | No multiplatform UTS 46 library. Stricter where it matters: user info, backslashes and inner whitespace are declined |
| A refresh that fails | inside rmcp's `AuthClient`, during the request | before the handshake; a rejected refresh leaves no token, and the 401 that follows is the login path (or `LoginRequired` with "token expired") | Same notice; one path for "no usable token" |
| Server-to-client GET stream, DELETE on close | opened, sent | not used | cox needs no unsolicited notifications; servers expire sessions on their own |
| Server stderr | logged | drained and dropped | A server's log lines would corrupt the terminal; a log file comes with session wiring if wanted |
| Opening a URL | `open` crate in the client | `Opener` injected through `Auth`; the default opens nothing | Tests never launch a browser; the surface decides |
| Client version in `initialize` | the crate version | `Implementation` from the caller | `:mcp` does not know the binary's version |
| JSON key order | `serde_json` `preserve_order` | kotlinx-serialization keeps wire order already | Elicitation asks fields in the order the server sent them |
| Trust store | `cox-store` table | `TrustStore` interface, `MemoryTrust` | The store-backed one comes with session wiring (see [k4-storage.md](k4-storage.md)) |
| Windows stdio of `cox mcp serve` | Rust's raw handles | the C runtime's `read`/`write` on descriptors 0 and 1, in its default text mode | Not switched to binary yet: a written `\n` becomes `\r\n`, which a JSON reader takes as whitespace. Open until Windows parity (#126) |

## Parity

Every archive test is ported. Ports keep the archive's names in camel case and its assertions; the fake servers are
in-memory peers instead of rmcp handlers, and wiremock is a scripted `HttpTransport`.

| Archive test | cox test |
|---|---|
| `trust.rs`: 2 tests | `TrustTest`: both |
| `discovery.rs`: `client_env_expansion_matches_shell_forms`, `project_mcp_json_shadows_plugin_server` | `DiscoveryTest` |
| `elicit.rs`: 18 tests | `ElicitTest`: all 18 (URL opening checked with a recording opener) |
| `auth.rs`: `judge_decodes_the_state_before_comparing`, `status_reads_expiry_and_refreshability`, `opener_passes_the_url_as_one_argument_without_a_shell`, `memory_secrets_hand_out_one_store_per_server` | `AuthTest` |
| `auth.rs`: `callback_ignores_junk_and_waits_for_the_matching_state` | `LoopbackRedirectsTest` (`nativeTest`, real loopback socket and HTTP client) |
| `client.rs`: `oauth_401_then_token_then_200`, `oauth_refresh_failure_is_a_warning` | `OAuthClientTest` |
| `client.rs`: `a_skipped_notice_reads_back_its_server_and_reason` | `AuthTest` |
| `tests/client.rs`: `client_round_trips_a_namespaced_call_over_a_duplex`, `client_server_crash_does_not_end_session` | `ClientTest`; the missing program also in `ChildServerTest` (`posixTest`) with a real spawn |
| `tests/client.rs`: `client_discovery_prefers_config_over_mcp_json_over_claude_json` | `DiscoveryTest` (the environment is an injected lookup, not `set_var`) |
| `tests/client.rs`: the 7 elicitation tests | `ClientTest` (real clock, so the 200 ms deadline races the 500 ms answers) |
| `tests/client.rs`: the 3 MCP Apps tests | `ServedToolsTest` |
| `tests/client.rs`: `untrusted_description_and_read_only_hint_do_not_reach_the_model` | `ServedToolsTest` |
| `tests/server.rs`: `server_lists_tools_and_runs_a_gated_call_over_a_duplex` | `ServerTest` |
| (new) | `LineTransportTest` (stray lines, split reads), `ChildServerTest.aChildServerRoundTripsOverItsPipes`, `ElicitTest.anElicitResultIsWrittenAsTheSpecSpellsIt` |

Counts: 46 tests on `jvm`, 49 on `macosArm64` (the loopback and child tests are native).

## Left for session wiring

- `cox-session/src/mcp.rs`: discovery from the loaded config and granted plugins, sandbox-wrapping stdio commands,
  `connectAll` at session start, notices into the session's warnings, closing clients at the end, and the asker
  and opener of each surface.
- A store-backed `TrustStore` (the archive's `mcp_trust` table, a K5 migration) and `TrustContext` per session.
- The real `Keyring` behind `KeyringSecrets`, with the archive's `COX_KEYRING` switch, and `BrowserOpener` as the
  default opener for an interactive surface.
- `cox mcp serve` (the permission engine's `never` policy as the `Gate`, `ToolServer.serveStdio()`), `cox mcp login`,
  `logout`, `trust` and `list`, and the `doctor` lines that read `status()`.
- The binary's version as `Implementation`.

## How to check

```
mise exec -- ./gradlew :mcp:jvmTest :mcp:macosArm64Test
mise exec -- ./gradlew :mcp:compileKotlinLinuxX64 :mcp:compileKotlinMingwX64 :mcp:compileTestKotlinLinuxX64 :mcp:compileTestKotlinMingwX64
```
