plugins {
    id("com.android.application")
    kotlin("android")
}

android {
    namespace = "app.chalk"
    compileSdk = 35
    defaultConfig {
        applicationId = "app.chalk"
        minSdk = 24
        // 35 = Android 15 = LineageOS 22.2 on the Mi 6. Consequences: camera FGS needs FOREGROUND_SERVICE_CAMERA + CAMERA granted
        // before start, and edge-to-edge is enforced (MainActivity applies window insets). See README.md.
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += "arm64-v8a" }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("org.opencv:opencv:4.14.0")
    implementation(project(":core"))
    implementation(project(":server"))
    testImplementation(kotlin("test"))
}
