package cox.protocol

import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

class SubmissionWireTest {
    private fun encode(submission: Submission): String = CoxJson.encodeToString(Submission.serializer(), submission)

    @Test
    fun everySubmissionVariantRoundTripsThroughJson() {
        for (submission in allSubmissions()) {
            val back = CoxJson.decodeFromString(Submission.serializer(), encode(submission))
            assertEquals(submission, back, "round trip of $submission")
        }
    }

    @Test
    fun theSamplesCoverEverySubmissionVariant() {
        val declared =
            Submission
                .serializer()
                .descriptor
                .getElementDescriptor(1)
                .elementNames
                .toSet()
        val covered = allSubmissions().map { Json.parseToJsonElement(encode(it)).jsonObject.getValue("type") }
        assertEquals(declared, covered.map { it.jsonPrimitive.content }.toSet())
    }

    @Test
    fun aUnitVariantIsJustItsTag() {
        assertEquals("""{"type":"interrupt"}""", encode(Submission.Interrupt))
        assertEquals(
            Submission.Interrupt,
            CoxJson.decodeFromString(Submission.serializer(), """{"type":"interrupt"}"""),
        )
    }

    @Test
    fun userTurnUsesSnakeCaseFieldsInDeclarationOrder() {
        val json = encode(Submission.UserTurn("create hello.txt containing hi", emptyList(), confirmThink = false))
        assertEquals(
            """{"type":"user_turn","text":"create hello.txt containing hi","attachments":[],"confirm_think":false}""",
            json,
        )
    }

    @Test
    fun taskMessageWritesAnAbsentSenderAsNull() {
        val json = encode(Submission.TaskMessage(TaskId.new(), null, 0, "from the parent"))
        assertEquals(true, "\"from\":null" in json)
    }

    @Test
    fun decisionVariantsCarryTheirOwnFields() {
        val deny = CoxJson.encodeToString(Decision.serializer(), Decision.Deny("no"))
        assertEquals("""{"type":"deny","reason":"no"}""", deny)
        val allow = CoxJson.encodeToString(Decision.serializer(), Decision.AllowForSession)
        assertEquals("""{"type":"allow_for_session"}""", allow)
    }
}
