plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "org.open.cartoonstudio"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.open.cartoonstudio"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.1"
    }

    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
    // FFmpegKit calls this at runtime; include it explicitly to avoid NoClassDefFoundError.
    implementation("com.arthenica:smart-exception-java:0.2.1")
    // Community-maintained FFmpegKit continuation. LGPL build; no GPL encoder bundle.
    implementation("dev.ffmpegkit-maintained:ffmpeg-kit-full:8.1.7")
}
