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
        // The JNI class of the llama.cpp engine, also compiled from where it lives.
        kotlin.srcDir(rootDir.resolve("../llama/src/main/java"))
        kotlin.include("ai/alal/llama/LlamaJni.kt")
        // The desktop stand-in for Android's generated BuildConfig.
        kotlin.include("ai/alal/app/BuildConfig.kt")
        // The patterns apply to every source folder of this set: the desktop code plus the listed shared files.
        kotlin.include("ai/alal/desktop/**")
        kotlin.include(sharedSources)
    }
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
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

// Native code: the vendored llama.cpp with the Android app's JNI wrapper (native/CMakeLists.txt)
// and the Rust core, both built for this computer and bundled inside the app. CPU only.
val nativeDir = layout.buildDirectory.dir("native")
val nativeJobs = providers.gradleProperty("nativeJobs")
    .orElse((Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(2).toString())

val cmakeConfigure by tasks.registering(Exec::class) {
    inputs.file("native/CMakeLists.txt")
    outputs.file(nativeDir.map { it.file("llama/CMakeCache.txt") })
    commandLine(
        "cmake", "-S", "native", "-B", nativeDir.get().dir("llama").asFile.path,
        "-DCMAKE_BUILD_TYPE=Release", "-DJAVA_HOME=${System.getProperty("java.home")}",
    )
}

// Always asks the native build tool, which rebuilds only what changed.
val cmakeBuild by tasks.registering(Exec::class) {
    dependsOn(cmakeConfigure)
    commandLine("cmake", "--build", nativeDir.get().dir("llama").asFile.path, "--target", "alal-llama", "-j", nativeJobs.get())
}

val cargoBuild by tasks.registering(Exec::class) {
    commandLine(
        "cargo", "build", "--release", "--locked", "--jobs", nativeJobs.get(),
        "--manifest-path", rootDir.resolve("../core-rs/Cargo.toml").path,
        "--target-dir", nativeDir.get().dir("rust").asFile.path,
    )
}

// Everything the app loads at run time, in the folder Compose packs for linux-x64.
val appResources = layout.buildDirectory.dir("appResources")
val nativeLibs by tasks.registering(Sync::class) {
    dependsOn(cmakeBuild, cargoBuild)
    from(nativeDir.map { it.dir("llama/lib") }) { include("*.so") }
    from(nativeDir.map { it.dir("llama/bin") }) { include("*.so") }
    from(nativeDir.map { it.dir("rust/release") }) { include("libalal_core.so") }
    into(appResources.map { it.dir("linux-x64") })
}

tasks.matching { it.name == "prepareAppResources" }.configureEach { dependsOn(nativeLibs) }

tasks.test {
    useJUnit()
    dependsOn(nativeLibs)
    systemProperty("alal.native.dir", appResources.get().dir("linux-x64").asFile.path)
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
            appResourcesRootDir.set(appResources)
        }
    }
}
