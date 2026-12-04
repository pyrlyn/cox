// Build logic of cox: the convention plugins (`cox.root`, `cox.module`) and the tasks behind `./gradlew check`.
plugins {
    `kotlin-dsl`
}

apply(from = "../gradle/mise-pins.gradle.kts")

@Suppress("UNCHECKED_CAST")
val misePins = extra["misePins"] as Map<String, String>

dependencies {
    implementation("org.jetbrains.kotlin:kotlin-gradle-plugin:${misePins.getValue("kotlin")}")
    // Not applied by the conventions: a module that has serializable types asks for the plugin by id.
    implementation("org.jetbrains.kotlin:kotlin-serialization:${misePins.getValue("kotlin")}")
    // Not applied by the conventions either: `:store` generates its queries from SQL with it.
    implementation(libs.sqldelight.gradle.plugin)
}
