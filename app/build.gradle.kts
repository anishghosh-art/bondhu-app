import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// ---------------------------------------------------------------------------------------------
// Signing keys come from environment variables (set by GitHub Actions from GitHub Secrets).
// The keystore file itself is NEVER in the repo. If any variable is missing (for example on a
// developer laptop), we simply use Android's normal debug key, so the build never fails.
// ---------------------------------------------------------------------------------------------
val keystorePath: String = System.getenv("BONDHU_KEYSTORE_PATH") ?: ""
val keystorePassword: String = System.getenv("BONDHU_KEYSTORE_PASSWORD") ?: ""
val keyAliasName: String = System.getenv("BONDHU_KEY_ALIAS") ?: ""
val keyPasswordValue: String = System.getenv("BONDHU_KEY_PASSWORD") ?: ""
val hasPermanentKey: Boolean =
    keystorePath.isNotBlank() && File(keystorePath).exists() &&
        keystorePassword.isNotBlank() && keyAliasName.isNotBlank() && keyPasswordValue.isNotBlank()

android {
    // The bench code still lives in the package in.bynq.bondhu.bench (Diagnostics tab).
    namespace = "in.bynq.bondhu"
    compileSdk = 35

    defaultConfig {
        applicationId = "in.bynq.bondhu"
        minSdk = 29
        targetSdk = 35
        // versionCode must grow with every build, or Android refuses to update the app.
        // CI sets GITHUB_RUN_NUMBER automatically; on a laptop it is 1.
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionName = "0.4.0"
    }

    // Two flavors, one dimension:
    //  - remoteOnly  (the default, published by CI): NO on-device model runtime, so the APK stays small.
    //                 Diagnostics > Models shows "Install Local-AI flavor to run on-device models".
    //  - withLocalAi: adds LiteRT-LM (about 35 MB of native code) so the local-model experiments still compile.
    flavorDimensions += "ai"
    productFlavors {
        create("remoteOnly") {
            dimension = "ai"
            buildConfigField("boolean", "LOCAL_AI", "false")
        }
        create("withLocalAi") {
            dimension = "ai"
            buildConfigField("boolean", "LOCAL_AI", "true")
            // Real phones are 64-bit ARM. Dropping the x86_64 emulator copy of the LiteRT-LM native library
            // saves ~25 MB per download.
            ndk { abiFilters += "arm64-v8a" }
        }
    }

    signingConfigs {
        if (hasPermanentKey) {
            create("bondhu") {
                storeFile = File(keystorePath)
                storePassword = keystorePassword
                keyAlias = keyAliasName
                keyPassword = keyPasswordValue
            }
        }
    }

    buildTypes {
        debug {
            // Same permanent key for debug AND release, so in-app updates always match.
            if (hasPermanentKey) signingConfig = signingConfigs.getByName("bondhu")
        }
        release {
            // R8 shrinking is ON for the remoteOnly release (that is how it gets under 12 MB: Compose + Material 3
            // are most of the code). The withLocalAi flavor stays unshrunk, see androidComponents below.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasPermanentKey) signingConfig = signingConfigs.getByName("bondhu")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint {
        // arm64-only on purpose (see abiFilters); ChromeOS/emulators are not a target.
        disable += "ChromeOsAbiSupport"
    }
    testOptions {
        // Plain JVM unit tests (no device). android.* calls in tests would be a bug, so keep the default
        // (throw) instead of silently returning defaults.
        unitTests.isReturnDefaultValues = false
    }
    packaging {
        resources.excludes += setOf("META-INF/LICENSE.md", "META-INF/LICENSE-notice.md")
    }
    buildFeatures {
        compose = true
        buildConfig = true // gives us BuildConfig.VERSION_CODE / VERSION_NAME for the updater
    }
}

// LiteRT-LM (withLocalAi) uses JNI/reflection and has not been tested shrunk on a real phone, so only the
// remoteOnly release is minified.
androidComponents {
    beforeVariants(selector().withFlavor("ai" to "withLocalAi")) { variantBuilder ->
        variantBuilder.isMinifyEnabled = false
        variantBuilder.shrinkResources = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        // The LiteRT-LM library is built with a very new Kotlin. This flag stops the compiler
        // from refusing to read it just because of a version-number difference.
        freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}

dependencies {
    // Compose BOM keeps all Compose library versions in sync.
    val composeBom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation(composeBom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // On-device language model runtime (LiteRT-LM), only in the withLocalAi flavor. Pinned to 0.16.1 on purpose:
    //  - it exists on Google Maven (checked 2026-11-19),
    //  - the Qwen3 model card reports that 0.18.0 and newer break the "thinking" model file.
    "withLocalAiImplementation"("com.google.ai.edge.litertlm:litertlm-android:0.16.1")

    // Networking: OkHttp gives us per-request timeouts, cancellable calls and streaming for SSE.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Encrypted storage for server URLs and tokens (Android Keystore backed).
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    // Background retry queue for UPI events.
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("androidx.compose.material:material-icons-core")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    // Real org.json for JVM tests (the Android one is only a stub there).
    testImplementation("org.json:json:20240303")
}
