import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsPlugin

plugins {
    // this is necessary to avoid the plugins to be loaded multiple times
    // in each subproject's classloader
    alias(libs.plugins.androidApplication) apply false
    alias(libs.plugins.androidLibrary) apply false
    alias(libs.plugins.androidKmpLibrary) apply false
    alias(libs.plugins.compose) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.kotlinJvm) apply false
    alias(libs.plugins.multiplatform) apply false
    alias(libs.plugins.sqlDelight) apply false
    // Rust builds of all modules share one Cargo run
    alias(libs.plugins.oxikt) apply false
}

// taglib-wasm refuses to install with the Node.js of the Kotlin plugin, 24.22.1; drop this once that is 24.23 or newer
allprojects {
    plugins.withType<WasmNodeJsPlugin> {
        the<WasmNodeJsEnvSpec>().version = "24.23.0"
    }
}
