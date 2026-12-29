plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Firebase push is optional at build time: the app still builds without google-services.json.
if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
}

// The committed google-services.json only lists the release package name, so skip
// the (failing) debug variant processing. Push notifications stay off in debug.
afterEvaluate {
    tasks.findByName("processDebugGoogleServices")?.enabled = false
}

android {
    namespace = "com.privora.app"
    compileSdk = 35
    // Strip debug symbols from native libs (notably LibSignal) when an NDK is available.
    val ndkCandidate = listOf(
        System.getenv("ANDROID_NDK_HOME"),
        System.getenv("ANDROID_NDK_ROOT"),
        (System.getenv("ANDROID_SDK_ROOT") ?: "") + "/ndk/27.1.12297006",
        (System.getenv("ANDROID_HOME") ?: "") + "/ndk/27.1.12297006",
        System.getProperty("user.home") + "/Library/Android/sdk/ndk/27.1.12297006",
        System.getProperty("user.home") + "/Android/Sdk/ndk/27.1.12297006",
    ).firstOrNull { it != null && File(it).isDirectory }
    if (ndkCandidate != null) {
        ndkVersion = "27.1.12297006"
        ndkPath = ndkCandidate
    }

    defaultConfig {
        applicationId = "com.privora.app"
        // Built-in relay address, so the app needs no manual address entry.
        // Set at build time with: gradle -PdefaultRelayUrl=https://YOUR-RELAY
        val defaultRelayUrl = providers.gradleProperty("defaultRelayUrl").orNull?.trim().orEmpty()
        buildConfigField("String", "DEFAULT_RELAY_URL", "\"$defaultRelayUrl\"")
        minSdk = 33
        targetSdk = 35
        versionCode = 7
        versionName = "0.2.5"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Build a small APK for a phone with: gradle -PphoneApk=true :app:assembleRelease
        if (providers.gradleProperty("phoneApk").orNull == "true") {
            ndk { abiFilters.add("arm64-v8a") }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            ndk {
                debugSymbolLevel = "NONE"
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Make the release build installable on a phone without a release keystore.
            if (providers.gradleProperty("phoneApk").orNull == "true") {
                signingConfig = signingConfigs.getByName("debug")
            }
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    kotlinOptions {
        jvmTarget = "21"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    packaging {
        resources {
            excludes += setOf("libsignal_jni*.dylib", "signal_jni*.dll", "META-INF/DEPENDENCIES")
        }
        jniLibs {
            // LibSignal's test library is not used by the app and is about 590 MB.
            excludes += "**/libsignal_jni_testing.so"
        }
    }

    bundle {
        language { enableSplit = true }
        density { enableSplit = true }
        abi { enableSplit = true }
    }
}

dependencies {
    val libsignalVersion = "0.108.7"
    val composeBom = platform("androidx.compose:compose-bom:2025.02.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-process:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-messaging")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    // Required by the Android protocol port. Keep both artifacts at the same exact version.
    implementation("org.signal:libsignal-client:$libsignalVersion")
    implementation("org.signal:libsignal-android:$libsignalVersion")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}


