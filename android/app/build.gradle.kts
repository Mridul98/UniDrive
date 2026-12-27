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
        // can't sign in, and says so on its first screen.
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
    // Asks for the phone's screen lock before showing a saved passphrase.
    implementation("androidx.biometric:biometric:1.1.0")
    // biometric pulls in fragment 1.2.5, which rejects the activity-result request codes
    // used by the Save-as and file pickers ("Can only use lower 16 bits"). 1.3+ fixes it.
    implementation("androidx.fragment:fragment-ktx:1.8.9")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}
