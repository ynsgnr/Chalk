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
