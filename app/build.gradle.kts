import java.util.Properties

// Dashphonera: phone dash cam with a rolling buffer, both cameras + audio, Android Auto live view.
plugins {
    id("com.android.application")
    kotlin("plugin.compose")
}

// Release signing: keystore.properties in the project root (gitignored), else the shared
// ~/.android/keystore.properties, or DASHPHONERA_* env vars. Keys: storeFile, storePassword, keyAlias, keyPassword.
val signingProps = Properties().apply {
    listOf(rootProject.file("keystore.properties"), File(System.getProperty("user.home"), ".android/keystore.properties"))
        .firstOrNull { it.exists() }?.inputStream()?.use { load(it) }
}
fun signingValue(key: String): String? =
    signingProps.getProperty(key) ?: System.getenv("DASHPHONERA_" + key.replace(Regex("([A-Z])"), "_$1").uppercase())

android {
    namespace = "ture.dashphonera"
    compileSdk = 37

    defaultConfig {
        applicationId = "ture.dashphonera"
        minSdk = 30          // concurrent (front + rear) camera API
        targetSdk = 36
        versionCode = 4
        versionName = "1.0"
    }

    signingConfigs {
        create("release") {
            signingValue("storeFile")?.let { storeFile = rootProject.file(it) }
            storePassword = signingValue("storePassword")
            keyAlias = signingValue("keyAlias")
            keyPassword = signingValue("keyPassword")
        }
    }

    buildTypes {
        // installs next to the Play version (own package name), so test builds never need an uninstall
        debug { applicationIdSuffix = ".debug" }
        release {
            if (signingValue("storeFile") != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures { compose = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("androidx.car.app:app:1.7.0")

    testImplementation(kotlin("test-junit"))
}
