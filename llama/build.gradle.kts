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
                // One CPU backend per instruction set (baseline, dotprod, fp16, i8mm, SVE2, SME).
                // ggml loads the best one the phone supports, so old phones keep working and
                // new ones use their faster instructions.
                arguments += "-DGGML_CPU_ALL_VARIANTS=ON"
                arguments += "-DGGML_LLAMAFILE=OFF"
                // The OpenCL backend (Adreno GPUs) is built whenever the OpenCL files are present;
                // -Pgpu=false leaves it out and -Pgpu=true insists on it. It is a separate
                // library that ggml loads only when the phone has a usable libOpenCL.so, so the
                // same APK still runs on the CPU elsewhere. -PopenclDir=<dir> must hold
                // include/CL/*.h and lib/<abi>/libOpenCL.so (link-time only, never packaged).
                val dir = file(project.findProperty("openclDir")?.toString() ?: "${rootDir}/third_party/opencl")
                val gpuAsked = project.findProperty("gpu")?.toString()
                require(gpuAsked != "true" || dir.resolve("include/CL/cl.h").isFile) { "OpenCL headers not found in $dir (pass -PopenclDir=<dir>)" }
                if (gpuAsked != "false" && dir.resolve("include/CL/cl.h").isFile) {
                    arguments += "-DGGML_OPENCL=ON"
                    arguments += "-DGGML_OPENCL_USE_ADRENO_KERNELS=ON"
                    arguments += "-DOpenCL_INCLUDE_DIR=${dir}/include"
                    arguments += "-DOpenCL_LIBRARY=${dir}/lib/arm64-v8a/libOpenCL.so"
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