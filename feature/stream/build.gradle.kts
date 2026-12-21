plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.dylan.remotepad.feature.stream"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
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

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(project(":core:ui"))
    implementation(project(":core:session"))
    // 遠端連線：PSN token 生命週期與 NAT 判定（07 §3.4、§6）
    implementation(project(":core:net"))
    implementation(project(":core:data"))
    implementation(libs.androidx.navigation.compose)
    implementation(project(":core:input"))
    implementation(project(":core:media"))
    // AI 副駕駛：取幀登錄、提問 session、字幕條用的事件型別（docs/23/06 §2.1）
    implementation(project(":core:copilot"))
    // 直播助手（docs/28 §7.1）：串流頁只認得引擎的 host 介面，面板由 feature-live 以疊層掛鉤掛進來
    implementation(project(":core:live"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.hilt.navigation.compose)
    // PiP 參數與離開提示要直接拿 ComponentActivity（01 §4.3）
    implementation(libs.androidx.activity.compose)
    // 摺疊狀態（FoldingFeature），分割版面用（01 §4.7）
    implementation(libs.androidx.window)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test.junit)
}
