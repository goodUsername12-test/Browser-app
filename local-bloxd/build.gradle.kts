import java.io.FileInputStream
import java.util.zip.ZipFile
import java.security.MessageDigest
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

val signingProps = Properties().apply {
    val f = rootProject.file("signing.properties")
    if (f.exists()) load(FileInputStream(f))
}

val ciKeystorePath: String? = System.getenv("FABLE_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
val ciKeystoreFile: File? = ciKeystorePath?.let { File(it) }?.takeIf { it.isFile }


// Keep the existing repository-wide unit-test entry point after splitting the flavors.
if (tasks.findByName("testDebugUnitTest") == null) {
    tasks.register("testDebugUnitTest") { dependsOn("testOfflineDebugUnitTest", "testWifiDebugUnitTest") }
}
// Exercise the offline service contract on the GitHub runner without private assets.
if (System.getenv("GITHUB_ACTIONS") == "true") {
    val serviceTests = tasks.register<Exec>("testDeviceServices") {
        workingDir(projectDir)
        commandLine("node", "--test", "harness/device-services.test.mjs")
    }
    tasks.named("testDebugUnitTest").configure { dependsOn(serviceTests) }
}
val deviceAssets = tasks.register<Sync>("stageDeviceAssets") {
    from("src/main/assets") {
        include("bloxd/local_bloxd_engine.js", "bloxd/original-terrain.js", "bloxd/local-device.js", "bloxd/peer.js",
            "bloxd/bloxd_protocol_map.json", "bloxd/bloxd_world_meta.json", "bloxd/device-services.mjs",
            "bloxd/static/js/7rp1w.156.69c43f4d.chunk.js")
    }
    // CI ships the importer only. The verified pack stays on the user's device.
    if (System.getenv("GITHUB_ACTIONS") != "true" && project.findProperty("localBloxd.bundleClient") == "true") {
        from("client") { include("December-client.zip") }
    }
    into(layout.buildDirectory.dir("deviceAssets"))
}
android {
    sourceSets.getByName("main") {
        assets.setSrcDirs(listOf(layout.buildDirectory.dir("deviceAssets").get().asFile))

    }
    flavorDimensions += "network"
    productFlavors {
        create("offline") { dimension = "network" }
        create("wifi") {
            dimension = "network"
            applicationId = "com.fable.localbloxd.wifi"
        }
    }
    namespace = "com.fable.localbloxd"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.fable.localbloxd.preview"
        minSdk = 26
        targetSdk = 35
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = 15
        versionName = "1.6.1-offline-preview"

        externalNativeBuild {
            cmake {
                cppFlags("-std=c++20", "-O3", "-Wall", "-Wextra")
            }
        }
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
            storeType = "PKCS12"
        }
        if (ciKeystoreFile != null) {
            create("ci") {
                storeFile = ciKeystoreFile
                storePassword = System.getenv("FABLE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("FABLE_KEY_ALIAS")
                keyPassword = System.getenv("FABLE_KEY_PASSWORD")
            }
        }
        if (signingProps.isNotEmpty()) {
            create("release") {
                storeFile = rootProject.file(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = when {
                signingProps.isNotEmpty() -> signingConfigs.getByName("release")
                ciKeystoreFile != null -> signingConfigs.getByName("ci")
                else -> signingConfigs.getByName("debug")
            }
        }
        debug {
            applicationIdSuffix = ".debug"
            if (ciKeystoreFile != null) {
                signingConfig = signingConfigs.getByName("ci")
            }
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            val abis = (project.findProperty("fable.abis") as String?)
                ?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
                ?: listOf("arm64-v8a")
            include(*abis.toTypedArray())
            isUniversalApk = false
        }
    }

    val sdkRoot = System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")
    val hasNdk = sdkRoot?.let { File(it, "ndk").listFiles()?.any { d -> d.isDirectory } } == true
    val hasCmake = sdkRoot?.let { File(it, "cmake").exists() } == true || File("/usr/bin/cmake").canExecute()
    if (hasNdk && hasCmake) {
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    androidResources {
        noCompress += listOf("woff2", "glb", "wasm", "ogg")
    }
}

tasks.matching { it.name == "preBuild" || (it.name.startsWith("merge") && it.name.endsWith("Assets")) }.configureEach {
    dependsOn(deviceAssets)
}
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.webkit)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}

abstract class BuildLocalBloxdRustTask : DefaultTask() {
    @get:InputDirectory
    abstract val rustProjectDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun buildRust() {
        val outRoot = outputDir.get().asFile.apply { mkdirs() }
        try {
            val sdk = System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT") ?: return
            val ndkDir = File(sdk, "ndk").listFiles()?.filter { it.isDirectory }?.maxByOrNull { it.name } ?: return
            val llvmBin = File(ndkDir, "toolchains/llvm/prebuilt/linux-x86_64/bin")
            val aarchLinker = File(llvmBin, "aarch64-linux-android26-clang")
            val x86Linker = File(llvmBin, "x86_64-linux-android26-clang")

            val home = System.getProperty("user.home").orEmpty()
            val cargoBin = File(home, ".cargo/bin")
            val rustupExe = if (File(cargoBin, "rustup").canExecute()) File(cargoBin, "rustup").absolutePath else "rustup"
            val cargoExe = if (File(cargoBin, "cargo").canExecute()) File(cargoBin, "cargo").absolutePath else "cargo"

            val addProc = ProcessBuilder(rustupExe, "target", "add", "aarch64-linux-android", "x86_64-linux-android")
                .redirectErrorStream(true).start()
            val addLog = addProc.inputStream.bufferedReader().readText()
            val addCode = addProc.waitFor()
            if (addCode != 0) {
                logger.warn("Local Bloxd rustup target add exited $addCode: $addLog")
            }

            val manifest = File(rustProjectDir.get().asFile, "Cargo.toml").absolutePath
            val targets = listOf(
                Triple("aarch64-linux-android", "arm64-v8a", aarchLinker),
                Triple("x86_64-linux-android", "x86_64", x86Linker)
            )
            for ((rustTarget, abi, linker) in targets) {
                if (!linker.canExecute()) {
                    logger.warn("Local Bloxd Rust linker missing for $rustTarget: ${linker.absolutePath}")
                    continue
                }
                val pb = ProcessBuilder(
                    cargoExe, "build", "--manifest-path", manifest, "--release", "--target", rustTarget
                ).redirectErrorStream(true)
                val env = pb.environment()
                env["CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER"] = aarchLinker.absolutePath
                env["CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER"] = x86Linker.absolutePath
                env["RUSTFLAGS"] = "-C link-arg=-Wl,-z,max-page-size=16384"
                val proc = pb.start()
                val logOut = proc.inputStream.bufferedReader().readText()
                val exit = proc.waitFor()
                if (exit == 0) {
                    val soFile = File(rustProjectDir.get().asFile, "target/$rustTarget/release/liblocal_bloxd_rust.so")
                    if (soFile.isFile) {
                        val dest = File(File(outRoot, abi).apply { mkdirs() }, "liblocal_bloxd_rust.so")
                        soFile.copyTo(dest, overwrite = true)
                        logger.lifecycle("Built Local Bloxd Rust $abi/liblocal_bloxd_rust.so (${dest.length() / 1024} KB)")
                    } else {
                        logger.warn("Local Bloxd Rust output missing: ${soFile.absolutePath}")
                    }
                } else {
                    logger.warn("Local Bloxd Cargo build failed ($exit) for $rustTarget: $logOut")
                }
            }
        } catch (e: Exception) {
            logger.warn("Local Bloxd Rust build skipped: ${e.message}")
        }
    }
}

val buildLocalBloxdRust by tasks.registering(BuildLocalBloxdRustTask::class) {
    rustProjectDir.set(rootProject.layout.projectDirectory.dir("rust/local_bloxd_rust"))
    outputDir.set(layout.buildDirectory.dir("generated/rustJniLibs"))
}

android.sourceSets.getByName("main").jniLibs.srcDir(buildLocalBloxdRust.flatMap { it.outputDir })

tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }.configureEach {
    dependsOn(buildLocalBloxdRust)
}

