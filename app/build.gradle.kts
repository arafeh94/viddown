plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.arafeh.downloader"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.arafeh.downloader"
        minSdk = 29 // MediaStore can save to Movies and Music without a storage permission from here on
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
    }

    // One APK per processor: arm64 for phones, x86_64 for the emulator.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = false
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true // the tools are started as programs, so they must be unpacked on install
            keepDebugSymbols += "**/*.so" // already stripped; stripping again breaks them
            excludes += listOf("**/libffmpeg.zip.so", "**/libpy__test*.so", "**/libpy__ctypes_test.so", "**/libpy__xxtestfuzz.so", "**/libpy_xx*.so")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        buildConfig = true
    }
}

dependencies {
    // Python + yt-dlp + QuickJS, and ffmpeg: programs only, no code, so what their poms ask for isn't needed.
    implementation(libs.engine.python) { isTransitive = false }
    implementation(libs.engine.ffmpeg) { isTransitive = false }
    testImplementation(libs.junit)
    testImplementation(libs.json)
}
