plugins {
    id("com.android.application")
    kotlin("android")
}

// The version is in phone/version.txt. Raise it for each release: Android and
// Sally both refuse an update that isn't newer.
val version = providers.gradleProperty("sallyVersion").orNull ?: rootDir.resolve("../version.txt").readText().trim()
val code = version.split(".").map { it.toInt() }.let { (major, minor, patch) ->
    require(minor < 100 && patch < 100)
    major * 10_000 + minor * 100 + patch
}
// Where the app looks for updates. Only a test build looks somewhere else.
val updates = providers.gradleProperty("sallyUpdates").orNull
    ?: "https://github.com/Techma2004/SALLY/releases/download/phone-app"

android {
    namespace = "app.sally.station"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.sally.station"
        minSdk = 29
        targetSdk = 35
        versionCode = code
        versionName = version
        buildConfigField("String", "UPDATES", "\"$updates\"")
        // The commit, so anyone can find the code that a build was made from.
        buildConfigField("String", "BUILD", "\"${providers.environmentVariable("GITHUB_SHA").orNull?.take(7) ?: "local"}\"")
    }
    // Sally's own rules and her link to Mika are plain Kotlin, tested apart.
    sourceSets["main"].kotlin.srcDir("../../core/src/main/kotlin")

    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging {
        resources.excludes += setOf("**/*.kotlin_module", "**/*.kotlin_builtins", "META-INF/*.version")
        // The voice engine is large, so it travels packed, and only 64-bit phones
        // get it. The others keep the small file beside it, so Sally still installs.
        jniLibs.useLegacyPackaging = true
        jniLibs.excludes += setOf("armeabi-v7a", "x86", "x86_64").map { "lib/$it/libonnxruntime.so" }
    }
}

dependencies {
    // Runs the downloadable voice on the phone (MIT licence).
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.29.0")
    // Reads web pages (MIT licence), as Mika does.
    implementation("org.jsoup:jsoup:1.18.3")
}
