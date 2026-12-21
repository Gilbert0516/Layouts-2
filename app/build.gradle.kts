import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

// ---------------------------------------------------------------------------
// 發佈簽名：讀根目錄的 keystore.properties（與 .jks 一起被 .gitignore 排除）。
// 檔案不存在時 release 退回 debug 簽章——公開快照的獨立建置（04 §4.8 步驤 5）靠這條路。
// ---------------------------------------------------------------------------
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
val hasReleaseKeystore = keystoreProperties.getProperty("storeFile") != null

// ---------------------------------------------------------------------------
// Firebase：app/google-services.json 存在才套 google-services plugin（04 §4.1）。
// 公開快照沒有這個檔也要能建出可安裝的包；此時 corekit 的 Firebase 相關功能走 no-op。
// ---------------------------------------------------------------------------
val hasGoogleServices = file("google-services.json").exists()
// 內部演示工具（docs/23/06 §4.1）：lab/agent 目錄存在、且明確以 -Plab.enabled=true 開啟才編進去；公開快照沒有它。
// 2026-10-13 代操作整個擱置（docs/23/07 §11）：程式碼留著，預設連 debug 建置也不編，串流頁沒有 lab 入口。
val hasLab = findProject(":lab:agent") != null && findProperty("lab.enabled")?.toString() == "true"
if (hasGoogleServices) {
    apply(plugin = "com.google.gms.google-services")
}

android {
    namespace = "com.dylan.remotepad"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        // 正式 applicationId（04 §1.3 於 2026-09-07 定案、2026-09-15 改為此值，上傳 Play 後不可改）；
        // 不得含商標字樣（04 §5.6）。namespace 沿用開發期的 com.dylan.remotepad，兩者不同不影響建置與 Firebase。
        applicationId = "com.relaypad.remoteplay.app"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 111
        versionName = "1.1.1"
        buildConfigField("boolean", "FIREBASE_AVAILABLE", hasGoogleServices.toString())
        buildConfigField("boolean", "LAB", hasLab.toString())
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            buildConfigField("boolean", "LAB", "false")
            // R8 混淆 + 資源縮減（04 §5.7，依 android-r8-obfuscation skill）。
            // scan_reflection.sh 確認專案無 getIdentifier，資源縮減可開；
            // JNI 契約的 keep 在 core/session/consumer-rules.pro，序列化與 Room 由函式庫 consumer rules 覆蓋。
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = if (hasReleaseKeystore) signingConfigs.getByName("release")
                            else signingConfigs.getByName("debug")
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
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
        buildConfig = true
    }

    // 系統「應用程式語言」清單（Android 13+，19 A6、決策 13）：由 AGP 依 values-* 目錄產生
    // locale config 並寫進 manifest，不手寫 xml——新增或刪一個語言時兩邊不會對不上。
    // 預設語言（values/，不帶限定詞）是哪一種由 src/main/res/resources.properties 宣告。
    androidResources {
        generateLocaleConfig = true
    }
}

dependencies {
    implementation(project(":core:session"))
    implementation(project(":core:media"))
    implementation(project(":core:ui"))
    implementation(project(":core:data"))
    implementation(project(":core:input"))
    implementation(project(":core:net"))
    // AI 副駕駛的設定頁要讀 key 儲存與服務商設定（docs/23/06 §3.6）
    implementation(project(":core:copilot"))
    // AI 副駕駛設定頁的「申請 key」用 Custom Tabs 開服務商後台（docs/23/06 §3.6）
    implementation(libs.androidx.browser)
    // 只進 debug、且要 -Plab.enabled=true：release AAB 從同一個私有倉庫打，不能把代操作工具帶給使用者（03 §0）
    if (hasLab) debugImplementation(project(":lab:agent"))
    implementation(project(":feature:hosts"))
    implementation(project(":feature:controller"))
    implementation(project(":feature:stream"))
    // Android TV 頁面（M3b）：同一個 AAB，MainActivity 依裝置切換導航圖
    implementation(project(":feature:tv"))
    implementation(project(":feature:doctor"))
    // 直播助手（docs/28）：引擎在 core-live，精靈、面板與純淨模式頁在 feature-live
    implementation(project(":core:live"))
    implementation(project(":feature:live"))
    implementation(project(":corekit"))

    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.datastore.preferences)
    // 好評引導（01 §4.9）：只有殼層的首頁會請求評分卡，feature 模組只經 core-data 記使用量
    implementation(libs.play.review.ktx)
    // 應用內更新（flexible，docs/38 A2）：冷啟動查一次、下載完在底部出重新啟動橫條，只有殼層的 MainActivity 用
    implementation(libs.play.app.update.ktx)
    // 桌面小工具（01 §4.6）：主機捷徑，喚醒與進控制器模式
    implementation(libs.androidx.glance.appwidget)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.foundation)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test.junit)
}
