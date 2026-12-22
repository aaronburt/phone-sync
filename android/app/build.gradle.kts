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
        versionCode = providers.gradleProperty("appVersionCode").map(String::toInt).getOrElse(1)
        versionName = providers.gradleProperty("appVersionName").getOrElse("0.0-dev")
    }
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
