package cox.protocol

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ImagesTest {
    private val png = bytes(0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0, 0, 0, '\r', 'I', 'H', 'D', 'R')
    private val jpeg = bytes(0xff, 0xd8, 0xff, 0xe0, 0, 0x10, 'J', 'F', 'I', 'F', 0)
    private val gif87 = bytes('G', 'I', 'F', '8', '7', 'a', 1, 0, 1, 0)
    private val gif89 = bytes('G', 'I', 'F', '8', '9', 'a', 1, 0, 1, 0)
    private val webp = bytes('R', 'I', 'F', 'F', 0x24, 0, 0, 0, 'W', 'E', 'B', 'P', 'V', 'P', '8', ' ')

    private fun bytes(vararg parts: Any): ByteArray =
        ByteArray(parts.size) { index ->
            when (val part = parts[index]) {
                is Char -> part.code.toByte()
                is Int -> part.toByte()
                else -> error("a byte is written as a Char or an Int")
            }
        }

    private fun encoded(
        mediaType: String,
        bytes: ByteArray,
    ) = Attachment("x", mediaType, Base64.encode(bytes))

    private fun output(structured: JsonObject) = ToolOutput(text = "", isError = false, structured = structured)

    @Test
    fun sniffNamesEachAcceptedFormat() {
        assertEquals("image/png", Images.sniff(png))
        assertEquals("image/jpeg", Images.sniff(jpeg))
        assertEquals("image/gif", Images.sniff(gif87))
        assertEquals("image/gif", Images.sniff(gif89))
        assertEquals("image/webp", Images.sniff(webp))
    }

    @Test
    fun sniffRefusesAnythingElse() {
        val wave = bytes('R', 'I', 'F', 'F', 0x24, 0, 0, 0, 'W', 'A', 'V', 'E', 'f', 'm', 't', ' ')

        assertNull(Images.sniff("hello, world".encodeToByteArray()))
        assertNull(Images.sniff(ByteArray(0)))
        assertNull(Images.sniff(wave))
        assertNull(Images.sniff(png.copyOf(3)))
        assertNull(Images.sniff("RIFF".encodeToByteArray()))
    }

    @Test
    fun anImageAtTheCapIsAcceptedAndOneByteOverIsTooLarge() {
        val atCap = png.copyOf(Images.MAX_BYTES)

        assertEquals("image/png", Images.attachment("big.png", atCap).mediaType)
        val failure =
            assertFailsWith<ImageException> { Images.attachment("big.png", atCap.copyOf(Images.MAX_BYTES + 1)) }

        assertEquals(ImageError.TooLarge(Images.MAX_BYTES + 1, Images.MAX_BYTES), failure.error)
        assertEquals("image is 3750001 bytes, over the 3750000-byte cap", failure.message)
    }

    @Test
    fun bytesThatAreNotAnImageAreRefused() {
        val failure = assertFailsWith<ImageException> { Images.attachment("a.txt", "plain text".encodeToByteArray()) }

        assertEquals(ImageError.NotAnImage, failure.error)
    }

    @Test
    fun anAttachmentMadeHerePassesTheCheck() {
        val attachment = Images.attachment("shot.png", png)

        assertEquals("shot.png", attachment.name)
        assertEquals(Base64.encode(png), attachment.dataB64)
        assertNull(Images.validate(attachment))
        assertNull(Images.validate(attachment.copy(mediaType = "IMAGE/PNG")))
    }

    @Test
    fun base64OverTheCapIsRefusedBeforeItIsDecoded() {
        val over = png.copyOf(Images.MAX_BYTES + 3)

        assertEquals(
            ImageError.TooLarge(Images.MAX_BYTES + 3, Images.MAX_BYTES),
            Images.validate(encoded("image/png", over)),
        )
    }

    @Test
    fun aDeclaredTypeTheBytesContradictIsRefused() {
        val error = Images.validate(encoded("image/png", jpeg))

        assertEquals(ImageError.MediaTypeMismatch("image/png", "image/jpeg"), error)
        assertEquals("declared image/png, but the bytes are image/jpeg", error?.describe())
    }

    @Test
    fun badBase64IsRefusedEvenAfterAValidPrefix() {
        val attachment = encoded("image/png", png)

        assertEquals(ImageError.BadBase64, Images.validate(attachment.copy(dataB64 = attachment.dataB64 + "!!!!")))
    }

    @Test
    fun encodedBytesThatAreNotAnImageAreRefused() {
        val error = Images.validate(encoded("image/png", "not an image".encodeToByteArray()))

        assertEquals(ImageError.NotAnImage, error)
        assertEquals("not a PNG, JPEG, GIF or WebP image", error?.describe())
    }

    @Test
    fun takingTheImageOutDropsAPayloadItLeavesEmpty() {
        val taken = Images.takeStructured(output(Images.toStructured("image/gif", gif89)))

        assertEquals("image/gif", taken?.mediaType)
        assertEquals(Base64.encode(gif89), taken?.dataB64)
        assertNull(taken?.rest?.structured)
    }

    @Test
    fun otherKeysStayAndAnOutputWithoutAnImageIsLeftAlone() {
        val payload = JsonObject(Images.toStructured("image/webp", webp) + ("lines" to JsonPrimitive(3)))
        val lines = buildJsonObject { put("lines", 3) }

        val taken = Images.takeStructured(output(payload))

        assertEquals(lines, taken?.rest?.structured)
        assertNull(Images.takeStructured(output(lines)))
        assertNull(Images.takeStructured(ToolOutput(text = "", isError = false)))
    }
}
