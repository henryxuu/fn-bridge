import com.android.build.api.artifact.SingleArtifact
import java.security.MessageDigest
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose.compiler)
}

val ffmpegDependency = "org.jellyfin.media3:media3-ffmpeg-decoder:1.6.1+1"

android {
    namespace = "com.yingqiao.bridge"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.yingqiao.bridge"
        minSdk = 35
        targetSdk = 35
        versionCode = 56
        versionName = "1.1.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters.add("arm64-v8a") }
    }

    // A side-by-side QA install has its own data directory. Release always uses the main ID.
    val sideBySide = providers.gradleProperty("fnBridgePreview").orNull == "true"
    if (sideBySide) {
        sourceSets.getByName("debug").res.setSrcDirs(listOf("src/preview/res"))
    }
    buildTypes {
        debug {
            applicationIdSuffix = if (sideBySide) ".preview" else ".debug"
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(platform(libs.spatial.bom))
    implementation(libs.spatial.core)
    implementation(libs.spatial.ui.platform)
    implementation(libs.spatial.ui.foundation)
    implementation(libs.spatial.ui.design)
    implementation(libs.spatial.ui.sense)
    implementation(libs.spatial.ui.tracking)
    implementation(libs.androidx.annotation)
    implementation(libs.androidx.appcompat)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.security:security-crypto:1.1.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Media3 ExoPlayer surface output for 4K HDR, native stereo and VR.
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.hls)
    // In-process FFmpeg audio decoder (E-AC-3 / DDP5.1 Atmos / AC-3 / DTS / TrueHD) for lossless 4K Direct Play
    implementation(ffmpegDependency)
    testImplementation(libs.junit)
    // Real org.json for JVM unit tests: the Android SDK stub throws on every method.
    testImplementation("org.json:json:20240303")
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.tooling.preview)
}

configurations.all {
    resolutionStrategy {
        exclude("androidx.compose.ui", "ui")
        exclude("androidx.compose.ui", "ui-graphics")
        exclude("androidx.compose.ui", "ui-text")
        exclude("androidx.compose.foundation", "foundation")
    }
}

// Fail closed for sparse checkouts that omit the license from Android assets.
val verifyBundledLicense by tasks.registering {
    val source = rootProject.layout.projectDirectory.file("LICENSE")
    val bundled = layout.projectDirectory.file("src/main/assets/licenses/GPL-3.0.txt")
    inputs.files(source, bundled)
    doLast {
        check(bundled.asFile.isFile && source.asFile.length() > 0 &&
            source.asFile.readBytes().contentEquals(bundled.asFile.readBytes())) {
            "Missing or inconsistent GPL text. Restore app/src/main/assets/licenses before building."
        }
    }
}
tasks.named("preBuild").configure { dependsOn(verifyBundledLicense) }

// Both build types ship the same decoder. Only explicitly requested control builds
// omit it. The runtime independently checks whether the current track is eligible.
val surroundEnabled = providers.gradleProperty("fnBridgeSurround")
    .orElse(providers.gradleProperty("fnBridgeDtsPreview"))
    .orElse("true").get().toBooleanStrict()
val decoderAar = configurations.detachedConfiguration(
    dependencies.create("$ffmpegDependency@aar"),
).apply { isTransitive = false }
// Vibe Lab builds from a checkout without a Python/NDK bootstrap step.
// Keep the bundled input out of src/main so control builds cannot pick it up.
val rebuildSurround = providers.gradleProperty("fnBridgeRebuildSurround")
    .orElse("false").get().toBooleanStrict()
val surroundDir = if (rebuildSurround) layout.buildDirectory.dir("generated/surround").get()
    else layout.projectDirectory.dir("src/surround/jniLibs")
val surroundLib = surroundDir.file("arm64-v8a/libguarded_dts.so")

fun ByteArray.sha256() = MessageDigest.getInstance("SHA-256").digest(this)
    .joinToString("") { "%02x".format(it) }

