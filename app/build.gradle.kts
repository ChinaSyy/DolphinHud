plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.dolphin.hud"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.dolphin.hud"
        minSdk = 24
        targetSdk = 34
        versionCode = 3
        versionName = "1.0.2"
    }

    buildTypes {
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

dependencies {
    // 仅用它的 FileProvider 给系统安装器递 APK 文件 URI。
    implementation("androidx.core:core-ktx:1.17.0")
}
