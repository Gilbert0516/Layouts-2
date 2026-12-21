plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

// 直播助手的引擎（docs/28 §7.1）：GL 合成器、編碼、混音、RTMP 發送、錄影、推流狀態機、
// 平台目錄與平台 API。沒有頁面，也不碰 JNI：遊戲聲的 PCM 經 core-session 的分路介面進來。
android {
    namespace = "com.dylan.remotepad.core.live"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        consumerProguardFiles("consumer-rules.pro")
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
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
}

dependencies {
    // ProFeature／ProGates、遊戲聲分路（RemoteSession 的 audio tap）
    implementation(project(":core:session"))
    // AppAnalytics、AppRemoteConfig
    implementation(project(":core:data"))

    // 平台 API 與聊天室（docs/28 §15.2：不把 Ktor 帶進這個模組）
    implementation(libs.okhttp)
    // YouTube 一鍵登入（docs/28 §6.2）：GIS AuthorizationClient，用套件名＋簽章認 client，不需要 client secret
    implementation(libs.play.services.auth)
    // 鏡頭小窗（docs/28 §7.5）
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test.junit)
}
