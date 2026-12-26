import java.security.MessageDigest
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
        kotlin.include("ai/alal/llama/AsrJni.kt")
        // The JNI class of the image engine, the same way.
        kotlin.srcDir(rootDir.resolve("../imagegen/src/main/java"))
        kotlin.include("ai/alal/imagegen/SdJni.kt")
        // The desktop stand-in for Android's generated BuildConfig.
        kotlin.include("ai/alal/app/BuildConfig.kt")
        // The desktop stand-in for the Android app's phone-data summarizer.
        kotlin.include("ai/alal/app/personal/PersonalSummarizerDesktop.kt")
        // The desktop's voice pack folders, under the Android class name the shared voice code calls.
        kotlin.include("ai/alal/app/voice/neural/VoicePackManagerDesktop.kt")
        // The plain-Kotlin part of the Android app's SttPack.kt, cut out at build time (sttPackShared below).
        kotlin.srcDir(layout.buildDirectory.dir("generated/shared"))
        kotlin.include("ai/alal/app/voice/stt/SttPackShared.kt")
        // The desktop's network gate, under the Android class name the shared cloud, search and sign-in code calls.
        kotlin.include("ai/alal/app/net/NetworkPrivacyDesktop.kt")
        // The desktop's offline version of the Android app's ModelCatalog object.
        kotlin.include("ai/alal/app/inference/ModelCatalogDesktop.kt")
        // The patterns apply to every source folder of this set: the desktop code plus the listed shared files.
        kotlin.include("ai/alal/desktop/**")
        kotlin.include(sharedSources)
    }
}

// Speech: sherpa-onnx, the engine the Android app uses, at the same pinned version. It is not on
// Maven Central: the two jars come from the project's GitHub release and must match these checksums
// (the ones GitHub publishes for the release files). 1.13.8 is the last version with the built-in
// espeak-ng phonemizer that the Piper, Kokoro, Kitten and Matcha voices need. Never 2.x.
val sherpaVersion = "1.13.8"
val sherpaJvmJar = "sherpa-onnx-jvm-$sherpaVersion.jar"
val sherpaNativeJar = "sherpa-onnx-native-lib-linux-x64-$sherpaVersion.jar"
val sherpaSha256 = mapOf(
    sherpaJvmJar to "77b7b047fade4eadada96b568eb92615049aaf1dc317c7244e46c1ea38b9a63b",
    sherpaNativeJar to "30c93b59381113f9c20aedbbf9fc1ad399158f6bc03dddc0f8934a6e28e069ba",
)

