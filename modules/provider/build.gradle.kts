// What every wire shares: the HTTP seam, SSE framing, retry, error mapping and credential lookup. A wire module
// adds the two things that are its own: the request body and the stream state machine.
import cox.buildlogic.embeddedFixtures

plugins {
    id("cox.module")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":protocol"))
            // The price table costs a call where it is made, so no caller looks prices up itself.
            api(project(":models"))
        }
        // The kit's client exists on the native targets only; the JVM target stays a test bed for the wires.
        nativeMain.dependencies {
            // `api`: KitTransport takes the kit's client and factory.
            api(libs.pyrlyn.kit.http.ktor)
            // The client for `cox_http` and plugin downloads, which must not follow redirects; the kit's always
            // does. The engine is the one the kit links in. Its URL builder resolves a redirect's `Location`.
            implementation(libs.ktor.client.core)
        }
        nativeTest.dependencies {
            implementation(libs.pyrlyn.kit.loopback)
        }
        commonTest {
            // The model list a live LM Studio server answered with.
            kotlin.srcDir(embeddedFixtures("fixtures/lmstudio", "cox.provider.lmstudio", "LmStudioFixtures"))
            dependencies {
                // The scripted transport lives with the other test doubles, which build on this module.
                implementation(project(":provider-testkit"))
                implementation(libs.kotlinx.coroutines.test)
            }
        }
    }
}
