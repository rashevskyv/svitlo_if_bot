plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.gms.google-services")
}

android {
    namespace = "ua.svitlo.widget"
    compileSdk = 35
    defaultConfig {
        applicationId = "ua.svitlo.widget"
        minSdk = 26
        targetSdk = 35
        // Raise versionCode for every APK put on the VPS: the app offers an update when the server has a higher one.
        versionCode = 23
        versionName = "3.2"  // 3.2: ring edge to edge, compact card, H:MM countdown; 3.1: update button shows download progress; 3.0: bigger widget ring
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isReturnDefaultValues = true; unitTests.isIncludeAndroidResources = true }
}

dependencies {
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-messaging")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
