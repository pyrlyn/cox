package cox.core

import cox.protocol.Attachment
import cox.protocol.Content
import cox.protocol.ContextBreakdown
import cox.protocol.CoxJson
import cox.protocol.Images
import cox.protocol.Job
import cox.protocol.Message
import cox.protocol.ModelId
import cox.protocol.PermissionMode
import cox.protocol.Request
import cox.protocol.SystemBlock
import cox.protocol.ToolSpec
import cox.protocol.Usage
import cox.protocol.debugQuote
import cox.tokens.IMAGE_TOKEN_ESTIMATE
import kotlinx.serialization.builtins.ListSerializer
import kotlin.io.encoding.Base64

/** What changes from call to call and so goes into the volatile block: the date, where the session works, its mode. */
public data class Surroundings(
    public val cwd: String,
    public val date: String,
    public val mode: PermissionMode,
    /** What a `SessionStart` hook added for the model; it follows the session's facts. */
    public val hookContext: String = "",
) {
    internal fun text(): String = "date=$date\ncwd=$cwd\npermission_mode=${mode.titleName()}\n$hookContext"
}

/**
 * The repository's text that joins the instructions block: the instruction files, the skills index, the memory index
 * and the repo map. Each is read once, so the block stays byte for byte the same for every call; only the map is drawn
 * anew when the person asks or the conversation is compacted. This module reads no files.
 */
public data class Stable(
    /** The instruction files, as `:ext` renders them; empty when there are none. */
    public val instructions: String = "",
    /** The names and descriptions of the skills the `skill` tool loads; empty when there are none. */
    public val skillsIndex: String = "",
    /**
     * The names and descriptions of the facts `memory_get` reads; empty when there are none. It comes last, since a
     * saved fact changes it for the next session while the parts before it stay the same.
     */
    public val memoryIndex: String = "",
    /**
     * The repo map; empty when there is none. The session fills it in, and it stands after everything else because it
     * is the one part a running session may replace.
     */
    public val repoMap: String = "",
) {
    internal fun block(head: String): String {
        val map = if (repoMap.isEmpty()) "" else "<repo_map>\n${repoMap.trimEnd('\n')}\n</repo_map>"
        return listOf(instructions, skillsIndex, memoryIndex, map)
            .filter { it.isNotEmpty() }
            .fold(head) { block, part -> "$block\n$part" }
    }
}

/**
 * Builds the request of one provider call.
 *
 * The system prompt has four blocks in a fixed order: the tool list, the prompt, the instructions, and a volatile
 * block (date, working directory, permission mode). The first three stay byte for byte the same from call to
 * call, so a provider's prompt cache keeps hitting; everything that changes goes into the fourth, after the last
 * cache breakpoint in the system prompt. There are two exceptions, and each re-caches the prefix once: a deferred tool
 * the model found, whose spec joins the end of the tool list, and a repo map that was drawn anew.
 */
public object Context {
    /** The system prompt of every session. */
    public const val PROMPT: String =
        "You are cox, a terminal coding agent. Follow instruction files in system[2]. Prefer the smallest change " +
            "that satisfies the user. Do not invent dates, cwd, or secrets; those belong in the volatile block " +
            "after the last cache breakpoint.\n"

    private const val INSTRUCTIONS = "Follow repository instruction files when present."

    // The blocks of the system prompt, by position.
    private const val TOOLS_BLOCK = 0
    private const val PROMPT_BLOCK = 1
    private const val INSTRUCTIONS_BLOCK = 2

    // A provider takes a few breakpoints at most: one after the stable system blocks, two at the tail of the
    // conversation, so the newest turn extends a cached prefix instead of replacing it.
    private const val MAX_BREAKPOINTS = 3
    private const val TAIL_BREAKPOINTS = 2

    /**
     * The request for [messages] on [route]. [tools] are the specs it carries, in this order, as [offeredTools]
     * gives them. [stable] follows the instructions line in the instructions block.
     */
    public fun assemble(
        messages: List<Message>,
        route: Route,
        tools: List<ToolSpec>,
        around: Surroundings,
        stable: Stable = Stable(),
    ): Request {
        val system =
            listOf(
                SystemBlock(CoxJson.encodeToString(ListSerializer(ToolSpec.serializer()), tools), cache = true),
                SystemBlock(PROMPT, cache = true),
                SystemBlock(stable.block(INSTRUCTIONS), cache = true),
                SystemBlock(around.text(), cache = false),
            )
        return Request(
            tier = route.tier,
            job = Job.Main,
            model = route.model,
            system = system,
            tools = tools,
            messages = messages,
            effort = route.effort,
            maxTokens = route.maxTokens,
            thinking = route.thinking,
            cacheBreakpoints = breakpoints(system.size, messages.size),
            stopSequences = emptyList(),
        )
    }

    /** The cache breakpoints, as indices into the system blocks followed by the messages. */
    internal fun breakpoints(
        systemBlocks: Int,
        messages: Int,
    ): List<Int> {
        val tail = (messages - TAIL_BREAKPOINTS until messages).filter { it >= 0 }.map { systemBlocks + it }
        return (listOf(INSTRUCTIONS_BLOCK) + tail).distinct().take(MAX_BREAKPOINTS)
    }

