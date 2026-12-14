plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.phonesync"
    compileSdk = 34

    defaultConfig {
        applicationId = "app.phonesync"
        minSdk = 26
        targetSdk = 34
        // CI passes the real numbers (see .github/workflows/android.yml).
        versionCode = providers.gradleProperty("appVersionCode").map(String::toInt).getOrElse(1)
        versionName = providers.gradleProperty("appVersionName").getOrElse("0.0-dev")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

// No dependencies: the app uses only the Android SDK (and the Kotlin standard library
// that the Kotlin plugin adds).
