import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm")
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}
kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_11 } }

dependencies {
    implementation(project(":core"))
    implementation("org.json:json:20240303")
    testImplementation("junit:junit:4.13.2")
}

application { mainClass = "fr.zappette.server.MainKt" }

/** A single file to copy, dependencies included. */
val fatJar = tasks.register<Jar>("fatJar") {
    archiveFileName = "zappette.jar"
    manifest { attributes("Main-Class" to "fr.zappette.server.MainKt") }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(sourceSets["main"].output)
    dependsOn(configurations.runtimeClasspath)
    from({ configurations.runtimeClasspath.get().map { if (it.isDirectory) it else zipTree(it) } })
    exclude("META-INF/versions/**", "module-info.class")
}

tasks.register<Zip>("macZip") {
    archiveFileName = "zappette-mac.zip"
    into("zappette-mac")
    from(fatJar)
    from(rootProject.file("mac"))
}
