import org.jetbrains.compose.desktop.application.dsl.TargetFormat

// Alal for Linux desktop. A standalone build: it reads shared Kotlin sources from the
// Android app's folder but does not touch or depend on the Android Gradle build.
plugins {
    kotlin("jvm") version "2.5.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
    id("org.jetbrains.compose") version "1.13.0"
}

group = "ai.alal"
version = providers.gradleProperty("alalDesktopVersion").get()

// Shared logic: the files listed in shared-sources.txt, compiled where they already live.
val sharedRoot = rootDir.resolve("../app/src/main/java")
val sharedSources: List<String> = file("shared-sources.txt").readLines()
    .map { it.trim() }
    .filter { it.isNotEmpty() && !it.startsWith("#") }

kotlin {
    jvmToolchain(17)
    sourceSets.main {
        kotlin.srcDir(sharedRoot)
        // The patterns apply to every source folder of this set: the desktop code plus the listed shared files.
        kotlin.include("ai/alal/desktop/**")
        kotlin.include(sharedSources)
    }
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    // Used by the shared agent and tool code. Android ships org.json; the desktop JVM does not.
    implementation("org.json:json:20261213")
    implementation("org.mozilla:rhino:1.7.15.1")

    testImplementation("junit:junit:4.13.2")
}

tasks.processResources {
    val appVersion = project.version.toString()
    inputs.property("version", appVersion)
    filesMatching("alal-desktop.properties") { expand("version" to appVersion) }
}

tasks.test {
    useJUnit()
}

compose.desktop {
    application {
        mainClass = "ai.alal.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Deb)
            packageName = "Alal"
            packageVersion = project.version.toString()
            description = "Private AI that runs on this computer"
            modules("jdk.unsupported")
        }
    }
}
