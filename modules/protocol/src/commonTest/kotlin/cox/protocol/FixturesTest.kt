package cox.protocol

import kotlin.test.Test
import kotlin.test.assertEquals

class FixturesTest {
    @Test
    fun embeddedFixtureIsTheFileByteForByte() {
        assertEquals("[[turn]]\ntext = \"hello from scripted\"\n", ScenarioFixtures.files.getValue("text_only.toml"))
    }
}
