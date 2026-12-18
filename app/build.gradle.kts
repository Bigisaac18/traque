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
        versionCode = 11
        versionName = "4.4"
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
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            // rendu des écrans en local : runtime Robolectric téléchargé à part
            it.systemProperty("robolectric.offline", "true")
            it.systemProperty("robolectric.dependency.dir", System.getenv("ROBO_DIR") ?: "/tmp/robo")
            it.systemProperty("shots.dir", System.getenv("SHOTS_DIR") ?: "build/shots")
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("org.osmdroid:osmdroid-android:6.1.20")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
