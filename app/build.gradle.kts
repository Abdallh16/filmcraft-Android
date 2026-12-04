plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.reelcode.lite"
    compileSdk = 33
    defaultConfig {
        applicationId = "app.reelcode.lite"
        minSdk = 21
        targetSdk = 28
        versionCode = 30
        versionName = "0.19.5"
    }
    val ks = System.getenv("KEYSTORE_PATH")
    signingConfigs {
        if (ks != null && file(ks).exists()) {
            create("release") {
                storeFile = file(ks)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    kotlinOptions { jvmTarget = "1.8" }
    lint { abortOnError = false; checkReleaseBuilds = false }
}

dependencies {
    implementation("com.caverock:androidsvg-aar:1.4")
    implementation("com.airbnb.android:lottie:6.4.0")
}
