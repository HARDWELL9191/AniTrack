// Google's own FFmpeg audio decoder for Media3, built by tools/build_ffmpeg_audio.sh.
plugins { id("com.android.library") }
val media = rootProject.file("engines/media/libraries/decoder_ffmpeg")
android {
    namespace = "androidx.media3.decoder.ffmpeg"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    ndkVersion = "30.0.16248370"
    defaultConfig {
        minSdk = 36
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        consumerProguardFiles(File(media, "proguard-rules.txt"))
    }
    sourceSets.getByName("main") {
        manifest.srcFile(File(media, "src/main/AndroidManifest.xml"))
        java.directories.add(File(media, "src/main/java").path)
    }
    externalNativeBuild { cmake { path = File(media, "src/main/jni/CMakeLists.txt"); version = "3.22.1" } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
dependencies {
    val media3 = "1.11.2"
    api("androidx.media3:media3-decoder:$media3")
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.annotation:annotation:1.10.0")
    compileOnly("org.checkerframework:checker-qual:3.51.1")
}