// Limit legacy APK staging to unqualified combined CI tasks. The existing workflow
// collects the APKs and a small, separately downloadable verification bundle.
if (System.getenv("GITHUB_ACTIONS") == "true" &&
    gradle.startParameter.taskNames.any { it == "assembleDebug" || it == "assembleRelease" } &&
    !providers.gradleProperty("fable.abis").orNull.orEmpty().contains("x86_64")) {
    for (kind in listOf("debug", "release")) {
        val cap = if (kind == "release") "Release" else "Debug"
        val generated = layout.buildDirectory.dir("outputs/apk")
        val output = rootProject.layout.projectDirectory.dir("app/build/outputs/apk/$kind")
        val report = rootProject.layout.projectDirectory.dir("app/build/reports/local-bloxd/$kind")
        val stage = tasks.register("reportLocalBloxd$cap") {
            mustRunAfter(":app:assemble$cap")
            doLast {
                output.asFile.mkdirs()
                report.asFile.mkdirs()
                val results = mutableListOf<String>()
                val sdk = System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")
                    ?: error("Android SDK path unavailable")
                val tools = File(sdk, "build-tools").listFiles().orEmpty().filter { File(it, "aapt").isFile && File(it, "apksigner").isFile }.maxByOrNull { it.name }
                    ?: error("SDK build-tools unavailable")
                fun runSdk(tool: String, vararg args: String): String {
                    val p = ProcessBuilder(listOf(File(tools, tool).absolutePath) + args.toList()).redirectErrorStream(true).start()
                    val text = p.inputStream.bufferedReader().use { it.readText() }
                    check(p.waitFor() == 0) { "$tool failed: $text" }
                    return text
                }
                for (edition in listOf("offline", "wifi")) {
                    val apk = generated.get().dir("$edition/$kind").asFile
                        .listFiles().orEmpty().single { it.name.endsWith("arm64-v8a-$kind.apk") }
                    ZipFile(apk).use { zip ->
                        val names = zip.entries().asSequence().map { it.name }.toSet()
                        check(names.containsAll(listOf("classes.dex", "AndroidManifest.xml", "assets/bloxd/original-terrain.js",
                            "assets/bloxd/peer.js", "assets/bloxd/local-device.js", "assets/bloxd/local_bloxd_engine.js",
                            "assets/bloxd/device-services.mjs", "assets/bloxd/bloxd_protocol_map.json", "assets/bloxd/bloxd_world_meta.json")))
                        check(names.none { it.startsWith("assets/bloxd/local26/") || it.startsWith("assets/bloxd/static/js/awn0ps.") ||
                            it.endsWith("December-client.zip") || it.endsWith(".jks") || it.endsWith(".keystore") })
                    }
                    runSdk("apksigner", "verify", apk.absolutePath)
                    val perms = runSdk("aapt", "dump", "permissions", apk.absolutePath)
                    val badging = runSdk("aapt", "dump", "badging", apk.absolutePath)
                    val pkg = (if (edition == "wifi") "com.fable.localbloxd.wifi" else "com.fable.localbloxd.preview") +
                        (if (kind == "debug") ".debug" else "")
                    val launcher = if (edition == "wifi") "Launcher" else "LocalBloxdActivity"
                    check(badging.contains("package: name='$pkg'")) { "Wrong application ID for $edition/$kind" }
                    check(badging.contains("launchable-activity: name='com.fable.localbloxd.$launcher'")) { "Wrong launcher for $edition" }
                    for (permission in listOf("INTERNET", "ACCESS_NETWORK_STATE")) {
                        check(perms.contains("android.permission.$permission'") == (edition == "wifi")) { "Unexpected $permission for $edition" }
                    }
                    report.file("permissions-$edition.txt").asFile.writeText(perms)
                    val name = "z-local-bloxd-$edition-arm64-v8a-$kind.apk"
                    fun digest(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
                    val sha = digest(apk)
                    check(digest(apk.copyTo(output.file(name).asFile, overwrite = true)) == sha)
                    if (kind == "release") check(digest(apk.copyTo(report.file(name).asFile, overwrite = true)) == sha)
                    results.add("$sha  $name")
                    println("Local Bloxd verified contents: $name ${apk.length()} bytes $sha")
                }
                report.file("SHA256SUMS.txt").asFile.writeText(results.joinToString("\n", postfix = "\n"))
            }
        }
        tasks.matching { it.name == "assemble$cap" }.configureEach { finalizedBy(stage) }
    }
}
