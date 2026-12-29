import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.inkmode"
    compileSdk = 36
    // The same NDK the DjVu library is built with: the APK's native libraries are stripped with it.
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "app.inkmode"
        minSdk = 29
        targetSdk = 36
        versionCode = 23
        versionName = "0.10"
        // MuPDF is native: phones (64- and 32-bit ARM) and the x86-64 emulator; 32-bit x86 devices are gone.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    androidResources {
        // English is the default.
        // Indonesian and Filipino go by Android's legacy resource codes "in" and "tl".
        localeFilters += listOf(
            "en", "ru", "es", "pt", "de", "fr",
            "zh-rCN", "zh-rTW", "ja", "ko", "hi", "bn", "ta", "te", "mr", "gu", "kn", "ml",
            "in", "ms", "vi", "th", "tl", "kk",
            "ar", "fa", "ur",
            "it", "pl", "uk", "nl", "sv", "da", "nb", "fi", "cs", "sk", "hu", "ro", "bg", "el",
            "hr", "sr", "sl", "lt", "lv", "et", "ca", "tr",
            "sw",
        )
        // The app's language in the system settings (Android 13+) comes from res/xml/locales_config.xml.
        // Fonts are mapped straight from the APK (see Fonts), which needs them stored uncompressed.
        noCompress += "ttf"
    }

    // The release key lives outside the repository: keystore.properties (storeFile, storePassword,
    // keyAlias, keyPassword) in this Gradle project's root, android/. Without it, release builds use the debug key.
    val keystoreFile = rootProject.file("keystore.properties")
    val releaseSigning = if (keystoreFile.exists()) {
        val props = Properties().apply { keystoreFile.inputStream().use(::load) }
        signingConfigs.create("release") {
            storeFile = file(props.getProperty("storeFile"))
            storePassword = props.getProperty("storePassword")
            keyAlias = props.getProperty("keyAlias")
            keyPassword = props.getProperty("keyPassword")
        }
    } else {
        null
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = releaseSigning ?: signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        // MuPDF's libraries compressed in the APK: a third of the download; they are unpacked on install.
        jniLibs.useLegacyPackaging = true
        resources {
            // Kotlin and coroutines metadata the app never reads at run time.
            excludes += listOf("/META-INF/{AL2.0,LGPL2.1}", "DebugProbesKt.bin", "kotlin-tooling-metadata.json")
        }
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core-formats"))
    implementation(project(":core-layout"))
    implementation(project(":core-mode"))
    implementation(project(":data"))
    implementation(libs.androidx.core.ktx)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)

    testImplementation(libs.kotlin.test)
}
