plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val orelKeystorePath = System.getenv("OREL_KEYSTORE_FILE")

android {
    namespace = "com.orel.messenger"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.orel.messenger"
        minSdk = 24
        targetSdk = 35
        versionCode = 5
        versionName = "0.3.2"
    }

    // Use the same private signing key for every published build.
    // Local builds without CI secrets continue using Android's default debug key.
    if (!orelKeystorePath.isNullOrBlank()) {
        signingConfigs {
            create("orelRelease") {
                storeFile = file(orelKeystorePath)
                storePassword = System.getenv("OREL_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("OREL_KEY_ALIAS")
                keyPassword = System.getenv("OREL_KEY_PASSWORD")
            }
        }
        buildTypes {
            getByName("debug") {
                signingConfig = signingConfigs.getByName("orelRelease")
            }
        }
    }

    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

// UnifiedPush and AndroidX Security both bundle Tink. Use one Android Tink artifact
// to prevent duplicate classes during D8.
configurations.configureEach {
    val tink = "com.google.crypto.tink:tink-android:1.20.0"
    resolutionStrategy {
        force(tink)
        dependencySubstitution {
            substitute(module("com.google.crypto.tink:tink")).using(module(tink))
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.security:security-crypto:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.unifiedpush.android:connector:3.3.5")
    implementation("io.github.webrtc-sdk:android:150.7871.09")
    implementation("io.coil-kt:coil-compose:2.7.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
