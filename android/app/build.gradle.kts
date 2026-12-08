import groovy.json.JsonSlurper

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Single source of truth for the version: the newest entry of the bundled
// changelog (core/data/changelog.json), also shown in the app.
@Suppress("UNCHECKED_CAST")
val appVersion: String = run {
    val json = JsonSlurper().parse(rootProject.file("../core/data/changelog.json")) as Map<String, Any>
    ((json["versions"] as List<Map<String, Any>>).first()["version"]) as String
}
// "beta-0.1" → (0*10000 + 1*100 + 0) * 10 + stage, stage: alpha 0, beta 1,
// rc 2, release 3 (same formula as core/src/update.rs `version_code`).
val appVersionCode: Int = run {
    val n = Regex("\\d+").findAll(appVersion).map { it.value.toInt() }.take(3).toList() + listOf(0, 0, 0)
    val label = appVersion.filter { it.isLetter() }.lowercase().removePrefix("v")
    val stage = when {
        label.isEmpty() -> 3
        "alpha" in label -> 0
        "beta" in label || "bêta" in label -> 1
        "rc" in label || "pre" in label -> 2
        else -> 3
    }
    (n[0] * 10000 + n[1] * 100 + n[2]) * 10 + stage
}
// Where new versions are announced: "owner/repo" (GitHub Releases) or the
// URL of an update manifest. Empty = update checks disabled.
val updateSource: String = (project.findProperty("discoapphooks.updateSource") as String?) ?: ""
// GitHub repository ("owner/repo") for links in the release notes
// Discord application behind "Se connecter avec Discord" (public id, not a secret;
// its OAuth2 redirect must contain discoapphooks://oauth)
val discordClientId: String = (project.findProperty("discoapphooks.discordClientId") as String?)?.trim() ?: ""
val githubRepo: String = updateSource.takeIf { Regex("^[\\w.-]+/[\\w.-]+$").matches(it) } ?: ""
// Commit the APK is built from (shown as "(abc1234)" in the release notes)
val gitSha: String = providers.exec {
    commandLine("git", "rev-parse", "--short=7", "HEAD")
    isIgnoreExitValue = true
}.standardOutput.asText.get().trim()

android {
    namespace = "app.discoapphooks"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.discoapphooks"
        // Android 5.0: the lowest level supported by both the Rust/NDK
        // toolchain and Jetpack Compose (versions below are pinned to the
        // last releases that still support API 21).
        minSdk = 21
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersion
        buildConfigField("String", "UPDATE_SOURCE", "\"$updateSource\"")
        buildConfigField("String", "GITHUB_REPO", "\"$githubRepo\"")
        buildConfigField("String", "GIT_SHA", "\"$gitSha\"")
        buildConfigField("String", "DISCORD_CLIENT_ID", "\"$discordClientId\"")
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86") }
        vectorDrawables { useSupportLibrary = true }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Sign with the debug key so `assembleRelease` produces an
            // installable APK; replace with your own keystore to publish.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        jniLibs { useLegacyPackaging = true }
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    }
}

// Builds the Rust core (all ABIs) and regenerates the UniFFI Kotlin
// bindings before every build, so Android Studio "Run" just works.
val buildRust by tasks.registering(Exec::class) {
    group = "rust"
    description = "Cross-compiles core/ with cargo-ndk and generates Kotlin bindings"
    val root = rootProject.projectDir.parentFile
    workingDir = root
    val profile = if (gradle.startParameter.taskNames.any { it.contains("Release", ignoreCase = true) }) "release" else "debug"
    commandLine("bash", "${root}/scripts/build-rust.sh", profile)
    // the profile is an input: a release build after a debug one must
    // rebuild the (optimised, smaller) release libraries
    inputs.property("profile", profile)
    inputs.file("${root}/scripts/build-rust.sh")
    inputs.dir("${root}/core/src")
    inputs.dir("${root}/core/data")
    inputs.file("${root}/core/Cargo.toml")
    inputs.file("${root}/core/uniffi.toml")
    outputs.dir("src/main/jniLibs")
    outputs.dir("src/main/java/uniffi")
}
tasks.named("preBuild") { dependsOn(buildRust) }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    // Drag & drop reordering (Compose 1.7, minSdk 21)
    implementation("sh.calvin.reorderable:reorderable:2.4.3")

    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("io.coil-kt:coil-gif:2.7.0")

    // UniFFI's Kotlin bindings call into libdiscohook_core.so through JNA
    implementation("net.java.dev.jna:jna:5.15.0@aar")
}
