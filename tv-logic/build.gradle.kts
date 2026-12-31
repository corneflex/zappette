import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/*
 * The TV app's logic without Android: the same files as in tv/, minus the ones that touch the device.
 * Its tests and its browser version need desktop Java (a small HTTP server), which Android modules cannot see.
 */
plugins { kotlin("jvm") }

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}
kotlin {
    compilerOptions { jvmTarget = JvmTarget.JVM_11 }
    sourceSets["main"].kotlin {
        srcDir("../tv/src/main/kotlin")
        exclude(listOf("TvApp", "TvActivity", "Player", "RadioPlayer", "ReminderReceiver", "PlaybackListenerService", "ScreensaverService", "HomeRows", "Clip", "Sound", "LocalPages").map { "**/$it.kt" })
    }
}

dependencies {
    implementation(project(":core"))
    implementation("org.json:json:20240303")
    testImplementation("junit:junit:4.13.2")
}

// Tests start tools/ and read both apps' artwork, so they run from the root.
tasks.test { workingDir = rootDir }

/** The TV interface and its real core in a browser, with tools/fake_web.py 8095 and tools/fake_tuya.py 8097: http://localhost:8090 */
tasks.register<JavaExec>("dev") {
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "fr.zappette.tv.TvDevKt"
    workingDir = rootDir
    args(rootProject.file("tv/src/main/assets").path, layout.buildDirectory.file("dev-data.json").get().asFile.path, "8090", "http://127.0.0.1:8095", "http://127.0.0.1:8097")
}
