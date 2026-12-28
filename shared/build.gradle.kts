@file:OptIn(ExperimentalKotlinGradlePluginApi::class)

import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType

plugins {
    alias(libs.plugins.multiplatform)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose)
    alias(libs.plugins.androidKmpLibrary)
    alias(libs.plugins.kotlinx.serialization)
    alias(libs.plugins.sqlDelight)
}

kotlin {
    // Shared library; app entry points live in :androidApp, :desktopApp, :serverApp and :webApp
    android {
        namespace = "dr.ulysses.shared"
        compileSdk {
            version = release(libs.versions.android.compileSdk.get().toInt()) {
                minorApiLevel = libs.versions.android.compileSdkMinor.get().toInt()
            }
        }
        minSdk = libs.versions.android.minSdk.get().toInt()
        androidResources.enable = true
        compilerOptions {
            jvmTarget = JvmTarget.fromTarget(libs.versions.android.jvmTarget.get())
        }
    }

    jvm()

    jvmToolchain {
        languageVersion.set(JavaLanguageVersion.of(libs.versions.jvmTarget.get()))
    }

    wasmJs {
        browser()
    }

    // The app around it is the Xcode project in iosApp. Not a static framework: Xcode would have to link SQLite itself
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "Shared"
            binaryOption("bundleId", "dr.ulysses.kristine.shared")
        }
    }
    applyDefaultHierarchyTemplate {
        common {
            // The apps share what a browser can't do: files and sockets
            group("apps") {
                // Android and desktop share the JVM-only code: Ktor server, UDP discovery, jaudiotagger
                group("jvmCommon") {
                    withCompilations {
                        it.platformType == KotlinPlatformType.jvm || it.platformType == KotlinPlatformType.androidJvm
                    }
                }
                group("ios") {
                    withIos()
                }
            }
            withWasmJs()
        }
    }
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    sourceSets {
        all {
            languageSettings {
                optIn("org.jetbrains.compose.resources.ExperimentalResourceApi")
                optIn("kotlin.time.ExperimentalTime")
            }
        }
        commonMain.dependencies {
            implementation(libs.compose.components.resources)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.material.icons.extended)
            implementation(libs.reorderable)
            implementation(libs.compose.runtime)
            implementation(libs.compose.ui)
            implementation(libs.compose.ui.util)
            implementation(libs.compose.material3.adaptive.navigation.suite)
            implementation(libs.androidx.navigation.compose)
            implementation(libs.bundles.ktor.client)
            implementation(libs.bundles.ktor.server)
            implementation(libs.coil.compose)
            implementation(libs.coil.ktor)
            implementation(libs.filekit.dialogs.compose)
            implementation(libs.kermit)
            implementation(libs.koin.core)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.datetime)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.multiplatformSettings)
            implementation(libs.androidx.lifecycle.runtime.compose)
            implementation(libs.androidx.lifecycle.viewmodel.compose)
            implementation(libs.sqldelight.coroutines.extension)
            implementation(libs.androidx.material3.adaptive)
        }
        getByName("appsMain").dependencies {
            implementation(libs.kotlinx.io.core)
        }
        getByName("jvmCommonMain").dependencies {
            implementation(projects.fingerprint)
            implementation(libs.jthink.jaudiotagger)
            implementation(libs.ktor.client.okhttp)
            implementation(libs.ktor.network.tls.certificates)
            // The audio tagger; the same ai.onnxruntime API as onnxruntime-android, whose classes Android uses at runtime
            compileOnly(libs.onnxruntime)
        }
        androidMain.dependencies {
            implementation(libs.accompanist.permissions)
            implementation(libs.androidx.activity.compose)
            implementation(libs.androidx.appcompat)
            implementation(libs.androidx.media3.exoplayer)
            implementation(libs.androidx.media3.exoplayer.dash)
            implementation(libs.androidx.media3.session)
            implementation(libs.androidx.media3.ui)
            implementation(libs.koin.android)
            // A Cast device seeks in the song it gets from the phone
            implementation(libs.ktor.server.partial.content)
            // yt-dlp with Python and ffmpeg, for downloading missing songs
            implementation(libs.youtubedl.android)
            implementation(libs.youtubedl.android.ffmpeg)
            implementation(libs.sqldelight.android.driver)
            implementation(libs.onnxruntime.android)
        }
        jvmMain.dependencies {
            implementation(libs.appdirs)
            implementation(libs.caprica.vlcj)
            implementation(libs.sqldelight.driver)
            implementation(libs.onnxruntime)
        }
        iosMain.dependencies {
            implementation(libs.ktor.client.darwin)
            implementation(libs.sqldelight.native.driver)
        }
        wasmJsMain {
            languageSettings.optIn("kotlin.js.ExperimentalWasmJsInterop")
        }
        wasmJsMain.dependencies {
            implementation(libs.ktor.client.js)
            implementation(libs.sqldelight.webworker.driver)
            npm("@sqlite.org/sqlite-wasm", libs.versions.sqliteWasm.get())
            npm("taglib-wasm", libs.versions.taglibWasm.get())
        }
    }
}

compose.resources {
    // desktopApp's main.kt uses Res for the window icon
    publicResClass = true
}

// shortcut: shared has no wasm Compose UI tests, and this check demands an executable binary in a library; re-enable when wasm UI tests are added
tasks.named { it == "checkComposeUiTestConfigurationForWasmJs" }.configureEach { enabled = false }

sqldelight {
    databases {
        create("Database") {
            packageName = "dr.ulysses.database"
            generateAsync = true
            verifyMigrations = false
        }
    }
    linkSqlite = true
}

configurations.all {
    resolutionStrategy {
        force(libs.androidx.core.ktx) // Force a specific version
    }
}
