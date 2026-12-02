plugins {
    id("com.android.application")
}

android {
    namespace = "com.lcs.likehaptic"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.lcs.likehaptic"
        minSdk = 21
        targetSdk = 28
        versionCode = 9
        versionName = "1.9"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
}