    /**
     * The content of a user message: the images in the order they were attached, then the text, then every text
     * file as a tagged block, which every wire can carry. Images lead because a model reads a picture best
     * before the question about it. The live turn and the rebuild from a rollout both go through here.
     */
    public fun attachedContent(
        text: String,
        attachments: List<Attachment>,
    ): List<Content> {
        val (images, files) = attachments.partition(::isImage)
        return images.map { Content.Image(it.mediaType.lowercase(), it.dataB64) } +
            Content.Text(text) +
            files.mapNotNull { file ->
                textBody(file)?.let { body ->
                    val name = debugQuote(file.name)
                    val type = debugQuote(file.mediaType.lowercase())
                    Content.Text("<attachment name=$name media_type=$type>\n$body\n</attachment>")
                }
            }
    }

    /**
     * Splits [attachments] into the ones a user message carries and the reason each of the others is held back.
     * A text file must be UTF-8. An image must pass the one image check, and [model] must take images on its
     * provider, which [images] says. The text of the turn goes either way.
     */
    public fun admit(
        attachments: List<Attachment>,
        model: ModelId,
        images: Boolean,
    ): Pair<List<Attachment>, List<String>> {
        val kept = ArrayList<Attachment>()
        val held = ArrayList<String>()
        for (attachment in attachments) {
            val refusal = refusal(attachment, model, images)
            if (refusal == null) kept += attachment else held += refusal
        }
        return kept to held
    }

    private fun refusal(
        attachment: Attachment,
        model: ModelId,
        images: Boolean,
    ): String? {
        val name = debugQuote(attachment.name)
        // A broken image is refused whatever the model takes: the user learns the file is bad, not the route.
        val broken = if (isImage(attachment)) Images.validate(attachment) else null
        return when {
            !isImage(attachment) && textBody(attachment) != null -> {
                null
            }

            !isImage(attachment) -> {
                "attachment $name not sent: ${attachment.mediaType.lowercase()} is neither a " +
                    "png/jpeg/gif/webp image nor UTF-8 text"
            }

            broken != null -> {
                "attachment $name dropped: ${broken.describe()}"
            }

            images -> {
                null
            }

            else -> {
                "attachment $name not sent: ${model.value} does not take images on this provider " +
                    "(a chat-api model opts in with `images = true` on its `models` entry)"
            }
        }
    }

    private fun isImage(attachment: Attachment): Boolean = attachment.mediaType.lowercase() in Images.TYPES

    private fun textBody(attachment: Attachment): String? =
        try {
            Base64.decode(attachment.dataB64).decodeToString(throwOnInvalidSequence = true)
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: CharacterCodingException) {
            null
        }

    /**
     * Where the tokens of [request] go: [total], the estimate of the whole request, shared out by rendered bytes
     * among the tool list, the prompt, the instructions and the conversation. The shares are rounded
     * cumulatively, so they always sum to [total]. [window] is the model's context window when known, and
     * [lastUsage] says how much the previous call read from cache.
     */
    public fun breakdown(
        request: Request,
        total: Int,
        window: Int?,
        lastUsage: Usage?,
    ): ContextBreakdown {
        val weights = LongArray(Segment.entries.size)
        request.system.forEachIndexed { index, block ->
            val segment =
                when (index) {
                    TOOLS_BLOCK -> Segment.TOOLS
                    PROMPT_BLOCK -> Segment.SYSTEM
                    INSTRUCTIONS_BLOCK -> Segment.INSTRUCTIONS
                    else -> Segment.VOLATILE
                }
            weights[segment.ordinal] += utf8Bytes(block.text) + 1
        }
        // An image has no bytes to weigh. The estimate charges it a flat cost, and the same cost goes to the
        // conversation before the bytes share out the rest.
        var imageTokens = 0L
        for (content in request.messages.flatMap { it.content }) {
            if (content is Content.Image) {
                imageTokens += IMAGE_TOKEN_ESTIMATE
            } else {
                weights[Segment.HISTORY.ordinal] += utf8Bytes(CoxJson.encodeToString(Content.serializer(), content))
            }
        }
        val images = imageTokens.coerceAtMost(total.toLong())
        val rest = total - images
        val sum = weights.sum()
        val shares = LongArray(weights.size)
        var seen = 0L
        var given = 0L
        for (index in weights.indices) {
            seen += weights[index]
            val upTo = if (sum == 0L) 0L else rest * seen / sum
            shares[index] = upTo - given
            given = upTo
        }
        // A request with no bytes still costs something; the volatile block is the catch-all.
        if (sum == 0L) shares[Segment.VOLATILE.ordinal] += rest
        return ContextBreakdown(
            window = window,
            total = total,
            system = (shares[Segment.SYSTEM.ordinal] + shares[Segment.VOLATILE.ordinal]).toInt(),
            tools = shares[Segment.TOOLS.ordinal].toInt(),
            instructions = shares[Segment.INSTRUCTIONS.ordinal].toInt(),
            history = (shares[Segment.HISTORY.ordinal] + images).toInt(),
            cached = lastUsage?.cacheReadTokens ?: 0,
        )
    }

    // In the order the shares are rounded: a later segment takes what rounding left over.
    private enum class Segment { TOOLS, SYSTEM, INSTRUCTIONS, VOLATILE, HISTORY }
}
