plugins {
    alias(libs.plugins.android.library)
}

// 自 android-pro-iap skill 的 corekit 模板拷入（Java module，namespace com.common.corekit）。
// 模板的 Groovy build.gradle 改成 Kotlin DSL 並走 Version Catalog（04 §4.3）。
android {
    namespace = "com.common.corekit"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        consumerProguardFiles("proguard-rules.pro")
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
}

dependencies {
    implementation(libs.androidx.annotation)
    // 統計 + Remote Config；經 api 傳遞給宿主，宿主不重複宣告
    api(platform(libs.firebase.bom))
    api(libs.firebase.analytics)
    api(libs.firebase.config)
    // Google Play 內購（Pro 買斷）；8.x 為 Play 2026-08-31 起的最低要求版本
    api(libs.play.billing)

    // 还原结果等纯函数的 JVM 单测（19 D3）
    testImplementation(libs.junit)
}
