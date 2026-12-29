plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}
val appVersion = rootProject.file("VERSION").readText().trim()
val abis = (findProperty("abis") as String? ?: "arm64-v8a,x86_64").split(",")

android {
    namespace = "com.jelly.jellyreco"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    ndkVersion = "30.0.16248370"
    defaultConfig {
        applicationId = "com.jelly.jellyreco"
        minSdk = 36
        targetSdk = 37
        versionName = appVersion
        // 0.0.1 = 1, 1.2.3 = 1002003: always higher for a newer version.
        versionCode = appVersion.split(".").map { it.toInt() }.let { (a, b, c) -> a * 1_000_000 + b * 1_000 + c }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += abis }
    }
    signingConfigs {
        System.getenv("ANDROID_KEY_FILE")?.let { file ->
            create("release") {
                storeFile = File(file); storeType = "PKCS12"; keyAlias = "jellyreco"
                storePassword = System.getenv("ANDROID_KEY_PASSWORD"); keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    sourceSets.getByName("main") {
        jniLibs.directories.add(rootProject.file("engines/mpv/jniLibs").path)
        kotlin.directories.add(rootProject.file("engines/mpv/java").path)
    }
    // libass and mpv both bring the NDK's own C++ library.
    packaging {
        jniLibs { pickFirsts += "**/libc++_shared.so" }
        resources { excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/*.version", "DebugProbesKt.bin") }
    }
    testOptions { animationsDisabled = true }
}

dependencies {
    val media3 = "1.11.2"
    implementation(project(":ffmpeg"))
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")   // what the server converts comes this way
    implementation("androidx.media3:media3-session:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("io.github.peerless2012:ass-media:0.5.1")
    implementation("io.github.peerless2012:ass-kt:0.5.1")   // the same library, for its subtitle tracks
    implementation("io.github.kyant0:backdrop:2.0.2")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")   // runs the AI model for anime
    implementation("io.coil-kt.coil3:coil-compose:3.7.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.7.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.4.1")
}

// What's really inside the app, for tools/check_licenses.py.
tasks.register("listParts") {
    val root = configurations.named("releaseRuntimeClasspath").flatMap { it.incoming.resolutionResult.rootComponent }
    val out = layout.buildDirectory.file("parts.txt")
    outputs.file(out)
    outputs.upToDateWhen { false }
    doLast {
        val seen = sortedSetOf<String>()
        fun walk(c: org.gradle.api.artifacts.result.ResolvedComponentResult) {
            c.dependencies.filterIsInstance<org.gradle.api.artifacts.result.ResolvedDependencyResult>().forEach { if (seen.add(it.selected.id.displayName)) walk(it.selected) }
        }
        walk(root.get())
        out.get().asFile.apply { parentFile.mkdirs() }.writeText(seen.joinToString("\n"))
    }
}
