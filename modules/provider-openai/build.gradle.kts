// The OpenAI-shaped wires: Responses for OpenAI's own models, Chat Completions for everything that copies it
// (Ollama, vLLM, LM Studio, OpenRouter, DeepSeek, Gemini's compatible endpoint).
import cox.buildlogic.embeddedFixtures

plugins {
    id("cox.module")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":protocol"))
            api(project(":provider"))
            api(project(":models"))
        }
        commonTest {
            // The streams the archive recorded, and the snapshots of what it built and read from them.
            kotlin.srcDir(embeddedFixtures("fixtures/openai-chat", "cox.provider.openai", "ChatFixtures"))
            kotlin.srcDir(embeddedFixtures("fixtures/openai-responses", "cox.provider.openai", "ResponsesFixtures"))
            kotlin.srcDir(embeddedFixtures("fixtures/openai-snapshots", "cox.provider.openai", "SnapshotFixtures"))
            dependencies {
                implementation(project(":provider-testkit"))
                implementation(libs.kotlinx.coroutines.test)
            }
        }
    }
}
