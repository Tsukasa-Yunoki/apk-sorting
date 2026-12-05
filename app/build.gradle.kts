plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "app.roze.apksorter"
    compileSdk {
        version = release(36)
    }

    defaultConfig {
        applicationId = "app.roze.apksorter"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.2.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    // フレームワークのみ使用 (外部依存なし)
}
