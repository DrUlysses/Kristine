@file:OptIn(ExperimentalWasmDsl::class)

import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.targets.js.webpack.KotlinWebpackConfig

plugins {
    alias(libs.plugins.multiplatform)
    alias(libs.plugins.compose)
    alias(libs.plugins.compose.compiler)
}

kotlin {
    wasmJs {
        binaries.executable()
        browser {
            commonWebpackConfig {
                outputFileName = "webApp.js"
                devServer = (devServer ?: KotlinWebpackConfig.DevServer()).apply {
                    // Serve sources to debug inside browser
                    static(project.rootDir.path)
                    static(project.projectDir.path)
                }
            }
        }
    }

    sourceSets {
        wasmJsMain.dependencies {
            implementation(projects.shared)
            implementation(libs.compose.ui)
            implementation(libs.koin.core)
            // used by webpack.config.d/config.js; no longer hoisted from Kotlin's npm tooling
            npmDev("terser-webpack-plugin", libs.versions.terserWebpackPlugin.get())
        }
    }
}

// The Rust library of :fingerprint for sound.worker.mjs; `rustup target add wasm32-unknown-unknown` once
val buildSoundLibrary by tasks.registering(Exec::class) {
    val fingerprint = layout.projectDirectory.dir("../fingerprint")
    val target = "wasm32-unknown-unknown"
    inputs.files(
        fingerprint.dir("src/commonMain/rust"),
        fingerprint.file("Cargo.toml"),
        fingerprint.file("Cargo.lock")
    )
    val library = fingerprint.file("target/$target/release/kristine_fingerprint.wasm")
    outputs.file(library)
    workingDir(fingerprint)
    commandLine("cargo", "build", "--release", "--lib", "--target", target)
}

tasks.named<Copy>("wasmJsProcessResources") {
    from(buildSoundLibrary) {
        rename {
            "sound.wasm"
        }
    }
}
