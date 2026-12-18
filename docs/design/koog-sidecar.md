---
title: "The provider sidecar on Koog"
tags:
  - cox
  - spec
---

# The provider sidecar on Koog

How cox reaches a model through [JetBrains Koog](https://github.com/JetBrains/koog) while cox itself stays a native
binary. Koog's sources were read at the `1.4.0` artifacts on Maven Central (`ai.koog:*-jvm:1.4.0`, sources jars,
checked 2026-12-04).

## The decision

Ivan decided on 2026-12-04 that provider work moves to Koog (Apache-2.0, `ai.koog:*` 1.4.0, approved), and that Koog
is not forked. Koog has JVM, Android, iOS, JS and Wasm targets and no macOS, Linux or Windows native target, so it
cannot link into the `cox` executable. cox stays native (`macosArm64`, `linuxX64`, `mingwX64`); the provider calls go
through a separate JVM process, the **provider sidecar**, built on Koog, that cox speaks to over stdio with JSON-RPC.

This changes plan decision D3 ("own thin provider layer, no LLM framework") for the transport and the vendor wire
shapes: Koog builds the request bodies, makes the HTTP calls and parses the SSE streams. What stays cox's own is the
`Provider` contract, routing, pricing, retries and the mapping from Koog's frames to cox's events.

## Modules

| Module | Targets | Holds |
|---|---|---|
| `:provider-sidecar-jvm` | JVM application (`cox.jvm-app`) | The sidecar: `main`, the JSON-RPC server, the Koog adapter per wire, the runnable jar (`sidecarJar`) |
| `:provider-sidecar` | every cox target | The client: `SidecarProvider` (a `Provider` that calls the sidecar), the connection, how the JVM and the jar are found, the launcher |

`:provider-sidecar-jvm` depends on the JVM targets of `:protocol`, `:models`, `:provider`, `:provider-anthropic`,
`:provider-openai` (for the rules both engines must share: cache marks, header values, the text of system blocks,
tool results and pointers), `:provider-sidecar` (the wire shapes) and `:jsonrpc`. Its third-party libraries are Koog,
Ktor's Java engine at the Ktor version Koog was built against (3.3.3), and kotlin-logging at compile time only (it is
named in a Koog signature). `:provider-sidecar` depends on `:protocol`, `:provider` and `:jsonrpc`; the process API is
the kit's, through `:jsonrpc`'s `ChildPipe`, the same pipe stdio MCP servers run on.

## Process model

- **Who starts it.** The native client, lazily, on the first provider call of the process. Opening a session does
  not start a JVM, so `cox doctor`, `cox config` and a session that never calls a model pay nothing.
- **One per cox process.** Every session and every provider section of the process shares one sidecar (an ACP
  server holds many sessions). A section is opened once (`provider/open`) and reused across turns; the HTTP client
  of a section, and so its connection pool, lives in the sidecar for as long as the process.
- **How it is found.** `java`: `COX_SIDECAR_JAVA`, else `$JAVA_HOME/bin/java` (`java.exe` on Windows), else the
  first `java` on `PATH`. The jar: `COX_SIDECAR_JAR`, else `<cox home>/sidecar/cox-provider-sidecar.jar`. Both are
  checked for existence when the session picks its provider; nothing is spawned to look.
- **When it is not found.** The session uses the native wire of the section, as before: the native wires stay in
  the tree as the fallback (see "Wiring"). `COX_SIDECAR=off` forces the fallback.
- **Startup cost.** One JVM start plus Koog's class loading, paid once per process on the first call; not measured
  yet (K8 measures it beside the other budgets). The `initialize` answer is awaited before the first call.
