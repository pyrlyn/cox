// The provider sidecar: a JVM program that makes cox's provider calls with Koog and answers over its stdio. See
// docs/design/koog-sidecar.md. `sidecarJar` is what ships, next to cox, in `<cox home>/sidecar/`.
plugins {
    id("cox.jvm-app")
    id("org.jetbrains.kotlin.plugin.serialization")
}

dependencies {
    implementation(project(":protocol"))
    implementation(project(":models"))
    implementation(project(":provider"))
    // The native wires' own rules (cache marks, header values, system and tool result text), so both engines
    // write the same thing.
    implementation(project(":provider-anthropic"))
    implementation(project(":provider-openai"))
    // The wire shapes, compiled from the same source as the native end.
    implementation(project(":provider-sidecar"))
    implementation(project(":jsonrpc"))
    implementation(libs.koog.anthropic.client)
    implementation(libs.koog.openai.client)
    implementation(libs.koog.http.client.ktor)
    // Koog's own logger, named in its HTTP client factory's signature; Koog brings it at run time.
    compileOnly(libs.kotlin.logging)
    // The JDK's own HTTP client under Ktor: no extra native code in the jar.
    implementation(libs.ktor.client.java)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.kotlinx.coroutines.test)
}

// The Koog version the sidecar reports to cox in `initialize`.
tasks.processResources {
    val koog = libs.versions.koog.get()
    inputs.property("koog", koog)
    filesMatching("cox-sidecar.properties") { expand("koog" to koog) }
}

application {
    mainClass.set("cox.provider.sidecar.jvm.MainKt")
}

// One jar with every dependency in it, so cox starts the sidecar with `java -jar` and no classpath to assemble.
val sidecarJar =
    tasks.register<Jar>("sidecarJar") {
        archiveFileName.set("cox-provider-sidecar.jar")
        manifest { attributes("Main-Class" to application.mainClass) }
        from(sourceSets.main.map { it.output })
        from(configurations.runtimeClasspath.map { jars -> jars.map { zipTree(it) } })
        // A signature of one dependency is wrong for the merged jar, and a module descriptor would make it a module.
        exclude(
            "META-INF/*.SF",
            "META-INF/*.DSA",
            "META-INF/*.RSA",
            "module-info.class",
            "META-INF/versions/*/module-info.class",
        )
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    }

// The end-to-end test runs the jar that ships, not the classes on the test classpath.
tasks.test {
    dependsOn(sidecarJar)
    val jar = sidecarJar.flatMap { it.archiveFile }
    jvmArgumentProviders += CommandLineArgumentProvider { listOf("-Dcox.sidecar.jar=${jar.get().asFile.absolutePath}") }
    systemProperty("cox.fixtures", rootDir.resolve("fixtures").absolutePath)
}
