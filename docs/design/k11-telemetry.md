---
title: "K11: telemetry export"
tags:
  - cox
  - spec
---

# K11: telemetry export

Status: **started**. A session's spans can be sent to an OpenTelemetry collector over OTLP/HTTP. Nothing is sent
unless the user turns it on. This is one item of the milestone ([#114](https://github.com/pyrlyn/cox/issues/114));
what is missing from it is under [[#Left]].

`cox stats` reads the local ledger and needs none of this.

## Turning it on

Both are needed, and neither has a default that sends anything:

```toml
[telemetry]
otel = true
endpoint = "http://localhost:4318"   # the collector's base URL; the spans go to /v1/traces under it
```

With `otel` on, the standard variables are read:

| Variable | Use |
|---|---|
| `OTEL_EXPORTER_OTLP_TRACES_ENDPOINT` | The whole URL, when `telemetry.endpoint` is empty |
| `OTEL_EXPORTER_OTLP_ENDPOINT` | The base URL, when neither of the two above is set |
| `OTEL_EXPORTER_OTLP_TRACES_HEADERS`, `OTEL_EXPORTER_OTLP_HEADERS` | `name=value` pairs sent with each request; every one is handled as a credential |
| `OTEL_SERVICE_NAME`, `OTEL_RESOURCE_ATTRIBUTES` | `service.name` (default `cox`) and further resource attributes |
| `OTEL_SDK_DISABLED` | `true` turns the export off |

- A variable alone never starts an export: it may be set for another program.
- `otel` on with no endpoint, or with one that is no plain http(s) URL, is a warning when the session opens, and
  nothing is sent. A warning names the setting and never repeats its value.
- A project file cannot set `[telemetry]`: the guard list puts the whole table back to the user's values.

## What a span holds

`SpanFold` in `:telemetry` folds the events a session records (`EventTap`), so the core has no call for it. The names
are the archive's, which follow OpenTelemetry's GenAI conventions:

| Span | Parent | Attributes besides `gen_ai.operation.name` and `cox.session.id` |
|---|---|---|
| `invoke_agent cox` | - | `gen_ai.agent.name`, `gen_ai.conversation.id` |
| `invoke_agent cox.turn` | the session | the same, `cox.turn.id`, `cox.turn.seq`, `cox.tier`, `cox.turn.stop_reason` |
| `chat` | the turn | `cox.provider.call.ordinal`, `gen_ai.provider.name`, `gen_ai.request.model`, `gen_ai.usage.input_tokens`, `gen_ai.usage.output_tokens`, `cox.usage.*`, `cox.cost.usd`, `cox.duration_ms` |
| `execute_tool` | the turn | `gen_ai.tool.name`, `cox.tool.risk`, `cox.tool.success`, `cox.tool.duration_ms`, `cox.tool.output_bytes` |

A failed span has the error status and an `error.type`, a fixed word such as `overloaded` or `tool_error`.

**No text of the session leaves.** The fold never reads a prompt, an answer, a tool's input, subject or output, the
working directory or an error's message, so there is nothing to filter. Four names could still carry text and are
limited:

- a tool name the session does not offer, which the model made up, is `unknown`;
- a model id that is a file path keeps the file's name only;
- a provider section the user added is `custom`;
- no text value is longer than 200 characters.

What the user puts into `OTEL_RESOURCE_ATTRIBUTES` is sent as it is.

A span of a call runs from the event that announces it to the event that records it. For a tool this includes the
wait for an approval and for the rest of its batch, so `cox.tool.duration_ms` is the tool's own time.

## Sending

`SpanExporter` sends OTLP's JSON encoding from a coroutine of its own, over the same HTTP seam as the providers; no
SDK and no protobuf library is added ([[dependencies|dependencies.md]]).

- Finished spans go into a queue of 2048. The session never waits for it: a span that does not fit is dropped.
- A request carries up to 256 spans gathered over 5 seconds and may take 10 seconds.
- A request with no answer, or with 429, 502, 503 or 504, is made up to three times with a growing pause. Any other
  refusal is not repeated.
- Closing a session sends what is queued and waits at most 2 seconds for it.
- No failure is an event, a notice or an error of the session.

## Differences from the archive

- The archive exported `cox.cwd` and `cox.tool.subject` (a path, a command line). They are left out.
- With `otel` on and no endpoint the archive's SDK sent to `localhost:4318`. Here nothing is sent.
- The archive could add prompts, answers and tool content when a variable asked for it. There is no such switch.
- `gen_ai.response.model`, `gen_ai.response.finish_reasons`, the retry counts and the tool call id are not in the
  events or not exported.

## Left

- The logs signal (`/v1/logs`) and the structured log file of decision D16.
- Spans of subagents: a child session runs without the parent's tap.
- A way to see that a collector refuses spans, such as a `cox doctor` row.
- A run against a real collector from a native binary: the tests use a collector in memory.
