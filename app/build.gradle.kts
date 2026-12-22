plugins {
    id("com.android.application")
}

android {
    namespace = "com.example.multiaccount"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "com.example.multiaccount"
        minSdk = 26
        targetSdk = 36
        versionCode = 80
        versionName = "0.12.34"

        // GeckoView 的 AAR 含多个 CPU 架构，只打 arm64，APK 小很多
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    // 固定签名，保证每次构建的 APK 都能覆盖安装、不丢环境数据
    signingConfigs {
        create("release") {
            storeFile = file("multiaccount.keystore")
            storePassword = "multiaccount"
            keyAlias = "multiaccount"
            keyPassword = "multiaccount"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    // 版本固定，升级时只改这一行（见 AGENTS.md）
    implementation("org.mozilla.geckoview:geckoview-omni:162.0.20261214154921")
    // 坚果云（WebDAV）同步用；版本和互传项目一致
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
