plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.lockplayer"
    compileSdk = 33
    buildToolsVersion = "33.0.2"

    defaultConfig {
        applicationId = "com.example.lockplayer"
        minSdk = 26
        targetSdk = 33
        versionCode = 1
        versionName = "1.0"
    }

    // A fixed key lets new builds install over old ones without losing permissions.
    // CI provides it from repository secrets; without it the default debug key is used.
    val keystorePath = System.getenv("LOCKPLAYER_KEYSTORE")
    val keystorePassword = System.getenv("LOCKPLAYER_KEYSTORE_PASSWORD")
    val stableSigning = if (!keystorePath.isNullOrBlank() && file(keystorePath).exists() &&
        !keystorePassword.isNullOrBlank()
    ) {
        signingConfigs.create("stable") {
            storeFile = file(keystorePath)
            storeType = "pkcs12"
            storePassword = keystorePassword
            keyAlias = "lockplayer"
            keyPassword = keystorePassword
        }
    } else {
        null
    }

    buildTypes {
        debug {
            if (stableSigning != null) signingConfig = stableSigning
        }
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

// No dependencies beyond the Kotlin standard library (added by the Kotlin plugin).
