import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.compose)
    alias(libs.plugins.compose.compiler)
}

kotlin {
    jvmToolchain(libs.versions.jvmTarget.get().toInt())
}

// ONNX Runtime without its debug symbols for the Mac: packageDmg signs every .dylib, and codesign can't sign files
// laid out like them
val onnxRuntime = configurations.create("onnxRuntime") {
    isTransitive = false
}
val onnxRuntimeWithoutSymbols = tasks.register<Jar>("onnxRuntimeWithoutSymbols") {
    archiveBaseName = "onnxruntime"
    from({
        onnxRuntime.map(::zipTree)
    })
    exclude("**/*.dSYM/**")
}
configurations.runtimeClasspath {
    exclude(group = "com.microsoft.onnxruntime")
}

dependencies {
    onnxRuntime(libs.onnxruntime)
    runtimeOnly(files(onnxRuntimeWithoutSymbols))
    implementation(projects.shared)
    implementation(libs.compose.ui)
    implementation(libs.compose.components.resources)
    implementation(libs.koin.core)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.logback.classic)
}

// Runs from the IDE keep using the database and certificate in the project folder
tasks.withType<JavaExec>().configureEach {
    environment("KRISTINE_HOME", System.getenv("KRISTINE_HOME") ?: rootDir.path)
}

compose.desktop {
    application {
        mainClass = "MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Exe, TargetFormat.AppImage, TargetFormat.Dmg)
            packageName = "Kristine"
            packageVersion = libs.versions.kristine.get()
            // From suggestRuntimeModules; without java.sql the packaged app can't open its database
            modules(
                "java.instrument",
                "java.management",
                "java.sql",
                "jdk.security.auth",
                "jdk.unsupported"
            )
            macOS {
                bundleID = "dr.ulysses.kristine"
                iconFile = file("icon.icns")
                // ONNX Runtime needs it
                minimumSystemVersion = "14.0"
                infoPlist {
                    // Apps opened from the Finder don't get the PATH of the terminal, where Homebrew has yt-dlp and ffmpeg
                    extraKeysRawXml = """
                        <key>LSEnvironment</key>
                        <dict>
                            <key>PATH</key>
                            <string>/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin</string>
                        </dict>
                        <key>NSLocalNetworkUsageDescription</key>
                        <string>Kristine finds and connects to other Kristines and MPD servers.</string>
                    """.trimIndent()
                }
            }
        }
    }
}
