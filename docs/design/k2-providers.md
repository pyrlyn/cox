---
title: "K2: providers"
tags:
  - cox
  - spec
---

# K2: providers

Since 2026-12-04 the calls of these wires are made by Koog in the provider sidecar when it is installed; the
wires below stay as the fallback and as the rules both engines share. See [[koog-sidecar|koog-sidecar.md]].

The third milestone of the [plan](../plan.md#7-milestones): the wires cox speaks to a model over, the layer they
share, and what cox knows about models. Exit check: **the archive's cassettes replay byte for byte on all
targets**. Issue: [#105](https://github.com/pyrlyn/cox/issues/105); archive phases P1
([#2](https://github.com/pyrlyn/cox/issues/2)), P38, P39 and P40.

## What the archive had

- `cox-provider-http`: a reqwest client, an SSE reader, retry with backoff, the mapping from HTTP statuses to
  `ProviderError`, the credential lookup (environment, then the OS keyring).
- `cox-provider-anthropic` and `cox-provider-openai`: per wire, a request builder and a stream state machine.
  The OpenAI crate holds two wires, Responses and Chat Completions. Their types were generated from the vendors'
  OpenAPI documents or came from `async-openai`.
- Gemini had no wire of its own. It is served through its OpenAI-compatible endpoint by the Chat wire, which
  replays Gemini's thought signature on the tool call it came with.
- `cox-models`: the model catalog (context window, efforts, capabilities, price) built from rows that
  `cox-vendor models` took from models.dev, and the effort each wire sends.
- `cox-provider`: the `Priced` and `Retried` wrappers, the LM Studio native API, the scripted and replay
  providers.
- The "cassettes" are recorded SSE bodies (`fixtures/{anthropic,openai-chat,openai-responses}/*.sse`) with insta
  snapshots of the events each replays to and of the request bodies the builders write.

## Modules

| Module | Holds | From the archive |
|---|---|---|
| `:provider` | The `HttpTransport` seam, the SSE parser, `StreamMachine`, `streamed` and `retrying`, `HttpErrors`, `Credentials`, the `Priced` and `Retried` wrappers, the LM Studio native API | `cox-provider-http`, `cox-provider` |
| `:provider-anthropic` | `AnthropicRequest`, `AnthropicStream`, `AnthropicProvider` | `cox-provider-anthropic` |
| `:provider-openai` | `ResponsesRequest`, `ResponsesStream`, `ResponsesProvider`; `ChatRequest`, `ChatStream`, `ChatProvider`; the Gemini thought-signature path | `cox-provider-openai` |
| `:models` | `Catalog`, `ModelRow`, `PriceTable`, `Capabilities`, `effortFor`, the context-window rules | `cox-models`, the window fallbacks of `cox-session` |
| `:provider-testkit` | `FakeTransport` and `Replay`, beside the scripted provider of K1 | `cox-provider::replay`, wiremock in the archive's tests |
| `:protocol` | `Images`, the one image check; `ProviderSection` with every field a wire reads; `Providers.BUILTIN` | `cox-protocol::image`, the provider sections of `default.toml` |

`:provider-gemini` is not created: see "Gemini" below.

## Decisions

**A wire is two pure pieces and a thin client.** The request builder turns a `Request` into a `JsonObject`. The
stream machine (`StreamMachine`) takes SSE frames and returns `ProviderEvent`s; it does no I/O, so a recorded
stream replays through it with no network. The client joins them: `retrying(policy) { streamed(http, call) {
machine } }`. `streamed` is one attempt: it sends the call, maps a failed status to its error, reads the body
through a fresh machine, and ends with the usage and its measured latency. `retrying` tries again only before the
first event, because a caller that already holds half an answer cannot take it back.

**One seam to the network.** A wire sees `HttpTransport.exchange(call) { reply -> ... }` and nothing else. The
connection lives as long as the block, so cancelling the collector drops the call. Tests script the seam with
`FakeTransport`; the engine behind it can change without a wire noticing. **The engine itself is not in K2**: it
needs a library ([[dependencies|dependencies.md]], section 3), and that needs approval. Until then no wire can
make a real call, and nothing reads the environment or a keyring: `Credentials` takes both lookups as functions.

**The SSE parser is ours.** No approved library has one, and the format is small. It follows the standard: `\n`,
`\r` and `\r\n` line ends, a leading byte order mark, comments, several `data` lines, a sticky `id`, a frame the
stream ended inside is dropped. It takes bytes, so a chunk may end anywhere, inside a character included. A test
cuts one body at every byte.

**Wire shapes are written by hand and held by the snapshots.** The archive's generated types are gone: the
builders write keys in the archive's order, and every request snapshot matches both as a JSON tree and as text.
The machines read the fields they need and check what the generated types checked for those fields. What is lost
is the type check on fields cox never reads, and the compile-time check of field names against the vendor's
document; the byte-equal snapshots stand in for the second.

**An error the vendor sends inside a stream is thrown.** All three machines throw a `ProviderException` for an
`error` frame, as a failed status does. The archive sent an `Error` event and went on. Thrown, an overload that
arrives before anything else is tried again like any other.

**The end of a body is an event.** `StreamMachine.finish()` returns what the end of the body completes. The Chat
wire needs it: a server may close a stream without a `finish_reason`, leaving tool calls open. `streamed` and
`replay` both call it, so the live path and a replayed cassette cannot differ.

**Sections.** Every `[providers.*]` section has one shape, `ProviderSection`; `Providers.BUILTIN` holds the five
sections the archive's `default.toml` defined, so pointing a tier at `local` works with no table written. The
router reads the built-in pin as it reads a configured one.

**The catalog is data.** `data/models/models.json` and `prices.json` are generated by `scripts/models_data.py`
from the archive's rows (`mise run models:gen -- --archive <dir>`) or from a models.dev dump
(`--models-dev <api.json>`), and `mise run models:check` holds their shape in CI. `:models` embeds them and
layers config, user prices, plugin rows and what a server reports on top, in the archive's order. `PriceTable` is
immutable; which unpriced models a session already warned about is the session's state, not the table's.

**What keeps a cache hit a hit is tested by bytes.** A provider finds a cached prefix by its bytes, so the tests the
archive proposed in its PR #490 ([#98](https://github.com/pyrlyn/cox/issues/98)) compare text: `CachePrefixTest` in
`:provider-anthropic` (where a mark lands, its TTL, the prefix unchanged by a later turn or a new date and changed by a
new prompt or tool), `ContextTest` in `:core` (at most three breakpoints, ascending and in range), and a test per OpenAI
wire that the breakpoints never reach its body.

**Images.** `Images` in `:protocol` is the one check: the format by the first bytes, the size cap of 3,750,000
raw bytes, the base64, a declared type the bytes contradict. `Context.admit` asks the provider whether the model
takes images (`Provider.acceptsImages`) and holds back, with a notice, an image that is broken or that the model
cannot take. Anthropic and Responses take images for every model; a Chat section only for a model whose
`models` entry says `images = true`.

An image a tool returns in its structured output goes the same way (`ToolImages` in `:core`): it follows the tool
results of its batch in the same user message. A broken one leaves `[image dropped: <reason>]` in the tool's
result; for a model that takes no images the turn ends with one notice that counts them. Both are decided before the
result is recorded, so the fold of a rollout builds the same message. A plugin that called the tool still gets the
image.

**Replay.** `Replay` answers each call from the next recorded body, through the wire's own machine. The
archive's cassette store, which finds a recording by a hash of the request and reads it from a file, needs files
and SHA-256; it comes with `cox record` when those exist (K4 and K5).

## Gemini

The plan has a `:provider-gemini` row. The archive never had that wire: Gemini runs on the Chat wire against
Google's OpenAI-compatible endpoint, and the only Gemini-specific code is the thought signature
(`ThoughtSignature.kt`), replayed on the tool call it came with. K2 ports that, with the archive's recorded
stream and its two-round tool loop. A native Gemini wire is new work, not a port, and is left as an open
question; the row stays in the module table until it is answered.

## A tool_use is always answered

Issue [#118](https://github.com/pyrlyn/cox/issues/118), found in K1: a turn interrupted inside a tool batch left
an assistant `tool_use` with no `tool_result`, and the next request carried it. Anthropic's Messages API refuses
such a request. The archive did the same and pinned it.

The fold now closes a batch whenever a turn ends or the next one starts: the results the batch has are kept, a
stopped call's `cancelled` included, and a call that never reported back is answered with an error result,
`interrupted before the tool returned`. Because the fold does it, a resumed session sends what the live one
would have. Three tests were written first and failed: the turn after an interrupted batch, a caller cancelled
mid-batch, and a rollout cut inside a batch.

## Where K2 differs from the archive

Each of these has a test.

| What | The archive | cox |
|---|---|---|
| An `error` frame inside a stream | An `Error` event; never retried | Thrown; retried when nothing was delivered yet |
| An interrupted tool batch | The `tool_use` stays unanswered | Every `tool_use` gets a result |
| A Chat tool call with a huge `index` | The call list grows to that index | A parse error from 1024 up |
| Token counters beyond the integer range | Truncated | Saturate |
| `PriceTable` and "warned already" | A set behind a mutex inside the table | The caller's set; the table is immutable |
| A config model entry with no context window | The field was required | 0 means "not said" and keeps the catalog's window |
| A built-in section nobody configured | Came from `default.toml` | `Providers.BUILTIN`, read by the router too |

The Chat tool-call index was fixed together with its test, not test first.

Kept as the archive had it:

- a live call never replays a thinking block: `Provider.stream` cannot say which model produced it;
- `countTokens` is `Unsupported` on all three wires, and the caller falls back to its estimate;
- the Gemini signature path is not checked against a live answer.

## Cassettes in K2

| Fixtures | Replayed by | Compared with |
|---|---|---|
| `fixtures/anthropic/*.sse` (6) | `AnthropicStream` | The archive's 5 stream snapshots; `live_tool_use` by its own test |
| `fixtures/openai-responses/*.sse` (3) | `ResponsesStream` | The archive's 3 stream snapshots |
| `fixtures/openai-chat/*.sse` (5) | `ChatStream` | The archive's 3 stream snapshots; `reasoning` and `gemini-tool-signature` by their own tests |
| Request snapshots (4 Anthropic, 4 Responses, 3 Chat) | The request builders | The snapshot, as a JSON tree and as text |
| `fixtures/lmstudio/models.json` | `LmStudio` | The archive's assertions |

The fixtures are copied from the archive by `mise run fixtures:import`, never edited by hand.

## Not in K2

- **The keyring and the environment lookup**: platform code per OS
  ([#120](https://github.com/pyrlyn/cox/issues/120)). The HTTP engine came after K2: `KitTransport` in
  `:provider` (native targets) implements `HttpTransport` over `pyrlyn.kit:http-ktor`; every Anthropic cassette,
  served by a local server through the platform engine, gives the same events as the replay.
- **Wiring**: choosing a wire from a section's `api`, building a provider from config. It is session assembly
  (`:session`, K5).
- **The cassette store** by request hash, and `cox record` ([#121](https://github.com/pyrlyn/cox/issues/121)).
- **Jev** (`jev.rs`): it arrives with plugins (K7).
- **`[providers.*]` in a config file**, and the user's `prices.toml`: the config owner is K5.

## How to check

```bash
mise run check                                               # everything CI runs
mise exec -- ./gradlew :provider-anthropic:jvmTest :provider-openai:jvmTest   # the cassettes, no native link
mise exec -- ./gradlew :provider-anthropic:macosArm64Test :provider-openai:macosArm64Test   # as native code
mise run models:check                                        # the model and price data
```
