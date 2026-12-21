plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ai.alal.llama"
    compileSdk = 34
    // NDK 27+ is required for 16 KB page-size compatible output (its own libomp
    // and linker defaults are 16 KB aligned; NDK 25 emits 4 KB segments).
    ndkVersion = "27.1.12297006"

    defaultConfig {
        minSdk = 26

        ndk {
            abiFilters += listOf("arm64-v8a")
            // Build an x86_64 slice too when requested, so the app can run on an
            // x86_64 emulator (arm64 code can't infer via ARM translation).
            if (project.findProperty("includeX86")?.toString() == "true") {
                abiFilters += "x86_64"
            }
        }
        externalNativeBuild {
            cmake {
                arguments += "-DCMAKE_BUILD_TYPE=Release"
                arguments += "-DBUILD_SHARED_LIBS=ON"
                arguments += "-DLLAMA_BUILD_APP=OFF"
                arguments += "-DLLAMA_BUILD_COMMON=ON"
                arguments += "-DLLAMA_OPENSSL=OFF"
                arguments += "-DGGML_NATIVE=OFF"
                arguments += "-DGGML_BACKEND_DL=ON"
                // One CPU library per instruction set (baseline, dotprod, fp16, i8mm, SVE2, SME);
                // the best one the phone supports is picked when the engine starts. A single
                // baseline ARMv8 build left dotprod and i8mm unused on every recent phone.
                arguments += "-DGGML_CPU_ALL_VARIANTS=ON"
                arguments += "-DGGML_LLAMAFILE=OFF"
                // Optional GPU backend (OpenCL, Adreno kernels): -PopenclSdk=<dir from
                // scripts/fetch-opencl-sdk.sh>. Packaged as its own library and used only when
                // GPU layers are requested; without the property the build is CPU only.
                project.findProperty("openclSdk")?.toString()?.let { sdk ->
                    arguments += "-DGGML_OPENCL=ON"
                    arguments += "-DGGML_OPENCL_EMBED_KERNELS=ON"
                    arguments += "-DGGML_OPENCL_USE_ADRENO_KERNELS=ON"
                    arguments += "-DOpenCL_INCLUDE_DIR=$sdk/include"
                    arguments += "-DOpenCL_LIBRARY=$sdk/lib/libOpenCL.so"
                }
            }
        }
    }

    externalNativeBuild {
        cmake {
            path("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    kotlinOptions {
        jvmTarget = "1.8"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
}