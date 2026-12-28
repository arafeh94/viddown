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
        versionCode = 5
        versionName = "1.1.3"
    }

    // Phones are arm64, and the store takes one APK. With -Pemulator there is a second one, x86_64.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a")
            if (providers.gradleProperty("emulator").isPresent) include("x86_64")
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
    buildTypes {
        release {
            isMinifyEnabled = false // nearly all of the size is Python and ffmpeg, which it can't shrink
        }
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
