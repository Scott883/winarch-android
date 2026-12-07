plugins {
    id("com.android.application")
}

// Release signing: set these four environment variables (GitHub Actions does it
// from repository secrets). Without them the release APK is signed with the
// debug key, which is fine for installing on your own phone.
val keystoreFile = System.getenv("WINARCH_KEYSTORE")

android {
    namespace = "io.github.winarch.android"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.winarch"
        minSdk = 26                 // Android 8.0, same as libmpv
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true     // NewPipe Extractor uses newer Java APIs
    }

    signingConfigs {
        if (keystoreFile != null) {
            create("release") {
                storeFile = file(keystoreFile)
                storePassword = System.getenv("WINARCH_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("WINARCH_KEY_ALIAS")
                keyPassword = System.getenv("WINARCH_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = if (keystoreFile != null) signingConfigs.getByName("release")
                            else signingConfigs.getByName("debug")
        }
    }

    // one APK per processor type keeps the download small; "universal" works everywhere
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    packaging {
        resources.excludes += setOf("META-INF/*.kotlin_module", "META-INF/versions/9/OSGI-INF/MANIFEST.MF")
    }
}

dependencies {
    implementation("dev.jdtech.mpv:libmpv:1.1.0")
    // YouTube changes often: if links stop working, raise this to the newest release
    // (https://github.com/TeamNewPipe/NewPipeExtractor/releases) and rebuild.
    implementation("com.github.teamnewpipe:NewPipeExtractor:v0.26.5")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.0.4")
}
