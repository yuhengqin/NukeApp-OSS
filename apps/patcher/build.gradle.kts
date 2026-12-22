import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

abstract class PreparePatchEngine : Exec() {
    @get:OutputDirectory abstract val assetsDirectory: DirectoryProperty
}

abstract class PreparePatchLibraries : DefaultTask() {
    @get:InputFiles abstract val libraries: ConfigurableFileCollection
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

    @TaskAction fun prepare() {
        val destination = outputDirectory.get().asFile
        destination.deleteRecursively()
        libraries.forEach { library ->
            val target = destination.resolve("${library.parentFile.name}/${library.name}")
            target.parentFile.mkdirs()
            library.copyTo(target, overwrite = true)
        }
    }
}

abstract class PreparePatchLicense : DefaultTask() {
    @get:InputFile abstract val license: RegularFileProperty
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

    @TaskAction fun prepare() {
        val destination = outputDirectory.get().asFile
        destination.deleteRecursively()
        val target = destination.resolve("third-party/GPL-3.0.txt")
        target.parentFile.mkdirs()
        license.get().asFile.copyTo(target)
    }
}

val buildRustNative = tasks.register<Exec>("buildRustNative") {
    inputs.files(fileTree("src/main/rust") { exclude("target/**") })
    inputs.files(rootProject.file("tools/build_rust.py"), rootProject.file("tools/build_native.py"))
    inputs.file(rootProject.file("apps/module/src/main/cpp/dependencies.lock.json"))
    outputs.files(listOf("arm64-v8a", "x86_64").map { rootProject.file("build/rust/$it/libnuke_patch_core.so") })
    commandLine("python3", rootProject.file("tools/build_rust.py"), "--crate", "patcher")
}

val checkRust = tasks.register<Exec>("checkRust") {
    group = "verification"
    inputs.files(fileTree("src/main/rust") { exclude("target/**") })
    inputs.file(rootProject.file("tools/build_rust.py"))
    outputs.file(rootProject.file("build/rust/target/debug/libnuke_patch_core.so"))
    commandLine("python3", rootProject.file("tools/build_rust.py"), "--crate", "patcher", "--check")
}

val prepareLspatch = tasks.register<PreparePatchEngine>("prepareLspatch") {
    inputs.files("lspatch.lock.json", rootProject.file("tools/prepare_lspatch.py"))
    outputs.file(rootProject.file("build/lspatch/lspatch-engine.jar"))
    assetsDirectory.set(rootProject.layout.buildDirectory.dir("lspatch/resources/assets"))
    commandLine("python3", rootProject.file("tools/prepare_lspatch.py"))
}

val preparePatchLibraries = tasks.register<PreparePatchLibraries>("preparePatchLibraries") {
    dependsOn(buildRustNative)
    outputDirectory.set(layout.buildDirectory.dir("generated/patcher/jniLibs"))
    libraries.from(listOf("arm64-v8a", "x86_64").map { rootProject.file("build/rust/$it/libnuke_patch_core.so") })
}

val preparePatchLicense = tasks.register<PreparePatchLicense>("preparePatchLicense") {
    license.set(rootProject.layout.projectDirectory.file("apps/module/src/main/resources/third-party/GPL-3.0.txt"))
    outputDirectory.set(layout.buildDirectory.dir("generated/patcher/resources"))
}

// Loaded by the root build from local.properties; null keeps the default debug key. This signs the patcher APK
// itself; the key the patcher signs patched apps with is generated on the device and never comes from here.
@Suppress("UNCHECKED_CAST")
val releaseSigning = rootProject.extra["releaseSigning"] as Map<String, Any>?

android {
    namespace = "io.github.nuke.oss.patcher"
    compileSdk = 37
    // The NDK tools/build_native.py builds with, so AGP finds its strip tool: without it a machine that has only this NDK ships
    // every library with its debug symbols.
    ndkVersion = "29.0.13113456"
    defaultConfig {
        applicationId = "io.github.nuke.oss.patcher"
        minSdk = 28
        targetSdk = 37
        versionCode = 5
        versionName = rootProject.version.toString()
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    buildFeatures { buildConfig = true; compose = true }
    signingConfigs {
        releaseSigning?.let { key ->
            create("release") {
                storeFile = key["storeFile"] as File
                storePassword = key["storePassword"] as String
                keyAlias = key["keyAlias"] as String
                keyPassword = key["keyPassword"] as String
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (releaseSigning != null) signingConfig = signingConfigs.getByName("release")
        }
        // Debug builds carry the same key, so a debug build installs over a release one and the reverse.
        debug {
            if (releaseSigning != null) signingConfig = signingConfigs.getByName("release")
        }
    }
}

androidComponents.onVariants { variant ->
    variant.sources.jniLibs?.addGeneratedSourceDirectory(preparePatchLibraries) { it.outputDirectory }
    variant.sources.assets?.addGeneratedSourceDirectory(prepareLspatch) { it.assetsDirectory }
    variant.sources.resources?.addGeneratedSourceDirectory(preparePatchLicense) { it.outputDirectory }
}

kotlin { jvmToolchain(21) }

// The pinned patch engine already contains Guava's identical ListenableFuture API.
configurations.configureEach { exclude(group = "com.google.guava", module = "listenablefuture") }

val patcherResourcesDir = rootProject.layout.buildDirectory.dir("lspatch/resources")
val packageLspatchTestResources = tasks.register<Jar>("packageLspatchTestResources") {
    dependsOn(prepareLspatch)
    archiveFileName.set("lspatch-test-resources.jar")
    destinationDirectory.set(layout.buildDirectory.dir("tmp/lspatch-test-resources"))
    from(patcherResourcesDir)
}

dependencies {
    implementation(files(rootProject.file("build/lspatch/lspatch-engine.jar")).builtBy(prepareLspatch))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.phosphor.icon)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.coroutines.android)
    testImplementation(libs.junit)
    testRuntimeOnly(files(packageLspatchTestResources.flatMap { it.archiveFile }))
}

// The round trip test embeds the separately built module APK, never this patcher APK, into a target APK it builds itself.
val moduleDebugApk = rootProject.layout.projectDirectory.file("apps/module/build/outputs/apk/debug/module-debug.apk")
val patcherDebugLib = rootProject.layout.buildDirectory.file("rust/target/debug/libnuke_patch_core.so")
val patchReportDir = rootProject.layout.buildDirectory.dir("patch-round-trip")
val patcherDebugLibDir = rootProject.layout.buildDirectory.dir("rust/target/debug")

tasks.withType<Test>().configureEach {
    dependsOn(packageLspatchTestResources)
    inputs.dir(patcherResourcesDir).withPropertyName("patcherResources")
    if (name == "testDebugUnitTest") {
        dependsOn(checkRust, ":apps:module:assembleDebug")
        inputs.files(moduleDebugApk, patcherDebugLib)
            .withPropertyName("patchRoundTripInputs")
        systemProperty("nuke.patch.module", moduleDebugApk.asFile.absolutePath)
        systemProperty("nuke.patch.report", patchReportDir.get().asFile.absolutePath)
        systemProperty("java.library.path", patcherDebugLibDir.get().asFile.absolutePath)
    }
}
