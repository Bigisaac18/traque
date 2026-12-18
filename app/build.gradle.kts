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
        versionCode = 15
        versionName = "6.0"
    }
    // Clé de signature privée : jamais dans le dépôt. GitHub la fournit à partir de ses
    // secrets (TRAQUE_KEYSTORE_B64, TRAQUE_KEYSTORE_PASSWORD) ; sans elle, la version
    // compilée est signée avec une clé de test et n'est pas publiée.
    val keystore = System.getenv("TRAQUE_KEYSTORE")?.let { file(it) }?.takeIf { it.exists() }
    signingConfigs {
        if (keystore != null) create("traque") {
            storeFile = keystore
            storePassword = System.getenv("TRAQUE_KEYSTORE_PASSWORD")
            keyAlias = "traque"
            keyPassword = System.getenv("TRAQUE_KEYSTORE_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (keystore != null) "traque" else "debug")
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
