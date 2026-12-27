plugins {
    alias(libs.plugins.kotlinJvm)
}

kotlin {
    jvmToolchain(libs.versions.jvmTarget.get().toInt())
}

dependencies {
    implementation(projects.shared)
    implementation(libs.koin.core)
    // Also for Dispatchers.Main, which the player and saving tags use
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.logback.classic)
}

// Everything from which the Dockerfile builds the program
tasks.register<Sync>("collectJars") {
    from(tasks.jar, configurations.runtimeClasspath)
    into(layout.buildDirectory.dir("jars"))
    // Compose's and AndroidX's jars share names; in Gradle's cache each has a folder of its own
    eachFile {
        name = "${file.parentFile.name}-$name"
    }
}

// Runs from the IDE keep using the database and certificate in the project folder
tasks.withType<JavaExec>().configureEach {
    environment("KRISTINE_HOME", System.getenv("KRISTINE_HOME") ?: rootDir.path)
}
