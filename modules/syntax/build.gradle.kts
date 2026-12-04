// tree-sitter behind a small tree interface: the bash parse tree the risk classifier walks, the outlines of `read` and
// the highlight captures code is coloured by. The parser exists on the native targets only; the JVM target compiles
// the interface and what is written against it.
import cox.buildlogic.EmbedFixtures
import groovy.json.JsonSlurper
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.tasks.CInteropProcess

plugins {
    id("cox.module")
}

val pins = rootDir.resolve("data/grammars.json")
val fetchScript = rootDir.resolve("scripts/grammars.py")
val grammarsDir = layout.buildDirectory.dir("grammars")

// A grammar is generated C that no package manager ships for Kotlin/Native, so the script downloads the pinned
// sources and checks each file's hash; nothing of it is committed.
val fetchGrammars =
    tasks.register<Exec>("fetchGrammars") {
        description = "Downloads the tree-sitter grammar sources pinned in data/grammars.json into build/grammars."
        inputs.file(pins)
        inputs.file(fetchScript)
        outputs.dir(grammarsDir)
        commandLine("python3", fetchScript.path, "fetch", "--out", grammarsDir.get().asFile.path)
    }

// Each grammar's highlight queries, fetched and checked with its C, are compiled in as strings: Kotlin/Native has no
// resources, and a query is read once per grammar when the first block of it is coloured.
val highlightQueries =
    tasks.register<Sync>("highlightQueries") {
        from(fetchGrammars) { include("*/queries/*.scm") }
        into(layout.buildDirectory.dir("highlightQueries"))
    }

val embedHighlightQueries =
    tasks.register<EmbedFixtures>("embedHighlightQueries") {
        source.set(layout.dir(highlightQueries.map { it.destinationDir }))
        packageName.set("cox.syntax")
        objectName.set("HighlightQueries")
        outputDirectory.set(layout.buildDirectory.dir("generated/fixtures/HighlightQueries/kotlin"))
    }

/** Every C file the pins list, as `<grammar>/<path in its repository>`. */
fun grammarSources(): List<String> =
    grammarPins().flatMap { grammar ->
        (grammar["files"] as Map<*, *>).keys.map { "${grammar["name"]}/$it" }.filter { it.endsWith(".c") }
    }

fun grammarPins(): List<Map<*, *>> =
    ((JsonSlurper().parse(pins) as Map<*, *>)["grammars"] as List<*>).map {
        it as Map<*, *>
    }

/**
 * The include directories the pins name. A grammar finds its own headers next to its sources; only a file shared
 * between two grammars of one repository, sitting outside both, needs to be told where they are.
 */
fun grammarIncludes(): List<String> =
    grammarPins().mapNotNull { grammar -> grammar["include"]?.let { "${grammar["name"]}/$it" } }

kotlin {
    targets.withType<KotlinNativeTarget>().configureEach {
        compilations.getByName("main").cinterops.create("grammars") {
            defFile(file("src/nativeInterop/cinterop/grammars.def"))
            // cinterop compiles these with the target's own toolchain into the library, so no C compiler is
            // called from here and a Mac builds the Linux and Windows parsers as well.
            grammarSources().forEach {
                extraOpts(
                    "-Xcompile-source",
                    grammarsDir
                        .get()
                        .file(it)
                        .asFile.path,
                )
            }
            grammarIncludes().forEach {
                extraOpts(
                    "-Xsource-compiler-option",
                    "-I" +
                        grammarsDir
                            .get()
                            .dir(it)
                            .asFile.path,
                )
            }
            // Compiling sources into the library is only offered by the indirect call mode (KT-79749).
            extraOpts("-Xccall-mode", "indirect")
            // Generated tables: a parser built without optimisation is several times slower.
            extraOpts("-Xsource-compiler-option", "-O2")
            // cinterop hands every source to clang++, which would otherwise read the C as C++.
            extraOpts("-Xsource-compiler-option", "-x", "-Xsource-compiler-option", "c")
        }
    }

    sourceSets {
        nativeMain {
            kotlin.srcDir(embedHighlightQueries.flatMap { it.outputDirectory })
            dependencies {
                implementation(libs.ktreesitter)
            }
        }
    }
}

tasks.withType<CInteropProcess>().configureEach {
    dependsOn(fetchGrammars)
    inputs.dir(grammarsDir)
}
