// mise.toml is the only place a tool version lives. Both builds (build-logic and the root project) apply this
// script and read the pins from `extra["misePins"]`: a map from tool name to its pinned version.
// It is a script, not a class in build-logic, because build-logic itself needs the Kotlin pin before it compiles.

val miseToml =
    listOf(rootDir, rootDir.parentFile)
        .map { it.resolve("mise.toml") }
        .firstOrNull { it.isFile }
        ?: error("mise.toml not found next to $rootDir")

// Read through a provider so the configuration cache is invalidated when a pin changes.
val miseText = providers.fileContents(layout.projectDirectory.file(miseToml.absolutePath)).asText.get()

val pinPattern = Regex("""^"?(?<tool>[\w:./-]+)"?\s*=\s*(?:"(?<plain>[^"]+)"|\{.*?\bversion\s*=\s*"(?<table>[^"]+)")""")

extra["misePins"] =
    miseText
        .lineSequence()
        .map { it.trim() }
        .dropWhile { it != "[tools]" }
        .drop(1)
        .takeWhile { !it.startsWith("[") }
        .mapNotNull { pinPattern.find(it) }
        .associate { match ->
            val version = match.groups["plain"] ?: match.groups["table"]
            match.groups["tool"]!!.value to version!!.value
        }
