// The app's own rules and its link to Mika, as plain Kotlin. The Android app
// compiles these same files; this build only runs their tests, on any computer.
plugins { kotlin("jvm") version "2.1.20" }

repositories { mavenCentral() }

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    // Android brings its own org.json and SQLite.
    implementation("org.json:json:20240303")
    // Reads web pages (MIT licence), as Mika does.
    implementation("org.jsoup:jsoup:1.18.3")
    // The engine that runs the downloadable voice. The app takes Android's build of it.
    implementation("com.microsoft.onnxruntime:onnxruntime:1.29.0")
    testImplementation("org.xerial:sqlite-jdbc:3.47.1.0")
    testImplementation(kotlin("test-junit"))
}

tasks.test { testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL } }

tasks.register<JavaExec>("serve") {
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "app.sally.core.ServeKt"
}
