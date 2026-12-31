import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins { kotlin("jvm") }

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}
kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_11 } }

dependencies {
    // Provided by Android at run time: nothing to bundle in the APK.
    compileOnly("org.json:json:20240303")
    testImplementation("org.json:json:20240303")
    testImplementation("junit:junit:4.13.2")
}

// Tests start tools/fake_tuya.py, so they run from the root.
tasks.test { workingDir = rootDir }

/** The phone interface and the real core in a browser: ./gradlew :core:dev then http://localhost:8080 */
tasks.register<JavaExec>("dev") {
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "fr.zappette.core.DevServerKt"
    args(rootProject.file("app/src/main/assets").path, layout.buildDirectory.file("dev-data.json").get().asFile.path, "8080")
}
