import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("kotlin-kapt")
}

// Rust core (core-rs): on by default. -PrustCore=false builds without it; the app then runs
// the Kotlin implementations that every Rust-backed function keeps as its fallback.
// The OpenCL (Adreno GPU) backend is built in when its files are present; see llama/build.gradle.kts.
val openclDir = file(project.findProperty("openclDir")?.toString() ?: "${rootDir}/third_party/opencl")
val gpuBuild = project.findProperty("gpu")?.toString() != "false" && openclDir.resolve("include/CL/cl.h").isFile
// A GPU build is the normal one: it also runs on the CPU. Only a CPU-only build is tagged.
val computeTag = if (gpuBuild) "" else "-cpu"
val rustCoreEnabled = project.findProperty("rustCore")?.toString() != "false"
// -Pbench=true makes the release build measurable: SpeedBenchTest then runs against the
// shrunk release app (the one users install) instead of the debug build. The extra keep rules
// only stop R8 from renaming or dropping what the benchmark calls; the engine is unchanged.
val benchBuild = project.findProperty("bench")?.toString() == "true"
val rustCrateDir = rootProject.file("core-rs")
val rustJniLibsDir = layout.buildDirectory.dir("rustJniLibs")
val rustHostLib = rustCrateDir.resolve(
    "target/release/" + System.getProperty("os.name").lowercase().let {
        when {
            it.contains("mac") -> "libalal_core.dylib"
            it.contains("win") -> "alal_core.dll"
            else -> "libalal_core.so"
        }
    }
)

// Release signing. Set alal.storeFile / alal.storePassword / alal.keyAlias / alal.keyPassword in
// local.properties (git-ignored) to sign with a real key. Without them the release build is
// signed with this machine's debug key, which only installs over builds signed with that key.
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
fun signProp(name: String): String? = localProps.getProperty(name) ?: project.findProperty(name)?.toString()