if (surroundEnabled) {
    val script = rootProject.file("tools/build_surround.py")
    val source = file("src/main/cpp/guarded_dts.c")
    val bridge = if (rebuildSurround) {
        val ndkRevision = "27.2.12479018"
        val localNdk = rootProject.file(".scratch/ndk")
        val ndk = providers.gradleProperty("fnBridgeNdk").orElse(providers.gradleProperty("previewNdk"))
            .orNull?.let { rootProject.file(it) }
            ?: localNdk.takeIf { it.isDirectory }
            ?: androidComponents.sdkComponents.sdkDirectory.get().dir("ndk/$ndkRevision").asFile
        val archivePath = providers.gradleProperty("fnBridgeFfmpegArchive").orNull
        val archive = rootProject.file(archivePath ?: ".scratch/ffmpeg.tar.gz")
        val python = providers.gradleProperty("fnBridgePython").getOrElse("python3")
        val offline = gradle.startParameter.isOffline
        val fetchHeaders = tasks.register<Exec>("fetchSurroundHeaders") {
            onlyIf { archivePath == null && !offline && !archive.exists() }
            commandLine(python, script, "--fetch", archive)
        }
        tasks.register<Exec>("buildSurround") {
            dependsOn(fetchHeaders)
            inputs.files(ndk.resolve("source.properties"), archive, script, source, decoderAar)
            outputs.file(surroundLib)
            doFirst {
                check(ndk.resolve("source.properties").isFile) {
                    "Install NDK $ndkRevision or set -PfnBridgeNdk=/path/to/android-ndk-r27c. See docs/BUILD.md."
                }
                check(archive.isFile) {
                    "Missing $archive. Build online once or set -PfnBridgeFfmpegArchive=/path/to/ffmpeg.tar.gz. See docs/BUILD.md."
                }
                commandLine(python, script, ndk, archive, decoderAar.singleFile, source, surroundLib.asFile)
            }
        }
    } else {
        tasks.register("verifyBundledSurround") {
            val pinned = mapOf(
                surroundLib.asFile to "d1155b39f28805211a96dbaa682f5e346e528720073de6b565c14ed0a4917f75",
                source to "7863c5c88adf76ccf7ab14256af5d4abb7bc259a8e9958e59d815b85b1842e5b",
                script to "2a679b474962237e8e5de57aeacf50e0b6229881a83e798e0d1a705cd1c2aae0",
            )
            inputs.files(pinned.keys, decoderAar)
            doLast {
                pinned.forEach { (file, expected) ->
                    check(file.readBytes().sha256() == expected) {
                        "Unexpected ${file.name}. Rebuild and verify the bridge as described in docs/BUILD.md."
                    }
                }
                ZipFile(decoderAar.singleFile).use { aar ->
                    val jni = checkNotNull(aar.getEntry("jni/arm64-v8a/libffmpegJNI.so"))
                    check(aar.getInputStream(jni).readBytes().sha256() ==
                        "ec20c3b09a65164c61873f6c37b1bdb17df4a95d9cc63704b17ddb4af67e4a3b") {
                        "FFmpeg JNI does not match the bundled bridge. See docs/BUILD.md."
                    }
                }
            }
        }
    }
    // Keep both binaries identical to the pair used in the ABI check, regardless
    // of whether the host also has a different version of llvm-strip installed.
    android.packaging.jniLibs.keepDebugSymbols.addAll(
        listOf("**/libguarded_dts.so", "**/libffmpegJNI.so"),
    )
    android.sourceSets.getByName("main").jniLibs.srcDir(surroundDir)
    tasks.matching { it.name == "mergeDebugJniLibFolders" || it.name == "mergeReleaseJniLibFolders" }
        .configureEach { dependsOn(bridge) }
}

// Inspect the actual package, including on incremental builds that switch policy.
androidComponents.onVariants { variant ->
    val suffix = variant.name.replaceFirstChar { it.uppercase() }
    val apkDir = variant.artifacts.get(SingleArtifact.APK)
    val verify = tasks.register("verify${suffix}SurroundApk") {
        inputs.dir(apkDir)
        inputs.files(decoderAar)
        if (surroundEnabled) inputs.file(surroundLib)
        doLast {
            val apk = apkDir.get().asFile.listFiles { file -> file.extension == "apk" }?.singleOrNull()
                ?: error("Expected a single $suffix APK in ${apkDir.get().asFile}")
            val codecPath = "arm64-v8a/libffmpegJNI.so"
            val decoder = ZipFile(decoderAar.singleFile).use { aar ->
                aar.getInputStream(aar.getEntry("jni/$codecPath")).readBytes()
            }
            ZipFile(apk).use { zip ->
                val ffmpeg = checkNotNull(zip.getEntry("lib/$codecPath")) { "$apk is missing $codecPath" }
                val guarded = zip.getEntry("lib/arm64-v8a/libguarded_dts.so")
                if (surroundEnabled) {
                    check(zip.getInputStream(ffmpeg).readBytes().contentEquals(decoder)) {
                        "Unexpected FFmpeg native library in $apk"
                    }
                    check(guarded != null && guarded.size > 0 &&
                        zip.getInputStream(guarded).readBytes().contentEquals(surroundLib.asFile.readBytes())) {
                        "Missing or stale libguarded_dts.so in $apk"
                    }
                } else {
                    check(guarded == null) { "Control APK unexpectedly contains libguarded_dts.so" }
                }
            }
            logger.lifecycle("${apk.name}: guarded audio = $surroundEnabled")
        }
    }
    tasks.matching { it.name == "assemble$suffix" }.configureEach { dependsOn(verify) }
}
