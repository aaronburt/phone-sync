plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.phonesync"
    compileSdk = 35

    defaultConfig {
        applicationId = "uk.co.aaronburt.phonesync"
        minSdk = 26
        targetSdk = 35
        // CI passes the real numbers (see .github/workflows/android.yml).
        versionCode = providers.gradleProperty("appVersionCode").map(String::toInt).getOrElse(1)
        versionName = providers.gradleProperty("appVersionName").getOrElse("0.0-dev")
    }
    // Releases are signed with a fixed key so that a new version installs over the old one (the app's own
    // "Install update" needs that). CI supplies the key from repository secrets; without them (a local
    // build, a pull request from a fork) the normal debug key is used and such a build can't update a release.
    signingConfigs {
        getByName("debug") {
            System.getenv("SIGNING_KEYSTORE")?.let { path ->
                storeFile = file(path)
                storePassword = System.getenv("SIGNING_PASSWORD")
                keyAlias = "phonesync"
                keyPassword = System.getenv("SIGNING_PASSWORD")
            }
        }
    }
    flavorDimensions += "push"
    productFlavors {
        create("standard") { dimension = "push" }
        create("fcm") { dimension = "push" }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        warningsAsErrors = true
        // OldTargetApi compares targetSdk against the newest platform installed on the runner
        // (API 36+ / 37+ on GitHub Actions), beyond AGP 8.7.3's tested max of API 35.
        disable += "OldTargetApi"
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    "fcmImplementation"(platform("com.google.firebase:firebase-bom:35.3.0"))
    "fcmImplementation"("com.google.firebase:firebase-messaging")
}

if (file("src/fcm/google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
    tasks.matching { it.name.startsWith("processStandard") && it.name.endsWith("GoogleServices") }.configureEach { enabled = false }
}

// The standard build has no runtime dependencies: only the Android SDK (and the Kotlin standard library
// that the Kotlin plugin adds). The fcm build adds Firebase Cloud Messaging. JUnit is used for JVM unit tests only.