// Checks both jars at every build, and fetches one that is missing (the only step that uses the network).
val sherpaFetch by tasks.registering {
    val script = rootDir.resolve("../scripts/fetch-verified.py")
    val libs = layout.projectDirectory.dir("libs").asFile
    val release = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaVersion"
    val wanted = sherpaSha256
    outputs.files(wanted.keys.map { File(libs, it) })
    outputs.upToDateWhen { false }
    doLast {
        libs.mkdirs()
        wanted.forEach { (name, sha) ->
            val file = File(libs, name)
            val have = if (file.isFile) {
                val digest = MessageDigest.getInstance("SHA-256")
                file.inputStream().use { input ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            } else ""
            if (have != sha) {
                if (have.isNotEmpty()) throw GradleException("$name does not have the pinned sha256. Delete ${file.path} and build again.")
                val fetch = ProcessBuilder("python3", script.path, "$release/$name", file.path, sha).inheritIO().start()
                if (fetch.waitFor() != 0) throw GradleException("$name could not be fetched with the pinned sha256.")
            }
        }
    }
}

// SttPack.kt of the Android app holds plain data (the speech recognition packs and their files) next to
// an Android class. This cuts the plain part out, unchanged, so there is still one copy of it.
val sttPackShared by tasks.registering {
    val source = rootDir.resolve("../app/src/main/java/ai/alal/app/voice/stt/SttPack.kt")
    val out = layout.buildDirectory.file("generated/shared/ai/alal/app/voice/stt/SttPackShared.kt")
    inputs.file(source)
    outputs.file(out)
    doLast {
        val text = source.readText()
        val from = text.indexOf("enum class SttKind")
        val manager = text.indexOf("class SttPackManager")
        if (from < 0 || manager < from) throw GradleException("SttPack.kt no longer has the expected layout")
        val to = text.lastIndexOf("\n/**", manager).takeIf { it > from } ?: manager
        out.get().asFile.apply { parentFile.mkdirs() }.writeText(
            "// Generated from the Android app's SttPack.kt. Do not edit.\npackage ai.alal.app.voice.stt\n\nimport java.io.File\n\n" +
                text.substring(from, to).trimEnd() + "\n"
        )
    }
}
tasks.matching { it.name == "compileKotlin" }.configureEach { dependsOn(sttPackShared, sherpaFetch) }

// The database driver's jar carries native code for every system it supports (about 24 MB).
// This repacks it with none: the one for this system goes beside the app's other native code (nativeLibs),
// so that the driver never unpacks it into a temp folder.
val sqliteDriver: Configuration by configurations.creating { isTransitive = false }
val sqliteLinuxJar by tasks.registering(Jar::class) {
    archiveBaseName.set("sqlite-jdbc-classes")
    archiveVersion.set("")
    destinationDirectory.set(layout.buildDirectory.dir("repacked"))
    includeEmptyDirs = false
    from({ sqliteDriver.map { zipTree(it) } }) {
        exclude("META-INF/MANIFEST.MF", "META-INF/versions/**", "META-INF/native-image/**")
        exclude("org/sqlite/native/**")
    }
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    // Used by the shared agent and tool code. Android ships org.json; the desktop JVM does not.
    implementation("org.json:json:20261213")
    // The HTTP client the Android app uses, same version. Only ai.alal.desktop.net touches it.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.mozilla:rhino:1.7.15.1")
    // Reads mail over IMAP: the JVM build of the library the Android app uses (android-mail 1.6.x).
    // It gets its connections from ai.alal.desktop.net.NetworkGate and opens none itself.
    implementation("com.sun.mail:jakarta.mail:1.6.8")

    // Encrypted storage: SQLite with SQLCipher-compatible page encryption (SQLite3 Multiple Ciphers).
    // Only its Linux x86-64 native code is shipped: see sqliteLinuxJar below.
    sqliteDriver("io.github.willena:sqlite-jdbc:3.53.4.0")
    implementation(files(sqliteLinuxJar))
    // Text out of PDF files. The Android app uses the Android port of this same library.
    implementation("org.apache.pdfbox:pdfbox:3.0.8")
    // Speech synthesis and recognition (see sherpaFetch above). Its native code is bundled by nativeLibs.
    implementation(files("libs/$sherpaJvmJar") { builtBy(sherpaFetch) })
    // Unpacks voice pack archives (.tar.bz2). The Android app uses the same library.
    implementation("org.apache.commons:commons-compress:1.28.0")
    // The database key lives in the desktop keyring (Secret Service, over D-Bus).
    implementation("de.swiesend:secret-service:1.8.1-jdk17")
    // Argon2id, for the passphrase fallback when there is no keyring.
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    // The libraries above log through SLF4J. Nothing is logged: this binding discards it all.
    implementation("org.slf4j:slf4j-nop:2.0.20")
    // Room's annotations only (no Room runtime), so the Android entities and DAO interfaces
    // compile unchanged and the desktop database keeps their table and column names.
    implementation("androidx.room:room-common:2.8.5")

    testImplementation("junit:junit:4.13.2")
    // A local HTTPS server and a certificate for it: tests never touch the real internet.
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    // A mail server inside the test, for the same library.
    testImplementation("com.icegreen:greenmail:1.6.15")
}

// The catalogue's public key, read from the Android source so there is one copy of it.
val catalogKey by tasks.registering {
    val source = rootDir.resolve("../app/src/main/java/ai/alal/app/inference/ModelCatalog.kt")
    val out = layout.buildDirectory.file("generated/catalog/alal-catalog.properties")
    val imageSource = rootDir.resolve("../app/src/main/java/ai/alal/app/agent/ImageModelStore.kt")
    inputs.file(source)
    inputs.file(imageSource)
    outputs.file(out)
    doLast {
        val key = Regex("""PUBLIC_KEY\s*=\s*"([A-Za-z0-9+/=]+)"""").find(source.readText())?.groupValues?.get(1)
            ?: error("PUBLIC_KEY not found in ${source.path}")
        // Where the signed model list is published, and the pinned image model's address: also the Android app's.
        val url = Regex("""const val URL\s*=\s*"(https://[^"]+)"""").find(source.readText())?.groupValues?.get(1)
            ?: error("URL not found in ${source.path}")
        val builtIn = Regex("""BUILT_IN_VERSION\s*=\s*(\d+)""").find(source.readText())?.groupValues?.get(1)
            ?: error("BUILT_IN_VERSION not found in ${source.path}")
        val image = Regex("""BUILTIN_URL\s*=\s*"(https://[^"]+)"\s*\+\s*"([^"]+)"""").find(imageSource.readText())
            ?.let { it.groupValues[1] + it.groupValues[2] } ?: error("BUILTIN_URL not found in ${imageSource.path}")
        out.get().asFile.apply { parentFile.mkdirs() }.writeText("publicKey=$key\ncatalogUrl=$url\nimageModelUrl=$image\nbuiltInVersion=$builtIn\n")
    }
}

tasks.processResources {
    // The signed model catalogue and its public key, bundled so it is verified offline.
    from(rootDir.resolve("../catalog")) {
        include("models.json", "models.json.sig")
        into("catalog")
    }
    from(catalogKey)
    // The window's icon: the same picture as the launcher entry's.
    from("packaging/alal.png")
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

// The image engine: the vendored stable-diffusion.cpp with the Android app's JNI wrapper
// (native/sd/CMakeLists.txt), one self-contained library next to the chat engine's.
val sdConfigure by tasks.registering(Exec::class) {
    inputs.file("native/sd/CMakeLists.txt")
    outputs.file(nativeDir.map { it.file("sd/CMakeCache.txt") })
    commandLine(
        "cmake", "-S", "native/sd", "-B", nativeDir.get().dir("sd").asFile.path,
        "-DCMAKE_BUILD_TYPE=Release", "-DJAVA_HOME=${System.getProperty("java.home")}",
    )
}

val sdBuild by tasks.registering(Exec::class) {
    dependsOn(sdConfigure)
    commandLine("cmake", "--build", nativeDir.get().dir("sd").asFile.path, "--target", "alal-sd", "-j", nativeJobs.get())
}

// The same image engine built for the graphics card (Vulkan), as a second library. It is left
// out, without failing the build, on a machine that lacks the Vulkan headers, glslc or SPIRV-Headers.
val sdVulkanConfigure by tasks.registering(Exec::class) {
    inputs.file("native/sd/CMakeLists.txt")
    outputs.file(nativeDir.map { it.file("sd-vulkan/CMakeCache.txt") })
    isIgnoreExitValue = true
    commandLine(
        "cmake", "-S", "native/sd", "-B", nativeDir.get().dir("sd-vulkan").asFile.path,
        "-DCMAKE_BUILD_TYPE=Release", "-DJAVA_HOME=${System.getProperty("java.home")}", "-DALAL_SD_VULKAN=ON",
    )
}

val sdVulkanBuild by tasks.registering(Exec::class) {
    dependsOn(sdVulkanConfigure)
    isIgnoreExitValue = true
    commandLine("cmake", "--build", nativeDir.get().dir("sd-vulkan").asFile.path, "--target", "alal-sd", "-j", nativeJobs.get())
}

val quietConfigure by tasks.registering(Exec::class) {
    inputs.file("native/quiet/CMakeLists.txt")
    outputs.file(nativeDir.map { it.file("quiet/CMakeCache.txt") })
    commandLine(
        "cmake", "-S", "native/quiet", "-B", nativeDir.get().dir("quiet").asFile.path,
        "-DCMAKE_BUILD_TYPE=Release", "-DJAVA_HOME=${System.getProperty("java.home")}",
    )
}

val quietBuild by tasks.registering(Exec::class) {
    dependsOn(quietConfigure)
    commandLine("cmake", "--build", nativeDir.get().dir("quiet").asFile.path, "--target", "alal-quiet")
}

val cargoBuild by tasks.registering(Exec::class) {
    // The library names its source files in error messages: without the folders of whoever built it.
    val cargoHome = System.getenv("CARGO_HOME") ?: (System.getProperty("user.home") + "/.cargo")
    environment("RUSTFLAGS", "--remap-path-prefix=$cargoHome=cargo --remap-path-prefix=${rootDir.resolve("..").canonicalPath}=alal")
    commandLine(
        "cargo", "build", "--release", "--locked", "--jobs", nativeJobs.get(),
        "--manifest-path", rootDir.resolve("../core-rs/Cargo.toml").path,
        "--target-dir", nativeDir.get().dir("rust").asFile.path,
    )
}

// Everything the app loads at run time, in the folder Compose packs for linux-x64.
val appResources = layout.buildDirectory.dir("appResources")
val nativeLibs by tasks.registering(Sync::class) {
    dependsOn(cmakeBuild, sdBuild, sdVulkanBuild, quietBuild, cargoBuild, sherpaFetch)
    includeEmptyDirs = false
    // The speech engine's native code, out of its jar, so nothing is unpacked into a temp folder at run time.
    from({ zipTree(file("libs/$sherpaNativeJar")) }) {
        include("sherpa-onnx/native/linux-x64/*.so")
        eachFile { path = name }
    }
    // The database driver's native code, the same way.
    from({ sqliteDriver.map { zipTree(it) } }) {
        include("org/sqlite/native/Linux/x86_64/libsqlitejdbc.so")
        eachFile { path = name }
    }
    // The voice activity model the Android app ships in its assets (used to notice someone starting to speak).
    from(rootDir.resolve("../app/src/main/assets/vad")) { include("silero_vad.onnx") }
    // The graphics backend gets a name of its own, so the engine does not load it by itself at start.
    from(nativeDir.map { it.dir("llama/lib") }) { include("*.so"); rename("libggml-vulkan.so", "libalal-gpu-vulkan.so") }
    from(nativeDir.map { it.dir("llama/bin") }) { include("*.so"); rename("libggml-vulkan.so", "libalal-gpu-vulkan.so") }
    from(nativeDir.map { it.dir("sd/lib") }) { include("libalal-sd.so") }
    from(nativeDir.map { it.dir("sd-vulkan/lib") }) { include("libalal-sd-vulkan.so") }
    from(nativeDir.map { it.dir("quiet/lib") }) { include("libalal-quiet.so") }
    from(nativeDir.map { it.dir("rust/release") }) { include("libalal_core.so") }
    into(appResources.map { it.dir("linux-x64") })
}

tasks.matching { it.name == "prepareAppResources" }.configureEach { dependsOn(nativeLibs) }

tasks.test {
    useJUnit()
    dependsOn(nativeLibs)
    systemProperty("alal.native.dir", appResources.get().dir("linux-x64").asFile.path)
    // Set before any test runs, so shared code uses the Rust core whichever test touches it first.
    systemProperty("sherpa_onnx.native.path", appResources.get().dir("linux-x64").asFile.path)
    systemProperty("org.sqlite.lib.path", appResources.get().dir("linux-x64").asFile.path)
    systemProperty("alal.core.lib", appResources.get().file("linux-x64/libalal_core.so").asFile.path)
}

compose.desktop {
    application {
        mainClass = "ai.alal.desktop.MainKt"
        // A crash must not write what is in memory (chats, the database key) to a file: no core dump
        // and no Java error file. No performance data file in the temp folder either.
        jvmArgs("-XX:-CreateCoredumpOnCrash", "-XX:ErrorFile=/dev/null", "-XX:-UsePerfData")
        nativeDistributions {
            targetFormats(TargetFormat.Deb)
            packageName = "Alal"
            packageVersion = project.version.toString()
            description = "Private AI that runs on this computer"
            // java.sql: the encrypted database driver. java.xml, java.logging: the PDF reader.
            // The rest: the D-Bus client that talks to the keyring.
            modules(
                "jdk.unsupported", "java.sql", "java.naming", "java.security.jgss", "java.management", "jdk.security.auth",
                "java.xml", "java.logging",
            )
            appResourcesRootDir.set(appResources)
            linux { iconFile.set(file("packaging/alal.png")) }
        }
    }
}
