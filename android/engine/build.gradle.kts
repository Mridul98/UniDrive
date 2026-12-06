plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    // scrypt and X25519 (the JDK only has X25519 from Java 11, Android only from API 33).
    implementation("org.bouncycastle:bcprov-jdk18on:1.80")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    testImplementation(kotlin("test"))
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}

tasks.test {
    useJUnitPlatform()
    // The test vectors are shared with the Python engine and live at the repository root.
    systemProperty("unidrive.spec", rootProject.projectDir.resolve("../spec").canonicalPath)
    systemProperty("unidrive.interop", layout.buildDirectory.dir("interop-out").get().asFile.absolutePath)
    maxHeapSize = "1g"
}
