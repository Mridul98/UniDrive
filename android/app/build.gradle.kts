plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// One version for every platform: the desktop app's version in desktop/package.json.
val unidriveVersion: String = Regex("\"version\"\\s*:\\s*\"(\\d+)\\.(\\d+)\\.(\\d+)\"")
    .find(rootProject.projectDir.resolve("../desktop/package.json").readText())
    ?.groupValues?.drop(1)?.joinToString(".")
    ?: error("Could not read the version from desktop/package.json")
val unidriveVersionCode: Int = unidriveVersion.split(".").map { it.toInt() }.let { (major, minor, patch) -> major * 10000 + minor * 100 + patch }

android {
    namespace = "app.unidrive"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.unidrive"
        minSdk = 26
        targetSdk = 36
        versionCode = unidriveVersionCode
        versionName = unidriveVersion
        // UniDrive's own Google client (a Desktop-type client; installed apps can't keep it secret, and Google
        // expects that). It comes from the environment (CI secrets), never from the repo. Without it the app
        // falls back to asking for the person's own client.
        fun quoted(v: String?) = "\"" + (v ?: "").replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        buildConfigField("String", "GOOGLE_CLIENT_ID", quoted(System.getenv("UNIDRIVE_GOOGLE_CLIENT_ID")))
        buildConfigField("String", "GOOGLE_CLIENT_SECRET", quoted(System.getenv("UNIDRIVE_GOOGLE_CLIENT_SECRET")))
    }

    // The release key comes from the environment (CI secrets, or a local shell), never from the repo.
    // Without it the release build is left unsigned, and CI refuses to publish it.
    val keystore = System.getenv("UNIDRIVE_KEYSTORE_FILE")
    if (keystore != null) {
        signingConfigs.create("release") {
            storeFile = file(keystore)
            storePassword = System.getenv("UNIDRIVE_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("UNIDRIVE_KEY_ALIAS") ?: "unidrive"
            keyPassword = System.getenv("UNIDRIVE_KEY_PASSWORD") ?: System.getenv("UNIDRIVE_KEYSTORE_PASSWORD")
        }
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = false   // not yet: the engine uses reflection-free JSON, but this needs a device test first
        }
    }

    buildFeatures { compose = true; buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":engine"))
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.core:core-splashscreen:1.0.1")
    // Opens Google's sign-in page as a tab on top of the app, so the app can come back by itself.
    implementation("androidx.browser:browser:1.8.0")
    // Scans the pairing QR code with no camera permission; the scanner itself runs inside Google Play services.
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    // Draws the pairing QR code for another device (encoding only; pure Java, no network).
    implementation("com.google.zxing:core:3.5.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}
