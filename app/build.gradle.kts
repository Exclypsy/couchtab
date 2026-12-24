plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "org.couchtab"
    compileSdk {
        // GeckoView 161 requires compiling against API 37.2 (this does not raise minSdk).
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "org.couchtab"
        minSdk = 26 // GeckoView's minimum
        targetSdk = 36
        versionCode = 10
        versionName = "0.1.9"
    }

    // GeckoView ships native code for three ABIs. Build one APK per ABI.
    // Most TCL Google/Android TVs run a 32-bit userland -> use the armeabi-v7a APK.
    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86_64")
            isUniversalApk = false
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the debug key so the release APK can be sideloaded for testing.
            // Replace with your own signingConfig before publishing anywhere.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }

    packaging {
        jniLibs {
            // Compress GeckoView's native libraries: ~3x smaller APK to sideload onto the TV.
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation(libs.geckoview)
}
