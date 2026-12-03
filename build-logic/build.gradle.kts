// Build logic of cox: the convention plugins (`cox.root`, `cox.module`) and the tasks behind `./gradlew check`.
plugins {
    `kotlin-dsl`
}

apply(from = "../gradle/mise-pins.gradle.kts")

@Suppress("UNCHECKED_CAST")
val misePins = extra["misePins"] as Map<String, String>

dependencies {
    implementation("org.jetbrains.kotlin:kotlin-gradle-plugin:${misePins.getValue("kotlin")}")
}
