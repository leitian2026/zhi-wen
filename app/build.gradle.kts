plugins {
    id("com.android.application")
}

// 内核版本，升级时只改这一行（见 AGENTS.md）；设置页“检查内核更新”也读它
val geckoVersion = "162.0.20261218144139"

android {
    namespace = "com.example.multiaccount"
    compileSdk = 37
    compileSdkMinor = 2

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        applicationId = "com.example.multiaccount"
        minSdk = 26
        targetSdk = 36
        versionCode = 235
        versionName = "0.24.26"
        buildConfigField("String", "GECKO_VERSION", "\"$geckoVersion\"")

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

    // 普通 APK 压缩原生库，减小分发体积；安装时由系统提取。
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    // GeckoView 的 omni.ja 保持不压缩，避免启动时额外解压。
    androidResources {
        noCompress += "ja"
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation("org.mozilla.geckoview:geckoview-omni:$geckoVersion")
    // 坚果云（WebDAV）同步用；版本和互传项目一致
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // 侧载安装的 APK 要靠它把 src/main/baseline-prof.txt 交给系统做预编译
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
}
