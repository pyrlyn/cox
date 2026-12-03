// The byte-count estimate of a request: what the loop and every provider size a request with before any call.
import cox.buildlogic.embeddedFixtures

plugins {
    id("cox.module")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":protocol"))
        }
        commonTest {
            // Requests with a known token count: the estimate must stay within a band of each.
            kotlin.srcDir(embeddedFixtures("fixtures/count_tokens", "cox.tokens", "CountTokensFixtures"))
        }
    }
}
