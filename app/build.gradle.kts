plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "com.yingqiao.bridge"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.yingqiao.bridge"
        minSdk = 35
        targetSdk = 35
        versionCode = 31
        versionName = "1.0.2"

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
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.6.1+1")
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
