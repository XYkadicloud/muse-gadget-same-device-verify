plugins {
    id("com.android.application")
    id("com.chaquo.python")
}

android {
    namespace = "ai.muse.gadgetverify"
    compileSdk = 35

    defaultConfig {
        applicationId = "ai.muse.gadgetverify"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

chaquopy {
    defaultConfig {
        version = "3.11"
        pip {
            install("cryptography==42.0.8")
            install("websockets==17.2")
            install("cffi==1.17.1")
            install("chaquopy-libffi==3.3")
            install("pycparser==3.0")
            install("certifi==2026.11.20")
        }
    }
    sourceSets {
        getByName("main") {
            srcDirs(
                "src/main/python",
                // Upstream Python SDK (meta/muse-gadget-sdk linux/src), unmodified.
                "../vendor/muse-gadget-sdk/linux/src",
            )
        }
    }
}
