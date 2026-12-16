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

    // 배포 서명 키는 저장소에 두지 않는다. CI 가 GitHub 비밀값에서 꺼내 파일로 만들고
    // SIGNING_STORE_FILE / SIGNING_PASSWORD 환경 변수로 알려 준다.
    val signFile = System.getenv("SIGNING_STORE_FILE")?.let { file(it) }?.takeIf { it.exists() }
    val signPw = System.getenv("SIGNING_PASSWORD")
    signingConfigs {
        if (signFile != null && signPw != null) create("release") {
            storeFile = signFile
            storePassword = signPw
            keyAlias = "doc-ink"
            keyPassword = signPw
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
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