android {
    namespace = "ai.alal.app"
    compileSdk = 34
    ndkVersion = "27.1.12297006"

    defaultConfig {
        applicationId = "ai.alal.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 279
        versionName = "2.0.19$computeTag"
        manifestPlaceholders["appLabel"] = "@string/app_name"
        manifestPlaceholders["sharePermission"] = "ai.alal.permission.SHARE_MODELS"
        buildConfigField("boolean", "RUST_CORE", rustCoreEnabled.toString())

        // -PlegacyBridge=true builds a one-time update for the old "Abbas" install
        // (package ai.abbas.app). It is the same app plus ModelShareProvider, so once
        // installed over Abbas, Alal can import its downloaded models. Must be signed
        // with the same key as Alal.
        if (project.findProperty("legacyBridge")?.toString() == "true") {
            applicationId = "ai.abbas.app"
            versionCode = 279
            versionName = "2.0.19$computeTag-bridge"
            manifestPlaceholders["appLabel"] = "Abbas"
        }

        // -PsideId=<name> installs the build next to the real app as "Alal <Name>"
        // (ai.alal.app.<name>) with its own storage, so on-device tests never touch the real
        // app's chats, models or settings. Two installed apps cannot declare the same
        // permission, so the side install gets its own.
        manifestPlaceholders["sharePermission"] = "ai.alal.permission.SHARE_MODELS"
        project.findProperty("sideId")?.toString()?.takeIf { it.matches(Regex("[a-z]{2,12}")) }?.let { side ->
            applicationIdSuffix = ".$side"
            manifestPlaceholders["appLabel"] = "Alal ${side.replaceFirstChar { it.uppercase() }}"
            manifestPlaceholders["sharePermission"] = "ai.alal.$side.permission.SHARE_MODELS"
        }

        // -PbenchId=true is kept as a shorthand for -PsideId=bench ("Alal Bench",
        // ai.alal.app.bench), which the speed-bench scripts use.
        if (project.findProperty("benchId")?.toString() == "true") {
            applicationIdSuffix = ".bench"
            manifestPlaceholders["appLabel"] = "Alal Bench"
            manifestPlaceholders["sharePermission"] = "ai.alal.bench.permission.SHARE_MODELS"
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        vectorDrawables {
            useSupportLibrary = true
        }

        // arm64-v8a is the shipping ABI. Pass -PincludeX86=true to ALSO build an
        // x86_64 slice, needed to run chat/inference on the desktop emulator
        // (its ARM translation aborts inside llama.cpp's compute graph).
        ndk {
            abiFilters.add("arm64-v8a")
            if (project.findProperty("includeX86")?.toString() == "true") {
                abiFilters.add("x86_64")
            }
        }
    }

    signingConfigs {
        create("ship") {
            storeFile = file(signProp("alal.storeFile") ?: "${System.getProperty("user.home")}/.android/debug.keystore")
            storePassword = signProp("alal.storePassword") ?: "android"
            keyAlias = signProp("alal.keyAlias") ?: "androiddebugkey"
            keyPassword = signProp("alal.keyPassword") ?: "android"
        }
    }

    if (benchBuild) testBuildType = "release"

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("ship")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (benchBuild) proguardFiles("proguard-bench.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    kotlinOptions {
        jvmTarget = "1.8"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.8"
    }

    if (rustCoreEnabled) {
        sourceSets["main"].jniLibs.srcDir(rustJniLibsDir)
    }

    packaging {
        // The vendored sherpa-onnx AAR ships its own (older-NDK) libc++_shared.so / libomp.so. They collide
        // with the llama module's NDK 27 builds; without an explicit rule the merge may package the AAR's
        // copy, which breaks System.loadLibrary("alal-llama") / backend loading. Module libs win the merge.
        jniLibs {
            pickFirsts += listOf("**/libc++_shared.so", "**/libomp.so")
            // Both the sherpa AAR and onnxruntime carry this one for 32-bit x86, which is never packaged.
            pickFirsts += "lib/x86/libonnxruntime.so"
            // The phone's own OpenCL library is used at run time.
            excludes += "**/libOpenCL.so"
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            // JavaMail ships duplicate license/notice files.
            excludes += "/META-INF/{LICENSE.md,NOTICE.md,LICENSE.txt,NOTICE.txt}"
        }
    }

    // CRITICAL FIX: Disable compression for model files to prevent OutOfMemoryError
    androidResources {
        noCompress.addAll(listOf("bin", "params", "json", "wasm"))
    }
}

// Single place to change the on-device neural TTS runtime version.
val sherpaOnnxVersion = "1.13.8"

dependencies {
    // sherpa-onnx (Apache-2.0): on-device neural TTS (Kokoro, Piper, Matcha, Kitten, Supertonic). Not on Maven Central, so the AAR is
    // vendored in app/libs (git-ignored; fetch with `make vendor-sherpa`). arm64-v8a is kept in abiFilters.
    implementation(files("libs/sherpa-onnx-static-link-onnxruntime-$sherpaOnnxVersion.aar"))
    // MIT: runs the sound decoder of the NeuTTS Darija voice (sherpa-onnx keeps its own copy private).
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    // Apache-2.0: extracts .tar.bz2 voice packs (pure Java).
    implementation("org.apache.commons:commons-compress:1.26.1")
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.fragment:fragment-ktx:1.6.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("androidx.activity:activity-compose:1.8.2")
    implementation(platform("androidx.compose:compose-bom:2023.08.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("com.halilibo.compose-richtext:richtext-commonmark:0.16.0")
    implementation("com.halilibo.compose-richtext:richtext-ui-material3:0.16.0")

    // Room
    val room_version = "2.6.1"
    implementation("androidx.room:room-runtime:$room_version")
    implementation("androidx.room:room-ktx:$room_version")
    kapt("androidx.room:room-compiler:$room_version")

    // Security & Encryption. sqlcipher-android is the maintained SQLCipher
    // binding; the retired android-database-sqlcipher bundles 4 KB-aligned
    // .so files, which Play rejects on 16 KB-page devices.
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("net.zetetic:sqlcipher-android:4.6.1")
    implementation("androidx.sqlite:sqlite-ktx:2.4.0")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.7.0")

    // (LiteRT / TensorFlow Lite removed: document search is BM25, no embedding model.)

    // Networking for model download
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // PDF text extraction for document ingestion
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // WorkManager for background tasks
    implementation("androidx.work:work-runtime-ktx:2.9.0")
    // Health Connect (read steps / sleep / heart rate / workouts for daily summaries)
    implementation("androidx.health.connect:connect-client:1.1.0-alpha07")
    // IMAP for Gmail / Outlook / other mailboxes (read-only)
    implementation("com.sun.mail:android-mail:1.6.7")
    implementation("com.sun.mail:android-activation:1.6.7")

    // llama.cpp LLM Local dependency
    implementation(project(":llama"))
    // stable-diffusion.cpp for on-device image generation (own static ggml, separate library).
    implementation(project(":imagegen"))
    // Gson for model config parsing
    implementation("com.google.code.gson:gson:2.10.1")

    // JavaScript engine for the agent's sandboxed run_code tool. Pure JVM, interpreted, no network.
    // 1.7.15.1 is the last line that needs only Java 8 APIs (minSdk 26); 1.8+ needs Java 11 APIs.
    implementation("org.mozilla:rhino:1.7.15.1")

    testImplementation("junit:junit:4.13.2")
    // Real org.json for JVM unit tests (the android.jar copy is a throwing stub).
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.1")
    // Compose-rule tests can't run on this device: Espresso's onIdle() reflects
    // into the removed InputManager.getInstance() on Android 15+. UiAutomator
    // drives the real app through accessibility nodes instead.
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2023.08.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// ── Rust core build ────────────────────────────────────────────────────────
// cargo-ndk builds libalal_core.so for the packaged ABIs; a host build of the same crate
// lets the JVM unit tests run the Rust path and compare it with the Kotlin one.
if (rustCoreEnabled) {
    val rustAbis = buildList {
        add("arm64-v8a")
        if (project.findProperty("includeX86")?.toString() == "true") add("x86_64")
    }
    val cargoNdkBuild = tasks.register<Exec>("cargoNdkBuild") {
        group = "rust"
        description = "Builds the Rust core for Android and the host."
        inputs.dir(rustCrateDir.resolve("src"))
        inputs.files(rustCrateDir.resolve("Cargo.toml"), rustCrateDir.resolve("Cargo.lock"))
        inputs.property("abis", rustAbis)
        outputs.dir(rustJniLibsDir)
        outputs.file(rustHostLib)
        environment("ANDROID_NDK_HOME", android.ndkDirectory.absolutePath)
        environment("ANDROID_PLATFORM", "26")
        environment("HOST", "1")
        commandLine(
            listOf(rootProject.file("scripts/build-rust-android.sh").absolutePath, rustCrateDir.absolutePath, rustJniLibsDir.get().asFile.absolutePath) + rustAbis
        )
    }
    tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }.configureEach {
        dependsOn(cargoNdkBuild)
    }
    tasks.withType<Test>().configureEach {
        dependsOn(cargoNdkBuild)
        inputs.file(rustHostLib) // a changed core must re-run the tests
        systemProperty("alal.core.lib", rustHostLib.absolutePath)
        systemProperty("alal.core.required", "true")
        systemProperty("alal.bench", project.findProperty("bench")?.toString() ?: "false")
        if (project.findProperty("bench")?.toString() == "true") testLogging.showStandardStreams = true
    }
}
