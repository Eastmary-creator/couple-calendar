plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

/* v1.3.2 — 고정 서명 키(CI Secrets로 복원 · 저장소 밖 보관).
   환경변수가 모두 있고 키스토어 파일이 실제로 있을 때만 fixedRelease 서명을 사용하고,
   없으면(로컬 빌드·fork 등) 기존 debug 서명으로 안전하게 폴백한다. */
val fixedKeystorePath = System.getenv("ANDROID_KEYSTORE_PATH").orEmpty()
val fixedKeystorePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD").orEmpty()
val fixedKeyAlias = System.getenv("ANDROID_KEY_ALIAS").orEmpty()
val fixedKeyPassword = System.getenv("ANDROID_KEY_PASSWORD").orEmpty()
val hasFixedSigning = fixedKeystorePath.isNotBlank() &&
    file(fixedKeystorePath).exists() &&
    fixedKeystorePassword.isNotBlank() &&
    fixedKeyAlias.isNotBlank() &&
    fixedKeyPassword.isNotBlank()

android {
    namespace = "com.sanghun.couplecalendar"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.sanghun.couplecalendar"
        minSdk = 26
        targetSdk = 34
        versionCode = 6
        versionName = "1.3.2"
    }

    signingConfigs {
        if (hasFixedSigning) {
            create("fixedRelease") {
                storeFile = file(fixedKeystorePath)
                storePassword = fixedKeystorePassword
                keyAlias = fixedKeyAlias
                keyPassword = fixedKeyPassword
                storeType = "JKS"
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            /* 고정 서명 키가 있으면 debug APK도 같은 키로 서명 → 다음부터는 덮어쓰기 업데이트 */
            signingConfig = if (hasFixedSigning) signingConfigs.getByName("fixedRelease") else signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
            signingConfig = if (hasFixedSigning) signingConfigs.getByName("fixedRelease") else signingConfigs.getByName("debug")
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
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.0")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
}
