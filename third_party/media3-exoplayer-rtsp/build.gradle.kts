// Media3's RTSP module (androidx/media, tag 1.11.1) with three fixes that are not in a Media3
// release yet. It replaces the media3-exoplayer-rtsp artifact. Why, what changed and when to
// remove it: README.md in this folder.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "androidx.media3.exoplayer.rtsp"
    compileSdk = 36

    defaultConfig {
        // Media3 1.11.1's own minSdk, not the app's: a library may not ask for more than the app.
        minSdk = 23
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    // Must stay on the Media3 version the sources were copied from (libs.versions.toml: media3).
    api(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.annotation)
    // Annotations the upstream sources use; the published AARs do not expose them.
    compileOnly(libs.errorprone.annotations)
    compileOnly(libs.checker.qual)
    compileOnly(libs.kotlin.annotations.jvm)
    testImplementation(libs.junit)
}
