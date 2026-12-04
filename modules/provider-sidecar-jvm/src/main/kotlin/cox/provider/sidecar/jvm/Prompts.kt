package cox.provider.sidecar.jvm

import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.prompt.Prompt
import ai.koog.prompt.message.AttachmentContent
import ai.koog.prompt.message.AttachmentSource
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart
import ai.koog.prompt.message.RequestMetaInfo
import ai.koog.prompt.message.ResponseMetaInfo
import ai.koog.prompt.params.LLMParams
import cox.protocol.CallId
import cox.protocol.Content
import cox.protocol.Request
import cox.protocol.Role
import cox.provider.openai.systemText
import cox.provider.openai.wireText
import cox.provider.wireText

/**
 * A cox [Request] as Koog's prompt: one Koog message per cox message, so a cache breakpoint still names the same
 * message. Thinking blocks are not replayed, as the native wires replay none to a model they cannot vouch for.
 */
internal object Prompts {
    /** [openAi] joins the system blocks and puts a tool error in the result's text, as both OpenAI wires do. */
    fun of(
        request: Request,
        openAi: Boolean,
        params: LLMParams,
    ): Prompt {
        val names =
            request.messages
                .flatMap { it.content }
                .filterIsInstance<Content.ToolUse>()
                .associate { it.id to it.name }
        val messages =
            buildList {
                system(request, openAi)?.let(::add)
                request.messages.forEach { message ->
                    if (message.role == Role.USER) {
                        add(Message.User(message.content.mapNotNull { user(it, names, openAi) }, RequestMetaInfo.Empty))
                    } else {
                        add(Message.Assistant(message.content.mapNotNull(::assistant), ResponseMetaInfo.Empty))
                    }
                }
            }
        return Prompt(messages, PROMPT_ID, params)
    }

    /** The tools by name only: their schemas go into the body as cox wrote them, past Koog's typed parameters. */
    fun tools(request: Request): List<ToolDescriptor> = request.tools.map { ToolDescriptor(it.name, it.description) }

    private fun system(
        request: Request,
        openAi: Boolean,
    ): Message.System? {
        val parts =
            if (openAi) {
                listOfNotNull(systemText(request)?.let { MessagePart.Text(it) })
            } else {
                request.system.map { MessagePart.Text(it.text) }
            }
        return parts.takeIf { it.isNotEmpty() }?.let { Message.System(it, RequestMetaInfo.Empty) }
    }

    private fun user(
        content: Content,
        names: Map<CallId, String>,
        openAi: Boolean,
    ): MessagePart.RequestPart? =
        when (content) {
            is Content.Text -> {
                MessagePart.Text(content.text)
            }

            is Content.Pointer -> {
                MessagePart.Text(content.wireText())
            }

            is Content.Image -> {
                val source =
                    AttachmentSource.Image(
                        content = AttachmentContent.Binary.Base64(content.dataB64),
                        format = content.mediaType.substringAfter('/'),
                        mimeType = content.mediaType,
                    )
                MessagePart.Attachment(source)
            }

            is Content.ToolResult -> {
                val output = if (openAi) content.wireText() else content.content
                MessagePart.Tool.Result(content.callId.value, names[content.callId].orEmpty(), output, content.isError)
            }

            else -> {
                null
            }
        }

    private fun assistant(content: Content): MessagePart.ResponsePart? =
        when (content) {
            is Content.Text -> MessagePart.Text(content.text)
            is Content.Pointer -> MessagePart.Text(content.wireText())
            is Content.ToolUse -> MessagePart.Tool.Call(content.id.value, content.name, content.input.toString())
            else -> null
        }

    // Koog wants a prompt id; no vendor ever sees it.
    private const val PROMPT_ID = "cox"
}
