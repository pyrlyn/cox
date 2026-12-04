package cox.protocol

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.io.encoding.Base64

/** Why bytes or an attachment are not an image cox sends. */
public sealed interface ImageError {
    /** The bytes are not PNG, JPEG, GIF or WebP. */
    public data object NotAnImage : ImageError

    /** The decoded image is over the cap. */
    public data class TooLarge(
        /** The image's size in raw bytes. */
        public val bytes: Int,
        /** The cap it exceeds. */
        public val cap: Int,
    ) : ImageError

    /** The declared media type is not what the bytes are. */
    public data class MediaTypeMismatch(
        /** The media type the attachment claims. */
        public val declared: String,
        /** The media type the bytes carry. */
        public val sniffed: String,
    ) : ImageError

    /** The data is not standard padded base64. */
    public data object BadBase64 : ImageError

    /** The text shown to the user. */
    public fun describe(): String =
        when (this) {
            NotAnImage -> "not a PNG, JPEG, GIF or WebP image"
            is TooLarge -> "image is $bytes bytes, over the $cap-byte cap"
            is MediaTypeMismatch -> "declared $declared, but the bytes are $sniffed"
            BadBase64 -> "image data is not valid base64"
        }
}

/**
 * The one image check: the format by its first bytes, the size, the encoding. Surfaces, tools and the core all
 * call it, so there is no second check anywhere. It is pure: bytes in, an answer out.
 */
public object Images {
    /**
     * The largest image cox sends, in raw bytes: 5,000,000 base64 bytes, the smallest per-image limit any
     * supported host documents.
     */
    public const val MAX_BYTES: Int = 3_750_000

    public const val PNG: String = "image/png"
    public const val JPEG: String = "image/jpeg"
    public const val GIF: String = "image/gif"
    public const val WEBP: String = "image/webp"

    /** The formats every wire takes, so an image that passes never needs a per-wire fallback. */
    public val TYPES: Set<String> = setOf(PNG, JPEG, GIF, WEBP)

    // The key of a tool output's structured payload that carries its image.
    private const val STRUCTURED_KEY = "image"
    private const val MEDIA_TYPE_KEY = "media_type"
    private const val DATA_KEY = "data_b64"

    private const val BASE64_QUANTUM = 4
    private const val BYTES_PER_QUANTUM = 3
    private const val MAX_PADDING = 2
    private const val WEBP_TAG_AT = 8

    // A PNG opens with a byte outside ASCII, so a text file is never mistaken for one.
    private const val PNG_LEAD = 0x89
    private const val JPEG_MARKER = 0xFF
    private const val JPEG_START_OF_IMAGE = 0xD8
    private val PNG_MAGIC = byteArrayOf(PNG_LEAD.toByte()) + "PNG".encodeToByteArray()
    private val JPEG_MAGIC = byteArrayOf(JPEG_MARKER.toByte(), JPEG_START_OF_IMAGE.toByte(), JPEG_MARKER.toByte())
    private val GIF_MAGICS = listOf("GIF87a", "GIF89a").map { it.encodeToByteArray() }
    private val RIFF_MAGIC = "RIFF".encodeToByteArray()
    private val WEBP_TAG = "WEBP".encodeToByteArray()

    /** The media type of [bytes] by their first bytes, or `null` for anything but the four formats. */
    public fun sniff(bytes: ByteArray): String? =
        when {
            bytes.has(PNG_MAGIC) -> PNG
            bytes.has(JPEG_MAGIC) -> JPEG
            GIF_MAGICS.any { bytes.has(it) } -> GIF
            bytes.has(RIFF_MAGIC) && bytes.has(WEBP_TAG, at = WEBP_TAG_AT) -> WEBP
            else -> null
        }

    /** Checks raw [bytes] and wraps them as an attachment named [name]. A refusal is an [ImageException]. */
    public fun attachment(
        name: String,
        bytes: ByteArray,
    ): Attachment {
        val mediaType = check(bytes)
        return Attachment(name, mediaType, Base64.encode(bytes))
    }

    /**
     * What is wrong with an attachment that arrived already encoded, from a surface or a resumed rollout: its
     * size, its base64, its format, a declared type the bytes contradict. `null` when it is an image cox sends.
     */
    public fun validate(attachment: Attachment): ImageError? {
        val encoded = attachment.dataB64
        // The decoded length follows from the encoded one, so an image that is too large is refused before
        // anything is allocated for it.
        val padding = encoded.takeLastWhile { it == '=' }.length.coerceAtMost(MAX_PADDING)
        val size = (encoded.length / BASE64_QUANTUM * BYTES_PER_QUANTUM - padding).coerceAtLeast(0)
        val decoded =
            if (size > MAX_BYTES) {
                null
            } else {
                try {
                    Base64.decode(encoded)
                } catch (_: IllegalArgumentException) {
                    return ImageError.BadBase64
                }
            }
        val sniffed = decoded?.let(::sniff)
        return when {
            decoded == null -> {
                ImageError.TooLarge(size, MAX_BYTES)
            }

            sniffed == null -> {
                ImageError.NotAnImage
            }

            !attachment.mediaType.equals(sniffed, ignoreCase = true) -> {
                ImageError.MediaTypeMismatch(attachment.mediaType, sniffed)
            }

            else -> {
                null
            }
        }
    }

    /** The structured payload of a tool output that returns an image. [mediaType] is what [sniff] said. */
    public fun toStructured(
        mediaType: String,
        bytes: ByteArray,
    ): JsonObject =
        buildJsonObject {
            putJsonObject(STRUCTURED_KEY) {
                put(MEDIA_TYPE_KEY, mediaType)
                put(DATA_KEY, Base64.encode(bytes))
            }
        }

    /**
     * Splits the image out of [output]: the media type and the base64 data, and the output without them. A
     * payload the image leaves empty is dropped, so the output reads as it would without the image. `null` when
     * the output carries no image.
     */
    public fun takeStructured(output: ToolOutput): ToolImage? {
        val payload = output.structured as? JsonObject
        val image = payload?.get(STRUCTURED_KEY) as? JsonObject
        val mediaType = (image?.get(MEDIA_TYPE_KEY) as? JsonPrimitive)?.takeIf { it.isString }?.content
        val data = (image?.get(DATA_KEY) as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (payload == null || mediaType == null || data == null) return null
        val rest = JsonObject(payload - STRUCTURED_KEY)
        return ToolImage(mediaType, data, output.copy(structured = rest.takeIf { it.isNotEmpty() }))
    }

    private fun check(bytes: ByteArray): String {
        if (bytes.size > MAX_BYTES) throw ImageException(ImageError.TooLarge(bytes.size, MAX_BYTES))
        return sniff(bytes) ?: throw ImageException(ImageError.NotAnImage)
    }

    private fun ByteArray.has(
        magic: ByteArray,
        at: Int = 0,
    ): Boolean = size >= at + magic.size && magic.indices.all { this[at + it] == magic[it] }
}

/** The image a tool returned, unchecked, beside its output without it. */
public data class ToolImage(
    /** The media type the tool declared. */
    public val mediaType: String,
    /** The image, base64. */
    public val dataB64: String,
    /** The output as it reads without the image. */
    public val rest: ToolOutput,
)

/** An image refused in flight. */
public class ImageException(
    public val error: ImageError,
) : Exception(error.describe())
