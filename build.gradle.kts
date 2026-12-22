import java.io.StringReader
import java.util.Properties

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
}

allprojects {
    group = "io.github.nuke.oss"
    version = "1.1.0"
}

// The release key both applications sign with, named by signing.storeFile, storePassword, keyAlias and keyPassword in
// the ignored local.properties; the keystore itself stays outside the repository. Without all four the applications
// keep the default debug key.
val localPropertiesFile = layout.projectDirectory.file("local.properties")
val localPropertiesText = providers.fileContents(localPropertiesFile).asText.orNull
extra["releaseSigning"] = localPropertiesText?.let { text ->
    Properties().apply { load(StringReader(text)) }
}?.let { properties ->
    fun value(name: String) = properties.getProperty("signing.$name")?.trim()?.takeIf { it.isNotEmpty() }
    val storeFile = value("storeFile")?.let { path -> File(path).let { if (it.isAbsolute) it else file(path) } }?.takeIf { it.isFile }
    val storePassword = value("storePassword")
    val keyAlias = value("keyAlias")
    val keyPassword = value("keyPassword")
    if (storeFile == null || storePassword == null || keyAlias == null || keyPassword == null) null
    else mapOf("storeFile" to storeFile, "storePassword" to storePassword, "keyAlias" to keyAlias, "keyPassword" to keyPassword)
}

fun Exec.recordMarker(name: String) {
    val marker = layout.buildDirectory.file("reports/checks/$name.ok")
    outputs.file(marker)
    doLast {
        val file = marker.get().asFile
        file.parentFile.mkdirs()
        file.writeText("ok\n")
    }
}

val scriptSdkInputs = fileTree("sdk/script-sdk") { exclude("node_modules/**") }
val moduleSources = fileTree("apps/module/src/main") { exclude("rust/target/**") }
val patcherSources = fileTree("apps/patcher/src/main") { exclude("rust/target/**") }
val coreSources = fileTree("core") { exclude("**/build/**") }
val moduleBoundarySources = fileTree("apps/module") {
    include("**/*.kt", "**/*.java", "**/*.rs", "**/*.kts")
    exclude("**/build/**", "**/test/**")
}
val sdkBoundarySources = fileTree("sdk") {
    include("**/*.kt", "**/*.java", "**/*.rs", "**/*.kts")
    exclude("**/build/**", "**/test/**")
}

tasks.register<Exec>("checkBoundaries") {
    group = "verification"
    description = "Check module boundaries and framework API isolation."
    inputs.files(
        "tools/check_boundaries.py",
        "settings.gradle.kts",
        "LICENSE",
        "NOTICE",
        "apps/patcher/LICENSE",
        "apps/module/build.gradle.kts",
        "apps/patcher/build.gradle.kts",
        "apps/patcher/lspatch.lock.json",
        "apps/module/src/debug/resources/META-INF/xposed/module.prop",
        "native",
        "packaging",
        "apps/module/src/main/cpp/build",
        "apps/module/src/main/cpp/licenses",
        "apps/patcher/src/main/assets/xposed_init",
        "apps/patcher/src/main/resources/META-INF/xposed",
        "apps/patcher/src/main/resources/module.prop",
        "apps/patcher/src/main/resources/customize.sh",
        "apps/patcher/src/main/cpp",
    )
    inputs.files(moduleSources, patcherSources, coreSources, scriptSdkInputs, moduleBoundarySources, sdkBoundarySources)
    recordMarker("boundaries")
    commandLine("python3", layout.projectDirectory.file("tools/check_boundaries.py").asFile)
}

tasks.register<Exec>("checkZygiskInstaller") {
    group = "verification"
    inputs.files(
        "tools/check_zygisk_installer.py",
        "apps/module/src/main/resources/customize.sh",
        "apps/module/src/main/resources/module.prop",
        "apps/module/src/main/resources/META-INF/com/google/android/update-binary",
    )
    recordMarker("zygisk-installer")
    commandLine("python3", layout.projectDirectory.file("tools/check_zygisk_installer.py").asFile)
}

tasks.register<Exec>("checkSplitBoundaries") {
    group = "verification"
    description = "Reject module and patcher dependency or APK payload leakage."
    inputs.files(
        "tools/test_split_boundaries.py",
        "tools/check_apks.py",
        "settings.gradle.kts",
        "apps/module/src/main/kotlin/io/github/nuke/oss/assembly/HostScope.kt",
        "apps/module/src/main/cpp/module.cpp",
        "apps/module/src/main/res/values/arrays.xml",
    )
    recordMarker("split-boundaries")
    commandLine("python3", layout.projectDirectory.file("tools/test_split_boundaries.py").asFile)
}

