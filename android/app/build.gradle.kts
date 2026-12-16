plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "kr.docink.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "kr.docink.app"
        minSdk = 26
        targetSdk = 35
        versionCode = (System.getenv("VERSION_CODE") ?: "1").toInt()
        versionName = System.getenv("VERSION_NAME") ?: "0.1-dev"
        ndk { abiFilters += (System.getenv("ABIS") ?: "arm64-v8a,x86_64").split(",") }
    }

    // 개인용 배포 서명 키. 같은 키로 서명해야 새 버전을 덮어 설치할 수 있다.
    signingConfigs {
        create("release") {
            storeFile = file("../keystore/doc-ink.jks")
            storePassword = "doc-ink-store"
            keyAlias = "doc-ink"
            keyPassword = "doc-ink-store"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    // 글꼴(TTF)은 압축하지 않아야 바로 파일로 복사·사용하기 쉽다
    androidResources { noCompress += listOf("ttf") }
    packaging { jniLibs { useLegacyPackaging = false } }
}
