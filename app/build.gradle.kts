plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.leafvibe.leafsound"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.leafvibe.leafsound"
        minSdk = 26
        targetSdk = 35
        versionCode = 16
        versionName = "0.14.1"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-session:1.11.1")
    implementation("androidx.media3:media3-common:1.11.1")
    implementation("androidx.documentfile:documentfile:1.0.1")
}
