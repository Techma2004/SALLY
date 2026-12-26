plugins {
    id("com.android.application")
    kotlin("android")
}

// GitHub counts its builds, so each one can be installed over the last.
val build = providers.environmentVariable("GITHUB_RUN_NUMBER").orNull?.toInt() ?: 1

android {
    namespace = "app.sally.station"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.sally.station"
        minSdk = 29
        targetSdk = 35
        versionCode = build
        versionName = "0.1.$build"
    }
    // Sally's own rules and her link to Mika are plain Kotlin, tested apart.
    sourceSets["main"].kotlin.srcDir("../../core/src/main/kotlin")

    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging { resources.excludes += setOf("**/*.kotlin_module", "**/*.kotlin_builtins", "META-INF/*.version") }
}
