import com.android.build.api.artifact.SingleArtifact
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
        versionCode = 45
        versionName = "1.1"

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
val surroundDir = layout.buildDirectory.dir("generated/surround")
val surroundLib = surroundDir.map { it.file("arm64-v8a/libguarded_dts.so") }

if (surroundEnabled) {
    val ndkRevision = "27.2.12479018"
    val localNdk = rootProject.file(".scratch/ndk")
    val ndk = providers.gradleProperty("fnBridgeNdk").orElse(providers.gradleProperty("previewNdk"))
        .orNull?.let { rootProject.file(it) }
        ?: localNdk.takeIf { it.isDirectory }
        ?: androidComponents.sdkComponents.sdkDirectory.get().dir("ndk/$ndkRevision").asFile
    val archivePath = providers.gradleProperty("fnBridgeFfmpegArchive").orNull
    val archive = rootProject.file(archivePath ?: ".scratch/ffmpeg.tar.gz")
    val script = rootProject.file("tools/build_surround.py")
    val source = file("src/main/cpp/guarded_dts.c")
    val python = providers.gradleProperty("fnBridgePython").getOrElse("python3")
    val offline = gradle.startParameter.isOffline
    val fetchHeaders = tasks.register<Exec>("fetchSurroundHeaders") {
        onlyIf { archivePath == null && !offline && !archive.exists() }
        commandLine(python, script, "--fetch", archive)
    }
    val bridge = tasks.register<Exec>("buildSurround") {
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
            commandLine(python, script, ndk, archive, decoderAar.singleFile, source, surroundLib.get().asFile)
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
                        zip.getInputStream(guarded).readBytes().contentEquals(surroundLib.get().asFile.readBytes())) {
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
