package cox.pluginapi

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** The design's example manifest (the archive's `EXAMPLE`); the TOML twin is in `ManifestTomlTest`. */
internal fun example(): PluginManifest =
    PluginManifest(
        api = 1u,
        id = "git-glance",
        version = "0.3.0",
        name = "Git glance",
        description = "Branch and CI state in the status line",
        wasm = "plugin.wasm",
        limits = Limits(memoryMib = 16u, callMs = 200u),
        capabilities =
            Capabilities(
                events = listOf("turn_started", "tool_call_done", "usage"),
                hooks = listOf("PreToolUse", "PostToolUse"),
                tools = listOf("summarise"),
                invoke = listOf("read", "grep"),
                context = true,
                kv = true,
                model = ModelTier.Cheap,
                net = listOf("api.github.com"),
                fs = FsCaps(read = listOf("\$WORKSPACE"), write = emptyList()),
                decide = listOf("risk"),
                ui =
                    UiCaps(
                        status = true,
                        panel = true,
                        overlay = false,
                        commands = true,
                        keys = true,
                        render = listOf("tool:wasm__git-glance__summarise"),
                    ),
            ),
        provider =
            listOf(
                ProviderDecl(
                    name = "typesafe",
                    api = ProviderApi.Plugin,
                    baseUrl = "https://api.typesafe.ai",
                    apiKeyEnv = "TYPESAFE_API_KEY",
                    auth = ProviderAuth.Bearer,
                ),
            ),
        models =
            listOf(
                ModelDecl(
                    id = "jev-latest",
                    provider = "typesafe",
                    contextWindow = 64000u,
                    price = PriceDecl(input = 0.042, output = 0.0),
                ),
            ),
        mcp = listOf(McpDecl(name = "gh", command = "bin/gh-mcp", args = listOf("--stdio"))),
    )

private val encoding = Json { encodeDefaults = true }

internal fun PluginManifest.toTree(): JsonObject =
    encoding.encodeToJsonElement(PluginManifest.serializer(), this) as JsonObject

/** [this] with `key` added at `path` (object keys), so a test can plant one unknown key anywhere. */
internal fun JsonObject.plant(
    path: List<String>,
    key: String,
): JsonObject {
    val head = path.firstOrNull() ?: return JsonObject(this + (key to kotlinx.serialization.json.JsonPrimitive(true)))
    val child: JsonElement = getValue(head)
    val planted =
        when (child) {
            is JsonObject -> {
                child.plant(path.drop(1), key)
            }

            is kotlinx.serialization.json.JsonArray -> {
                kotlinx.serialization.json.JsonArray(
                    listOf((child[0] as JsonObject).plant(path.drop(1), key)),
                )
            }

            else -> {
                error("no table at $head")
            }
        }
    return JsonObject(this + (head to planted))
}