tasks.register<Exec>("checkScriptSdk") {
    group = "verification"
    description = "Run the script SDK's tests: manifest rules, packaging and its command line."
    workingDir = layout.projectDirectory.dir("sdk/script-sdk").asFile
    inputs.files(scriptSdkInputs)
    recordMarker("script-sdk")
    // A pattern, not a directory: from Node 24 on, a directory argument is no longer searched for tests.
    commandLine("node", "--test", "test/**/*.test.js")
}

tasks.register<Exec>("checkDevDevice") {
    group = "verification"
    description = "Run host-independent device tool contract tests."
    inputs.files(fileTree("tools/dev_device/nuke_dev") { exclude("**/__pycache__/**") },
        fileTree("tools/dev_device/tests") { exclude("**/__pycache__/**") }, "tools/check_apks.py")
    environment("PYTHONPATH", layout.projectDirectory.dir("tools/dev_device").asFile.absolutePath)
    recordMarker("dev-device")
    commandLine("python3", "-m", "unittest", "discover", "-s", "tools/dev_device/tests")
}

tasks.register("verify") {
    group = "verification"
    description = "Run Hook and patching contracts and build both applications."
    dependsOn(
        "checkBoundaries",
        "checkSplitBoundaries",
        "checkScriptSdk",
        "checkDevDevice",
        ":apps:patcher:checkRust",
        "checkZygiskInstaller",
        "checkApks",
        ":core:runtime:test",
        ":core:script:test",
        ":core:loader:testDebugUnitTest",
        ":apps:module:assembleDebug",
        ":apps:module:testDebugUnitTest",
        ":apps:patcher:assembleDebug",
        ":apps:patcher:testDebugUnitTest",
    )
}

tasks.register("checkApks") {
    group = "verification"
    dependsOn("checkDebugApk")
}

val releaseKeyed = extra["releaseSigning"] != null
val moduleVersionCode = providers.gradleProperty("nuke.versionCode").map { raw ->
    raw.trim().toIntOrNull()?.takeIf { it > 0 } ?: error("nuke.versionCode must be a positive integer: $raw")
}.orElse(8)

for ((buildType, taskBuildType) in listOf("debug" to "Debug", "release" to "Release")) {
    tasks.register<Exec>("check${taskBuildType}Apk") {
        group = "verification"
        dependsOn(":apps:module:assemble$taskBuildType", ":apps:patcher:assemble$taskBuildType")
        // The two applications carry a release key only when local.properties names it.
        val suffix = if (buildType == "release" && !releaseKeyed) "-unsigned" else ""
        val moduleApk = layout.projectDirectory.file("apps/module/build/outputs/apk/$buildType/module-$buildType$suffix.apk").asFile
        val patcherApk = layout.projectDirectory.file("apps/patcher/build/outputs/apk/$buildType/patcher-$buildType$suffix.apk").asFile
        val reportFile = layout.buildDirectory.file("reports/apks/$buildType.json").get().asFile
        val expectedVersionCode = moduleVersionCode.get()
        inputs.files(
            moduleApk,
            patcherApk,
            layout.projectDirectory.file("tools/check_apks.py").asFile,
            layout.projectDirectory.file("apps/module/src/main/kotlin/io/github/nuke/oss/assembly/HostScope.kt").asFile,
            layout.projectDirectory.file("apps/module/src/main/cpp/module.cpp").asFile,
            layout.projectDirectory.file("apps/module/src/main/res/values/arrays.xml").asFile,
            layout.projectDirectory.file("apps/patcher/lspatch.lock.json").asFile,
            layout.projectDirectory.file("apps/patcher/src/main/resources/third-party/LSPatch-NOTICE.txt").asFile,
            layout.projectDirectory.file("build/lspatch/lspatch-engine.jar").asFile,
        )
        inputs.dir(layout.projectDirectory.dir("apps/module/src/main/resources"))
        inputs.files(fileTree("apps/module/src/$buildType/resources"))
        inputs.dir(layout.projectDirectory.dir("build/lspatch/resources"))
        inputs.property("expectedVersionCode", expectedVersionCode)
        inputs.property("buildType", buildType)
        outputs.file(reportFile)
        commandLine(
            "python3", layout.projectDirectory.file("tools/check_apks.py").asFile,
            moduleApk,
            "--patcher", patcherApk,
            "--expected-version-code", expectedVersionCode.toString(),
            "--build-type", buildType,
            "--report", reportFile,
        )
    }
}

tasks.register("verifyRelease") {
    group = "verification"
    description = "Run contracts and inspect both applications in Debug and R8 Release."
    dependsOn("verify", "checkReleaseApk")
}
