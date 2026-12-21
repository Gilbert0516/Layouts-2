plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

// AI 副駕駛的服務商 client、提示詞、key 儲存、取幀登錄、語音指令映射（docs/23/06 §2.1）。
// 沒有頁面：字幕條在 feature-stream、設定頁在 app。openai-kotlin 與 Ktor 只進這一個模組。
android {
    namespace = "com.dylan.remotepad.core.copilot"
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
    // ControllerState／ControllerButton（語音指令的輸出型別），不碰 JNI
    implementation(project(":core:session"))
    implementation(project(":core:data"))
    // AuxInputRegistry（語音脈衝）
    implementation(project(":core:input"))

    // 一個庫、三個 OpenAI 相容 base URL（docs/23/06 §3.3）；engine 明確指定 OkHttp，不靠 ServiceLoader
    implementation(libs.openai.client)
    implementation(libs.ktor.client.okhttp)
    // 攻略搜尋直打三條原生協定的 SSE（docs/23/08 §3.1）：HttpClient、HttpTimeout、bodyAsChannel 都是 core 的 API
    implementation(libs.ktor.client.core)

    implementation(libs.kotlinx.serialization.json)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test.junit)
}
