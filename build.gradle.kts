plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.room) apply false
    // 只放上 classpath；app 依 google-services.json 是否存在決定要不要 apply（04 §4.1）
    alias(libs.plugins.google.services) apply false
}

tasks.register<Delete>("clean") {
    description = "刪除根 build 目錄"
    delete(rootProject.layout.buildDirectory)
}