- **Shutdown.** The sidecar ends when its stdin closes: `cox` exiting, or the client closing the connection, ends
  it. The child runs in its own process group (the kit's spawn), so closing the pipe also stops what it started.
- **Crash.** When the sidecar dies, every call in flight fails with `ProviderError.Network` and the connection is
  dropped; the next call starts a new sidecar. `Network` is retryable, so a call that had sent nothing yet is tried
  again by the client's retry loop, on a fresh sidecar. A sidecar that cannot be spawned is a
  `ProviderError.Network` too, with the reason in the exception message.
- **Its stderr** is read and dropped, as for stdio MCP servers: a log line must never reach the terminal cox draws
  on. Koog logs through kotlin-logging; the jar carries no SLF4J provider, so nothing is logged. The sidecar also
  points `System.out` at stderr before it starts: stdout is the wire alone.
- **Its environment** is cleared to `:protocol`'s `CHILD_ENV_ALLOWLIST` (the one `bash` and stdio MCP servers get)
  and, on Windows, `SystemRoot`, `SystemDrive`, `TEMP`, `TMP`, `USERPROFILE` and `PATHEXT` (the JVM cannot open a
  socket or a temporary file without them). No key reaches it through the environment.

## The wire

JSON-RPC 2.0, one JSON object per line, over the sidecar's stdin and stdout, with `:jsonrpc`'s `Peer` and
`LineTransport` at both ends. The payloads are cox's own `:protocol` types in their existing JSON form
(`ProviderSection`, `Request`, `ProviderEvent`, `ProviderError`), so the sidecar is an adapter, not a second
contract.

| Method | Direction | Params | Result |
|---|---|---|---|
| `initialize` | cox → sidecar | `{"protocol": 1}` | `{"protocol": 1, "koog": "1.4.0"}`; another protocol is an error answer |
| `provider/open` | cox → sidecar | `{"wire": "anthropic" \| "responses" \| "chat", "section": ProviderSection, "apiKey": string?}` | `{"handle": string}` |
| `provider/stream` | cox → sidecar | `{"handle": string, "stream": string, "request": Request}` | `{}` when the call ended, `{"error": ProviderError}` when it failed |
| `provider/event` | sidecar → cox, notification | `{"stream": string, "event": ProviderEvent}` | - |
| `$/cancel_request` | cox → sidecar, notification | `{"requestId": id}` | - |

- Events of one call arrive in order, all before the `provider/stream` answer: the sidecar writes them on the
  call's coroutine before it answers, and the client's peer delivers notifications in order on its reader.
- Cancelling the collector of `SidecarProvider.stream` withdraws the request (`$/cancel_request`); the sidecar
  cancels the call's coroutine, which cancels Koog's flow and drops the HTTP connection.
- **Retries stay native.** The sidecar makes one attempt per `provider/stream`; `SidecarProvider` runs it inside
  `:provider`'s `retrying` with the section's `max_retries`, so the policy, the `Retrying` events and "never after
  the first event" are the same code as for the native wires. Koog's `RetryingLLMClient` is not used.
- **Usage** is measured by the sidecar (latency from the call to its end) and priced natively by `Priced`.

## Credentials

The key is resolved natively, as before (`Credentials`: the environment; the keyring later), and travels once per
section in `provider/open`, over the pipe: never on the command line, never in the child's environment, never in a
log. The sidecar keeps it in the section's HTTP client headers only. Nothing in the sidecar prints a request, a
header or a params object, and its error answers carry the vendor's message, never the request. An LM Studio
section with no key sends no `x-api-key` header at all, as the native wire does.

## What maps from Koog, and what Koog cannot say

Koog's streaming API is `LLMClient.executeStreaming(prompt, model, tools): Flow<StreamFrame>` with the frames
`TextDelta`/`TextComplete`, `ReasoningDelta`/`ReasoningComplete`, `ToolCallDelta`/`ToolCallComplete` and `End`
(finish reason and `ResponseMetaInfo` with input and output token counts). The sidecar maps them as follows.

| cox | From Koog | Notes |
|---|---|---|
| `TextDelta` | `StreamFrame.TextDelta` | Empty deltas are dropped (Koog emits one when a text block opens); `TextComplete` is ignored |
| `ThinkingDelta` | `StreamFrame.ReasoningDelta` (text or summary) | `ReasoningComplete` is ignored |
| `ToolUseStart`, `ToolUseInputDelta`, `ToolUseEnd` | `ToolCallDelta` and `ToolCallComplete`, keyed by the call's index | Held until the message ends, then sent whole (start, the joined input, end) in the order the calls began: a Chat server may continue a call's arguments after the next call has begun, and Koog then opens a third call. Every call gets a fresh `CallId`, as the archive did |
| `Stop` | `End.finishReason` | `refusal` is `Refusal`, Chat's `content_filter` is `Refusal("content_filter")`, anything else `EndTurn` |
| `Usage` input and output | `End.metaInfo` | |
| Request: system, messages, tool results, images, max tokens | `Prompt`, `Message.*`, `MessagePart.*`, `LLMParams.maxTokens` | A tool result's tool name is taken from the call it answers |
| Request: cache breakpoints | The body patch (below) puts `cache_control` with the section's TTL where `:provider-anthropic`'s `Breakpoints` says, on the blocks Koog wrote | Skipped if Koog's messages do not line up one to one with cox's |
| Request: base URL, keyless sections, extra headers | The sidecar builds Koog's `KtorKoogHttpClient` itself, with exactly the headers the native wire sends | |
| Timeouts | `socketTimeoutMillis` and `connectTimeoutMillis` from the section's `timeout_s` (a silence, not a cap); no cap on the whole call | |
| HTTP failures | `KoogHttpClientException.statusCode` and `errorBody`, mapped by `:provider`'s `HttpErrors` | |
| Network, timeout | The exception under Koog's `LLMClientException` | |

### Where Koog falls short, and what the sidecar does

Koog drops some fields of the streams it parses and cannot write some of what cox sends. The sidecar gives Koog its
own `KoogHttpClient` (the interface every Koog client takes) for each call. On the way in it hands each SSE `data`
string to a **tap** before Koog decodes it; the tap reads only the named fields below, and Koog still frames, decodes
and maps every frame. On the way out it applies a **patch** to the body Koog wrote (every Koog streaming client
writes it as a JSON string): the patch adds or replaces top-level members only, never a message, which stay Koog's.
When Koog learns a field, its tap reading or patch line is deleted.

| Gap in Koog 1.4.0 | Consequence without help | What the sidecar does |
|---|---|---|
| No streamed cache counters: Anthropic's `cache_read_input_tokens` and `cache_creation_input_tokens`, OpenAI's `cached_tokens` (Koog keeps them only for non-streamed calls) | Cache reads billed as full input, `cacheRatio` 0, wrong context accounting | Tap: the `usage` objects of the frames that carry them |
| No message-start frame: the model that answered is not reported | No `MessageStart`, the ledger records the requested alias | Tap: Anthropic's `message_start.message.model` (Responses and Chat emitted none in the archive either) |
| Anthropic refusal: `stop_details` is dropped | `Refusal` with no category or explanation | Tap: `message_delta.delta.stop_details` |
| In-stream `error` frames become an `LLMClientException` with a text message (Anthropic) or are skipped and end as `IncompleteStreamException` (Responses) | An overload mid-stream is not retried; every vendor error is one opaque message | Tap: the error frame, mapped like the native wires (`overloaded_error` is `Overloaded`, and so on) |
| Responses tool calls: `function_call_arguments.delta` frames carry the item id and no name; the name and `call_id` come only with `output_item.done` | No `ToolUseStart` before the arguments | Tap: `output_item.added` gives the item's name, so the start is emitted before its first delta |
| Anthropic `stop_sequence` is written as `stop_sequence`, not `stop_sequences` | Stop sequences ignored | Patch: `stop_sequence` removed, `stop_sequences` written |
| Anthropic adaptive thinking and `output_config.effort`; `fallbacks`; `tool_choice: auto` | Not expressible as typed params | Patch, with the values the native body writes |
| Tool input schemas: Koog takes a typed `ToolDescriptor`, not JSON Schema | Every keyword it cannot type would be lost | Patch: each tool's schema is replaced, by name, with cox's own, byte for byte |
| Chat `stop`, `reasoning_effort` (from the section's model list) and `stream_options.include_usage`; Responses `reasoning.effort` | No stop sequences, no effort, no usage on a Chat stream | Patch |

Gaps the sidecar does not close:

| Gap | Consequence |
|---|---|
| Request bytes differ from the archive's snapshots in key order | The archive's Anthropic plain-text body is equal to the sidecar's as a tree (tested); the order of keys is Koog's. The cache-stable prefix is still stable, since Koog serializes deterministically. The other request snapshots are not compared yet |
| Koog decodes strictly: a Chat frame's `created` must be a number; a Responses `response` object must carry `created_at`, `parallel_tool_calls` and `text` | OpenAI sends them all; a compatible server that leaves one out fails on the sidecar where the native wire, which reads none of them, does not. The archive's OpenAI cassettes were trimmed, so the tests complete them before serving |
| A tool call's input is no longer streamed as it comes | The whole call arrives at the end of the message; nothing in cox draws partial tool input today |
| A Chat model the section declares text-only: the native wire refuses an image before sending | The sidecar sends it and the server answers with its own error |
| Gemini thought signatures: Koog's Chat client neither reads nor writes `extra_content.google.thought_signature` | A Gemini thinking model fails on the second round of a tool loop. Sections whose base URL is Google's (`generativelanguage.googleapis.com`) keep the native Chat wire |
| `retry-after` of a 429 is not exposed by Koog | The retry waits by the backoff instead of the server's hint |
| Tool-call input that is not valid JSON in history: Koog parses `args` as an object | It is replayed as `{}` |
| Anthropic `signature_delta` is not surfaced | Same as the archive: a live call never replays a thinking block |
| Koog's Google client is published only as `1.4.0-beta` | Not used; Gemini stays on the Chat wire, as in the archive |
| `countTokens` | `Unsupported`, as on every native wire |

### Wiring

`providerFor` builds the section's native provider as before. A surface hands `openSession` the process's
`SidecarHost` in `StandIns.sidecar` (`cox run` and `cox acp` share one per process, through `processSidecar`); when
there is one (the JVM and the jar are found, `COX_SIDECAR` is not `off`) and the section's wire is one the sidecar
speaks, `SidecarProvider` takes over `stream`; `id`, `capabilities`, `acceptsImages` and `countTokens` stay the
native provider's, so the image rule, the context window and the provider id cannot drift between the two. LM Studio
is opened with the settings its native client uses (no `fallbacks`, the default TTL). The native wires stay in the
tree as the fallback for a machine without a JVM and for Gemini; retiring them is a separate decision.

## Tests

- **The adapter on the JVM** (`:provider-sidecar-jvm`): the recorded streams of `fixtures/anthropic` (all five),
  `fixtures/openai-responses` and `fixtures/openai-chat` (text and parallel tool calls) are served to Koog over its
  real Ktor Java engine by a JDK `HttpServer` on the loopback address, and the events are compared with the
  archive's snapshots, the same ones the native wires are held to. Ktor 3.3.3's `MockEngine` does not declare the
  SSE capability the SSE plugin asks for, so it cannot stand in. Chunk boundaries of text and tool input may differ,
  so consecutive deltas of one kind are joined before the comparison; call ids and latency are zeroed. The Anthropic
  plain-text body is compared with the archive's as a tree; the Chat and Responses bodies are checked for cox's
  schemas, stop sequences, usage, effort, paths and headers; HTTP statuses, an in-stream error frame and a cut
  stream are checked against the native mapping.
- **The native client** (`:provider-sidecar`): against a scripted sidecar, a `Peer` over `ChannelTransport.pair()`;
  no JVM in native tests. Event order, the error answer, cancellation, a crash mid-call, a respawn, the retry.
- **End to end** (`:provider-sidecar-jvm` test): the real runnable jar is started with the JVM that runs the tests,
  spoken to with `:jsonrpc` over its stdio, and streams a cassette from a JDK `HttpServer` on `127.0.0.1`.
- No test reads a real key, `~/.cox`, `~/.claude` or the keychain, or reaches beyond loopback.
- **CI** needs nothing new: `./gradlew check` runs the JVM tests of the new module, the end-to-end one included,
  with the JDK mise installs.

## Packaging

- Now: `./gradlew :provider-sidecar-jvm:sidecarJar` writes `build/libs/cox-provider-sidecar.jar`, one runnable jar
  with Koog, Ktor and the Kotlin runtime inside. It needs Java 25 (the build's toolchain; the JVM targets of the
  common modules are compiled for it). Put it at `<cox home>/sidecar/cox-provider-sidecar.jar` or point
  `COX_SIDECAR_JAR` at it.
- K11: a bundled runtime made with `jlink` (only the modules the jar uses: `java.base`, `java.net.http` and the few
  Ktor needs) shipped beside the `cox` executable, so no system JVM is needed; the lookup then tries the bundle
  first. Not in this change.

## Windows

The launcher, the pipe and the framing are the kit's and `:jsonrpc`'s, which already run stdio MCP servers on
`mingwX64`. The JVM is `java.exe`, the child's environment keeps `SystemRoot`, and the jar path is a native Windows
path. Nothing Windows-specific is tested yet: native tests do not run on Windows (A130), and the end-to-end test runs
on the JVM of the build host.

## Left

- A doctor row for the sidecar (found or not, its `initialize` answer).
- Measuring the start cost (K8) and the jlink bundle (K11).
- Upstream to Koog: streamed cache counters, the message-start model, raw JSON Schema tools, `stop_sequences`, the
  Responses tool start, Gemini signatures on the Chat client, lenient decoding of trimmed OpenAI frames. Each one
  deletes tap or patch code or a gap here.
- Comparing the remaining archived request bodies (tool round trip, images, compaction pointers, both OpenAI wires)
  as trees, and the text-only image refusal on the Chat wire.
- Shipping the jar: nothing installs it into `<cox home>/sidecar/` yet; until then the sidecar runs only where
  `COX_SIDECAR_JAR` points at a built jar.
- Ktor: the sidecar runs Ktor 3.3.3 (Koog's) while the native build runs 3.6.0 (the kit's). They never share a
  process, but moving the sidecar to 3.6.0 waits for a Koog release built on it.
