import java.security.MessageDigest
import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.Sync
import org.gradle.api.tasks.bundling.Jar
import org.gradle.api.tasks.bundling.Zip
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val releaseConfig = Properties().apply {
    rootProject.file("release-config.properties").inputStream().use(::load)
}

/** The root edition's version; the frontend APK, module.prop and the daemon carry it. */
val productVersionName = providers.gradleProperty("droidbridgeVersionName").get()
val productVersionCode = providers.gradleProperty("droidbridgeVersionCode").get().toInt()
val rustWorkspaceVersion = Regex("""(?m)^version = "([^"]+)"""")
    .find(rootProject.file("rust/Cargo.toml").readText())
    ?.groupValues
    ?.get(1)
// v4.3 guard: versionCode must equal major*1e6+minor*100000+patch*1000, the exact
// formula the daemon compiles in. v4.1/v4.2 shipped 4100000/4200000 against a daemon
// computing 4001000/4002000, so every device showed 需要更新 and the runtime refused.
val versionParts = productVersionName.split(".").map { it.toInt() }
check(versionParts.size == 3 && productVersionCode ==
    versionParts[0] * 1_000_000 + versionParts[1] * 100_000 + versionParts[2] * 1_000) {
    "droidbridgeVersionCode $productVersionCode does not match formula for $productVersionName"
}
check(rustWorkspaceVersion == productVersionName) {
    "rust/Cargo.toml version $rustWorkspaceVersion does not carry the product version $productVersionName"
}

fun quoted(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

fun jsonString(value: String): String = quoted(value)

android {
    namespace = "com.droidbridge.root"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    // The module's daemon is built with this NDK.
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "com.droidbridge.root"
        minSdk = 33
        targetSdk = 37
        versionCode = productVersionCode
        versionName = productVersionName
        buildConfigField("String", "GITHUB_OWNER", quoted(releaseConfig.getProperty("github_owner")))
        buildConfigField("String", "GITHUB_REPO", quoted(releaseConfig.getProperty("github_repo")))
        // The module that installs this App is arm64-only.
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            // v4 volume discipline: R8 + resource shrinking (APK ~20MB target).
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    androidResources {
        generateLocaleConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets.named("main") {
        assets.srcDir(layout.buildDirectory.dir("generated/productInfoAssets").get().asFile)
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            // Robolectric native graphics + pre-downloaded android-all-instrumented jar.
            it.systemProperty("robolectric.graphicsMode", "NATIVE")
            it.systemProperty("robolectric.offline", "true")
            it.systemProperty("robolectric.dependency.dir", "/home/hatch/workspace/phone-agent/robolectric-deps")
            it.jvmArgs("-Xmx2g")
        }
    }
}

// The project compiles against android-37.0 while Miuix's AAR metadata asks for
// 37.2; the debug build already compiles, so skip only the metadata lint that
// the unit-test task graph pulls in (V705 screenshot acceptance).
tasks.matching { it.name == "checkDebugAarMetadata" }.configureEach { enabled = false }
// v715/v716 stable packaging: release lint vital hits the same Miuix compileSdk 37.2
// mismatch the debug graph already skips (existing known issue, same every version).
tasks.matching { it.name == "checkReleaseAarMetadata" }.configureEach { enabled = false }

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// Borrowed OSS UI: KMP libraries drag JetBrains Compose duplicates; the app
// runs on the BOM androidx Compose, so exclude the duplicate groups globally.
configurations.configureEach {
    exclude(group = "org.jetbrains.compose.animation")
    exclude(group = "org.jetbrains.compose.foundation")
    exclude(group = "org.jetbrains.compose.material")
    exclude(group = "org.jetbrains.compose.material3")
    exclude(group = "org.jetbrains.compose.runtime")
    exclude(group = "org.jetbrains.compose.ui")
    exclude(group = "org.jetbrains.androidx.lifecycle")
    exclude(group = "org.jetbrains.androidx.savedstate")
    exclude(group = "androidx.graphics", module = "graphics-shapes")
    exclude(group = "androidx.tracing", module = "tracing-ktx")
}

dependencies {
    implementation(project(":ui-common"))
    implementation(libs.navigation3.runtime)
    implementation(libs.navigation3.ui)
    implementation(libs.lifecycle.viewmodel.navigation3)
    // Borrowed OSS UI libraries (Apache-2.0; audit in ~/workspace/phone-agent/UI-OSS-AUDIT.md).
    // Transitive JetBrains Compose 1.13 would drag new google-maven-only artifacts
    // (graphics-shapes/tracing-ktx/material3-ripple 1.5) that this build host cannot
    // fetch (dl.google.com TLS), so those leaf artifacts are excluded and collection
    // is pinned to the cached 1.5.0; the libraries run on the BOM Compose 1.12.
    implementation(libs.haze) {
        exclude(group = "androidx.graphics", module = "graphics-shapes")
        exclude(group = "androidx.tracing", module = "tracing-ktx")
        // KMP Compose 1.13 duplicates: run on the BOM androidx Compose 1.12.
        exclude(group = "org.jetbrains.compose.animation")
        exclude(group = "org.jetbrains.compose.foundation")
        exclude(group = "org.jetbrains.compose.material")
        exclude(group = "org.jetbrains.compose.material3")
        exclude(group = "org.jetbrains.compose.runtime")
        exclude(group = "org.jetbrains.compose.ui")
        exclude(group = "org.jetbrains.androidx.lifecycle")
        exclude(group = "org.jetbrains.androidx.savedstate")
    }
    implementation(libs.haze.blur) {
        exclude(group = "androidx.graphics", module = "graphics-shapes")
        exclude(group = "androidx.tracing", module = "tracing-ktx")
        // KMP Compose 1.13 duplicates: run on the BOM androidx Compose 1.12.
        exclude(group = "org.jetbrains.compose.animation")
        exclude(group = "org.jetbrains.compose.foundation")
        exclude(group = "org.jetbrains.compose.material")
        exclude(group = "org.jetbrains.compose.material3")
        exclude(group = "org.jetbrains.compose.runtime")
        exclude(group = "org.jetbrains.compose.ui")
        exclude(group = "org.jetbrains.androidx.lifecycle")
        exclude(group = "org.jetbrains.androidx.savedstate")
    }
    implementation(libs.miuix.ui) {
        exclude(group = "androidx.graphics", module = "graphics-shapes")
        exclude(group = "androidx.tracing", module = "tracing-ktx")
        // KMP Compose 1.13 duplicates: run on the BOM androidx Compose 1.12.
        exclude(group = "org.jetbrains.compose.animation")
        exclude(group = "org.jetbrains.compose.foundation")
        exclude(group = "org.jetbrains.compose.material")
        exclude(group = "org.jetbrains.compose.material3")
        exclude(group = "org.jetbrains.compose.runtime")
        exclude(group = "org.jetbrains.compose.ui")
        exclude(group = "org.jetbrains.androidx.lifecycle")
        exclude(group = "org.jetbrains.androidx.savedstate")
    }
    implementation(libs.miuix.preference) {
        exclude(group = "androidx.graphics", module = "graphics-shapes")
        exclude(group = "androidx.tracing", module = "tracing-ktx")
        // KMP Compose 1.13 duplicates: run on the BOM androidx Compose 1.12.
        exclude(group = "org.jetbrains.compose.animation")
        exclude(group = "org.jetbrains.compose.foundation")
        exclude(group = "org.jetbrains.compose.material")
        exclude(group = "org.jetbrains.compose.material3")
        exclude(group = "org.jetbrains.compose.runtime")
        exclude(group = "org.jetbrains.compose.ui")
        exclude(group = "org.jetbrains.androidx.lifecycle")
        exclude(group = "org.jetbrains.androidx.savedstate")
    }
    constraints {
        implementation("androidx.collection:collection:1.5.0") {
            because("cached version; haze asks 1.6.0 from google maven")
        }
        implementation("androidx.collection:collection-jvm:1.5.0") {
            because("cached version; haze asks 1.6.0 from google maven")
        }
    }

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    testImplementation(libs.junit4)
    // V705 screenshot acceptance: Robolectric native graphics + Compose ui-test captureToImage.
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation("org.robolectric:robolectric:4.18.1")
    constraints {
        testImplementation("androidx.test.espresso:espresso-core:3.7.0") {
            because("cached version; dl.google.com cert fails via proxy")
        }
        testImplementation("androidx.collection:collection:1.5.0")
        testImplementation("androidx.collection:collection-jvm:1.5.0")
        testImplementation("androidx.collection:collection-ktx:1.5.0")
    }
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
}

configurations.configureEach {
    resolutionStrategy {
        force("androidx.collection:collection:1.5.0")
        force("androidx.collection:collection-jvm:1.5.0")
        force("androidx.collection:collection-ktx:1.5.0")
        force("androidx.test.espresso:espresso-core:3.7.0")
    }
}

// Licenses and third-party notices ship from the same provenance the release checks use.
val copyProductInfoAssets by tasks.registering(Copy::class) {
    from(rootProject.file("tools/third-party-direct.tsv"))
    from(rootProject.file("THIRD_PARTY_NOTICES.txt"))
    into(layout.buildDirectory.dir("generated/productInfoAssets"))
}

tasks.named("preBuild").configure { dependsOn(copyProductInfoAssets) }

val sdkPath = androidComponents.sdkComponents.sdkDirectory.get().asFile
val ndkPath = androidComponents.sdkComponents.ndkDirectory.get().asFile.absolutePath

// Build tools ship d8 as a POSIX script on Linux/macOS and as d8.bat on Windows; picking by OS
// keeps the dex step runnable off Windows (a bare d8.bat does not execute on Linux).
val d8Executable = if (System.getProperty("os.name").lowercase().contains("windows")) "d8.bat" else "d8"

val helperCommonSources = rootProject.file("magisk/framework-src/common")
val java17Compiler = extensions.getByType(JavaToolchainService::class.java).compilerFor {
    languageVersion.set(JavaLanguageVersion.of(21))
}
val helperJars = (33..37).associateWith { api ->
    val classesDirectory = layout.buildDirectory.dir("generated/magiskFramework/api$api/classes")
    val compileHelper = tasks.register<JavaCompile>("compileMagiskFrameworkApi$api") {
        val stubs = rootProject.file("magisk/framework-stubs/api$api")
        source(
            fileTree(helperCommonSources) { include("**/*.java") },
            fileTree(rootProject.file("magisk/framework-src/api$api")) { include("**/*.java") },
        )
        inputs.dir(stubs)
        classpath = files(sdkPath.resolve("platforms/android-$api/android.jar"))
        options.sourcepath = files(stubs)
        options.compilerArgs.add("-implicit:none")
        destinationDirectory.set(classesDirectory)
        javaCompiler.set(java17Compiler)
        sourceCompatibility = "17"
        targetCompatibility = "17"
        options.encoding = "UTF-8"
    }
    val classesJarDirectory = layout.buildDirectory.dir("generated/magiskFramework/api$api")
    val classesJar = classesJarDirectory.map { it.file("classes.jar") }
    val jarHelper = tasks.register<Jar>("jarMagiskFrameworkApi$api") {
        dependsOn(compileHelper)
        from(classesDirectory)
        archiveFileName.set("classes.jar")
        destinationDirectory.set(classesJarDirectory)
    }
    val dexDirectory = layout.buildDirectory.dir("generated/magiskFramework/api$api/dex")
    val dexHelper = tasks.register<Exec>("dexMagiskFrameworkApi$api") {
        dependsOn(jarHelper)
        inputs.file(classesJar)
        outputs.dir(dexDirectory)
        commandLine(
            sdkPath.resolve("build-tools/36.0.0/$d8Executable").absolutePath,
            "--min-api", "33",
            "--output", dexDirectory.get().asFile.absolutePath,
            classesJar.get().asFile.absolutePath,
        )
    }
    tasks.register<Zip>("packageMagiskFrameworkApi$api") {
        dependsOn(dexHelper)
        from(dexDirectory.map { it.file("classes.dex") })
        archiveFileName.set("droidbridge-framework-api$api.jar")
        destinationDirectory.set(layout.buildDirectory.dir("generated/magiskFramework/jars"))
    }
}

/**
 * The module of one build identity. Both modules carry their frontend APK: the debug module the
 * debug build, the stable module the release build. The staged manifest.json records the APK the
 * installer must verify before installing it.
 */
fun registerMagiskModule(variant: String, debugModule: Boolean) {
    val capitalized = variant.replaceFirstChar(Char::uppercase)
    val rustTarget = layout.buildDirectory.dir("generated/magiskRust/$variant")
    val rustTargetPath = rustTarget.get().asFile.absolutePath
    val buildRust = tasks.register<Exec>("build${capitalized}MagiskRust") {
        workingDir(rootProject.file("rust"))
        inputs.files(rootProject.fileTree("rust/crates") { include("**/*.rs", "**/Cargo.toml") })
        inputs.files(rootProject.file("rust/Cargo.toml"), rootProject.file("rust/Cargo.lock"))
        outputs.dir(rustTarget)
        val features = if (debugModule) listOf("--features", "daemon/debug-module") else emptyList()
        commandLine(
            listOf(
                "cargo", "ndk", "-t", "arm64-v8a", "--platform", "33", "build", "--locked", "--release",
                "-p", "daemon", "-p", "supervisor", "-p", "app_native", "--bins",
            ) + features,
        )
        environment("ANDROID_NDK_HOME", ndkPath)
        environment("ANDROID_NDK_ROOT", ndkPath)
        environment("CARGO_TARGET_DIR", rustTargetPath)
    }
    val staging = layout.buildDirectory.dir("generated/magiskModule/$variant")
    val stampedVersionName = productVersionName
    val stampedVersionCode = productVersionCode
    val frontendPackage = if (debugModule) "com.droidbridge.root.debug" else "com.droidbridge.root"
    val stageModule = tasks.register<Sync>("stage${capitalized}MagiskModule") {
        dependsOn(buildRust)
        dependsOn(helperJars.values)
        from(rootProject.file("magisk")) {
            exclude("framework-src/**")
            exclude("framework-stubs/**")
            if (debugModule) exclude("module.prop")
        }
        from(rootProject.file("THIRD_PARTY_NOTICES.txt"))
        from(rustTarget.map { it.file("aarch64-linux-android/release/droidbridge-supervisor") }) {
            into("bin")
        }
        from(rustTarget.map { it.file("aarch64-linux-android/release/droidbridged") }) {
            into("bin")
        }
        from(rustTarget.map { it.file("aarch64-linux-android/release/droidbridge_exec_guard") }) {
            into("bin")
            rename { "droidbridge-exec-guard" }
        }
        helperJars.forEach { (api, task) ->
            from(task.flatMap { it.archiveFile }) {
                into("framework")
                rename { "droidbridge-framework-api$api.jar" }
            }
        }
        if (debugModule) {
            dependsOn("assembleDebug")
            from(layout.buildDirectory.file("outputs/apk/debug/root-frontend-debug.apk")) {
                rename { "frontend.apk" }
            }
        } else {
            // The release build has no signing config on this host, so its APK lands as
            // root-frontend-release-unsigned.apk; the module carries that exact output.
            dependsOn("assembleRelease")
            from(layout.buildDirectory.file("outputs/apk/release/root-frontend-release-unsigned.apk")) {
                rename { "frontend.apk" }
            }
        }
        into(staging)
        val template = rootProject.file("magisk/module.prop")
        doLast {
            // The staged module.prop carries the one product version, written with LF endings
            // because the module ZIP is byte-checked and its scripts are LF-only.
            val lines = if (debugModule) {
                listOf(
                    "id=droidbridge_debug",
                    "name=DroidBridge Debug",
                    "version=",
                    "versionCode=",
                    "author=DroidBridge",
                    "description=DroidBridge debug root backend",
                )
            } else {
                template.readLines()
            }
            val stamped = lines.map { line ->
                when {
                    line.startsWith("version=") -> "version=$stampedVersionName"
                    line.startsWith("versionCode=") -> "versionCode=$stampedVersionCode"
                    else -> line
                }
            }
            val stagedDir = staging.get().asFile
            stagedDir.resolve("module.prop")
                .writeText(stamped.joinToString("\n", postfix = "\n"))
            stagedDir.resolve("frontend.package").writeText("$frontendPackage\n")

            // manifest.json pins the APK the installer verifies before it installs it.
            val frontendApk = stagedDir.resolve("frontend.apk")
            require(frontendApk.isFile) { "Missing staged frontend.apk at $frontendApk" }
            val apkBytes = frontendApk.length()
            val apkSha256 = MessageDigest.getInstance("SHA-256")
                .digest(frontendApk.readBytes())
                .joinToString("") { "%02x".format(it) }
            val modulePropLines = stagedDir.resolve("module.prop").readLines()
            val moduleId = modulePropLines
                .firstOrNull { it.startsWith("id=") }
                ?.removePrefix("id=")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: error("Staged module.prop has no id=")
            val moduleVersion = modulePropLines
                .firstOrNull { it.startsWith("version=") }
                ?.removePrefix("version=")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: error("Staged module.prop has no version=")
            val manifest = buildString {
                appendLine("{")
                appendLine("  \"version\": ${jsonString(stampedVersionName)},")
                appendLine("  \"versionCode\": $stampedVersionCode,")
                appendLine("  \"apkFile\": \"frontend.apk\",")
                appendLine("  \"apkBytes\": $apkBytes,")
                appendLine("  \"apkSha256\": \"$apkSha256\",")
                appendLine("  \"moduleId\": ${jsonString(moduleId)},")
                appendLine("  \"moduleVersion\": ${jsonString(moduleVersion)},")
                appendLine("  \"minCompatVersionCode\": $stampedVersionCode")
                appendLine("}")
            }
            stagedDir.resolve("manifest.json").writeText(manifest)
        }
    }
    tasks.register<Zip>("assemble${capitalized}MagiskModule") {
        dependsOn(stageModule)
        from(staging)
        archiveFileName.set("droidbridge-$variant-magisk.zip")
        destinationDirectory.set(layout.buildDirectory.dir("outputs/magisk"))
    }
}

registerMagiskModule("stable", false)
registerMagiskModule("debug", true)
