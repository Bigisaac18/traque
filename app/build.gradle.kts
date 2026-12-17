plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "fr.traque"
    compileSdk = 35

    defaultConfig {
        applicationId = "fr.traque"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "2.0"
    }
    // Clé de signature fixe, gardée dans le projet : chaque nouvelle version
    // s'installe par-dessus l'ancienne, sans désinstaller.
    signingConfigs {
        create("traque") {
            storeFile = file("traque.keystore")
            storePassword = "traque-app"
            keyAlias = "traque"
            keyPassword = "traque-app"
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("traque")
        }
        debug {
            signingConfig = signingConfigs.getByName("traque")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("org.osmdroid:osmdroid-android:6.1.20")
}
